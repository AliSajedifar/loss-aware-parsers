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

import org.mono2micro.parser.representation.*;
import org.mono2micro.parser.frontend.ParsedUnit;
class FieldReferenceDescriptorIntegrationTest {
    private static final String DECLARATIONS = """
            package p;
            final class Constants {
                static final String PATH = "/orders";
                static final String CODE_200 = "200";
                static final String CODE_400 = "400";
                static final String OK = "ok";
                static final String BAD = "bad";
                static void ping() { }
            }
            @interface Route { String value(); }
            @interface Entry { String responseCode(); String description(); Class<?> type(); }
            @interface Entries { Entry[] value(); }
            """;
    private static final String USE = """
            package p;
            @Route(Constants.PATH)
            @Entries(value = {
                @Entry(responseCode = Constants.CODE_200, description = Constants.OK, type = Constants.class),
                @Entry(description = Constants.BAD, type = Use.class, responseCode = Constants.CODE_400)
            })
            final class Use {
                static final String SAME = "same";
                @Route(SAME) void local() { Constants.ping(); }
            }
            """;
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path temp;

    @Test void dtR2AndR6EveryNestedIndexConstantSpanAndExactTargetSurvivesRealPipeline() throws Exception {
        FixtureRun run = fixture();
        var b = run.bundle();
        var constants = b.entities().stream().filter(e -> "TYPE".equals(e.kind()) && "p.Constants".equals(e.qualifiedName())).findFirst().orElseThrow();
        var useType = b.entities().stream().filter(e -> "TYPE".equals(e.kind()) && "p.Use".equals(e.qualifiedName())).findFirst().orElseThrow();
        var route = b.annotationFacts().stream().filter(a -> a.exactSourceSlice().equals("@Route(Constants.PATH)")).findFirst().orElseThrow();
        assertConstant(route.memberValues().getFirst(), constants, "PATH", "/orders");
        var annotation = b.annotationFacts().stream().filter(a -> a.exactSourceSlice().startsWith("@Entries(")).findFirst().orElseThrow();
        var array = (ArrayAnnotationValue) annotation.memberValues().getFirst().normalizedValue();
        assertThat(array.elements()).hasSize(2);
        var parsed = run.parsed().get("use").annotations().stream().filter(a -> a.span().equals(annotation.span())).findFirst().orElseThrow();
        var sourceArray = (org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate.Array) parsed.memberValues().getFirst().normalizedValue();
        assertThat(sourceArray.elements()).hasSize(2);
        List<String> exactSpans = new ArrayList<>();
        for (int index = 0; index < 2; index++) {
            var nested = (NestedAnnotationValue) array.elements().get(index);
            assertThat(nested.memberValues()).extracting(AnnotationValueRecord::memberName)
                    .containsExactly("description", "responseCode", "type");
            assertConstant(nested.memberValues().get(0), constants, index == 0 ? "OK" : "BAD", index == 0 ? "ok" : "bad");
            assertConstant(nested.memberValues().get(1), constants, index == 0 ? "CODE_200" : "CODE_400", index == 0 ? "200" : "400");
            var type = nested.memberValues().get(2);
            var expectedType = index == 0 ? constants : useType;
            assertThat(type.normalizedValue()).isEqualTo(new ClassLiteralAnnotationValue(new SymbolReference.Local(expectedType.id(), expectedType.qualifiedName())));
            assertThat(type.resolution().descriptor()).isEqualTo(expectedType.qualifiedName());
            var source = (org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate.NestedAnnotation) sourceArray.elements().get(index);
            assertThat(source.memberValues()).extracting(org.mono2micro.parser.frontend.AnnotationValueCandidate::memberName)
                    .containsExactly("description", "responseCode", "type");
            for (var candidate : source.memberValues()) {
                assertThat(candidate.origin()).isEqualTo("EXPLICIT");
                int start = USE.indexOf(candidate.rawExpression());
                assertThat(candidate.valueSpan().startUtf8Byte()).isEqualTo(start);
                assertThat(candidate.valueSpan().endUtf8Byte()).isEqualTo(start + candidate.rawExpression().length());
                assertThat(run.documents().get("use").slice(candidate.memberSpan())).isEqualTo(candidate.memberName());
                assertThat(run.documents().get("use").slice(candidate.valueSpan())).isEqualTo(candidate.rawExpression());
                exactSpans.add(candidate.valueSpan().startUtf8Byte() + ":" + candidate.valueSpan().endUtf8Byte());
            }
        }
        assertThat(exactSpans).hasSize(6).doesNotHaveDuplicates();
        var same = b.annotationFacts().stream().filter(a -> a.exactSourceSlice().equals("@Route(SAME)")).findFirst().orElseThrow().memberValues().getFirst();
        var sameField = b.entities().stream().filter(e -> "FIELD".equals(e.kind()) && "SAME".equals(e.name())).findFirst().orElseThrow();
        assertThat(same.resolution().target()).isEqualTo(new SymbolReference.Local(sameField.id(), "p.Use.SAME"));
        assertThat(same.resolution().descriptor()).isEqualTo("p.Use.SAME");
        assertThat(b.invocationSites()).filteredOn(i -> i.lexicalName().equals("ping")).singleElement().satisfies(i -> {
            var target = (SymbolReference.Local) i.declaredTarget().target();
            assertThat(target.descriptor()).isEqualTo("ping()");
            assertThat(i.declaredTarget().descriptor()).isEqualTo("p.Constants.ping()");
        });
        for (var extension : b.extensions()) {
            if (!extension.namespace().equals(JavaAnnotationOccurrenceExtension.NAMESPACE)) continue;
            @SuppressWarnings("unchecked") var terminals = (List<JavaAnnotationOccurrenceExtension.OccurrenceTerminalFact>) extension.payload().get("occurrence_terminals");
            assertThat(terminals.stream().map(t -> t.family()+"|"+t.exactKind()+"|"+t.targetId()+"|"+t.ownerSuffix()+"|"+t.span()).toList()).doesNotHaveDuplicates();
            if (extension.payload().get("source_file_id").equals(run.fileIds().get("use"))) {
                for (String span : exactSpans) assertThat(terminals).anyMatch(t -> t.family().equals("annotation.value") && (t.span().startUtf8Byte()+":"+t.span().endUtf8Byte()).equals(span));
                terminals.forEach(t -> {
                    if (t.span() != null) {
                        assertThat(run.documents().get("use").slice(t.span())).isEqualTo(t.exactSourceSlice());
                    } else {
                        assertThat(t.family()).isEqualTo("annotation.member");
                        assertThat(t.exactKind()).isEqualTo("EXPLICIT");
                        assertThat(t.syntheticKind()).isEqualTo("MEMBER");
                        assertThat(t.syntheticAnchor()).isNotBlank();
                        assertThat(t.exactSourceSlice()).isNull();
                    }
                });
            }
        }
        assertThat(b.coverage().conserved()).isTrue();
        assertThat(b.coverage().observedCandidates()).isEqualTo(b.coverage().terminalCandidates());
        assertThat(b.coverage().silentLossCount()).isZero();
        assertThat(new SemanticInvariantValidator().validate(b).errors()).isEmpty();
        var serializer = new BundleSerializer();
        var path = temp.resolve("bundle.json");
        var serialized = serializer.serializeTo(b, path);
        assertThat(org.mono2micro.parser.contract.Hashing.sha256HexOfFile(path)).isEqualTo(serialized.resultHash());
        var readback = serializer.readValidatedFile(path);
        assertThat(new JsonSemanticInvariantValidator().validate(readback.document()).errors()).isEmpty();
        assertThat(readback.document().path("annotation_facts")).hasSize(b.annotationFacts().size());
        java.nio.file.Files.copy(path, java.nio.file.Path.of("target/field-descriptor-integration.json"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    @Test void dtR4RelocalizingCompletedValidBundleIsIdentical() throws Exception {
        var b = fixture().bundle();
        assertThat(new SemanticInvariantValidator().validate(b).errors()).isEmpty();
        var ctor = AggregatedPreLocalizationBundle.class.getDeclaredConstructor(RepresentationBundle.class, Map.class, Map.class, Map.class);
        ctor.setAccessible(true);
        var ownership = b.sourceFiles().stream().collect(java.util.stream.Collectors.toMap(f -> f.id(), f -> "module:main"));
        var again = new RunLevelReferenceLocalizer().localize(ctor.newInstance(b, Map.of(), ownership, Map.of("module:main", List.of())));
        assertThat(again).isEqualTo(b);
        assertThat(new SemanticInvariantValidator().validate(again).errors()).isEmpty();
    }

    @Test void dtR5BothUnchangedValidatorsRejectCorruptResolutionDescriptor() throws Exception {
        var b = fixture().bundle();
        var annotation = b.annotationFacts().stream().filter(a -> a.exactSourceSlice().equals("@Route(Constants.PATH)")).findFirst().orElseThrow();
        var v = annotation.memberValues().getFirst();var r = v.resolution();
        var badResolution = new org.mono2micro.parser.contract.resolution.ResolutionResult<SymbolReference>(r.requested(), r.attempted(), r.status(), r.target(), r.candidates(), "corrupt.descriptor", r.causeCode(), r.diagnosticIds(), r.declaringTypeReference(), r.receiverTypeReference(), r.nativeEvidenceReference());
        var badValue = new AnnotationValueRecord(v.memberName(),v.valueKind(),v.rawExpression(),v.normalizedValue(),v.origin(),badResolution);
        var badAnnotation = new AnnotationFactRecord(annotation.id(),annotation.semanticKey(),annotation.targetId(),annotation.fileId(),annotation.span(),annotation.exactSourceSlice(),annotation.annotationType(),List.of(badValue),annotation.requirementRefs());
        var bad = withAnnotations(b,b.annotationFacts().stream().map(a -> a.id().equals(annotation.id()) ? badAnnotation : a).toList());
        assertThat(new SemanticInvariantValidator().validate(bad).errors()).anyMatch(e -> e.contains(annotation.id()+"/value resolution descriptor disagrees"));
        var serializer = new BundleSerializer();
        var json = serializer.readValidated(serializer.serialize(b).bytes());
        for (var a : json.path("annotation_facts")) if (a.path("id").asText().equals(annotation.id()))
            ((com.fasterxml.jackson.databind.node.ObjectNode)a.path("member_values").get(0).path("resolution")).put("descriptor","corrupt.descriptor");
        assertThat(new JsonSemanticInvariantValidator().validate(json).errors()).anyMatch(e -> e.contains("resolution descriptor disagrees"));
    }

    private void assertConstant(AnnotationValueRecord value, EntityRecord owner, String name, String scalar) {
        String id = new IdentityService().idFor(IdentityKeyBuilders.field(owner.semanticKey(),name)).value();
        var expected = new SymbolReference.Local(id, owner.qualifiedName()+"."+name);
        assertThat(value.origin()).isEqualTo("EXPLICIT");
        assertThat(value.rawExpression()).isEqualTo("Constants."+name);
        assertThat(value.normalizedValue()).isEqualTo(new ConstantAnnotationValue(expected,new LiteralAnnotationValue("STRING",scalar)));
        assertThat(value.resolution().target()).isEqualTo(expected);
        assertThat(value.resolution().descriptor()).isEqualTo(expected.descriptor());
        assertThat(value.resolution().status()).isEqualTo(ResolutionStatus.RESOLVED_LOCAL);
    }
    private FixtureRun fixture() {
        return analyze("field-descriptor-integration",List.of(
                new SourceSpec("constants","module:main","src/main/java","src/main/java/p/Constants.java",DECLARATIONS),
                new SourceSpec("use","module:main","src/main/java","src/main/java/p/Use.java",USE)),Map.of("module:main",List.of()));
    }
    private RepresentationBundle withAnnotations(RepresentationBundle b,List<AnnotationFactRecord> annotations) {
        return new RepresentationBundle(b.analysis(),b.repositorySnapshots(),b.buildUnits(),b.sourceRoots(),b.scopeDecisions(),b.sourceFiles(),b.entities(),b.javaTypes(),b.executables(),b.fields(),annotations,b.lexicalFacts(),b.commentFacts(),b.invocationSites(),b.relations(),b.diagnostics(),b.coverage(),b.extensions());
    }

    private FixtureRun analyze(String fixtureId, List<SourceSpec> sources,
                               Map<String, List<String>> moduleDependencies) {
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
                List.of(JavaStaticSemanticsExtension.PROFILE_ID, JavaAnnotationOccurrenceExtension.PROFILE_ID));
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
        FrontendRunContext context = new FrontendRunContext(
                new ProjectModel(List.of(unit), Set.of()),
                prepared.stream().map(PreparedSource::request).toList(), request,
                Map.of("parallelism", "1", "process_isolation", "test-session"),
                NativeEvidenceSink.discarding(), ownership, moduleDependencies);

        Map<String, ParsedUnit> parsed = new LinkedHashMap<>();
        Map<String, SourceDocument> documents = new LinkedHashMap<>();
        List<PreLocalizationBundle> fileBundles = new ArrayList<>();
        try (ParserFrontendSession session = provider.open(context)) {
            for (PreparedSource source : prepared) {
                SourceSpec spec = source.spec();
                parsed.put(spec.key(), session.withParsedUnit(source.request(), (unitParsed, resolver) -> unitParsed));
                documents.put(spec.key(), source.document());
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
        RepresentationBundle bundle = new RunLevelReferenceLocalizer().localize(provisional);
        return new FixtureRun(Map.copyOf(fileIds), withRootScopeDecisions(bundle, scope), Map.copyOf(parsed), Map.copyOf(documents));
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


    private record SourceSpec(String key, String moduleId, String rootPath,
                              String relativePath, String text) { }

    private record PreparedSource(SourceSpec spec, String fileSemanticKey,
                                  SourceDocument document, ParseRequest request) { }

    private record FixtureRun(Map<String, String> fileIds, RepresentationBundle bundle, Map<String, ParsedUnit> parsed, Map<String, SourceDocument> documents) { }
}
