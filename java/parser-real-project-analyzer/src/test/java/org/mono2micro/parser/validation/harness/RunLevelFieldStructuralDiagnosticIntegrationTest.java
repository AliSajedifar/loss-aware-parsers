package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.AnalysisMode;
import org.mono2micro.parser.contract.AnalysisRequest;
import org.mono2micro.parser.contract.RequirementCatalog;
import org.mono2micro.parser.contract.ScientificConfiguration;
import org.mono2micro.parser.contract.SemanticEnvironmentManifest;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.frontend.FrontendRunContext;
import org.mono2micro.parser.frontend.NativeEvidenceSink;
import org.mono2micro.parser.frontend.ParseRequest;
import org.mono2micro.parser.frontend.ParserFrontendSession;
import org.mono2micro.parser.frontend.jdt.JdtFrontendProvider;
import org.mono2micro.parser.identity.IdentityKeyBuilders;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.orchestration.AnalysisInput;
import org.mono2micro.parser.orchestration.AggregatedPreLocalizationBundle;
import org.mono2micro.parser.orchestration.Analyzer;
import org.mono2micro.parser.orchestration.PreLocalizationAnalysisResult;
import org.mono2micro.parser.orchestration.PreLocalizationBundle;
import org.mono2micro.parser.orchestration.RunLevelBundleAggregator;
import org.mono2micro.parser.orchestration.RunLevelReferenceLocalizer;
import org.mono2micro.parser.project.BuildUnit;
import org.mono2micro.parser.project.Completeness;
import org.mono2micro.parser.project.ProjectModel;
import org.mono2micro.parser.project.ResolutionEnvironment;
import org.mono2micro.parser.project.SourceRoot;
import org.mono2micro.parser.repository.BuildSystem;
import org.mono2micro.parser.representation.EntityRecord;
import org.mono2micro.parser.representation.FieldRecord;
import org.mono2micro.parser.representation.ExtensionRecord;
import org.mono2micro.parser.representation.JavaStaticSemanticsExtension;
import org.mono2micro.parser.representation.RepositorySnapshotRecord;
import org.mono2micro.parser.representation.RepresentationBundle;
import org.mono2micro.parser.representation.ScopeDecisionRecord;
import org.mono2micro.parser.representation.SourceRootRecord;
import org.mono2micro.parser.scope.ScopeInclusion;
import org.mono2micro.parser.scope.ScopeManifest;
import org.mono2micro.parser.scope.ScopeResolver;
import org.mono2micro.parser.scope.ScopeRule;
import org.mono2micro.parser.scope.SourceOrigin;
import org.mono2micro.parser.scope.SourceRole;
import org.mono2micro.parser.serialization.BundleSerializer;
import org.mono2micro.parser.source.SourceDocument;
import org.mono2micro.parser.validation.JsonSemanticInvariantValidator;
import org.mono2micro.parser.validation.SemanticInvariantValidator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.coverage.*;
import org.mono2micro.parser.diagnostics.*;
import org.mono2micro.parser.frontend.NativeEvidence;
import org.mono2micro.parser.frontend.NativeEvidenceKind;
import org.mono2micro.parser.representation.InvocationSiteRecord;
import org.mono2micro.parser.representation.RelationRecord;
import org.mono2micro.parser.validation.BundleValidationException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RunLevelFieldStructuralDiagnosticIntegrationTest {
    private FixtureRun analyze(String fixtureId, List<SourceSpec> sources,
                               Map<String, List<String>> moduleDependencies) throws Exception {
        ScopeManifest scope = scope(fixtureId, sources);
        IdentityService identities = new IdentityService();
        var snapshotKey = IdentityKeyBuilders.snapshot(
                fixtureId, "0".repeat(40), "1".repeat(64), "2".repeat(64));
        String snapshotId = identities.register(snapshotKey, fixtureId + "-snapshot").value();
        var unitKey = IdentityKeyBuilders.buildUnit(snapshotId, BuildSystem.MANUAL.name(), ".");
        String unitId = identities.register(unitKey, fixtureId + "-unit").value();

        Map<String, SourceRoot> rootsByPath = new TreeMap<>();
        sources.stream().map(SourceSpec::rootPath).distinct().sorted().forEach(rootPath -> {
            var rootKey = IdentityKeyBuilders.sourceRoot(unitId, rootPath,
                    SourceRole.PRODUCTION.name(), SourceOrigin.DECLARED_BUILD.name());
            String rootId = identities.register(rootKey, fixtureId + "|" + rootPath).value();
            rootsByPath.put(rootPath, new SourceRoot(rootId, rootPath, SourceRole.PRODUCTION,
                    SourceOrigin.DECLARED_BUILD, ScopeInclusion.INCLUDED));
        });
        BuildUnit unit = new BuildUnit(unitId, ".", BuildSystem.MANUAL, 21,
                List.copyOf(rootsByPath.values()), new ResolutionEnvironment(
                "running-jdk-21", List.of(), List.of(), Map.of(), Completeness.COMPLETE));

        List<PreparedSource> prepared = new ArrayList<>();
        Map<String, String> fileIds = new LinkedHashMap<>();
        Map<String, String> ownership = new TreeMap<>();
        for (SourceSpec source : sources) {
            SourceRoot root = rootsByPath.get(source.rootPath());
            var fileKey = IdentityKeyBuilders.sourceFile(root.id(), source.relativePath());
            String fileId = identities.register(fileKey, fixtureId + "|" + source.key()).value();
            SourceDocument document = SourceDocument.decode(fileId,
                    source.text().getBytes(StandardCharsets.UTF_8), "UTF-8");
            prepared.add(new PreparedSource(source, fileKey.canonicalString(), document,
                    new ParseRequest(unit, document)));
            fileIds.put(source.key(), fileId);
            ownership.put(fileId, source.moduleId());
        }

        JdtFrontendProvider provider = new JdtFrontendProvider();
        var descriptor = provider.descriptor();
        ScientificConfiguration scientific = new ScientificConfiguration(
                "2.1", "m2m-id-v1", scope.checksum(), AnalysisMode.FULL,
                "DECLARED_TARGETS", "UTF-8",
                RequirementCatalog.BASELINE_P0.stream().sorted().toList(),
                RequirementCatalog.P1.stream().sorted().toList(), List.of(),
                List.of(JavaStaticSemanticsExtension.PROFILE_ID));
        RepositorySnapshotRecord snapshot = new RepositorySnapshotRecord(snapshotId,
                snapshotKey.canonicalString(), fixtureId, "0".repeat(40), "1".repeat(64),
                "2".repeat(64), List.of("JPR-SCOPE-001", "JPR-BUILD-001", "JPR-DET-001"));
        SemanticEnvironmentManifest environment = new SemanticEnvironmentManifest(
                "running-jdk", "21", fixtureId, List.of(), List.of(),
                prepared.stream().map(value -> value.document().contentHash())
                        .distinct().sorted().toList(),
                List.of(), descriptor.implementationConfiguration().frontendArtifacts());
        AnalysisRequest request = new AnalysisRequest(snapshot.id(), scientific,
                descriptor.implementationConfiguration(), environment);
        Map<String, NativeCapture> nativeEvidence = new TreeMap<>();
        FrontendRunContext context = new FrontendRunContext(
                new ProjectModel(List.of(unit), Set.of()),
                prepared.stream().map(PreparedSource::request).toList(), request,
                Map.of("parallelism", "1", "process_isolation", "test-session"),
                (kind, content, factIds, attributes) -> {
                    String reference = NativeEvidence.reference(kind, content, attributes);
                    nativeEvidence.put(reference, new NativeCapture(kind, content, attributes));
                    return reference;
                }, ownership, moduleDependencies);

        List<PreLocalizationBundle> fileBundles = new ArrayList<>();
        try (ParserFrontendSession session = provider.open(context)) {
            for (PreparedSource source : prepared) {
                SourceSpec spec = source.spec();
                AnalysisInput input = new AnalysisInput(request, snapshot, scope,
                        new ScopeResolver().resolve(
                                spec.relativePath(), scope, SourceOrigin.DECLARED_BUILD),
                        unit, source.document(), spec.relativePath(), source.fileSemanticKey(), session);
                PreLocalizationAnalysisResult result =
                        new Analyzer().analyzeForRunLevelAggregation(input);
                if (!(result instanceof PreLocalizationAnalysisResult.Completed completed)) {
                    var failed = (PreLocalizationAnalysisResult.Failed) result;
                    throw new AssertionError(failed.causeCode() + ": " + failed.message());
                }
                fileBundles.add(completed.bundle());
            }
        }
        AggregatedPreLocalizationBundle provisional = new RunLevelBundleAggregator().aggregate(
                fileBundles, ownership, moduleDependencies);
        var unwrap = AggregatedPreLocalizationBundle.class.getDeclaredMethod("unwrapForLocalization");
        unwrap.setAccessible(true);
        RepresentationBundle before = (RepresentationBundle) unwrap.invoke(provisional);
        RepresentationBundle bundle = new RunLevelReferenceLocalizer().localize(provisional);
        return new FixtureRun(Map.copyOf(fileIds), withRootScopeDecisions(bundle, scope), before, Map.copyOf(nativeEvidence));
    }

    /**
     * Materializes the run-level SOURCE_ROOT scope-decision universe this synthetic run owns.
     *
     * <p>Per-file analysis deliberately emits only SOURCE_FILE decisions, because the complete root
     * universe is a run-level fact. Production materializes it in the run-level harness, so a
     * fixture that drives the analyzer, aggregator and localizer directly must materialize it too
     * before it may be validated with production rules. The decision is built from the exact
     * canonical scope-decision identity contract and from the root's own recorded state; no
     * inclusion, role, origin or component role is invented here.
     */
    private RepresentationBundle withRootScopeDecisions(
            RepresentationBundle bundle, ScopeManifest scope) {
        IdentityService identities = new IdentityService();
        Map<String, String> componentRolesByRoot = new TreeMap<>();
        Map<String, String> rootIdsByFile = bundle.sourceFiles().stream().collect(
                java.util.stream.Collectors.toMap(value -> value.id(), value -> value.sourceRootId()));
        bundle.scopeDecisions().stream()
                .filter(value -> "SOURCE_FILE".equals(value.subjectKind()))
                .forEach(value -> {
                    String rootId = rootIdsByFile.get(value.subjectId());
                    if (rootId == null) return;
                    String previous = componentRolesByRoot.putIfAbsent(rootId, value.componentRole());
                    if (previous != null && !previous.equals(value.componentRole()))
                        throw new AssertionError("Fixture root has conflicting component roles");
                });
        List<ScopeDecisionRecord> decisions = new ArrayList<>(bundle.scopeDecisions());
        for (SourceRootRecord root : bundle.sourceRoots()) {
            String componentRole = componentRolesByRoot.get(root.id());
            if (componentRole == null)
                throw new AssertionError("Fixture root has no analyzed file: " + root.path());
            var key = IdentityKeyBuilders.scopeDecision(
                    root.id(), scope.checksum(), root.inclusionState());
            decisions.add(new ScopeDecisionRecord(identities.idFor(key).value(),
                    key.canonicalString(), root.id(), "SOURCE_ROOT", root.path(),
                    root.inclusionState(), root.sourceSetRole(), root.origin(), componentRole,
                    "CONTROLLED_SYNTHETIC_FIXTURE",
                    List.of("scope-manifest:" + scope.checksum()),
                    List.of("JPR-SCOPE-001", "JPR-SCOPE-002")));
        }
        return new RepresentationBundle(bundle.analysis(), bundle.repositorySnapshots(),
                bundle.buildUnits(), bundle.sourceRoots(), decisions.stream().sorted().toList(),
                bundle.sourceFiles(), bundle.entities(), bundle.javaTypes(), bundle.executables(),
                bundle.fields(), bundle.annotationFacts(), bundle.lexicalFacts(),
                bundle.commentFacts(), bundle.invocationSites(), bundle.relations(),
                bundle.diagnostics(), bundle.coverage(), bundle.extensions());
    }

    private ScopeManifest scope(String fixtureId, List<SourceSpec> sources) {
        List<ScopeRule> rules = sources.stream().map(SourceSpec::rootPath).distinct().sorted()
                .map(path -> new ScopeRule(path, ScopeInclusion.INCLUDED,
                        SourceRole.PRODUCTION, "DECLARED_PRODUCTION_ROOT"))
                .toList();
        return new ScopeManifest(fixtureId + "-scope-v1", rules);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"D", "T", "F"})
    void sourceTypeParameterUsesResolveLocallyWhileBaseFieldRemainsDiagnosed(String variable) throws Exception {
        FixtureRun run = generic(variable, false);
        var before = run.before(); var bundle = run.bundle();
        var field = before.fields().stream().filter(f -> f.declaredTypeSyntax().equals(variable)).findFirst().orElseThrow();
        var target = field.declaredType();
        assertThat(target.status()).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL);
        assertThat(target.diagnosticIds()).isEmpty();
        var external = (SymbolReference.External) target.target();
        assertThat(external.origin()).startsWith("jdt-source-binding@sha256:");
        assertThat(target.descriptor()).isEqualTo(variable);
        assertThat(run.nativeEvidence().get(target.nativeEvidenceReference()).attributes())
                .containsEntry("bindingName", variable).containsEntry("bindingKind", "TYPE").containsEntry("recovered", "false");
        var result = bundle.fields().stream().filter(f -> f.entityId().equals(field.entityId())).findFirst().orElseThrow();
        assertThat(result).usingRecursiveComparison().ignoringFields("declaredType").isEqualTo(field);
        assertThat(result.declaredType().status()).isEqualTo(ResolutionStatus.UNRESOLVED);
        assertThat(result.declaredType().causeCode()).isEqualTo("EXACT_SOURCE_ALIAS_NOT_VISIBLE");
        assertThat(result.declaredType().target()).isNull();
        assertThat(result.declaredType().candidates()).isEmpty();
        assertThat(result.declaredType().nativeEvidenceReference()).isEqualTo(target.nativeEvidenceReference());
        assertThat(result.declaredType().descriptor()).isEqualTo(target.descriptor());
        assertExpectedDiagnostic(bundle, result.declaredType().diagnosticIds(), result.declarationSpan(),
                target.descriptor(), result.entityId());
        var parameters = bundle.extensions().stream()
                .filter(e -> e.payload().containsKey("declarations"))
                .flatMap(e -> ((List<JavaStaticSemanticsExtension.DeclarationFact>) e.payload().get("declarations")).stream())
                .filter(d -> d.kind().equals("TYPE_PARAMETER") && d.name().equals(variable)).toList();
        assertThat(parameters).singleElement().satisfies(parameter -> {
            assertThat(parameter.baseEntityId()).isNull();
            assertThat(parameter.typeParameterErasure()).isEqualTo("p.Bound");
            assertThat(bundle.entities()).anySatisfy(owner -> {
                assertThat(owner.id()).isEqualTo(parameter.ownerId());
                assertThat(owner.qualifiedName()).isEqualTo("p.Box");
            });
        });
        var affected = structural(bundle).stream().filter(r -> r.requestedTarget().equals(variable)).toList();
        assertThat(affected).hasSize(4).extracting(JavaStaticSemanticsExtension.StructuralRelationFact::kind)
                .containsExactlyInAnyOrder("FIELD_TYPE", "PARAMETER_TYPE", "RETURN_TYPE", "GENERAL_TYPE_REFERENCE");
        assertThat(affected).allSatisfy(relation -> {
            assertThat(relation.resolutionStatus()).isEqualTo("RESOLVED_LOCAL");
            assertThat(relation.resolvedTarget()).isEqualTo(parameters.getFirst().id());
            assertThat(relation.terminal()).isEqualTo("EMITTED");
            assertThat(relation.diagnosticIds()).isEmpty();
            assertThat(structural(before)).contains(relation);
        });
        assertThat(bundle.diagnostics()).containsAll(before.diagnostics());
        String key = field.entityId() + "#declaredType";
        assertThat(bundle.coverage().events()).filteredOn(e -> e.candidate().sourceKey().equals(key))
                .singleElement().satisfies(e -> {
                    assertThat(e.terminalState()).isEqualTo(TerminalState.EMITTED_UNRESOLVED);
                    assertThat(e.causeCode()).isEqualTo(result.declaredType().causeCode());
                    assertThat(e.diagnosticIds()).isEqualTo(result.declaredType().diagnosticIds());
                });
        assertThat(bundle.coverage().events().stream().filter(e -> !e.candidate().sourceKey().equals(key)).toList())
                .isEqualTo(before.coverage().events().stream().filter(e -> !e.candidate().sourceKey().equals(key)).toList());
        assertThat(bundle.coverage().observedCandidates()).isEqualTo(before.coverage().observedCandidates());
        assertThat(bundle.coverage().terminalCandidates()).isEqualTo(before.coverage().terminalCandidates());
        assertThat(bundle.coverage().denominatorDefinitions()).isEqualTo(before.coverage().denominatorDefinitions());
        assertThat(bundle.coverage().silentLossCount()).isZero();
        assertThat(bundle.extensions().stream().map(e -> e.payload().get("native_candidate_universe")).toList())
                .isEqualTo(before.extensions().stream().map(e -> e.payload().get("native_candidate_universe")).toList());
        assertThat(bundle.analysis().requestedMode()).isEqualTo(before.analysis().requestedMode());
        assertThat(bundle.analysis().achievedMode()).isEqualTo(AnalysisMode.DEGRADED);
        assertValid(bundle);
    }

    @Test void reorderedRealSourcesPreserveCanonicalFactsDiagnosticsAndCoverage() throws Exception {
        var forward = generic("D", false).bundle(); var reverse = generic("D", true).bundle();
        var serializer = new BundleSerializer();
        var left = serializer.readValidated(serializer.serialize(forward).bytes());
        var right = serializer.readValidated(serializer.serialize(reverse).bytes());
        for (String key : List.of("fields", "diagnostics", "coverage"))
            assertThat(right.path(key)).as(key).isEqualTo(left.path(key));
        // Aggregation retains source traversal order for the outer extension list.
        // Compare every complete record, including its identity and ordered payload.
        assertThat((Iterable<JsonNode>) right.path("extensions"))
                .containsExactlyInAnyOrderElementsOf(left.path("extensions"));
    }

    @Test void typedAndJsonGuardsStillRejectMissingAndDanglingDiagnosticReferences() throws Exception {
        var bundle = missingType().bundle();
        var field = bundle.fields().stream().filter(f -> f.declaredTypeSyntax().equals("Missing")).findFirst().orElseThrow();
        var relation = structural(bundle).stream().filter(r -> r.requestedTarget().equals("Missing")).findFirst().orElseThrow();
        var serializer = new BundleSerializer();
        for (boolean fieldPath : List.of(true, false)) {
            var fields = bundle.fields().stream().map(f -> fieldPath && f.entityId().equals(field.entityId())
                    ? new FieldRecord(f.entityId(), f.ownerTypeId(), f.sourceOrderOrdinal(), f.declaredTypeSyntax(),
                        f.declaredType().withDiagnosticIds(List.of()), f.declarationSpan(), f.exactSourceSlice(), f.origin(), f.requirementRefs()) : f).toList();
            var extensions = fieldPath ? bundle.extensions() : replaceRelation(bundle, relation.id(), List.of());
            var invalid = copy(bundle, fields, extensions, bundle.diagnostics());
            assertThat(new SemanticInvariantValidator().validate(invalid).errors())
                    .anyMatch(e -> e.contains("incomplete resolution lacks a diagnostic"));
            assertThatThrownBy(() -> serializer.serialize(invalid)).isInstanceOf(BundleValidationException.class);
            ObjectNode json = (ObjectNode) serializer.readValidated(serializer.serialize(bundle).bytes());
            if (fieldPath) {
                for (JsonNode f : json.path("fields")) if (f.path("entity_id").asText().equals(field.entityId()))
                    ((ObjectNode) f.path("declared_type")).putArray("diagnostic_ids");
            } else {
                for (JsonNode e : json.path("extensions")) for (JsonNode r : e.path("payload").path("structural_relations"))
                    if (r.path("id").asText().equals(relation.id())) ((ObjectNode) r).putArray("diagnostic_ids");
            }
            assertThat(new JsonSemanticInvariantValidator().validate(json).errors())
                    .anyMatch(e -> e.contains("incomplete resolution lacks a diagnostic"));
        }
        var missingRecord = copy(bundle, bundle.fields(), bundle.extensions(), bundle.diagnostics().stream()
                .filter(d -> !field.declaredType().diagnosticIds().contains(d.diagnosticId())).toList());
        assertThat(new SemanticInvariantValidator().validate(missingRecord).errors()).isNotEmpty();
        ObjectNode json = (ObjectNode) serializer.readValidated(serializer.serialize(bundle).bytes());
        for (JsonNode f : json.path("fields")) if (f.path("entity_id").asText().equals(field.entityId()))
            ((ObjectNode) f.path("declared_type")).putArray("diagnostic_ids").add("diagnostic:" + "0".repeat(64));
        assertThat(new JsonSemanticInvariantValidator().validate(json).errors()).isNotEmpty();
    }

    @Test void extensionInternalDeclarationIsRejectedAsBaseDiagnosticAnchor() throws Exception {
        var bundle = missingType().bundle();
        Set<String> base = bundle.entities().stream().map(EntityRecord::id).collect(java.util.stream.Collectors.toSet());
        var relation = structural(bundle).stream().filter(r -> r.requestedTarget().equals("Missing")
                && !base.contains(r.sourceDeclarationId())).findFirst().orElseThrow();
        var existing = bundle.diagnostics().stream().filter(d -> relation.diagnosticIds().contains(d.diagnosticId())).findFirst().orElseThrow();
        var invalidDiagnostic = DiagnosticFactory.create(existing.code(), existing.severity(), existing.stage(), existing.location(),
                existing.parameters(), List.of(relation.sourceDeclarationId()), existing.disposition());
        var diagnostics = new ArrayList<>(bundle.diagnostics()); diagnostics.add(invalidDiagnostic);
        var invalid = copy(bundle, bundle.fields(), replaceRelation(bundle, relation.id(), List.of(invalidDiagnostic.diagnosticId())), diagnostics);
        assertThat(new SemanticInvariantValidator().validate(invalid).errors()).anyMatch(e -> e.contains("Diagnostic related fact"));
        assertThatThrownBy(() -> new BundleSerializer().serialize(invalid)).isInstanceOf(BundleValidationException.class);
        var serializer = new BundleSerializer();
        ObjectNode json = (ObjectNode) serializer.readValidated(serializer.serialize(bundle).bytes());
        for (JsonNode d : json.path("diagnostics")) if (d.path("diagnostic_id").asText().equals(existing.diagnosticId())) {
            ((ObjectNode) d).put("diagnostic_id", invalidDiagnostic.diagnosticId());
            ((ObjectNode) d).putArray("related_fact_ids").add(relation.sourceDeclarationId());
        }
        for (JsonNode e : json.path("extensions")) for (JsonNode r : e.path("payload").path("structural_relations"))
            if (r.path("id").asText().equals(relation.id())) ((ObjectNode) r).putArray("diagnostic_ids").add(invalidDiagnostic.diagnosticId());
        assertThat(new JsonSemanticInvariantValidator().validate(json).errors()).anyMatch(e -> e.contains("Diagnostic related fact"));
    }

    private FixtureRun missingType() throws Exception {
        return analyze("missing-type-diagnostic", List.of(new SourceSpec("box", "module:main",
                "src/main/java", "src/main/java/p/Box.java",
                "package p; class Box { Missing data; Missing method(Missing value) { Missing copy = value; return copy; } }")),
                Map.of("module:main", List.of()));
    }

    private FixtureRun generic(String variable, boolean reverse) throws Exception {
        String text = "package p; class Box<" + variable + " extends Bound> { private " + variable + " data; "
                + variable + " method(" + variable + " value) { " + variable + " copy = value; return copy; } }";
        var sources = new ArrayList<>(List.of(
                new SourceSpec("bound", "module:main", "src/main/java", "src/main/java/p/Bound.java", "package p; interface Bound {}"),
                new SourceSpec("box", "module:main", "src/main/java", "src/main/java/p/Box.java", text)));
        if (reverse) java.util.Collections.reverse(sources);
        return analyze("field-structural-" + variable, sources, Map.of("module:main", List.of()));
    }
    private void assertExpectedDiagnostic(RepresentationBundle bundle, List<String> ids,
            org.mono2micro.parser.source.SourceSpan span, String descriptor, String anchor) {
        var expected = DiagnosticFactory.create(DiagnosticCode.SYMBOL_UNRESOLVED, DiagnosticSeverity.WARNING,
                DiagnosticStage.RESOLUTION, span, Map.of("descriptor", descriptor, "expected_kind", "TYPE"),
                List.of(anchor), DiagnosticDisposition.MODE_DOWNGRADED);
        assertThat(ids).containsExactly(expected.diagnosticId());
        assertThat(bundle.diagnostics()).contains(expected);
    }
    @SuppressWarnings("unchecked")
    private List<JavaStaticSemanticsExtension.StructuralRelationFact> structural(RepresentationBundle bundle) {
        return bundle.extensions().stream().filter(e -> e.payload().containsKey("structural_relations"))
                .flatMap(e -> ((List<JavaStaticSemanticsExtension.StructuralRelationFact>) e.payload().get("structural_relations")).stream()).toList();
    }
    @SuppressWarnings("unchecked")
    private List<ExtensionRecord> replaceRelation(RepresentationBundle bundle, String id, List<String> diagnosticIds) {
        return bundle.extensions().stream().map(e -> {
            if (!e.payload().containsKey("structural_relations")) return e;
            var payload = new TreeMap<String, Object>(e.payload());
            payload.put("structural_relations", ((List<JavaStaticSemanticsExtension.StructuralRelationFact>) payload.get("structural_relations")).stream()
                    .map(r -> r.id().equals(id) ? new JavaStaticSemanticsExtension.StructuralRelationFact(r.id(), r.semanticKey(), r.kind(),
                            r.sourceDeclarationId(), r.requestedTarget(), r.resolutionStatus(), r.resolvedTarget(), r.span(), r.exactSourceSlice(),
                            r.terminal(), diagnosticIds, r.requirementRefs()) : r).toList());
            return new ExtensionRecord(e.id(), e.namespace(), e.version(), e.profileId(), e.requiredSemantics(), e.subjects(), e.provenance(), e.requirementRefs(), payload);
        }).toList();
    }
    private RepresentationBundle copy(RepresentationBundle b, List<FieldRecord> fields, List<ExtensionRecord> extensions, List<DiagnosticRecord> diagnostics) {
        return new RepresentationBundle(b.analysis(), b.repositorySnapshots(), b.buildUnits(), b.sourceRoots(), b.scopeDecisions(), b.sourceFiles(),
                b.entities(), b.javaTypes(), b.executables(), fields, b.annotationFacts(), b.lexicalFacts(), b.commentFacts(), b.invocationSites(),
                b.relations(), diagnostics, b.coverage(), extensions);
    }
    private void assertValid(RepresentationBundle bundle) throws Exception {
        assertThat(new SemanticInvariantValidator().validate(bundle).errors()).isEmpty();
        var serializer = new BundleSerializer();
        var json = serializer.readValidated(serializer.serialize(bundle).bytes());
        assertThat(new JsonSemanticInvariantValidator().validate(json).errors()).isEmpty();
    }

    private record SourceSpec(String key, String moduleId, String rootPath, String relativePath, String text) { }
    private record PreparedSource(SourceSpec spec, String fileSemanticKey, SourceDocument document, ParseRequest request) { }
    private record NativeCapture(NativeEvidenceKind kind, String content, Map<String, String> attributes) { }
    private record FixtureRun(Map<String, String> fileIds, RepresentationBundle bundle, RepresentationBundle before,
                              Map<String, NativeCapture> nativeEvidence) { }
}
