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

class RunLevelMissingDiagnosticIntegrationTest {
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

    private static final String DECLARATIONS = """
            package p;
            enum TicketType { ONE }
            enum BalanceModeType { ONE }
            enum ContextType { ONE }
            enum ApiPathExclusion { ONE }
            class HttpSecurity { }
            class ResponseEntity { static Object ok(Object value) { return value; } }
            """;
    private static final String USE = """
            package p;
            import java.util.Arrays;
            import java.util.List;
            class ResponseUtils {
                Object ticketTypeListResponse() { return ResponseEntity.ok(TicketType.values()); }
                Object balanceModeTypeListResponse() { return ResponseEntity.ok(BalanceModeType.values()); }
                Object contextTypeListResponse() { return Arrays.stream(ContextType.values()).map(value -> value); }
                String external() { return String.valueOf(1); }
                java.util.function.Function<Object, Object> reference() { return ResponseEntity::ok; }
                java.util.function.Supplier<HttpSecurity> constructorReference() { return HttpSecurity::new; }
            }
            class SecurityConfiguration {
                Object configure(HttpSecurity http) { return List.of(ApiPathExclusion.values()).stream().map(value -> value); }
                void configure(String ignored) { }
            }
            """;

    @Test void fourEnumCallShapesResolveToTheirExactSourceOwnedImplicitHelpers() throws Exception {
        FixtureRun run = fixture(false);
        var bundle = run.bundle();
        List<InvocationSiteRecord> affected = bundle.invocationSites().stream()
                .filter(site -> site.lexicalName().equals("values")).toList();
        assertThat(affected).hasSize(4);
        Map<String, String> callers = Map.of("TicketType", "ticketTypeListResponse()",
                "BalanceModeType", "balanceModeTypeListResponse()", "ContextType", "contextTypeListResponse()",
                "ApiPathExclusion", "configure(HttpSecurity)");
        Map<String, Object> evidence = new TreeMap<>();
        for (var site : affected) {
            var before = run.before().invocationSites().stream().filter(s -> s.id().equals(site.id())).findFirst().orElseThrow();
            var prior = before.declaredTarget();
            var target = site.declaredTarget();
            assertThat(prior.status()).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL);
            assertThat(prior.diagnosticIds()).isEmpty();
            assertThat(prior.target()).isInstanceOfSatisfying(SymbolReference.External.class, alias ->
                    assertThat(alias.origin()).startsWith("jdt-source-binding@sha256:"));
            NativeCapture nativeBinding = run.nativeEvidence().get(prior.nativeEvidenceReference());
            assertThat(nativeBinding).isNotNull();
            assertThat(nativeBinding.kind()).isEqualTo(NativeEvidenceKind.NATIVE_HANDLE_REFERENCE);
            assertThat(nativeBinding.content()).isNotBlank();
            assertThat(nativeBinding.attributes()).containsEntry("bindingKind", "METHOD")
                    .containsEntry("bindingName", "values").containsEntry("recovered", "false");
            assertThat(target.nativeEvidenceReference()).isEqualTo(prior.nativeEvidenceReference());
            assertThat(target.requested()).isTrue();
            assertThat(target.attempted()).isTrue();
            assertThat(target.status()).isEqualTo(ResolutionStatus.RESOLVED_LOCAL);
            assertThat(target.causeCode()).isNull();
            assertThat(target.target()).isInstanceOf(SymbolReference.Local.class);
            assertThat(target.candidates()).isEmpty();
            assertThat(target.descriptor()).isEqualTo("p." + site.receiverSourceSlice() + ".values()");
            assertThat(site).usingRecursiveComparison().ignoringFields("declaredTarget", "receiverStaticTypeReference")
                    .isEqualTo(before);
            assertThat(site.kind()).isEqualTo("METHOD_CALL");
            assertThat(site.argumentCount()).isZero();
            assertThat(site.exactSourceSlice()).isEqualTo(site.receiverSourceSlice() + ".values()");
            assertThat(site.fileId()).isEqualTo(run.fileIds().get("use"));
            int start = USE.indexOf(site.exactSourceSlice());
            var document = SourceDocument.decode(site.fileId(), USE.getBytes(StandardCharsets.UTF_8), "UTF-8");
            assertThat(site.span()).isEqualTo(document.coordinates().spanFromUtf16(site.fileId(), start,
                    start + site.exactSourceSlice().length()));
            var caller = bundle.entities().stream().filter(e -> e.id().equals(site.callerId())).findFirst().orElseThrow();
            assertThat(caller.signature()).isEqualTo(callers.get(site.receiverSourceSlice()));
            var owner = bundle.entities().stream().filter(e -> e.kind().equals("TYPE")
                    && e.name().equals(site.receiverSourceSlice())).findFirst().orElseThrow();
            assertThat(target.declaringTypeReference()).isEqualTo(new SymbolReference.Local(owner.id(), owner.qualifiedName()));
            assertThat(target.receiverTypeReference()).isEqualTo(target.declaringTypeReference());
            var helper = bundle.entities().stream().filter(e -> e.kind().equals("EXECUTABLE")
                    && e.name().equals("values") && owner.id().equals(e.ownerId())).toList();
            assertThat(helper).hasSize(1);
            assertThat(((SymbolReference.Local) target.target()).stableId()).isEqualTo(helper.getFirst().id());
            assertThat(bundle.executables()).filteredOn(e -> e.entityId().equals(helper.getFirst().id()))
                    .singleElement().satisfies(e -> {
                        assertThat(e.implicit()).isTrue();
                        assertThat(e.origin()).isEqualTo("LANGUAGE_IMPLICIT");
                        assertThat(e.sourceParameterTypes()).isEmpty();
                        assertThat(e.declarationSpan()).isNull();
                    });
            assertThat(target.diagnosticIds()).isEmpty();
            var relation = bundle.relations().stream().filter(r -> site.id().equals(r.siteId())).findFirst().orElseThrow();
            var oldRelation = run.before().relations().stream().filter(r -> site.id().equals(r.siteId())).findFirst().orElseThrow();
            assertThat(bundle.relations()).filteredOn(r -> site.id().equals(r.siteId())).hasSize(1);
            assertThat(relation.semanticKey()).contains(helper.getFirst().id());
            assertThat(relation.id()).isNotEqualTo(oldRelation.id());
            assertThat(relation.sourceId()).isEqualTo(site.callerId());
            assertThat(relation.occurrenceIndex()).isEqualTo(oldRelation.occurrenceIndex());
            assertThat(relation.evidenceChannel()).isEqualTo(oldRelation.evidenceChannel());
            assertThat(relation.declaredTarget()).isSameAs(target);
            assertThat(relation.targetReference()).isEqualTo(target.target());
            assertTerminal(bundle, CoverageDimension.RESOLUTION, "resolution.candidate", site.id() + "#declaredTarget", target);
            assertTerminal(bundle, CoverageDimension.RELATION, "relation.invocation", relation.id(), target);
            evidence.put(site.id(), Map.of("site", site, "relation", relation, "provisional", prior, "native", nativeBinding));
        }
        assertThat(bundle.invocationSites()).filteredOn(s -> s.lexicalName().equals("ok"))
                .allSatisfy(s -> {
                    assertThat(s.declaredTarget().status()).isEqualTo(ResolutionStatus.RESOLVED_LOCAL);
                    assertThat(s.declaredTarget().diagnosticIds()).isEmpty();
                });
        assertThat(bundle.invocationSites()).filteredOn(s -> s.lexicalName().equals("valueOf"))
                .singleElement().satisfies(s -> assertThat(s.declaredTarget().status()).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL));
        assertThat(bundle.invocationSites()).filteredOn(s -> s.kind().equals("METHOD_REFERENCE"))
                .hasSize(2).allSatisfy(s -> assertThat(bundle.relations()).noneMatch(r -> s.id().equals(r.siteId())));
        assertThat(bundle.coverage().observedCandidates()).isEqualTo(run.before().coverage().observedCandidates());
        assertThat(bundle.coverage().terminalCandidates()).isEqualTo(run.before().coverage().terminalCandidates());
        assertThat(bundle.coverage().denominatorDefinitions()).isEqualTo(run.before().coverage().denominatorDefinitions());
        assertThat(bundle.coverage().silentLossCount()).isZero();
        assertThat(bundle.coverage().conserved()).isTrue();
        assertThat(CoverageSummary.deriveCanonical(bundle.coverage().events(), bundle.coverage().denominatorDefinitions()).conserved()).isTrue();
        assertThat(bundle.coverage().events()).extracting(CoverageEvent::candidate).doesNotHaveDuplicates();
        var beforeDetails = run.before().extensions().stream().map(e -> e.payload().get("invocation_details")).toList();
        assertThat(bundle.extensions().stream().map(e -> e.payload().get("invocation_details")).toList()).isEqualTo(beforeDetails);
        assertValid(bundle);
        java.nio.file.Path evidencePath = java.nio.file.Path.of("target/missing-diagnostic-fixture-evidence.json");
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(evidencePath.toFile(), evidence);
    }

    @Test void traversalOrderIsDeterministicAndUnchangedValidatorsRejectMissingEvidence() throws Exception {
        var orderedBundle = fixture(false).bundle();
        var reversed = fixture(true).bundle();
        var serializer = new BundleSerializer();
        var forwardJson = serializer.readValidated(serializer.serialize(orderedBundle).bytes());
        var reverseJson = serializer.readValidated(serializer.serialize(reversed).bytes());
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(
                java.nio.file.Path.of("target/missing-diagnostic-forward.json").toFile(), forwardJson);
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(
                java.nio.file.Path.of("target/missing-diagnostic-reverse.json").toFile(), reverseJson);
        for (String field : List.of("invocation_sites", "relations", "diagnostics"))
            assertThat(forwardJson.path(field)).as("canonical %s under reversed traversal", field)
                    .isEqualTo(reverseJson.path(field));
        assertValid(orderedBundle);
        // A real absent member retains the original missing-diagnostic regression.
        var bundle = missingInvocation().bundle();
        var affected = bundle.invocationSites().stream().filter(s -> s.lexicalName().equals("missing")).findFirst().orElseThrow();
        assertThat(affected.declaredTarget().status()).isEqualTo(ResolutionStatus.UNRESOLVED);
        assertThat(affected.declaredTarget().diagnosticIds()).isNotEmpty();
        for (boolean removeSite : List.of(true, false)) {
            var sites = bundle.invocationSites().stream().map(s -> removeSite && s.id().equals(affected.id())
                    ? new InvocationSiteRecord(s.id(), s.semanticKey(), s.callerId(), s.fileId(), s.kind(), s.lexicalName(),
                    s.lexicalDescriptor(), s.span(), s.exactSourceSlice(), s.receiverSourceSlice(), s.argumentCount(),
                    s.receiverStaticTypeReference(), s.declaredTarget().withDiagnosticIds(List.of()), s.requirementRefs()) : s).toList();
            var relations = bundle.relations().stream().map(r -> !removeSite && affected.id().equals(r.siteId())
                    ? new RelationRecord(r.id(), r.semanticKey(), r.kind(), r.sourceId(), r.targetReference(), r.siteId(),
                    r.occurrenceIndex(), r.evidenceChannel(), r.declaredTarget().withDiagnosticIds(List.of()), r.requirementRefs()) : r).toList();
            var invalid = copy(bundle, sites, relations, bundle.diagnostics());
            String label = removeSite ? "InvocationSite " : "Relation ";
            assertThat(new SemanticInvariantValidator().validate(invalid).errors()).anyMatch(e ->
                    e.startsWith(label) && e.contains("incomplete resolution lacks a diagnostic"));
            assertThatThrownBy(() -> serializer.serialize(invalid)).isInstanceOf(BundleValidationException.class);
            ObjectNode json = (ObjectNode) serializer.readValidated(serializer.serialize(bundle).bytes());
            String collection = removeSite ? "invocation_sites" : "relations";
            for (JsonNode fact : json.path(collection)) {
                if ((removeSite ? fact.path("id").asText() : fact.path("site_id").asText()).equals(affected.id()))
                    ((ObjectNode) fact.path("declared_target")).putArray("diagnostic_ids");
            }
            assertThat(new JsonSemanticInvariantValidator().validate(json).errors()).anyMatch(e ->
                    e.contains("incomplete resolution lacks a diagnostic"));
        }
        var missingRecord = copy(bundle, bundle.invocationSites(), bundle.relations(), bundle.diagnostics().stream()
                .filter(d -> !affected.declaredTarget().diagnosticIds().contains(d.diagnosticId())).toList());
        assertThat(new SemanticInvariantValidator().validate(missingRecord).errors()).isNotEmpty();
        assertThatThrownBy(() -> serializer.serialize(missingRecord)).isInstanceOf(BundleValidationException.class);
    }

    private FixtureRun missingInvocation() throws Exception {
        return analyze("missing-invocation", List.of(new SourceSpec("use", "module:main", "src/main/java",
                "src/main/java/p/Use.java", "package p; class Use { void run() { missing(); } }")),
                Map.of("module:main", List.of()));
    }

    private FixtureRun fixture(boolean reverse) throws Exception {
        List<SourceSpec> sources = new ArrayList<>(List.of(
                new SourceSpec("declarations", "module:main", "src/main/java", "src/main/java/p/Types.java", DECLARATIONS),
                new SourceSpec("use", "module:main", "src/main/java", "src/main/java/p/ResponseUtils.java", USE)));
        if (reverse) java.util.Collections.reverse(sources);
        return analyze("late-invocation-diagnostic", sources, Map.of("module:main", List.of()));
    }

    private void assertTerminal(RepresentationBundle bundle, CoverageDimension dimension, String kind, String key,
            ResolutionResult<SymbolReference> target) {
        assertThat(bundle.coverage().events()).filteredOn(e -> e.candidate().equals(new CandidateKey(dimension, kind, key)))
                .singleElement().satisfies(e -> {
                    assertThat(e.terminalState()).isEqualTo(TerminalState.EMITTED);
                    assertThat(e.causeCode()).isEqualTo(target.causeCode());
                    assertThat(e.diagnosticIds()).isEqualTo(target.diagnosticIds());
                });
    }

    private void assertValid(RepresentationBundle bundle) throws Exception {
        assertThat(new SemanticInvariantValidator().validate(bundle).errors()).isEmpty();
        BundleSerializer serializer = new BundleSerializer();
        var document = serializer.readValidated(serializer.serialize(bundle).bytes());
        assertThat(new JsonSemanticInvariantValidator().validate(document).errors()).isEmpty();
        assertThat(document.path("analysis").path("schema_version").asText()).isEqualTo("2.1");
    }

    private RepresentationBundle copy(RepresentationBundle b, List<InvocationSiteRecord> sites,
            List<RelationRecord> relations, List<DiagnosticRecord> diagnostics) {
        return new RepresentationBundle(b.analysis(), b.repositorySnapshots(), b.buildUnits(), b.sourceRoots(),
                b.scopeDecisions(), b.sourceFiles(), b.entities(), b.javaTypes(), b.executables(), b.fields(),
                b.annotationFacts(), b.lexicalFacts(), b.commentFacts(), sites, relations, diagnostics, b.coverage(), b.extensions());
    }

    private record SourceSpec(String key, String moduleId, String rootPath, String relativePath, String text) { }
    private record PreparedSource(SourceSpec spec, String fileSemanticKey, SourceDocument document, ParseRequest request) { }
    private record NativeCapture(NativeEvidenceKind kind, String content, Map<String, String> attributes) { }
    private record FixtureRun(Map<String, String> fileIds, RepresentationBundle bundle, RepresentationBundle before,
                              Map<String, NativeCapture> nativeEvidence) { }
}
