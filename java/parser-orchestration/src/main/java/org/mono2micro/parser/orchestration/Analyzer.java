package org.mono2micro.parser.orchestration;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.mono2micro.parser.contract.AnalysisIds;
import org.mono2micro.parser.coverage.CoverageLedger;
import org.mono2micro.parser.coverage.CandidateKey;
import org.mono2micro.parser.coverage.CoverageDimension;
import org.mono2micro.parser.coverage.TerminalState;
import org.mono2micro.parser.diagnostics.DiagnosticCode;
import org.mono2micro.parser.diagnostics.DiagnosticDisposition;
import org.mono2micro.parser.diagnostics.DiagnosticFactory;
import org.mono2micro.parser.diagnostics.DiagnosticSeverity;
import org.mono2micro.parser.diagnostics.DiagnosticStage;
import org.mono2micro.parser.extraction.ExtractionResult;
import org.mono2micro.parser.extraction.StandardExtractor;
import org.mono2micro.parser.frontend.ParseRequest;
import org.mono2micro.parser.frontend.CapabilityStatus;
import org.mono2micro.parser.frontend.FrontendCapability;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.serialization.BundleSerializer;

public final class Analyzer {
    private final AnalysisModePolicy modePolicy = new AnalysisModePolicy();

    public AnalysisResult analyze(AnalysisInput input) {
        PreparedAnalysis prepared = prepare(input);
        if (prepared instanceof PreparedAnalysis.Failed failed) {
            return new AnalysisResult.Failed(
                    failed.executionId(), failed.causeCode(), failed.message(), failed.cause());
        }
        PreparedAnalysis.Completed completed = (PreparedAnalysis.Completed) prepared;
        try {
            PreLocalizationBundle perFile = new PreLocalizationBundle(
                    completed.bundle(), completed.localReferenceAliases());
            var finalized = new RunLevelReferenceLocalizer().localize(
                    new RunLevelBundleAggregator().aggregate(List.of(perFile)));
            // This API owns the declared single-build-unit inventory. Per-file aggregation does not.
            finalized = SourceRootScopeDecisions.complete(finalized, input.scopeManifest(),
                    input.buildUnit().sourceRoots().stream().collect(java.util.stream.Collectors.toMap(
                            org.mono2micro.parser.project.SourceRoot::id, root -> "APPLICATION")));
            var serialized = new BundleSerializer().serialize(finalized);
            return new AnalysisResult.Completed(finalized, serialized,
                    new ExecutionReport(completed.executionId(), completed.started(), Instant.now(),
                            completed.providerId(), serialized.resultHash()));
        } catch (RuntimeException exception) {
            return new AnalysisResult.Failed(completed.executionId(), "ANALYSIS_FAILED",
                    failureSummary(exception, input), exception);
        }
    }

    /**
     * Produces a deliberately provisional per-file bundle for the run-level aggregation path.
     * No serialized bytes escape this API: callers must aggregate, localize, and then use the
     * strict public {@link #analyze(AnalysisInput)} serialization contract or an equivalent final
     * serializer boundary.
     */
    public PreLocalizationAnalysisResult analyzeForRunLevelAggregation(AnalysisInput input) {
        return analyzeForRunLevelAggregation(input, new BundleSerializer());
    }

    /**
     * Reuses schema machinery for one serial run. The caller owns the service and must create
     * a new one for a different runtime, schema resources, classloader, or validation options.
     * Every file still receives fresh bundle trees, error lists, and invariant checks.
     */
    public PreLocalizationAnalysisResult analyzeForRunLevelAggregation(
            AnalysisInput input, BundleSerializer runSerializer) {
        java.util.Objects.requireNonNull(runSerializer, "runSerializer");
        PreparedAnalysis prepared = prepare(input);
        if (prepared instanceof PreparedAnalysis.Failed failed) {
            return new PreLocalizationAnalysisResult.Failed(
                    failed.executionId(), failed.causeCode(), failed.message(), failed.cause());
        }
        PreparedAnalysis.Completed completed = (PreparedAnalysis.Completed) prepared;
        try {
            runSerializer.validateBeforeRunLevelLocalization(completed.bundle());
            return new PreLocalizationAnalysisResult.Completed(
                    new PreLocalizationBundle(completed.bundle(), completed.localReferenceAliases()),
                    completed.executionId(),
                    completed.started(), completed.providerId());
        } catch (RuntimeException exception) {
            return new PreLocalizationAnalysisResult.Failed(
                    completed.executionId(), "ANALYSIS_FAILED", failureSummary(exception, input), exception);
        }
    }

    private PreparedAnalysis prepare(AnalysisInput input) {
        String executionId = AnalysisIds.newExecutionId();
        Instant started = Instant.now();
        try {
            String analysisId = AnalysisIds.analysisId(input.request());
            return input.frontend().withParsedUnit(new ParseRequest(input.buildUnit(), input.source()), (unit, resolver) -> {
                var diagnostics = new ArrayList<>(unit.diagnostics());
                if (input.buildUnit().environment().completeness()
                        == org.mono2micro.parser.project.Completeness.INCOMPLETE) {
                    var incomplete = org.mono2micro.parser.project.BuildEnvironmentDiagnostics
                            .incomplete(input.buildUnit().id());
                    if (input.buildUnit().diagnosticIds().contains(incomplete.diagnosticId()))
                        diagnostics.add(incomplete);
                }
                if (input.request().scientificConfiguration().activeProfiles().contains(
                        org.mono2micro.parser.representation.JavaStaticSemanticsExtension.PROFILE_ID)
                        && input.generatedSourceProvenance().hasUnmaterializedProcessorEffects()) {
                    diagnostics.add(DiagnosticFactory.create(DiagnosticCode.GENERATED_SOURCE_GAP,
                            DiagnosticSeverity.WARNING, DiagnosticStage.BUILD_MODEL, null,
                            Map.of("build_unit_id", input.buildUnit().id(),
                                    "processor_artifact_count", Integer.toString(
                                            input.generatedSourceProvenance().processorArtifacts().size()),
                                    "observed_generated_java_count", Integer.toString(
                                            input.generatedSourceProvenance().observedGeneratedJavaCount()),
                                    "completeness_state",
                                            input.generatedSourceProvenance().completenessState()),
                            List.of(input.buildUnit().id()), DiagnosticDisposition.MODE_DOWNGRADED));
                }
                CoverageLedger ledger = new CoverageLedger();
                ledger.declareDenominator(CoverageDimension.SCOPE, "scope.file", 1);
                var scopeCandidate = new CandidateKey(CoverageDimension.SCOPE, "scope.file", unit.sourceId());
                ledger.observe(scopeCandidate);
                ledger.terminalize(scopeCandidate, TerminalState.EMITTED);
                ledger.declareDenominator(CoverageDimension.FILE, "file.parse", 1);
                var fileCandidate = new CandidateKey(CoverageDimension.FILE, "file.parse", unit.sourceId());
                ledger.observe(fileCandidate);
                TerminalState fileTerminal = switch (unit.status()) {
                    case PARSED_FULL -> TerminalState.EMITTED;
                    case PARSED_PARTIAL -> TerminalState.EMITTED_PARTIAL;
                    case PARSED_FAILED -> TerminalState.CLASSIFIED_FAILURE;
                    case NOT_ATTEMPTED -> TerminalState.NOT_ATTEMPTED;
                };
                List<String> fileDiagnosticIds = fileTerminal == TerminalState.EMITTED ? List.of()
                        : diagnostics.stream()
                        .filter(diagnostic -> diagnostic.location() == null
                                || diagnostic.location().fileId().equals(unit.sourceId()))
                        .map(org.mono2micro.parser.diagnostics.DiagnosticRecord::diagnosticId).toList();
                if (fileTerminal != TerminalState.EMITTED && fileDiagnosticIds.isEmpty()) {
                    var diagnostic = DiagnosticFactory.create(
                            unit.status() == org.mono2micro.parser.frontend.ParseStatus.PARSED_PARTIAL
                                    ? DiagnosticCode.PARSE_RECOVERED : DiagnosticCode.PARSE_FAILED,
                            DiagnosticSeverity.ERROR, DiagnosticStage.PARSE, null,
                            Map.of("parseStatus", unit.status().name()), List.of(),
                            unit.status() == org.mono2micro.parser.frontend.ParseStatus.PARSED_FAILED
                                    ? DiagnosticDisposition.FILE_PARTIAL : DiagnosticDisposition.MODE_DOWNGRADED);
                    diagnostics.add(diagnostic);
                    fileDiagnosticIds = List.of(diagnostic.diagnosticId());
                }
                ledger.terminalize(fileCandidate, fileTerminal,
                        fileTerminal == TerminalState.EMITTED ? null : unit.status().name(), fileDiagnosticIds);
                var denominatorCapability = input.frontend().capabilities().capabilities()
                        .get(FrontendCapability.NATIVE_CANDIDATE_DENOMINATORS);
                if (denominatorCapability == CapabilityStatus.UNOBSERVABLE) {
                    ledger.declareDenominator(CoverageDimension.NORMALIZATION,
                            "normalization.native-denominator", 1);
                    var candidate = new CandidateKey(CoverageDimension.NORMALIZATION,
                            "normalization.native-denominator", unit.sourceId());
                    var diagnostic = DiagnosticFactory.create(DiagnosticCode.UNOBSERVABLE_DENOMINATOR,
                            DiagnosticSeverity.ERROR, DiagnosticStage.EXTRACTION, null,
                            Map.of("source", unit.sourceId()), List.of(), DiagnosticDisposition.MODE_DOWNGRADED);
                    diagnostics.add(diagnostic);
                    ledger.observe(candidate);
                    ledger.terminalize(candidate, TerminalState.UNOBSERVABLE_DENOMINATOR,
                            "UNOBSERVABLE_DENOMINATOR", List.of(diagnostic.diagnosticId()));
                } else if (denominatorCapability == CapabilityStatus.UNSUPPORTED) {
                    ledger.declareDenominator(CoverageDimension.NORMALIZATION,
                            "normalization.native-denominator", 1);
                    var candidate = new CandidateKey(CoverageDimension.NORMALIZATION,
                            "normalization.native-denominator", unit.sourceId());
                    var claim = input.frontend().capabilities().claim(FrontendCapability.NATIVE_CANDIDATE_DENOMINATORS);
                    var diagnostic = DiagnosticFactory.create(DiagnosticCode.MODE_DOWNGRADED,
                            DiagnosticSeverity.WARNING, DiagnosticStage.REQUEST, null,
                            Map.of("requested_mode", input.request().scientificConfiguration().requestedMode().name(),
                                    "achieved_mode", org.mono2micro.parser.contract.AnalysisMode.DEGRADED.name(),
                                    "cause", "CAPABILITY_UNSUPPORTED"),
                            List.of(), DiagnosticDisposition.MODE_DOWNGRADED);
                    diagnostics.add(diagnostic);
                    ledger.observe(candidate);
                    ledger.terminalize(candidate, TerminalState.NOT_ATTEMPTED,
                            "CAPABILITY_UNSUPPORTED:" + claim.evidenceReference(),
                            List.of(diagnostic.diagnosticId()));
                } else if (!unit.nativeCandidateCounts().keySet()
                        .containsAll(List.of("declaration", "invocation", "annotation", "comment"))) {
                    throw new org.mono2micro.parser.coverage.CoverageInvariantException(
                            "Supported native denominators must report declaration, invocation, annotation, and comment counts");
                }
                ExtractionResult extraction = new StandardExtractor().extract(unit, resolver, ledger,
                        input.fileSemanticKey(), unit.packageName());
                diagnostics.addAll(extraction.diagnostics());
                var coverage = ledger.freeze();
                var requested = input.request().scientificConfiguration().requestedMode();
                var effectiveCompleteness = input.generatedSourceProvenance()
                        .hasUnmaterializedProcessorEffects()
                        ? org.mono2micro.parser.project.Completeness.INCOMPLETE
                        : input.buildUnit().environment().completeness();
                var achieved = modePolicy.decide(requested, unit.status(), extraction, coverage,
                        effectiveCompleteness, input.request().scientificConfiguration().activeProfiles().contains(
                                org.mono2micro.parser.representation.JavaStaticSemanticsExtension.PROFILE_ID));
                if (requested != achieved && diagnostics.stream()
                        .noneMatch(value -> value.code() == DiagnosticCode.MODE_DOWNGRADED))
                    diagnostics.add(DiagnosticFactory.create(DiagnosticCode.MODE_DOWNGRADED,
                        DiagnosticSeverity.WARNING, DiagnosticStage.REQUEST, null,
                        Map.of("requested_mode", requested.name(), "achieved_mode", achieved.name(),
                                "cause", modeDowngradeCause(unit.status(), coverage, diagnostics)),
                        relatedModeDowngradeFacts(diagnostics),
                        DiagnosticDisposition.MODE_DOWNGRADED));
                var bundle = new RepresentationAssembler(new IdentityService()).build(analysisId, input,
                        achieved, extraction, diagnostics, coverage, unit.status(), unit.packageName());
                return new PreparedAnalysis.Completed(executionId, started,
                        input.frontend().capabilities().providerId(), bundle,
                        extraction.localReferenceAliases());
            });
        } catch (RuntimeException exception) {
            return new PreparedAnalysis.Failed(executionId, "ANALYSIS_FAILED",
                    failureSummary(exception, input), exception);
        }
    }

    private static String failureSummary(RuntimeException exception, AnalysisInput input) {
        String message = exception.getMessage();
        return exception.getClass().getName()
                + (message == null || message.isBlank() ? " (no exception message)" : ": " + message)
                + " [source=" + input.repositoryRelativePath()
                + ", build_unit=" + input.buildUnit().id() + "]";
    }

    private String modeDowngradeCause(org.mono2micro.parser.frontend.ParseStatus parseStatus,
                                      org.mono2micro.parser.coverage.CoverageSummary coverage,
                                      List<org.mono2micro.parser.diagnostics.DiagnosticRecord> diagnostics) {
        if (coverage.unobservableDenominators() > 0) return "UNOBSERVABLE_DENOMINATOR";
        if (parseStatus != org.mono2micro.parser.frontend.ParseStatus.PARSED_FULL) return parseStatus.name();
        if (diagnostics.stream().anyMatch(value -> value.code() == DiagnosticCode.BUILD_EXECUTION_FAILED))
            return "BUILD_EXECUTION_FAILED";
        if (diagnostics.stream().anyMatch(value -> value.code() == DiagnosticCode.GENERATED_SOURCE_GAP))
            return "GENERATED_SOURCE_GAP";
        return "INCOMPLETE_SEMANTIC_EVIDENCE";
    }

    private List<String> relatedModeDowngradeFacts(
            List<org.mono2micro.parser.diagnostics.DiagnosticRecord> diagnostics) {
        List<String> related = diagnostics.stream()
                .filter(value -> value.disposition() == DiagnosticDisposition.MODE_DOWNGRADED)
                .flatMap(value -> value.relatedFactIds().stream()).distinct().sorted().toList();
        return related.stream().filter(value -> value.startsWith("unit:"))
                .findFirst().or(() -> related.stream().filter(value -> value.startsWith("annotation:"))
                        .findFirst()).or(() -> related.stream().findFirst()).stream().toList();
    }

    private sealed interface PreparedAnalysis permits PreparedAnalysis.Completed, PreparedAnalysis.Failed {
        record Completed(String executionId, Instant started, String providerId,
                         org.mono2micro.parser.representation.RepresentationBundle bundle,
                         Map<String, String> localReferenceAliases)
                implements PreparedAnalysis { }
        record Failed(String executionId, String causeCode, String message, RuntimeException cause)
                implements PreparedAnalysis { }
    }
}
