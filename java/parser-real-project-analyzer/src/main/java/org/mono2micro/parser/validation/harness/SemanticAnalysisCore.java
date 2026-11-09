package org.mono2micro.parser.validation.harness;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.mono2micro.parser.contract.AnalysisRequest;
import org.mono2micro.parser.contract.RequirementCatalog;
import org.mono2micro.parser.contract.ScientificConfiguration;
import org.mono2micro.parser.contract.SemanticEnvironmentManifest;
import org.mono2micro.parser.frontend.FrontendDescriptor;
import org.mono2micro.parser.frontend.FrontendRunContext;
import org.mono2micro.parser.frontend.ParseRequest;
import org.mono2micro.parser.frontend.ParserFrontendSession;
import org.mono2micro.parser.frontend.jdt.JdtFrontendProvider;
import org.mono2micro.parser.identity.IdentityKeyBuilders;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.intake.IntakeSource;
import org.mono2micro.parser.intake.GeneratedSourceProvenanceDetector;
import org.mono2micro.parser.intake.SemanticProjectIntake;
import org.mono2micro.parser.orchestration.AnalysisInput;
import org.mono2micro.parser.orchestration.Analyzer;
import org.mono2micro.parser.orchestration.PreLocalizationAnalysisResult;
import org.mono2micro.parser.orchestration.PreLocalizationBundle;
import org.mono2micro.parser.orchestration.RunLevelBundleAggregator;
import org.mono2micro.parser.orchestration.RunLevelReferenceLocalizer;
import org.mono2micro.parser.project.BuildUnit;
import org.mono2micro.parser.project.SourceRoot;
import org.mono2micro.parser.representation.RepositorySnapshotRecord;
import org.mono2micro.parser.representation.RepresentationBundle;
import org.mono2micro.parser.scope.ScopeInclusion;
import org.mono2micro.parser.scope.ScopeManifest;
import org.mono2micro.parser.scope.ScopeResolver;
import org.mono2micro.parser.scope.SourceOrigin;

/** The one JDT semantic-analysis implementation shared by Stage 7 and Stage 8 entry paths. */
final class SemanticAnalysisCore {
    CoreResult analyze(SemanticAnalysisAuthority authority, SemanticProjectIntake intake,
                       JdtFrontendProvider provider, NativeEvidenceCollector nativeEvidence)
            throws Exception {
        ScopeManifest scope = authority.scopeManifest();
        RepositorySnapshotRecord snapshot = snapshotRecord(intake);
        List<ParseRequest> sourceInputs = parseRequests(intake);
        List<String> sourceHashes = intake.sources().stream()
                .map(value -> value.document().contentHash()).distinct().sorted().toList();
        var provenance = GeneratedSourceProvenanceDetector.prepare(
                intake.buildMetadata(), intake.javaPathScopeLedger(), intake.projectModel().buildUnits());
        Map<String, String> canonicalBinaryOrigins = provenance.canonicalOrigins();
        var repositoryGeneratedSourceProvenance = provenance.inspectRepository();
        FrontendDescriptor descriptor = provider.descriptor();
        ScientificConfiguration scientific = new ScientificConfiguration("2.1", "m2m-id-v1",
                scope.checksum(), authority.requestedAnalysisMode(),
                authority.requestedResolutionProfile(), authority.encoding(),
                RequirementCatalog.BASELINE_P0.stream().sorted().toList(),
                RequirementCatalog.P1.stream().sorted().toList(), authority.enabledExtensions(),
                authority.activeProfiles());
        SemanticEnvironmentManifest semanticEnvironment = new SemanticEnvironmentManifest(
                authority.analyzerDistribution(), authority.analyzerJavaVersion(),
                intake.buildMetadata().buildToolVersion(),
                intake.buildMetadata().orderedClasspath().stream()
                        .map(canonicalBinaryOrigins::get).toList(),
                List.of(), sourceHashes, List.of(repositoryGeneratedSourceProvenance.provenanceSha256()),
                descriptor.implementationConfiguration().frontendArtifacts());
        AnalysisRequest request = new AnalysisRequest(snapshot.id(), scientific,
                descriptor.implementationConfiguration(), semanticEnvironment);
        FrontendRunContext context = new FrontendRunContext(intake.projectModel(), sourceInputs,
                request, Map.of("parallelism", "1",
                "process_isolation", "fresh-process-per-repetition"), nativeEvidence,
                intake.buildMetadata().sourceOwnership(),
                intake.buildMetadata().moduleDependencies(),
                intake.buildMetadata().moduleClasspaths(),
                intake.buildMetadata().moduleLanguageLevels(),
                canonicalBinaryOrigins);

        long jdtStarted = System.nanoTime();
        List<PreLocalizationBundle> fileBundles = new ArrayList<>();
        Analyzer analyzer = new Analyzer();
        var runSerializer = new org.mono2micro.parser.serialization.BundleSerializer();
        try (ParserFrontendSession session = provider.open(context)) {
            if (!descriptor.equals(session.descriptor())) {
                throw new IllegalStateException("JDT session descriptor differs from provider descriptor");
            }
            for (IntakeSource source : intake.sources()) {
                BuildUnit unit = intake.projectModel().buildUnits().stream()
                        .filter(candidate -> candidate.id().equals(source.buildUnitId()))
                        .findFirst().orElseThrow();
                SourceRoot root = unit.sourceRoots().stream()
                        .filter(candidate -> candidate.id().equals(source.sourceRootId()))
                        .findFirst().orElseThrow();
                var decision = new ScopeResolver().resolve(source.repositoryRelativePath(), scope,
                        SourceOrigin.DECLARED_BUILD);
                if (decision.inclusion() != ScopeInclusion.INCLUDED) {
                    throw new IllegalStateException("Inventory source was not authority-included: "
                            + source.repositoryRelativePath());
                }
                String fileKey = IdentityKeyBuilders.sourceFile(root.id(),
                        source.repositoryRelativePath()).canonicalString();
                var generatedSourceProvenance = provenance.inspect(unit);
                AnalysisInput input = new AnalysisInput(request, snapshot, scope, decision, unit,
                        source.document(), source.repositoryRelativePath(), fileKey, session,
                        canonicalBinaryOrigins, generatedSourceProvenance);
                PreLocalizationAnalysisResult result =
                        analyzer.analyzeForRunLevelAggregation(input, runSerializer);
                if (result instanceof PreLocalizationAnalysisResult.Failed failed) {
                    throw new IllegalStateException(
                            failed.causeCode() + ": " + failed.message(), failed.cause());
                }
                fileBundles.add(((PreLocalizationAnalysisResult.Completed) result).bundle());
            }
        }
        var provisional = new RunLevelBundleAggregator().aggregate(fileBundles,
                intake.buildMetadata().sourceOwnership(),
                intake.buildMetadata().moduleDependencies(),
                resolutionOnlyBuildUnits(intake, snapshot, canonicalBinaryOrigins),
                intake.buildMetadata().moduleBuildUnits());
        fileBundles.clear();
        long jdtCompleted = System.nanoTime();
        long localizationStarted = System.nanoTime();
        RepresentationBundle bundle = new RunLevelReferenceLocalizer().localize(provisional);
        bundle = org.mono2micro.parser.orchestration.SourceRootScopeDecisions.complete(bundle, scope,
                intake.projectModel().buildUnits().stream().flatMap(unit -> unit.sourceRoots().stream())
                        .collect(java.util.stream.Collectors.toMap(SourceRoot::id, root -> "APPLICATION")));
        long localizationCompleted = System.nanoTime();
        return new CoreResult(bundle, request, descriptor, Map.of(
                "jdt", elapsedMillis(jdtStarted, jdtCompleted),
                "localization", elapsedMillis(localizationStarted, localizationCompleted)));
    }

    private List<org.mono2micro.parser.representation.BuildUnitRecord> resolutionOnlyBuildUnits(
            SemanticProjectIntake intake, RepositorySnapshotRecord snapshot,
            Map<String, String> canonicalBinaryOrigins) {
        var observedUnits = intake.sources().stream().map(IntakeSource::buildUnitId)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        IdentityService identities = new IdentityService();
        List<org.mono2micro.parser.representation.BuildUnitRecord> records = new ArrayList<>();
        for (BuildUnit unit : intake.projectModel().buildUnits()) {
            if (observedUnits.contains(unit.id())) continue;
            if (!unit.sourceRoots().isEmpty())
                throw new IllegalArgumentException(
                        "A source-bearing BuildUnit has no per-file observation: " + unit.id());
            var key = IdentityKeyBuilders.buildUnit(snapshot.id(), unit.buildSystem().name(), unit.path());
            if (!identities.register(key, "prepared resolution-only BuildUnit").value().equals(unit.id()))
                throw new IllegalArgumentException("BuildUnit ID does not match its semantic key");
            java.util.function.Function<String, String> canonical = entry -> {
                String identity = canonicalBinaryOrigins.get(entry);
                if (identity == null)
                    throw new IllegalArgumentException("Canonical binary identity is absent: " + entry);
                return identity;
            };
            var environment = unit.environment();
            List<String> classpath = environment.classpath().stream().map(canonical).toList();
            List<String> modulePath = environment.modulePath().stream().map(canonical).toList();
            var canonicalEnvironment = new org.mono2micro.parser.project.ResolutionEnvironment(
                    environment.jdkDescriptor(), classpath, modulePath,
                    environment.compilerOptions(), environment.completeness());
            records.add(new org.mono2micro.parser.representation.BuildUnitRecord(
                    unit.id(), key.canonicalString(), snapshot.id(), unit.buildSystem().name(),
                    unit.path(), unit.languageLevel(), environment.compilerOptions(), classpath,
                    modulePath, unit.dependencyEdges(), canonicalEnvironment.hash(),
                    environment.completeness().name(), unit.diagnosticIds(),
                    List.of("JPR-BUILD-001", "JPR-BUILD-002", "JPR-BUILD-003")));
        }
        return List.copyOf(records);
    }

    private RepositorySnapshotRecord snapshotRecord(SemanticProjectIntake intake) {
        var source = intake.repositorySnapshot();
        var key = IdentityKeyBuilders.snapshot(source.repositoryKey(), source.commit(),
                source.submoduleStateHash(), source.contentManifestHash());
        return new RepositorySnapshotRecord(source.snapshotId(), key.canonicalString(),
                source.repositoryKey(), source.commit(), source.submoduleStateHash(),
                source.contentManifestHash(), List.of("JPR-SCOPE-001", "JPR-BUILD-001", "JPR-DET-001"));
    }

    private List<ParseRequest> parseRequests(SemanticProjectIntake intake) {
        Map<String, BuildUnit> units = new TreeMap<>();
        intake.projectModel().buildUnits().forEach(unit -> units.put(unit.id(), unit));
        return intake.sources().stream().map(source -> new ParseRequest(
                java.util.Objects.requireNonNull(units.get(source.buildUnitId())), source.document())).toList();
    }

    private static long elapsedMillis(long started, long completed) {
        return Math.max(0L, java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(completed - started));
    }

    record CoreResult(RepresentationBundle bundle, AnalysisRequest analysisRequest,
                      FrontendDescriptor descriptor, Map<String, Long> phaseTimingsMillis) {
        CoreResult {
            if (bundle == null || analysisRequest == null || descriptor == null
                    || !phaseTimingsMillis.keySet().equals(java.util.Set.of("jdt", "localization"))) {
                throw new IllegalArgumentException("Semantic core result is incomplete");
            }
            phaseTimingsMillis = Map.copyOf(phaseTimingsMillis);
        }
    }
}
