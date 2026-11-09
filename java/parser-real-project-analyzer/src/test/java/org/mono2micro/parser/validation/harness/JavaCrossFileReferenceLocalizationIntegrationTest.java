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

class JavaCrossFileReferenceLocalizationIntegrationTest {
    private static final String DECLARATIONS = """
            package p;

            final class LocalTarget {
                static String hit() { return "x"; }
            }

            @interface Mark { }
            enum Choice { ONE }
            record Data(String value) { }

            final class Overloaded {
                private final String tag;
                Overloaded(String tag) { this.tag = tag; }
                Overloaded(int size) { this.tag = Integer.toString(size); }
                String tag() { return tag; }
            }
            """;

    private static final String USE = """
            package p;

            final class Use {
                LocalTarget make() {
                    @Mark LocalTarget value = new LocalTarget();
                    return value;
                }

                java.util.function.Supplier<String> reference() {
                    return LocalTarget::hit;
                }

                java.util.function.Supplier<LocalTarget> constructorReference() {
                    return LocalTarget::new;
                }

                String data() { return new Data("x").value(); }

                String overloadedText() { return new Overloaded("x").tag(); }

                String overloadedNumber() { return new Overloaded(1).tag(); }

                java.util.List<String> external() { return new java.util.ArrayList<>(); }
            }
            """;

    private static final String SAME_FILE = """
            package same;
            class C { }
            class Use {
                C make() { return new C(); }
                java.util.function.Supplier<C> reference() { return C::new; }
            }
            """;

    @Test void crossFileSourceBindingsAndImplicitConstructorsJoinTheirCanonicalEntitiesExactly()
            throws Exception {
        FixtureRun run = analyze("cross-file-targets", List.of(
                new SourceSpec("declarations", "module:main", "src/main/java",
                        "src/main/java/p/LocalTarget.java", DECLARATIONS),
                new SourceSpec("use", "module:main", "src/main/java",
                        "src/main/java/p/Use.java", USE)),
                Map.of("module:main", List.of()));
        String declarationsFile = run.fileIds().get("declarations");
        String useFile = run.fileIds().get("use");

        RepresentationBundle localized = run.bundle();
        EntityRecord targetType = type(localized, declarationsFile, "p.LocalTarget");
        EntityRecord targetExecutable = executable(localized, declarationsFile, "hit");
        EntityRecord targetConstructor = executable(localized, declarationsFile, "<init>", targetType.id());
        EntityRecord markType = type(localized, declarationsFile, "p.Mark");
        EntityRecord dataType = type(localized, declarationsFile, "p.Data");
        EntityRecord dataConstructor = executable(
                localized, declarationsFile, "<init>", dataType.id());
        EntityRecord dataAccessor = executable(localized, declarationsFile, "value", dataType.id());
        assertThat(structuralFacts(localized, useFile, "CONSTRUCTS_TYPE", targetType.id()))
                .hasSize(2)
                .allSatisfy(fact -> {
                    assertThat(fact.resolvedTarget()).isEqualTo(targetType.id());
                    assertThat(fact.resolutionStatus())
                            .isEqualTo(ResolutionStatus.RESOLVED_LOCAL.name());
                });
        assertThat(structuralFact(localized, useFile, "REFERENCES_EXECUTABLE",
                targetExecutable.id()).resolvedTarget())
                .isEqualTo(targetExecutable.id());
        assertThat(annotationFact(localized, useFile, "Mark").resolvedTarget())
                .isEqualTo(markType.id());
        assertThat(localized.invocationSites()).filteredOn(site ->
                        useFile.equals(site.fileId()) && "hit".equals(site.lexicalName()))
                .singleElement().satisfies(site -> {
                    assertThat(site.declaredTarget().status()).isEqualTo(ResolutionStatus.RESOLVED_LOCAL);
                    // Exact ID joins select the declaration; use-site resolution remains separate.
                    assertThat(targetExecutable.signature()).isEqualTo("hit()");
                    assertThat(site.declaredTarget().target()).isEqualTo(
                            new SymbolReference.Local(targetExecutable.id(), targetExecutable.signature()));
                    assertThat(site.declaredTarget().descriptor()).isEqualTo("p.LocalTarget.hit()");
                });
        assertThat(localized.invocationSites()).filteredOn(site -> useFile.equals(site.fileId())
                        && "CONSTRUCTOR_CALL".equals(site.kind())
                        && "LocalTarget".equals(site.lexicalName()))
                .singleElement().satisfies(site -> assertCanonicalLocal(site.declaredTarget(),
                        targetConstructor.id()));
        assertThat(localized.invocationSites()).filteredOn(site -> useFile.equals(site.fileId())
                        && "METHOD_CALL".equals(site.kind()) && "value".equals(site.lexicalName()))
                .singleElement().satisfies(site -> assertCanonicalLocal(
                        site.declaredTarget(), dataAccessor.id()));
        assertThat(localized.invocationSites()).filteredOn(site -> useFile.equals(site.fileId())
                        && "CONSTRUCTOR_CALL".equals(site.kind())
                        && "Data".equals(site.lexicalName()))
                .singleElement().satisfies(site -> assertCanonicalLocal(
                        site.declaredTarget(), dataConstructor.id()));
        assertThat(dataConstructor.id()).isNotEqualTo(targetConstructor.id());
        assertThat(localized.invocationSites()).filteredOn(site -> useFile.equals(site.fileId())
                        && "METHOD_REFERENCE".equals(site.kind()) && "new".equals(site.lexicalName())
                        && "p.LocalTarget.<init>()".equals(site.declaredTarget().descriptor()))
                .singleElement().satisfies(site -> assertCanonicalLocal(site.declaredTarget(),
                        targetConstructor.id()));
        EntityRecord overloadedType = type(localized, declarationsFile, "p.Overloaded");
        List<EntityRecord> overloadedConstructors = localized.entities().stream()
                .filter(value -> declarationsFile.equals(value.fileId()))
                .filter(value -> "EXECUTABLE".equals(value.kind()))
                .filter(value -> "<init>".equals(value.name()))
                .filter(value -> overloadedType.id().equals(value.ownerId())).toList();
        assertThat(overloadedConstructors).hasSize(2);
        assertThat(overloadedConstructors.stream().map(EntityRecord::id).distinct()).hasSize(2);
        List<String> overloadedCallTargets = localized.invocationSites().stream()
                .filter(site -> useFile.equals(site.fileId()))
                .filter(site -> "CONSTRUCTOR_CALL".equals(site.kind()))
                .filter(site -> "Overloaded".equals(site.lexicalName()))
                .map(site -> {
                    assertCanonicalLocal(site.declaredTarget(), ((SymbolReference.Local)
                            site.declaredTarget().target()).stableId());
                    return ((SymbolReference.Local) site.declaredTarget().target()).stableId();
                }).toList();
        assertThat(overloadedCallTargets).hasSize(2).doesNotHaveDuplicates()
                .containsExactlyInAnyOrderElementsOf(
                        overloadedConstructors.stream().map(EntityRecord::id).toList());
        assertThat(localized.invocationSites()).filteredOn(site -> useFile.equals(site.fileId())
                        && "CONSTRUCTOR_CALL".equals(site.kind())
                        && "java.util.ArrayList<>".equals(site.lexicalName()))
                .singleElement().satisfies(site -> {
                    assertThat(site.declaredTarget().status())
                            .isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL);
                    assertThat(site.declaredTarget().target())
                            .isInstanceOf(SymbolReference.External.class)
                            .isNotInstanceOf(SymbolReference.Local.class);
                });
        assertThat(localized.invocationSites()).filteredOn(site -> useFile.equals(site.fileId())
                        && "CONSTRUCTOR_CALL".equals(site.kind()))
                .extracting(site -> site.lexicalName())
                .doesNotContain("new");
        assertImplicitConstructor(localized, declarationsFile, "p.LocalTarget");
        assertImplicitConstructor(localized, declarationsFile, "p.Choice");
        assertImplicitConstructor(localized, declarationsFile, "p.Data");
        assertThat(localized.executables()).filteredOn(value ->
                        value.entityId().equals(dataAccessor.id()))
                .singleElement().satisfies(value -> {
                    assertThat(value.executableKind()).isEqualTo("METHOD");
                    assertThat(value.implicit()).isTrue();
                    assertThat(value.origin()).isEqualTo("LANGUAGE_IMPLICIT");
                });
        String canonicalJson = new String(new BundleSerializer().serialize(localized).bytes(),
                StandardCharsets.UTF_8);
        assertThat(canonicalJson).doesNotContain("jdt-source-binding@sha256:");
        assertValidInBothRepresentations(localized);
    }

    @Test void duplicateSameFqnDeclarationsAreResolvedOnlyWithinExactModuleVisibility() {
        FixtureRun run = analyze("same-unit-duplicate-fqn", List.of(
                new SourceSpec("alpha-declaration", "module:alpha", "alpha/src/main/java",
                        "alpha/src/main/java/dup/Pair.java", pairDeclaration("alpha")),
                new SourceSpec("alpha-use", "module:alpha", "alpha/src/main/java",
                        "alpha/src/main/java/dup/AlphaUse.java", pairReference("AlphaUse")),
                new SourceSpec("beta-declaration", "module:beta", "beta/src/main/java",
                        "beta/src/main/java/dup/Pair.java", pairDeclaration("beta")),
                new SourceSpec("beta-use", "module:beta", "beta/src/main/java",
                        "beta/src/main/java/dup/BetaUse.java", pairReference("BetaUse")),
                new SourceSpec("gamma-use", "module:gamma", "gamma/src/main/java",
                        "gamma/src/main/java/dup/GammaUse.java", pairReference("GammaUse"))),
                Map.of("module:alpha", List.of(), "module:beta", List.of(),
                        "module:gamma", List.of("module:alpha", "module:beta")));

        RepresentationBundle bundle = run.bundle();
        EntityRecord alpha = executable(
                bundle, run.fileIds().get("alpha-declaration"), "hit");
        EntityRecord beta = executable(
                bundle, run.fileIds().get("beta-declaration"), "hit");
        assertThat(alpha.id()).isNotEqualTo(beta.id());
        assertThat(bundle.entities()).extracting(EntityRecord::id).doesNotHaveDuplicates();

        assertThat(bundle.invocationSites()).filteredOn(site ->
                        run.fileIds().get("alpha-use").equals(site.fileId())
                                && "hit".equals(site.lexicalName()))
                .singleElement().satisfies(site ->
                        assertCanonicalLocal(site.declaredTarget(), alpha.id()));
        assertThat(bundle.invocationSites()).filteredOn(site ->
                        run.fileIds().get("beta-use").equals(site.fileId())
                                && "hit".equals(site.lexicalName()))
                .singleElement().satisfies(site ->
                        assertCanonicalLocal(site.declaredTarget(), beta.id()));
        assertThat(bundle.invocationSites()).filteredOn(site ->
                        run.fileIds().get("gamma-use").equals(site.fileId())
                                && "hit".equals(site.lexicalName()))
                .singleElement().satisfies(site -> {
                    assertThat(site.declaredTarget().status())
                            .isEqualTo(ResolutionStatus.AMBIGUOUS);
                    assertThat(site.declaredTarget().target()).isNull();
                    assertThat(site.declaredTarget().candidates())
                            .extracting(candidate -> ((SymbolReference.Local) candidate).stableId())
                            .containsExactlyInAnyOrder(alpha.id(), beta.id());
                });
        @SuppressWarnings("unchecked")
        List<JavaStaticSemanticsExtension.StructuralRelationFact> gammaRelations =
                (List<JavaStaticSemanticsExtension.StructuralRelationFact>) staticExtension(
                        bundle, run.fileIds().get("gamma-use")).payload()
                        .get("structural_relations");
        assertThat(gammaRelations).filteredOn(value ->
                        "REFERENCES_EXECUTABLE".equals(value.kind()))
                .singleElement().satisfies(value -> {
                    assertThat(value.resolutionStatus())
                            .isEqualTo(ResolutionStatus.AMBIGUOUS.name());
                    assertThat(value.resolvedTarget()).isNull();
                });
    }

    @Test void sameFileDefaultConstructorCallAndReferenceJoinTheSameCanonicalEntity()
            throws Exception {
        FixtureRun run = analyze("same-file-default-constructor", List.of(
                new SourceSpec("same", "module:main", "src/main/java",
                        "src/main/java/same/Use.java", SAME_FILE)),
                Map.of("module:main", List.of()));
        RepresentationBundle bundle = run.bundle();
        String fileId = run.fileIds().get("same");
        EntityRecord type = type(bundle, fileId, "same.C");
        EntityRecord constructor = executable(bundle, fileId, "<init>", type.id());

        assertThat(bundle.invocationSites()).filteredOn(site ->
                        "CONSTRUCTOR_CALL".equals(site.kind()) && "C".equals(site.lexicalName()))
                .singleElement().satisfies(site ->
                        assertCanonicalLocal(site.declaredTarget(), constructor.id()));
        assertThat(bundle.invocationSites()).filteredOn(site ->
                        "METHOD_REFERENCE".equals(site.kind()) && "new".equals(site.lexicalName()))
                .singleElement().satisfies(site ->
                        assertCanonicalLocal(site.declaredTarget(), constructor.id()));
        assertImplicitConstructor(bundle, fileId, "same.C");
        assertValidInBothRepresentations(bundle);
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
        FrontendRunContext context = new FrontendRunContext(
                new ProjectModel(List.of(unit), Set.of()),
                prepared.stream().map(PreparedSource::request).toList(), request,
                Map.of("parallelism", "1", "process_isolation", "test-session"),
                NativeEvidenceSink.discarding(), ownership, moduleDependencies);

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
        RepresentationBundle bundle = new RunLevelReferenceLocalizer().localize(provisional);
        return new FixtureRun(Map.copyOf(fileIds), withRootScopeDecisions(bundle, scope));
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

    private String pairDeclaration(String value) {
        return """
                package dup;

                final class Pair {
                    static String hit() { return "%s"; }
                }
                """.formatted(value);
    }

    private String pairReference(String className) {
        return """
                package dup;

                final class %s {
                    java.util.function.Supplier<String> reference() { return Pair::hit; }
                }
                """.formatted(className);
    }

    private JavaStaticSemanticsExtension.StructuralRelationFact structuralFact(
            RepresentationBundle bundle, String fileId, String kind, String targetId) {
        List<JavaStaticSemanticsExtension.StructuralRelationFact> matches =
                structuralFacts(bundle, fileId, kind, targetId);
        assertThat(matches).singleElement();
        return matches.getFirst();
    }

    /**
     * Every structural relation of one kind that resolved to one canonical target. A single kind
     * may legitimately occur more than once for one target: the occurrence census records a
     * constructor call and a constructor reference as two distinct construction occurrences.
     */
    private List<JavaStaticSemanticsExtension.StructuralRelationFact> structuralFacts(
            RepresentationBundle bundle, String fileId, String kind, String targetId) {
        @SuppressWarnings("unchecked")
        List<JavaStaticSemanticsExtension.StructuralRelationFact> facts =
                (List<JavaStaticSemanticsExtension.StructuralRelationFact>)
                        staticExtension(bundle, fileId).payload().get("structural_relations");
        return facts.stream()
                .filter(value -> kind.equals(value.kind()))
                .filter(value -> targetId.equals(value.resolvedTarget())).toList();
    }

    private JavaStaticSemanticsExtension.AnnotationTargetFact annotationFact(
            RepresentationBundle bundle, String fileId, String annotationType) {
        @SuppressWarnings("unchecked")
        List<JavaStaticSemanticsExtension.AnnotationTargetFact> facts =
                (List<JavaStaticSemanticsExtension.AnnotationTargetFact>)
                        staticExtension(bundle, fileId).payload().get("annotation_targets");
        List<JavaStaticSemanticsExtension.AnnotationTargetFact> matches = facts.stream()
                .filter(value -> annotationType.equals(value.annotationType())).toList();
        assertThat(matches).singleElement();
        return matches.getFirst();
    }

    private ExtensionRecord staticExtension(RepresentationBundle bundle, String fileId) {
        List<ExtensionRecord> matches = bundle.extensions().stream()
                .filter(value -> "org.mono2micro.java.staticsemantics".equals(value.namespace()))
                .filter(value -> fileId.equals(value.payload().get("source_file_id"))).toList();
        assertThat(matches).singleElement();
        return matches.getFirst();
    }

    private EntityRecord type(RepresentationBundle bundle, String fileId, String qualifiedName) {
        List<EntityRecord> matches = bundle.entities().stream()
                .filter(value -> fileId.equals(value.fileId()))
                .filter(value -> "TYPE".equals(value.kind()))
                .filter(value -> qualifiedName.equals(value.qualifiedName())).toList();
        assertThat(matches).singleElement();
        return matches.getFirst();
    }

    private EntityRecord executable(RepresentationBundle bundle, String fileId, String name) {
        List<EntityRecord> matches = bundle.entities().stream()
                .filter(value -> fileId.equals(value.fileId()))
                .filter(value -> "EXECUTABLE".equals(value.kind()))
                .filter(value -> name.equals(value.name())).toList();
        assertThat(matches).singleElement();
        return matches.getFirst();
    }

    private EntityRecord executable(
            RepresentationBundle bundle, String fileId, String name, String ownerId) {
        List<EntityRecord> matches = bundle.entities().stream()
                .filter(value -> fileId.equals(value.fileId()))
                .filter(value -> "EXECUTABLE".equals(value.kind()))
                .filter(value -> name.equals(value.name()))
                .filter(value -> ownerId.equals(value.ownerId())).toList();
        assertThat(matches).singleElement();
        return matches.getFirst();
    }

    private void assertCanonicalLocal(
            org.mono2micro.parser.contract.resolution.ResolutionResult<SymbolReference> resolution,
            String canonicalId) {
        assertThat(resolution.status()).isEqualTo(ResolutionStatus.RESOLVED_LOCAL);
        assertThat(resolution.target()).isInstanceOfSatisfying(SymbolReference.Local.class,
                target -> assertThat(target.stableId()).isEqualTo(canonicalId));
    }

    private void assertImplicitConstructor(
            RepresentationBundle bundle, String fileId, String qualifiedName) {
        EntityRecord owner = type(bundle, fileId, qualifiedName);
        EntityRecord constructor = executable(bundle, fileId, "<init>", owner.id());
        assertThat(bundle.executables()).filteredOn(value -> value.entityId().equals(constructor.id()))
                .singleElement().satisfies(value -> {
                    assertThat(value.executableKind()).isEqualTo("CONSTRUCTOR");
                    assertThat(value.implicit()).isTrue();
                    assertThat(value.origin()).isEqualTo("LANGUAGE_IMPLICIT");
                    assertThat(value.declarationSpan()).isNull();
                });
    }

    private void assertValidInBothRepresentations(RepresentationBundle bundle) throws Exception {
        assertThat(new SemanticInvariantValidator().validate(bundle).errors()).isEmpty();
        BundleSerializer serializer = new BundleSerializer();
        var canonical = serializer.readValidated(serializer.serialize(bundle).bytes());
        assertThat(new JsonSemanticInvariantValidator().validate(canonical).errors()).isEmpty();
    }

    private record SourceSpec(String key, String moduleId, String rootPath,
                              String relativePath, String text) { }

    private record PreparedSource(SourceSpec spec, String fileSemanticKey,
                                  SourceDocument document, ParseRequest request) { }

    private record FixtureRun(Map<String, String> fileIds, RepresentationBundle bundle) { }
}
