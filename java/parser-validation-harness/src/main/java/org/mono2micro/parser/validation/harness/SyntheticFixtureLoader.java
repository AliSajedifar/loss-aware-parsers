package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.contract.resolution.ExternalOrigin;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.frontend.DeclarationCandidate;
import org.mono2micro.parser.frontend.DeclarationKind;
import org.mono2micro.parser.frontend.InvocationCandidate;
import org.mono2micro.parser.frontend.InvocationKind;
import org.mono2micro.parser.frontend.AnnotationCandidate;
import org.mono2micro.parser.frontend.AnnotationValueCandidate;
import org.mono2micro.parser.frontend.CommentCandidate;
import org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate;
import org.mono2micro.parser.frontend.ParseStatus;
import org.mono2micro.parser.frontend.LexicalCandidate;
import org.mono2micro.parser.frontend.ParsedUnit;
import org.mono2micro.parser.frontend.fixture.FixtureDefinition;
import org.mono2micro.parser.identity.IdentityKeyBuilders;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.source.SourceDocument;
import org.mono2micro.parser.source.SourceSpan;

public final class SyntheticFixtureLoader {
    private final ObjectMapper yaml = new ObjectMapper(new YAMLFactory());

    /**
     * Loads the fixture's single declared primary source. File identity is taken from the generic
     * topology load, so the single-file view and the multi-unit view cannot derive different
     * identities for the same file.
     */
    public LoadedSyntheticFixture load(Path fixtureRoot) throws IOException {
        Path root = fixtureRoot.toAbsolutePath().normalize();
        JsonNode manifest = read(root.resolve("fixture.yaml"));
        validateFixtureManifest(manifest);
        String variantId = manifest.path("default_variant").asText("");
        LoadedFixtureTopology topology = loadTopology(root, variantId);
        List<LoadedFixtureFile> files = topology.buildUnits().stream()
                .flatMap(unit -> unit.files().stream()).toList();
        if (files.size() != 1) throw new IllegalArgumentException("Fixture declares " + files.size()
                + " source files; use loadTopology/executeTopology for a multi-source run");
        return loadInternal(root, files.getFirst().source().fileId(), variantId);
    }

    public LoadedSyntheticFixture load(Path fixtureRoot, String fileId) throws IOException {
        Path root = fixtureRoot.toAbsolutePath().normalize();
        JsonNode manifest = read(root.resolve("fixture.yaml"));
        validateFixtureManifest(manifest);
        return loadInternal(root, fileId, manifest.path("default_variant").asText(""));
    }

    public LoadedSyntheticFixture loadVariant(Path fixtureRoot, String variantId) throws IOException {
        Path root = fixtureRoot.toAbsolutePath().normalize();
        return loadInternal(root, primaryFileId(root, variantId), variantId);
    }

    /**
     * File identity of a single-source fixture. Multi-source topologies have no single primary file,
     * so they must be loaded and executed through {@link #loadTopology}.
     */
    private String primaryFileId(Path root, String variantId) throws IOException {
        LoadedFixtureTopology topology = loadTopology(root, variantId);
        Path variantFrontend = variantId == null || variantId.isBlank()
                ? root.resolve("fake/frontend-input.yaml")
                : root.resolve("fake/frontend-input-" + variantId + ".yaml");
        List<LoadedFixtureFile> files = topology.buildUnits().stream()
                .flatMap(unit -> unit.files().stream()).toList();
        if (files.isEmpty()) throw new IllegalArgumentException("Fixture declares no controlled source file");
        Path defaultFrontend = root.resolve("fake/frontend-input.yaml");
        if (!Files.isRegularFile(variantFrontend) && !Files.isRegularFile(defaultFrontend))
            return files.stream().sorted().findFirst().orElseThrow().source().fileId();
        JsonNode primaryFrontend = read(Files.isRegularFile(variantFrontend)
                ? variantFrontend : defaultFrontend);
        String primaryPath = requiredText(primaryFrontend, "source");
        return files.stream().filter(file -> file.relativePath().equals(primaryPath)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "Primary frontend source is not declared in the fixture topology: " + primaryPath))
                .source().fileId();
    }

    /**
     * Loads the full declared build topology of a variant: every build unit, its source roots, its
     * semantic environment and its controlled source files with per-unit file identities.
     *
     * <p>This is generic. A single-unit fixture yields one unit with one root, so the multi-unit path
     * is the only execution model and no fixture needs bespoke loading code.
     */
    public LoadedFixtureTopology loadTopology(Path fixtureRoot, String variantId) throws IOException {
        Path root = fixtureRoot.toAbsolutePath().normalize();
        JsonNode manifest = read(root.resolve("fixture.yaml"));
        validateFixtureManifest(manifest);
        String fixtureId = requiredText(manifest, "id");
        String resolvedVariantId = variantId == null || variantId.isBlank()
                ? manifest.path("default_variant").asText("") : variantId;
        JsonNode variant = resolvedVariantId.isBlank() ? yaml.createObjectNode()
                : readDeclaredVariant(root, manifest, resolvedVariantId);
        OracleSnapshot snapshot = OracleSnapshot.capture(root.resolve("oracle"));

        // Pass 1: read every declared frontend input so the content manifest covers the whole topology
        // before any identity that depends on it is derived.
        List<UnitPlan> plans = new ArrayList<>();
        List<FixtureProvenance.SourceEntry> sources = new ArrayList<>();
        for (JsonNode unitNode : manifest.path("build_units")) {
            String unitPath = requiredText(unitNode, "path");
            var buildSystem = org.mono2micro.parser.repository.BuildSystem.valueOf(
                    requiredText(unitNode, "build_system"));
            List<String> sourceRoots = strings(unitNode.path("source_roots"));
            if (sourceRoots.isEmpty())
                throw new IllegalArgumentException("Build unit declares no source root: " + unitPath);
            List<FrontendInput> inputs = new ArrayList<>();
            for (String inputPath : frontendInputPaths(root, manifest, unitNode, resolvedVariantId)) {
                JsonNode frontendInput = read(safeResolve(root, inputPath));
                String sourceRelativePath = requiredText(frontendInput, "source");
                byte[] bytes = Files.readAllBytes(safeResolve(root, sourceRelativePath));
                inputs.add(new FrontendInput(sourceRelativePath, sourceRootOf(sourceRoots, sourceRelativePath,
                        unitPath), frontendInput, bytes));
                sources.add(new FixtureProvenance.SourceEntry(sourceRelativePath,
                        Hashing.sha256Hex(bytes)));
            }
            plans.add(new UnitPlan(unitPath, buildSystem, sourceRoots, inputs));
        }
        ExternalAuthorityCatalog externalAuthorities = externalAuthorityCatalog(plans);

        // Pass 2: derive snapshot provenance, then per-unit identity chains and parsed units.
        String contentManifestHash = FixtureProvenance.contentManifestHash(fixtureId, sources);
        var snapshotKey = FixtureProvenance.snapshotKey(fixtureId,
                manifest.path("fixture_version").asText(), contentManifestHash);
        IdentityService identities = new IdentityService();
        String snapshotId = identities.register(snapshotKey, fixtureId).value();
        String defaultRole = manifest.path("root_role").asText("PRODUCTION");
        String defaultOrigin = manifest.path("root_origin").asText("MANIFEST");
        List<String> excluded = strings(variant.path("excluded_build_units"));
        List<String> missing = strings(variant.path("missing_build_units"));
        List<String> active = strings(variant.path("active_build_units"));

        List<LoadedFixtureBuildUnit> units = new ArrayList<>();
        for (UnitPlan plan : plans) {
            BuildUnitParticipation participation = participation(plan.path(), active, excluded, missing);
            var unitKey = IdentityKeyBuilders.buildUnit(snapshotId, plan.buildSystem().name(), plan.path());
            String unitId = identities.register(unitKey, fixtureId + ":unit:" + plan.path()).value();
            List<LoadedFixtureFile> files = new ArrayList<>();
            for (FrontendInput input : plan.inputs()) {
                var rootKey = IdentityKeyBuilders.sourceRoot(unitId, input.sourceRootPath(), defaultRole, defaultOrigin);
                String rootId = identities.register(rootKey,
                        fixtureId + ":root:" + plan.path() + ":" + input.sourceRootPath()).value();
                var fileKey = IdentityKeyBuilders.sourceFile(rootId, input.sourceRelativePath());
                String fileId = identities.register(fileKey,
                        fixtureId + ":source:" + input.sourceRelativePath()).value();
                SourceDocument source = sourceDocument(input, fileId);
                files.add(new LoadedFixtureFile(input.sourceRelativePath(), input.sourceRootPath(),
                        source, frontendDefinition(input.document(), fileId, source,
                        externalAuthorities)));
            }
            units.add(new LoadedFixtureBuildUnit(plan.path(), plan.buildSystem(), plan.sourceRoots(),
                    participation, unitCompleteness(variant, participation, missing),
                    strings(variant.path("dependency_edges")), files));
        }
        snapshot.assertUnchanged();
        return new LoadedFixtureTopology(root, fixtureId, requiredText(manifest, "status"), manifest,
                resolvedVariantId, variant, units, snapshot);
    }

    /**
     * Frontend inputs of one build unit. A unit may declare {@code frontend_inputs} explicitly;
     * otherwise the single-unit convention {@code fake/frontend-input[-variant].yaml} applies.
     */
    private List<String> frontendInputPaths(Path root, JsonNode manifest, JsonNode unitNode, String variantId) {
        List<String> declared = strings(unitNode.path("frontend_inputs"));
        if (!declared.isEmpty()) {
            List<String> variantScoped = new ArrayList<>();
            for (String value : declared) {
                Path variantSpecific = root.resolve(withVariantSuffix(value, variantId));
                variantScoped.add(!variantId.isBlank() && Files.isRegularFile(variantSpecific)
                        ? withVariantSuffix(value, variantId) : value);
            }
            return variantScoped;
        }
        if (manifest.path("build_units").size() != 1)
            throw new IllegalArgumentException("A multi-unit fixture must declare frontend_inputs per build unit");
        Path variantFrontend = root.resolve("fake/frontend-input-" + variantId + ".yaml");
        return List.of(!variantId.isBlank() && Files.isRegularFile(variantFrontend)
                ? "fake/frontend-input-" + variantId + ".yaml" : "fake/frontend-input.yaml");
    }

    private String withVariantSuffix(String path, String variantId) {
        int extension = path.lastIndexOf(".yaml");
        return extension < 0 ? path : path.substring(0, extension) + "-" + variantId + ".yaml";
    }

    private String sourceRootOf(List<String> sourceRoots, String sourceRelativePath, String unitPath) {
        String best = null;
        for (String candidate : sourceRoots) {
            String prefix = candidate.endsWith("/") ? candidate : candidate + "/";
            if (sourceRelativePath.startsWith(prefix) && (best == null || candidate.length() > best.length()))
                best = candidate;
        }
        if (best == null) throw new IllegalArgumentException("Source " + sourceRelativePath
                + " is not inside any declared source root of build unit " + unitPath);
        return best;
    }

    private BuildUnitParticipation participation(String unitPath, List<String> active, List<String> excluded,
                                                 List<String> missing) {
        boolean isExcluded = excluded.contains(unitPath);
        boolean isMissing = missing.contains(unitPath);
        if (isExcluded && isMissing)
            throw new IllegalArgumentException("Build unit cannot be both excluded and missing: " + unitPath);
        if (isExcluded) return BuildUnitParticipation.EXCLUDED;
        if (isMissing) return BuildUnitParticipation.MISSING;
        if (!active.isEmpty() && !active.contains(unitPath))
            throw new IllegalArgumentException("Build unit " + unitPath
                    + " is neither active, excluded nor missing in this variant");
        return BuildUnitParticipation.ACTIVE;
    }

    /**
     * A variant may declare its resolution environment; a variant that removes a declared unit is
     * technically incomplete for the units that remain, because part of the project model is absent.
     */
    private org.mono2micro.parser.project.Completeness unitCompleteness(JsonNode variant,
                                                                        BuildUnitParticipation participation,
                                                                        List<String> missing) {
        if (!missing.isEmpty()) return participation == BuildUnitParticipation.MISSING
                ? org.mono2micro.parser.project.Completeness.INCOMPLETE
                : org.mono2micro.parser.project.Completeness.COMPLETE;
        if (variant.has("resolution_environment"))
            return org.mono2micro.parser.project.Completeness.valueOf(
                    variant.path("resolution_environment").asText());
        return org.mono2micro.parser.project.Completeness.COMPLETE;
    }

    private SourceDocument sourceDocument(FrontendInput input, String fileId) {
        SourceDocument source = SourceDocument.decode(fileId, input.bytes(),
                input.document().path("encoding").asText("UTF-8"));
        long declaredEnd = input.document().path("source_end_utf8").asLong(-1);
        if (declaredEnd != source.canonicalUtf8Bytes().length)
            throw new IllegalArgumentException("Fixture source_end_utf8=" + declaredEnd
                    + " does not equal actual UTF-8 byte length=" + source.canonicalUtf8Bytes().length
                    + " for " + input.sourceRelativePath());
        return source;
    }

    private record UnitPlan(String path, org.mono2micro.parser.repository.BuildSystem buildSystem,
                            List<String> sourceRoots, List<FrontendInput> inputs) { }

    private record FrontendInput(String sourceRelativePath, String sourceRootPath, JsonNode document,
                                 byte[] bytes) { }

    private LoadedSyntheticFixture loadInternal(Path fixtureRoot, String fileId, String variantId) throws IOException {
        Path root = fixtureRoot.toAbsolutePath().normalize();
        LoadedFixtureTopology topology = loadTopology(root, variantId);
        JsonNode manifest = topology.manifest();
        String fixtureId = requiredText(manifest, "id");
        LoadedFixtureFile selected = topology.buildUnits().stream()
                .flatMap(unit -> unit.files().stream())
                .filter(file -> file.source().fileId().equals(fileId))
                .findFirst().orElseThrow(() -> new IllegalArgumentException(
                        "Controlled fixture file is not declared: " + fileId));
        String sourceRelativePath = selected.relativePath();
        SourceDocument source = selected.source();
        FixtureDefinition definition = selected.frontendDefinition();

        Path oracleDirectory = root.resolve("oracle");
        OracleSnapshot snapshot = OracleSnapshot.capture(oracleDirectory);
        Map<String, JsonNode> expectedDrafts = new TreeMap<>();
        if (Files.isDirectory(oracleDirectory)) {
            try (var stream = Files.list(oracleDirectory)) {
                for (Path file : stream.filter(Files::isRegularFile)
                        .filter(path -> path.getFileName().toString().startsWith("expected-"))
                        .sorted().toList()) {
                    expectedDrafts.put(file.getFileName().toString(), read(file));
                }
            }
        }
        JsonNode review = Files.isRegularFile(oracleDirectory.resolve("review.yaml"))
                ? read(oracleDirectory.resolve("review.yaml")) : yaml.createObjectNode();
        JsonNode variant = topology.variant();
        snapshot.assertUnchanged();
        return new LoadedSyntheticFixture(root, fixtureId, requiredText(manifest, "status"), manifest,
                sourceRelativePath, source, definition, expectedDrafts,
                review, snapshot, variantId, variant);
    }

    /** Builds the fake frontend observations for one source file. Shared by both loading paths. */
    private FixtureDefinition frontendDefinition(JsonNode frontendInput, String fileId, SourceDocument source,
                                                 ExternalAuthorityCatalog externalAuthorities) {
        List<DeclarationCandidate> declarations = new ArrayList<>();
        for (JsonNode node : frontendInput.path("declarations")) {
            boolean implicit = node.path("implicit").asBoolean(false);
            declarations.add(new DeclarationCandidate(node.path("token").asLong(),
                    DeclarationKind.valueOf(requiredText(node, "kind")), requiredText(node, "name"),
                    owner(node.path("owner")), strings(node.path("parameter_types")),
                    node.path("type_parameter_count").asInt(0), node.path("varargs").asBoolean(false),
                    implicit ? null : span(source, fileId, node), optionalSpan(source, fileId, node, "body"),
                    node.path("provenance").asText("SOURCE"), requiredText(node, "nesting"), implicit,
                    node.path("source_order_ordinal").asInt(0), optionalText(node, "declared_type_syntax"),
                    strings(node.path("record_component_types"))));
        }
        List<InvocationCandidate> invocations = new ArrayList<>();
        for (JsonNode node : frontendInput.path("invocations")) {
            invocations.add(new InvocationCandidate(node.path("token").asLong(),
                    InvocationKind.valueOf(requiredText(node, "kind")), node.path("caller").asLong(),
                    requiredText(node, "lexical_descriptor"), requiredText(node, "lexical_name"),
                    span(source, fileId, node), optionalSpan(source, fileId, node, "receiver"),
                    node.path("argument_count").asInt(-1)));
        }
        List<AnnotationCandidate> annotations = new ArrayList<>();
        for (JsonNode node : frontendInput.path("annotations")) {
            List<AnnotationValueCandidate> values = new ArrayList<>();
            for (JsonNode value : node.path("member_values"))
                values.add(annotationValue(value, externalAuthorities));
            annotations.add(new AnnotationCandidate(node.path("token").asLong(),
                    node.path("target").asLong(), span(source, fileId, node), values));
        }
        List<CommentCandidate> comments = new ArrayList<>();
        for (JsonNode node : frontendInput.path("comments")) {
            comments.add(new CommentCandidate(node.path("token").asLong(), span(source, fileId, node),
                    requiredText(node, "comment_kind"), owner(node.path("containment_owner")),
                    owner(node.path("doc_target")), longs(node.path("adjacency_targets")),
                    requiredText(node, "association_status")));
        }
        List<LexicalCandidate> lexicalFacts = new ArrayList<>();
        for (JsonNode node : frontendInput.path("lexical_facts")) {
            lexicalFacts.add(new LexicalCandidate(node.path("target").asLong(), requiredText(node, "role"),
                    span(source, fileId, node)));
        }
        Map<String, Long> nativeCounts = new TreeMap<>();
        frontendInput.path("native_candidate_counts").fields()
                .forEachRemaining(entry -> nativeCounts.put(entry.getKey(), entry.getValue().asLong()));
        ParsedUnit unit = new ParsedUnit(fileId, frontendInput.path("package_name").asText(""),
                ParseStatus.valueOf(requiredText(frontendInput, "parse_status")),
                declarations, invocations, annotations, comments, List.of(), nativeCounts, List.of(), lexicalFacts);
        Map<Long, ResolutionResult<SymbolReference>> resolutions = new HashMap<>();
        for (JsonNode node : frontendInput.path("resolutions"))
            resolutions.put(node.path("token").asLong(), resolution(node, externalAuthorities));
        return new FixtureDefinition(unit, resolutions);
    }

    private JsonNode readDeclaredVariant(Path root, JsonNode manifest, String variantId) throws IOException {
        JsonNode declared = manifest.has("required_variants") ? manifest.path("required_variants")
                : manifest.path("variants");
        boolean found = false;
        for (JsonNode value : declared) if (variantId.equals(value.asText())) found = true;
        if (!found) throw new IllegalArgumentException("Variant is not declared by fixture manifest: " + variantId);
        JsonNode variant = read(root.resolve("variants").resolve(variantId + ".yaml"));
        if (!variantId.equals(requiredText(variant, "id"))) throw new IllegalArgumentException("Variant id mismatch");
        // Technical input conditions and execution policy only. A variant must never declare an
        // expected scientific outcome such as a resolution state; that is the independent oracle
        // author's adjudication, not fixture configuration.
        java.util.Set<String> allowed = java.util.Set.of("variant_version", "id", "resolution_environment",
                "removed_roots", "expected_policy", "requested_mode", "schema_version",
                "identity_version", "resolution_profile", "preserve_raw_expressions", "preserve_default_origin",
                "mutation_manifest", "oracle_rewrite_allowed", "active_profiles", "dependency_edges",
                "active_build_units", "excluded_build_units", "missing_build_units", "scope_state",
                "resolution_requested", "descriptor", "discovery", "build_model",
                "source_discovery_must_continue", "project_model_origin", "build_execution_attempted",
                "build_execution", "manual_model");
        variant.fieldNames().forEachRemaining(field -> {
            if (!allowed.contains(field)) throw new IllegalArgumentException("Unknown synthetic variant field: " + field);
        });
        return variant;
    }

    private void validateFixtureManifest(JsonNode manifest) {
        validateFields(manifest, java.util.Set.of("fixture_version", "id", "status", "language_level",
                "scenario", "required_variants", "variants", "source_roots", "build_units", "requested_mode",
                "active_profiles", "default_variant", "root_role", "root_origin", "root_inclusion",
                "technical_environment", "active_requirements", "input_manifest", "oracle_status",
                "source_files", "content_hash_status", "coordinate_audit", "mutation_manifest",
                "topology_contract"),
                "fixture manifest");
        if (!manifest.path("build_units").isArray() || manifest.path("build_units").isEmpty())
            throw new IllegalArgumentException("build_units must be a non-empty array");
        for (JsonNode unit : manifest.path("build_units"))
            validateFields(unit, java.util.Set.of("path", "build_system", "source_roots",
                    "frontend_inputs"), "build unit");
        validateFields(manifest.path("technical_environment"), java.util.Set.of("jdk_descriptor",
                "jdk_distribution", "jdk_version", "build_tool_version", "frontend_artifact"),
                "technical environment");
    }

    private void validateFields(JsonNode node, java.util.Set<String> allowed, String label) {
        if (!node.isObject()) throw new IllegalArgumentException(label + " must be an object");
        node.fieldNames().forEachRemaining(field -> {
            if (!allowed.contains(field)) throw new IllegalArgumentException("Unknown " + label + " field: " + field);
        });
    }

    private ResolutionResult<SymbolReference> resolution(
            JsonNode node, ExternalAuthorityCatalog externalAuthorities) {
        ResolutionStatus status = ResolutionStatus.valueOf(requiredText(node, "status"));
        ResolutionResult<SymbolReference> result = switch (status) {
            case RESOLVED_EXTERNAL -> ResolutionResult.<SymbolReference>resolved(status,
                    externalAuthorities.reference(node),
                    requiredText(node, "descriptor"));
            case RESOLVED_LOCAL -> ResolutionResult.<SymbolReference>resolved(status,
                    new SymbolReference.Local(requiredText(node, "stable_id"), node.path("descriptor").asText()),
                    node.path("descriptor").asText());
            case RESOLVED_PROJECT_EXCLUDED -> ResolutionResult.<SymbolReference>resolved(status,
                    new SymbolReference.ProjectExcluded(requiredText(node, "stable_id"),
                            requiredText(node, "scope_root_id"), node.path("descriptor").asText()),
                    node.path("descriptor").asText());
            case UNRESOLVED -> ResolutionResult.unresolved(requiredText(node, "descriptor"),
                    requiredText(node, "cause"));
            case NOT_ATTEMPTED -> ResolutionResult.notAttempted(requiredText(node, "cause"));
            case NOT_APPLICABLE -> new ResolutionResult<>(false, false, status, null, List.of(),
                    node.path("descriptor").isMissingNode() ? null : node.path("descriptor").asText(),
                    requiredText(node, "cause"), List.of());
            case EXCLUDED -> new ResolutionResult<>(true, false, status, null, List.of(),
                    node.path("descriptor").isMissingNode() ? null : node.path("descriptor").asText(),
                    requiredText(node, "cause"), List.of());
            default -> throw new IllegalArgumentException("Fixture loader does not yet support resolution status " + status);
        };
        return result.withTypeEvidence(reference(node.path("declaring_type"), externalAuthorities),
                reference(node.path("receiver_type"), externalAuthorities),
                optionalText(node, "native_evidence_reference"));
    }

    private AnnotationValueCandidate annotationValue(
            JsonNode node, ExternalAuthorityCatalog externalAuthorities) {
        return new AnnotationValueCandidate(requiredText(node, "member_name"), requiredText(node, "value_kind"),
                optionalText(node, "raw_expression"),
                normalizedValue(node.path("normalized_value"), externalAuthorities),
                requiredText(node, "origin"), node.path("resolution_token").asLong(-1));
    }

    private NormalizedAnnotationValueCandidate normalizedValue(
            JsonNode node, ExternalAuthorityCatalog externalAuthorities) {
        return switch (requiredText(node, "kind")) {
            case "LITERAL" -> new NormalizedAnnotationValueCandidate.Literal(
                    requiredText(node, "literal_kind"), node.path("canonical_value").asText());
            case "ENUM_CONSTANT" -> new NormalizedAnnotationValueCandidate.EnumConstant(
                    reference(node.path("enum_type"), externalAuthorities),
                    requiredText(node, "constant_name"));
            case "CLASS_LITERAL" -> new NormalizedAnnotationValueCandidate.ClassLiteral(
                    reference(node.path("type_reference"), externalAuthorities));
            case "ARRAY" -> {
                List<NormalizedAnnotationValueCandidate> values = new ArrayList<>();
                for (JsonNode element : node.path("elements"))
                    values.add(normalizedValue(element, externalAuthorities));
                yield new NormalizedAnnotationValueCandidate.Array(values);
            }
            case "NESTED_ANNOTATION" -> {
                List<AnnotationValueCandidate> values = new ArrayList<>();
                for (JsonNode member : node.path("member_values"))
                    values.add(annotationValue(member, externalAuthorities));
                yield new NormalizedAnnotationValueCandidate.NestedAnnotation(
                        reference(node.path("annotation_type"), externalAuthorities), values);
            }
            case "CONSTANT" -> new NormalizedAnnotationValueCandidate.Constant(
                    reference(node.path("constant_reference"), externalAuthorities),
                    normalizedValue(node.path("value"), externalAuthorities));
            default -> throw new IllegalArgumentException("Unsupported normalized annotation value kind");
        };
    }

    private SymbolReference reference(
            JsonNode node, ExternalAuthorityCatalog externalAuthorities) {
        if (!node.isObject()) return null;
        return switch (requiredText(node, "reference_kind")) {
            case "LOCAL" -> new SymbolReference.Local(requiredText(node, "stable_id"), node.path("descriptor").asText());
            case "PROJECT_EXCLUDED" -> new SymbolReference.ProjectExcluded(requiredText(node, "stable_id"),
                    requiredText(node, "scope_root_id"), node.path("descriptor").asText());
            case "EXTERNAL" -> externalAuthorities.reference(node);
            case "UNRESOLVED" -> new SymbolReference.Unresolved(requiredText(node, "descriptor"),
                    requiredText(node, "expected_kind"));
            default -> throw new IllegalArgumentException("Unsupported fixture reference_kind");
        };
    }

    /**
     * Converts legacy controlled-provider authorities such as {@code fixture:dependency} into
     * content-addressed authorities derived from the actual declared source bytes. The opaque
     * historical environment key remains validation input only; it is not artifact provenance.
     */
    private ExternalAuthorityCatalog externalAuthorityCatalog(List<UnitPlan> plans) {
        Map<String, String> sourceHashes = new TreeMap<>();
        for (UnitPlan plan : plans) for (FrontendInput input : plan.inputs()) {
            String prior = sourceHashes.putIfAbsent(
                    input.sourceRelativePath(), Hashing.sha256Hex(input.bytes()));
            if (prior != null && !prior.equals(Hashing.sha256Hex(input.bytes())))
                throw new IllegalArgumentException(
                        "Fixture source path has conflicting controlled bytes: "
                                + input.sourceRelativePath());
        }

        Map<String, String> origins = new TreeMap<>();
        for (UnitPlan plan : plans) for (FrontendInput input : plan.inputs())
            for (JsonNode resolution : input.document().path("resolutions")) {
                if (!"RESOLVED_EXTERNAL".equals(resolution.path("status").asText())) continue;
                JsonNode identity = resolution.path("external_identity");
                if (!identity.isObject())
                    throw new IllegalArgumentException("RESOLVED_EXTERNAL requires external_identity");
                String origin = requiredText(resolution, "origin");
                if (!origin.equals(requiredText(identity, "origin")))
                    throw new IllegalArgumentException(
                            "External resolution origin disagrees with external_identity origin");
                origins.putIfAbsent(origin, canonicalFixtureOrigin(origin, sourceHashes));
            }

        Map<String, CanonicalExternalReference> references = new TreeMap<>();
        IdentityService identities = new IdentityService();
        for (UnitPlan plan : plans) for (FrontendInput input : plan.inputs())
            for (JsonNode resolution : input.document().path("resolutions")) {
                if (!"RESOLVED_EXTERNAL".equals(resolution.path("status").asText())) continue;
                JsonNode identity = resolution.path("external_identity");
                String environmentKey = requiredText(identity, "environment_key");
                if (!environmentKey.matches("[0-9a-f]{64}"))
                    throw new IllegalArgumentException(
                            "External resolution environment_key must be a lowercase SHA-256 value");
                String legacyOrigin = requiredText(identity, "origin");
                String binaryName = requiredText(identity, "binary_name");
                String signature = identity.path("signature").asText("");
                String descriptor = requiredText(resolution, "descriptor");
                String legacyId = requiredText(resolution, "external_id");
                String calculatedLegacyId = identities.idFor(IdentityKeyBuilders.externalSymbol(
                        environmentKey, legacyOrigin, binaryName, signature)).value();
                if (!calculatedLegacyId.equals(legacyId))
                    throw new IllegalArgumentException(
                            "External symbol ID does not match declared semantic ingredients");
                String canonicalOrigin = origins.get(legacyOrigin);
                String canonicalId = identities.idFor(IdentityKeyBuilders.externalSymbol(
                        canonicalOrigin, binaryName, signature)).value();
                CanonicalExternalReference canonical = new CanonicalExternalReference(
                        legacyOrigin, canonicalOrigin, canonicalId, descriptor);
                CanonicalExternalReference prior = references.putIfAbsent(legacyId, canonical);
                if (prior != null && !prior.equals(canonical))
                    throw new IllegalArgumentException(
                            "External symbol ID maps to conflicting controlled authorities: "
                                    + legacyId);
            }
        return new ExternalAuthorityCatalog(Map.copyOf(references));
    }

    private String canonicalFixtureOrigin(String origin, Map<String, String> sourceHashes) {
        if (ExternalOrigin.isAttributed(origin)) return origin;
        if (!origin.startsWith("fixture:"))
            throw new IllegalArgumentException("Unattributed non-fixture external origin: " + origin);
        String locator = origin.substring("fixture:".length());
        if (locator.isBlank() || locator.startsWith("/") || locator.endsWith("/")
                || locator.contains("\\") || locator.contains("//")
                || java.util.Arrays.stream(locator.split("/"))
                .anyMatch(segment -> segment.isBlank() || ".".equals(segment) || "..".equals(segment)))
            throw new IllegalArgumentException("Invalid fixture external-origin locator: " + origin);
        StringBuilder framed = new StringBuilder("fixture-external-origin-v1\n")
                .append(origin).append('\n');
        int matches = 0;
        for (Map.Entry<String, String> source : sourceHashes.entrySet()) {
            if (!source.getKey().equals(locator)
                    && !source.getKey().startsWith(locator + "/")) continue;
            matches++;
            framed.append(source.getKey().length()).append(':')
                    .append(source.getKey()).append('=')
                    .append(source.getValue()).append('\n');
        }
        if (matches == 0)
            throw new IllegalArgumentException(
                    "Fixture external origin matches no controlled source bytes: " + origin);
        return origin + "@sha256:" + Hashing.sha256Hex(framed.toString());
    }

    private record CanonicalExternalReference(
            String legacyOrigin, String canonicalOrigin, String canonicalId, String descriptor) { }

    private record ExternalAuthorityCatalog(
            Map<String, CanonicalExternalReference> byLegacyId) {
        private SymbolReference.External reference(JsonNode node) {
            String legacyId = requiredText(node, "external_id");
            String descriptor = requiredText(node, "descriptor");
            String origin = requiredText(node, "origin");
            CanonicalExternalReference canonical = byLegacyId.get(legacyId);
            if (canonical != null) {
                if (!origin.equals(canonical.legacyOrigin())
                        || !descriptor.equals(canonical.descriptor()))
                    throw new IllegalArgumentException(
                            "External reference disagrees with its controlled authority mapping");
                return new SymbolReference.External(canonical.canonicalId(), descriptor,
                        canonical.canonicalOrigin());
            }
            if (!ExternalOrigin.isAttributed(origin))
                throw new IllegalArgumentException(
                        "Unmapped unattributed fixture external reference: " + legacyId);
            return new SymbolReference.External(legacyId, descriptor, origin);
        }
    }

    private SourceSpan span(SourceDocument source, String fileId, JsonNode node) {
        int startUtf8 = Math.toIntExact(node.path("start_utf8").asLong(-1));
        int endUtf8 = Math.toIntExact(node.path("end_utf8").asLong(-1));
        if (startUtf8 < 0 || endUtf8 < startUtf8 || endUtf8 > source.canonicalUtf8Bytes().length)
            throw new IllegalArgumentException("Invalid fixture UTF-8 span " + startUtf8 + ".." + endUtf8);
        int startUtf16 = source.coordinates().utf16OffsetFromUtf8(startUtf8);
        int endUtf16 = source.coordinates().utf16OffsetFromUtf8(endUtf8);
        return source.coordinates().spanFromUtf16(fileId, startUtf16, endUtf16);
    }

    private SourceSpan optionalSpan(SourceDocument source, String fileId, JsonNode node, String prefix) {
        if (!node.has(prefix + "_start_utf8") && !node.has(prefix + "_end_utf8")) return null;
        var copy = node.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) copy)
                .set("start_utf8", node.path(prefix + "_start_utf8"));
        ((com.fasterxml.jackson.databind.node.ObjectNode) copy)
                .set("end_utf8", node.path(prefix + "_end_utf8"));
        return span(source, fileId, copy);
    }

    private Long owner(JsonNode node) {
        if (node.isMissingNode() || node.isNull() || "absent".equals(node.asText())) return null;
        return node.asLong();
    }

    private List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        for (JsonNode value : array) values.add(value.asText());
        return List.copyOf(values);
    }

    private List<Long> longs(JsonNode array) {
        List<Long> values = new ArrayList<>();
        for (JsonNode value : array) values.add(value.asLong());
        return List.copyOf(values);
    }

    private JsonNode read(Path path) throws IOException {
        if (!Files.isRegularFile(path)) throw new IllegalArgumentException("Missing fixture input: " + path);
        return yaml.readTree(Files.readAllBytes(path));
    }

    private Path safeResolve(Path root, String relative) {
        Path resolved = root.resolve(relative).normalize();
        if (!resolved.startsWith(root)) throw new IllegalArgumentException("Fixture path escapes root: " + relative);
        return resolved;
    }

    private static String requiredText(JsonNode node, String field) {
        String value = node.path(field).asText();
        if (value.isBlank()) throw new IllegalArgumentException(field + " is required");
        return value;
    }

    private String optionalText(JsonNode node, String field) {
        if (!node.has(field) || node.path(field).isNull()) return null;
        String value = node.path(field).asText();
        if (value.isBlank()) throw new IllegalArgumentException(field + " must be absent or non-blank");
        return value;
    }
}
