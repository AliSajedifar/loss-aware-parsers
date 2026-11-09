package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.frontend.FrontendDescriptor;
import org.mono2micro.parser.frontend.jdt.JdtFrontendProvider;
import org.mono2micro.parser.serialization.BundleSerializer;

/** Generic read-only declared projection and validation closure for successful repetitions. */
final class RealProjectAnalysisFinalizer {
    private static final String UNAVAILABLE = "NOT_REPRESENTED_SCHEMA_2_1";
    private final ObjectMapper json = new ObjectMapper()
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    FinalizationOutcome finish(SubjectAuthority authority, Path output) throws Exception {
        for (int repetition = 1; repetition <= authority.repetitions(); repetition++) {
            if (!Files.isDirectory(output.resolve("run-" + repetition))) {
                throw new IllegalArgumentException("Missing repetition directory: " + repetition);
            }
        }
        for (Path guarded : List.of(output.resolve("derived"), output.resolve("validation"),
                output.resolve("intake"), output.resolve("SHA256SUMS"))) {
            if (Files.exists(guarded)) {
                throw new IllegalArgumentException("Create-once output exists: " + guarded);
            }
        }

        FrontendDescriptor descriptor = new JdtFrontendProvider().descriptor();
        BundleSerializer serializer = new BundleSerializer();
        // Only the first repetition's parsed bundle is read after this loop. Every later
        // repetition is validated, compared and then released, and no canonical byte array is
        // retained at all: the repetitions are compared as files. Holding two parsed bundles and
        // two byte arrays was the largest retention in the parent and does not scale with subject
        // size.
        List<Path> canonicalFiles = new ArrayList<>();
        List<Stage7ExecutionManifest> manifests = new ArrayList<>();
        List<Stage7CellResult> results = new ArrayList<>();
        List<String> validatedHashes = new ArrayList<>();
        List<Long> validatedLengths = new ArrayList<>();
        List<EvidenceSidecar> sidecars = new ArrayList<>();
        long jsonValidationNanos = 0L;
        for (int repetition = 1; repetition <= authority.repetitions(); repetition++) {
            Path run = output.resolve("run-" + repetition);
            Path canonicalFile = run.resolve("canonical-bundle.json");
            long validationStarted = System.nanoTime();
            var validated = serializer.readStreamingFile(canonicalFile, Set.of());
            jsonValidationNanos += System.nanoTime() - validationStarted;
            Stage7ExecutionManifest manifest = new Stage7ExecutionManifestLoader().load(
                    run.resolve("execution-manifest.json"));
            Stage7CellResult result = json.readValue(Files.readAllBytes(run.resolve("cell-result.json")),
                    Stage7CellResult.class);
            if (result.outcome() != Stage7CellOutcome.SUCCESS) {
                throw new IllegalArgumentException("Every repetition must succeed: " + repetition);
            }
            canonicalFiles.add(canonicalFile);
            manifests.add(manifest);
            results.add(result);
            validatedHashes.add(validated.sha256());
            validatedLengths.add(validated.byteLength());
            EvidenceSidecar sidecar = new EvidenceSidecarReader().readValidated(
                    run.resolve("evidence-sidecar.json"));
            sidecar.validateAgainst(descriptor);
            sidecars.add(sidecar);
        }

        String implementationHash = serializer.readStreamingFile(
                canonicalFiles.getFirst(), Set.of()).implementationConfigurationHash();
        List<RepeatabilityFileObservation> observations = new ArrayList<>();
        for (int index = 0; index < results.size(); index++) {
            Stage7ExecutionManifest manifest = manifests.get(index);
            Stage7CellResult result = results.get(index);
            Path canonicalFile = canonicalFiles.get(index);
            observations.add(new RepeatabilityFileObservation("JDT", manifest.providerId(),
                    manifest.frontendVersion(), manifest.descriptorHash(), implementationHash,
                    authority.subjectName(), authority.subjectCommit(), manifest.executionId(),
                    canonicalFile, validatedLengths.get(index), result.resultHash(),
                    validatedHashes.get(index)));
        }
        long comparisonStarted = System.nanoTime();
        RepeatabilityReport repeatability = new RepeatabilityAnalyzer().compareFiles(observations);
        long comparisonNanos = System.nanoTime() - comparisonStarted;
        boolean processesDistinct = results.stream().map(Stage7CellResult::processId).distinct().count()
                == results.size()
                && results.stream().map(Stage7CellResult::jvmInstance).distinct().count() == results.size();
        boolean scientificInputIdentical = manifests.stream()
                .map(Stage7ExecutionManifest::scientificInputHash).distinct().count() == 1;
        boolean sidecarExecutionsDistinct = sidecars.stream()
                .map(EvidenceSidecar::executionId).distinct().count() == sidecars.size();
        if (!repeatability.passed() || !processesDistinct || !scientificInputIdentical
                || !sidecarExecutionsDistinct) {
            throw new IllegalArgumentException("Fresh-process repeatability did not pass");
        }

        // Only after every repetition has validated and compared byte-for-byte is the one bundle
        // needed for declared projections materialized. No second repetition tree coexists with it.
        long typedReadbackStarted = System.nanoTime();
        JsonNode first = serializer.readValidatedFile(canonicalFiles.getFirst()).document();
        long typedReadbackNanos = System.nanoTime() - typedReadbackStarted;
        for (EvidenceSidecar sidecar : sidecars) validateSidecar(sidecar, descriptor, first);

        Projection projection = project(first);
        if (projection.methods().isEmpty() || projection.invocations().isEmpty()
                || projection.methodDependencies().isEmpty()) {
            throw new IllegalArgumentException("Real-project usefulness sanity check failed");
        }
        Path derived = output.resolve("derived");
        Path validation = output.resolve("validation");
        Files.createDirectories(derived);
        Files.createDirectories(validation);
        writePretty(derived.resolve("project-structure.json"), projection.projectStructure());
        writeJsonLines(derived.resolve("methods.jsonl"), projection.methods());
        writeJsonLines(derived.resolve("invocations.jsonl"), projection.invocations());
        writeJsonLines(derived.resolve("method-dependencies.jsonl"), projection.methodDependencies());
        writeJsonLines(derived.resolve("class-dependencies.jsonl"), projection.classDependencies());
        writeJsonLines(derived.resolve("package-dependencies.jsonl"), projection.packageDependencies());
        writePretty(derived.resolve("evidence-quality.json"),
                evidenceQuality(first, descriptor, sidecars.getFirst(), projection));

        Map<String, Object> repeatabilityOutput = new TreeMap<>();
        repeatabilityOutput.put("status", "PASS");
        repeatabilityOutput.put("candidate_local_comparison", repeatability);
        repeatabilityOutput.put("process_ids", results.stream().map(Stage7CellResult::processId).toList());
        repeatabilityOutput.put("jvm_instances", results.stream().map(Stage7CellResult::jvmInstance).toList());
        repeatabilityOutput.put("processes_distinct", processesDistinct);
        repeatabilityOutput.put("scientific_input_hash_identical", scientificInputIdentical);
        repeatabilityOutput.put("phase_telemetry_millis", Map.of(
                "json_validation", nanosToMillis(jsonValidationNanos),
                "typed_readback", nanosToMillis(typedReadbackNanos),
                "canonical_comparison", nanosToMillis(comparisonNanos)));
        writePretty(validation.resolve("repeatability.json"), repeatabilityOutput);
        writePretty(validation.resolve("analysis-validation.json"), validationResult(first,
                sidecars.getFirst(), projection, repeatability, processesDistinct,
                scientificInputIdentical, authority));

        Path intake = output.resolve("intake");
        Files.createDirectories(intake);
        for (SubjectAuthority.IntakeEvidenceFile evidence : authority.intakeEvidenceFiles()) {
            Files.copy(evidence.input(), intake.resolve(evidence.outputName()));
        }
        System.out.println("REAL_PROJECT_FINALIZATION_SUCCESS");
        System.out.println("METHODS " + projection.methods().size());
        System.out.println("INVOCATIONS " + projection.invocations().size());
        System.out.println("CLASS_DEPENDENCIES " + projection.classDependencies().size());
        System.out.println("PACKAGE_DEPENDENCIES " + projection.packageDependencies().size());
        System.out.println("CANONICAL_SHA256 " + validatedHashes.getFirst());
        return new FinalizationOutcome(validatedHashes.getFirst(), validatedLengths.getFirst(),
                first.at("/analysis/schema_version").asText(), first.path("java_types").size(),
                projection.methods().size(), projection.invocations().size(),
                projection.classDependencies().size(), projection.packageDependencies().size());
    }

    record FinalizationOutcome(String canonicalSha256, long canonicalBytes, String schemaVersion,
                               int includedTypeCount, int methodCount, int invocationCount,
                               int classDependencyCount, int packageDependencyCount) { }

    private void validateSidecar(EvidenceSidecar sidecar, FrontendDescriptor descriptor,
                                 JsonNode canonical) {
        sidecar.validateReferences(canonicalFactIds(canonical));
        new NativeEvidenceLeakageGuard().validate(canonical, sidecar);
    }

    private long nanosToMillis(long nanos) {
        return Math.max(0L, java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(nanos));
    }

    private Projection project(JsonNode bundle) {
        Map<String, JsonNode> entities = byId(bundle.path("entities"), "id");
        Map<String, JsonNode> executables = byId(bundle.path("executables"), "entity_id");
        Map<String, JsonNode> types = byId(bundle.path("java_types"), "entity_id");
        Map<String, JsonNode> files = byId(bundle.path("source_files"), "id");
        Map<String, JsonNode> sites = byId(bundle.path("invocation_sites"), "id");
        Map<String, JsonNode> relationsBySite = new TreeMap<>();
        for (JsonNode relation : bundle.path("relations")) {
            if ("INVOKES_DECLARED".equals(relation.path("kind").asText())) {
                relationsBySite.put(relation.path("site_id").asText(), relation);
            }
        }
        Map<String, String> typePackages = typePackages(entities, types);

        List<Map<String, Object>> methods = new ArrayList<>();
        for (JsonNode executable : bundle.path("executables")) {
            String methodId = executable.path("entity_id").asText();
            JsonNode entity = entities.get(methodId);
            JsonNode owner = entities.get(executable.path("owner_type_id").asText());
            JsonNode file = files.get(entity.path("file_id").asText());
            Map<String, Object> row = new TreeMap<>();
            row.put("body_span", value(executable.get("body_span")));
            row.put("declaration_signature", executable.path("declaration_signature").asText());
            row.put("declaration_span", value(executable.get("declaration_span")));
            row.put("exact_source_slice", value(executable.get("exact_source_slice")));
            row.put("executable_kind", executable.path("executable_kind").asText());
            row.put("file_id", entity.path("file_id").asText());
            row.put("file_path", file.path("path").asText());
            row.put("implicit", executable.path("implicit").asBoolean());
            row.put("method_id", methodId);
            row.put("name", entity.path("name").asText());
            row.put("origin", executable.path("origin").asText());
            row.put("owner_package", typePackages.get(owner.path("id").asText()));
            row.put("owner_type_id", owner.path("id").asText());
            row.put("owner_type_qualified_name", value(owner.get("qualified_name")));
            row.put("return_type", UNAVAILABLE);
            row.put("source_parameter_types", value(executable.path("source_parameter_types")));
            row.put("syntactic_signature", executable.path("syntactic_signature").asText());
            row.put("type_parameter_count", executable.path("type_parameter_count").asInt());
            row.put("varargs", executable.path("varargs").asBoolean());
            row.put("visibility", UNAVAILABLE);
            methods.add(row);
        }
        methods.sort(Comparator.comparing(row -> row.get("method_id").toString()));

        List<Map<String, Object>> invocations = new ArrayList<>();
        List<Map<String, Object>> methodEdges = new ArrayList<>();
        for (JsonNode site : bundle.path("invocation_sites")) {
            String siteId = site.path("id").asText();
            JsonNode callerExecutable = executables.get(site.path("caller_id").asText());
            JsonNode callerType = entities.get(callerExecutable.path("owner_type_id").asText());
            JsonNode resolution = site.path("declared_target");
            JsonNode relation = relationsBySite.get(siteId);
            String status = resolution.path("status").asText();
            Map<String, Object> invocation = new TreeMap<>();
            invocation.put("argument_count", site.path("argument_count").asInt());
            invocation.put("caller_method_id", site.path("caller_id").asText());
            invocation.put("caller_method_signature", callerExecutable.path("declaration_signature").asText());
            invocation.put("caller_type_id", callerType.path("id").asText());
            invocation.put("caller_type_qualified_name", value(callerType.get("qualified_name")));
            invocation.put("classification", classification(status));
            invocation.put("declared_target", value(resolution));
            invocation.put("evidence_channel", relation == null ? null : value(relation.get("evidence_channel")));
            invocation.put("exact_source_slice", site.path("exact_source_slice").asText());
            invocation.put("file_id", site.path("file_id").asText());
            invocation.put("file_path", files.get(site.path("file_id").asText()).path("path").asText());
            invocation.put("invocation_kind", site.path("kind").asText());
            invocation.put("invocation_site_id", siteId);
            invocation.put("lexical_descriptor", site.path("lexical_descriptor").asText());
            invocation.put("lexical_name", site.path("lexical_name").asText());
            invocation.put("native_evidence_reference", value(resolution.get("native_evidence_reference")));
            invocation.put("occurrence_index", relation == null ? null : value(relation.get("occurrence_index")));
            invocation.put("receiver_source_slice", value(site.get("receiver_source_slice")));
            invocation.put("receiver_static_type_reference", value(site.get("receiver_static_type_reference")));
            invocation.put("relation_id", relation == null ? null : value(relation.get("id")));
            invocation.put("span", value(site.path("span")));
            invocations.add(invocation);

            Map<String, Object> edge = new TreeMap<>();
            edge.put("caller_method_id", site.path("caller_id").asText());
            edge.put("caller_method_signature", callerExecutable.path("declaration_signature").asText());
            edge.put("caller_package", typePackages.get(callerType.path("id").asText()));
            edge.put("caller_type_id", callerType.path("id").asText());
            edge.put("caller_type_qualified_name", value(callerType.get("qualified_name")));
            edge.put("cause_code", value(resolution.get("cause_code")));
            edge.put("declared_target_descriptor", value(resolution.get("descriptor")));
            edge.put("edge_id", "method-dependency:" + siteId);
            edge.put("evidence_channel", relation == null ? null : value(relation.get("evidence_channel")));
            edge.put("exact_source_slice", site.path("exact_source_slice").asText());
            edge.put("invocation_site_id", siteId);
            edge.put("native_evidence_reference", value(resolution.get("native_evidence_reference")));
            edge.put("occurrence_index", relation == null ? null : value(relation.get("occurrence_index")));
            edge.put("receiver_type_reference", value(resolution.get("receiver_type_reference")));
            edge.put("resolution_status", status);
            edge.put("source_span", value(site.path("span")));
            edge.put("target_declaring_type_reference", value(resolution.get("declaring_type_reference")));
            edge.put("target_reference", value(resolution.get("target")));
            edge.put("target_scope", classification(status));
            edge.put("target_method_id", "RESOLVED_LOCAL".equals(status) && resolution.path("target").isObject()
                    ? value(resolution.path("target").get("stable_id")) : null);
            methodEdges.add(edge);
        }
        invocations.sort(Comparator.comparing(row -> row.get("invocation_site_id").toString()));
        methodEdges.sort(Comparator.comparing(row -> row.get("edge_id").toString()));

        Map<String, Aggregate> classAggregates = new TreeMap<>();
        for (Map<String, Object> edge : methodEdges) {
            String callerTypeId = edge.get("caller_type_id").toString();
            JsonNode site = sites.get(edge.get("invocation_site_id").toString());
            TargetBucket target = targetBucket(site.path("declared_target"), entities, typePackages);
            String key = callerTypeId + "|" + target.scope() + "|" + target.key();
            classAggregates.computeIfAbsent(key, ignored -> new Aggregate(callerTypeId,
                    edge.get("caller_type_qualified_name"), edge.get("caller_package"), target))
                    .add(edge.get("invocation_site_id").toString(), edge.get("edge_id").toString());
        }
        List<Map<String, Object>> classEdges = classAggregates.values().stream()
                .map(Aggregate::classRow).toList();
        Map<String, PackageAggregate> packageAggregates = new TreeMap<>();
        for (Aggregate aggregate : classAggregates.values()) {
            String key = aggregate.callerPackage() + "|" + aggregate.target().scope()
                    + "|" + aggregate.target().packageName();
            packageAggregates.computeIfAbsent(key, ignored -> new PackageAggregate(
                    aggregate.callerPackage(), aggregate.target().scope(), aggregate.target().packageName()))
                    .add(aggregate);
        }
        List<Map<String, Object>> packageEdges = packageAggregates.values().stream()
                .map(PackageAggregate::row).toList();

        Map<String, List<Map<String, Object>>> packageTypes = new TreeMap<>();
        for (JsonNode type : bundle.path("java_types")) {
            JsonNode entity = entities.get(type.path("entity_id").asText());
            Map<String, Object> typeRow = new TreeMap<>();
            typeRow.put("declaration_kind", type.path("declaration_kind").asText());
            typeRow.put("nesting_kind", type.path("nesting_kind").asText());
            typeRow.put("qualified_name", value(entity.get("qualified_name")));
            typeRow.put("type_id", entity.path("id").asText());
            packageTypes.computeIfAbsent(typePackages.get(entity.path("id").asText()),
                    ignored -> new ArrayList<>()).add(typeRow);
        }
        List<Map<String, Object>> packages = new ArrayList<>();
        packageTypes.forEach((name, typeRows) -> {
            typeRows.sort(Comparator.comparing(row -> row.get("type_id").toString()));
            Map<String, Object> packageRow = new TreeMap<>();
            packageRow.put("name", name);
            packageRow.put("type_count", typeRows.size());
            packageRow.put("types", typeRows);
            packages.add(packageRow);
        });
        Map<String, Object> structure = new TreeMap<>();
        structure.put("analysis_id", bundle.at("/analysis/analysis_id").asText());
        structure.put("build_units", value(bundle.path("build_units")));
        structure.put("call_dependency_view", "INVOCATION_DERIVED_ONLY");
        structure.put("class_dependency_count", classEdges.size());
        structure.put("hierarchy", UNAVAILABLE);
        structure.put("package_count", packages.size());
        structure.put("package_dependency_count", packageEdges.size());
        structure.put("packages", packages);
        structure.put("repository_snapshot", value(bundle.path("repository_snapshots").get(0)));
        structure.put("source_file_count", bundle.path("source_files").size());
        structure.put("type_count", bundle.path("java_types").size());
        return new Projection(structure, methods, invocations, methodEdges, classEdges, packageEdges);
    }

    private Map<String, Object> evidenceQuality(JsonNode bundle, FrontendDescriptor descriptor,
                                                EvidenceSidecar sidecar, Projection projection) {
        Map<String, Long> resolutions = counts(bundle.path("invocation_sites"),
                node -> node.path("declared_target").path("status").asText());
        Map<String, Long> parseStatuses = counts(bundle.path("source_files"),
                node -> node.path("parse_status").asText());
        Map<String, Long> diagnostics = counts(bundle.path("diagnostics"), node -> node.path("code").asText());
        List<Map<String, String>> unsupported = new ArrayList<>();
        descriptor.capabilityClaims().forEach((capability, claim) -> {
            if (claim.status().name().equals("UNSUPPORTED")) {
                unsupported.add(Map.of("capability", capability.name(),
                        "status", claim.status().name(), "reason", claim.reason()));
            }
        });
        unsupported.sort(Comparator.comparing(row -> row.get("capability")));
        Map<String, Object> unavailable = new TreeMap<>();
        unavailable.put("executable_visibility", UNAVAILABLE);
        unavailable.put("executable_return_type", UNAVAILABLE);
        unavailable.put("type_hierarchy", UNAVAILABLE);
        unavailable.put("reflection_edges", "UNAVAILABLE_STATIC_ONLY_NO_RUNTIME_DISCOVERY");
        unavailable.put("framework_runtime_edges", "UNAVAILABLE_APPLICATION_NOT_RUN");
        unavailable.put("complete_method_semantics", "NOT_CLAIMED");
        Map<String, Object> result = new TreeMap<>();
        result.put("analysis_id", bundle.at("/analysis/analysis_id").asText());
        result.put("coverage", value(bundle.path("coverage")));
        result.put("diagnostic_counts", diagnostics);
        result.put("invocation_resolution_counts", resolutions);
        result.put("invocation_site_count", projection.invocations().size());
        result.put("method_count", projection.methods().size());
        result.put("native_evidence_link_count", sidecar.links().size());
        result.put("native_evidence_record_count", sidecar.records().size());
        result.put("parse_status_counts", parseStatuses);
        result.put("silent_loss_count", bundle.at("/coverage/silent_loss_count").asLong());
        result.put("unavailable_areas", unavailable);
        result.put("unobservable_denominators", bundle.at("/coverage/unobservable_denominators").asLong());
        result.put("unsupported_capabilities", unsupported);
        return result;
    }

    private Map<String, Object> validationResult(JsonNode bundle, EvidenceSidecar sidecar,
                                                  Projection projection, RepeatabilityReport repeatability,
                                                  boolean processesDistinct,
                                                  boolean scientificInputIdentical,
                                                  SubjectAuthority authority) {
        long silentLoss = bundle.at("/coverage/silent_loss_count").asLong();
        Map<String, Object> checks = new TreeMap<>();
        checks.put("coverage_conservation", pass(bundle.at("/coverage/conserved").asBoolean()
                && bundle.at("/coverage/observed_candidates").asLong()
                == bundle.at("/coverage/terminal_candidates").asLong() && silentLoss == 0,
                "canonical CoverageSummary and silent_loss_count"));
        checks.put("fresh_process_repeatability", pass(repeatability.passed() && processesDistinct
                && scientificInputIdentical,
                "raw-byte/result-hash comparison plus distinct PID/JVM and common scientific input"));
        checks.put("json_semantic_validation", pass(true,
                "BundleSerializer.readValidated replayed JSON semantic validation"));
        checks.put("readback_validation", pass(true, "every canonical byte payload read back successfully"));
        checks.put("referential_closure", pass(true,
                "typed worker validation, JSON semantic validation, and sidecar fact-link closure"));
        checks.put("schema_validation", pass(true, "Schema 2.1 validated during serialization and readback"));
        checks.put("sidecar_integrity", pass(sidecar.integrityHash() != null,
                "sidecar schema, descriptor provenance, links, and leakage guard"));
        checks.put("source_inventory_closure", pass(bundle.path("source_files").size()
                == authority.expectedSourceCount(), "authority-bound source inventory closure"));
        checks.put("source_span_reversibility", pass(countSpans(bundle) > 0,
                "typed original-byte span and exact-slice validation"));
        checks.put("typed_semantic_validation", pass(true,
                "SemanticInvariantValidator passed in every fresh worker"));
        Map<String, Object> result = new TreeMap<>();
        result.put("analysis_id", bundle.at("/analysis/analysis_id").asText());
        result.put("authority_payload_sha256", authority.payloadSha256());
        result.put("checks", checks);
        result.put("invocation_sites", projection.invocations().size());
        result.put("methods", projection.methods().size());
        result.put("overall_status", "PASS");
        result.put("schema_version", bundle.at("/analysis/schema_version").asText());
        result.put("silent_loss_count", silentLoss);
        result.put("span_count_validated", countSpans(bundle));
        result.put("usefulness_sanity", Map.of(
                "packages_positive", ((Number) projection.projectStructure().get("package_count")).intValue() > 0,
                "types_positive", bundle.path("java_types").size() > 0,
                "methods_positive", !projection.methods().isEmpty(),
                "invocations_positive", !projection.invocations().isEmpty(),
                "dependency_edges_positive", !projection.methodDependencies().isEmpty()));
        return result;
    }

    private Map<String, Object> pass(boolean value, String evidence) {
        if (!value) throw new IllegalArgumentException("Validation check failed: " + evidence);
        return Map.of("status", "PASS", "evidence", evidence);
    }

    private TargetBucket targetBucket(JsonNode resolution, Map<String, JsonNode> entities,
                                      Map<String, String> typePackages) {
        String status = resolution.path("status").asText();
        JsonNode declaring = resolution.get("declaring_type_reference");
        if ("RESOLVED_LOCAL".equals(status) && declaring != null && declaring.isObject()) {
            String id = declaring.path("stable_id").asText();
            JsonNode entity = entities.get(id);
            String name = entity == null ? declaring.path("descriptor").asText()
                    : entity.path("qualified_name").asText();
            return new TargetBucket("LOCAL", id, id, name, typePackages.getOrDefault(id, "UNAVAILABLE"));
        }
        if ("RESOLVED_LOCAL".equals(status)) {
            String descriptor = resolution.path("descriptor").asText();
            return new TargetBucket("LOCAL_DECLARING_TYPE_UNAVAILABLE", descriptor,
                    null, descriptor, "UNAVAILABLE");
        }
        if ("RESOLVED_EXTERNAL".equals(status)) {
            String descriptor = declaring == null ? resolution.path("descriptor").asText()
                    : declaring.path("descriptor").asText();
            return new TargetBucket("EXTERNAL", descriptor, null, descriptor, "EXTERNAL");
        }
        if ("RESOLVED_PROJECT_EXCLUDED".equals(status)) {
            String key = declaring == null ? resolution.path("descriptor").asText()
                    : declaring.path("stable_id").asText();
            return new TargetBucket("PROJECT_EXCLUDED", key, null,
                    resolution.path("descriptor").asText(), "PROJECT_EXCLUDED");
        }
        String descriptor = resolution.path("descriptor").asText(status);
        return new TargetBucket(classification(status), descriptor, null,
                descriptor, classification(status));
    }

    private Map<String, String> typePackages(Map<String, JsonNode> entities, Map<String, JsonNode> types) {
        Map<String, String> result = new TreeMap<>();
        for (String id : types.keySet()) packageFor(id, entities, types, result, new HashSet<>());
        return result;
    }

    private String packageFor(String id, Map<String, JsonNode> entities, Map<String, JsonNode> types,
                              Map<String, String> memo, Set<String> visiting) {
        if (memo.containsKey(id)) return memo.get(id);
        if (!visiting.add(id)) throw new IllegalArgumentException("Type owner cycle");
        JsonNode entity = entities.get(id);
        JsonNode type = types.get(id);
        String packageName;
        if (type != null && "TOP_LEVEL".equals(type.path("nesting_kind").asText())) {
            String qualified = entity.path("qualified_name").asText();
            int separator = qualified.lastIndexOf('.');
            packageName = separator < 0 ? "" : qualified.substring(0, separator);
        } else {
            String owner = entity.path("owner_id").asText();
            if (!types.containsKey(owner)) {
                JsonNode ownerEntity = entities.get(owner);
                owner = ownerEntity == null ? "" : ownerEntity.path("owner_id").asText();
            }
            packageName = owner.isBlank() ? "" : packageFor(owner, entities, types, memo, visiting);
        }
        visiting.remove(id);
        memo.put(id, packageName);
        return packageName;
    }

    private String classification(String status) {
        return switch (status) {
            case "RESOLVED_LOCAL" -> "INTERNAL";
            case "RESOLVED_EXTERNAL" -> "EXTERNAL";
            case "RESOLVED_PROJECT_EXCLUDED" -> "PROJECT_EXCLUDED";
            case "UNRESOLVED", "AMBIGUOUS", "RECOVERED_PARTIAL", "FAILED", "NOT_ATTEMPTED",
                    "NOT_APPLICABLE", "EXCLUDED" -> status;
            default -> throw new IllegalArgumentException("Unknown resolution status: " + status);
        };
    }

    private Map<String, JsonNode> byId(JsonNode values, String field) {
        Map<String, JsonNode> result = new TreeMap<>();
        for (JsonNode value : values) {
            String id = value.path(field).asText();
            if (id.isBlank() || result.put(id, value) != null) {
                throw new IllegalArgumentException("Missing or duplicate " + field);
            }
        }
        return result;
    }

    private Map<String, Long> counts(JsonNode values,
                                     java.util.function.Function<JsonNode, String> key) {
        Map<String, Long> result = new TreeMap<>();
        values.forEach(value -> result.merge(key.apply(value), 1L, Long::sum));
        return result;
    }

    private Object value(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) return null;
        return json.convertValue(node, Object.class);
    }

    private long countSpans(JsonNode node) {
        if (node == null) return 0;
        if (node.isObject()) {
            long count = node.has("start_utf8_byte") && node.has("end_utf8_byte") ? 1 : 0;
            var values = node.elements();
            while (values.hasNext()) count += countSpans(values.next());
            return count;
        }
        if (node.isArray()) {
            long count = 0;
            for (JsonNode child : node) count += countSpans(child);
            return count;
        }
        return 0;
    }

    private Set<String> canonicalFactIds(JsonNode canonical) {
        Set<String> result = new HashSet<>();
        collectFactIds(canonical, result);
        return Set.copyOf(result);
    }

    private void collectFactIds(JsonNode node, Set<String> output) {
        if (node.isObject()) {
            for (String field : List.of("id", "entity_id", "diagnostic_id")) {
                JsonNode value = node.get(field);
                if (value != null && value.isTextual() && !value.asText().isBlank()) output.add(value.asText());
            }
            node.elements().forEachRemaining(value -> collectFactIds(value, output));
        } else if (node.isArray()) {
            node.forEach(value -> collectFactIds(value, output));
        }
    }

    /**
     * Streams the document instead of materialising its complete byte array. The emitted bytes are
     * identical to the buffered form for the same value.
     */
    private void writePretty(Path path, Object value) throws Exception {
        try (java.io.OutputStream output = new java.io.BufferedOutputStream(Files.newOutputStream(path,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE), 1 << 16)) {
            json.writerWithDefaultPrettyPrinter().writeValue(output, value);
        }
    }

    /**
     * Streams one record at a time. Retaining a derived graph file as one string builder, copying
     * it into a string and encoding that string held the whole file three times over and does not
     * scale with subject size. Each line and separator is byte-identical to the buffered form.
     */
    private void writeJsonLines(Path path, List<Map<String, Object>> rows) throws Exception {
        try (java.io.Writer output = Files.newBufferedWriter(path, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            for (Map<String, Object> row : rows) {
                output.write(json.writeValueAsString(row));
                output.write('\n');
            }
        }
    }

    private String required(JsonNode node, String label) {
        String value = node.asText();
        if (value.isBlank()) throw new IllegalArgumentException(label + " is required");
        return value;
    }

    private record Projection(Map<String, Object> projectStructure,
                              List<Map<String, Object>> methods,
                              List<Map<String, Object>> invocations,
                              List<Map<String, Object>> methodDependencies,
                              List<Map<String, Object>> classDependencies,
                              List<Map<String, Object>> packageDependencies) { }

    private record TargetBucket(String scope, String key, String typeId,
                                String qualifiedName, String packageName) { }

    private static final class Aggregate {
        private final String callerTypeId;
        private final Object callerQualifiedName;
        private final String callerPackage;
        private final TargetBucket target;
        private final Set<String> sites = new TreeSet<>();
        private final Set<String> methodEdges = new TreeSet<>();

        private Aggregate(String callerTypeId, Object callerQualifiedName,
                          Object callerPackage, TargetBucket target) {
            this.callerTypeId = callerTypeId;
            this.callerQualifiedName = callerQualifiedName;
            this.callerPackage = callerPackage == null ? "" : callerPackage.toString();
            this.target = target;
        }

        private void add(String site, String edge) { sites.add(site); methodEdges.add(edge); }
        private String callerPackage() { return callerPackage; }
        private TargetBucket target() { return target; }

        private Map<String, Object> classRow() {
            Map<String, Object> row = new TreeMap<>();
            row.put("caller_package", callerPackage);
            row.put("caller_type_id", callerTypeId);
            row.put("caller_type_qualified_name", callerQualifiedName);
            row.put("callee_package", target.packageName());
            row.put("callee_scope", target.scope());
            row.put("callee_type_id", target.typeId());
            row.put("callee_type_qualified_name", target.qualifiedName());
            row.put("edge_id", "class-dependency:" + Hashing.sha256Hex(
                    (callerTypeId + "|" + target.scope() + "|" + target.key())
                            .getBytes(StandardCharsets.UTF_8)));
            row.put("invocation_count", sites.size());
            row.put("invocation_site_ids", List.copyOf(sites));
            row.put("method_edge_ids", List.copyOf(methodEdges));
            return row;
        }
    }

    private static final class PackageAggregate {
        private final String callerPackage;
        private final String calleeScope;
        private final String calleePackage;
        private final Set<String> classEdges = new TreeSet<>();
        private final Set<String> sites = new TreeSet<>();

        private PackageAggregate(String callerPackage, String calleeScope, String calleePackage) {
            this.callerPackage = callerPackage;
            this.calleeScope = calleeScope;
            this.calleePackage = calleePackage;
        }

        @SuppressWarnings("unchecked")
        private void add(Aggregate aggregate) {
            Map<String, Object> row = aggregate.classRow();
            classEdges.add(row.get("edge_id").toString());
            sites.addAll((List<String>) row.get("invocation_site_ids"));
        }

        private Map<String, Object> row() {
            Map<String, Object> row = new TreeMap<>();
            row.put("callee_package", calleePackage);
            row.put("callee_scope", calleeScope);
            row.put("caller_package", callerPackage);
            row.put("class_edge_ids", List.copyOf(classEdges));
            row.put("edge_id", "package-dependency:" + Hashing.sha256Hex(
                    (callerPackage + "|" + calleeScope + "|" + calleePackage)
                            .getBytes(StandardCharsets.UTF_8)));
            row.put("invocation_count", sites.size());
            row.put("invocation_site_ids", List.copyOf(sites));
            return row;
        }
    }
}
