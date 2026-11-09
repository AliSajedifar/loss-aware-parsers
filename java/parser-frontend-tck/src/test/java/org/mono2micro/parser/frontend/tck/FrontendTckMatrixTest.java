package org.mono2micro.parser.frontend.tck;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.diagnostics.DiagnosticCode;
import org.mono2micro.parser.diagnostics.DiagnosticDisposition;
import org.mono2micro.parser.diagnostics.DiagnosticFactory;
import org.mono2micro.parser.diagnostics.DiagnosticSeverity;
import org.mono2micro.parser.diagnostics.DiagnosticStage;
import org.mono2micro.parser.source.SourceDocument;
import org.mono2micro.parser.frontend.ParseStatus;
import org.mono2micro.parser.frontend.ParsedUnit;

class FrontendTckMatrixTest {
    @Test void coversEveryNormalizedResolutionStateIncludingAmbiguityRecoveryAndFailure() {
        var local = new SymbolReference.Local("type:local", "p.Local");
        var excluded = new SymbolReference.ProjectExcluded("type:excluded", "root:excluded", "p.Excluded");
        var external = new SymbolReference.External("external:string", "java.lang.String", "JDK");
        EnumMap<ResolutionStatus, ResolutionResult<SymbolReference>> probes = new EnumMap<>(ResolutionStatus.class);
        probes.put(ResolutionStatus.RESOLVED_LOCAL,
                ResolutionResult.resolved(ResolutionStatus.RESOLVED_LOCAL, local, "p.Local"));
        probes.put(ResolutionStatus.RESOLVED_PROJECT_EXCLUDED,
                ResolutionResult.resolved(ResolutionStatus.RESOLVED_PROJECT_EXCLUDED, excluded, "p.Excluded"));
        probes.put(ResolutionStatus.RESOLVED_EXTERNAL,
                ResolutionResult.resolved(ResolutionStatus.RESOLVED_EXTERNAL, external, "java.lang.String"));
        probes.put(ResolutionStatus.RECOVERED_PARTIAL, new ResolutionResult<>(true, true,
                ResolutionStatus.RECOVERED_PARTIAL, null, List.of(local), "p.Maybe", "RECOVERY", List.of()));
        probes.put(ResolutionStatus.AMBIGUOUS, new ResolutionResult<>(true, true, ResolutionStatus.AMBIGUOUS,
                null, List.of(local, excluded), "p.Shared", "MULTIPLE_CANDIDATES", List.of()));
        probes.put(ResolutionStatus.UNRESOLVED, ResolutionResult.unresolved("p.Missing", "NOT_FOUND"));
        probes.put(ResolutionStatus.NOT_ATTEMPTED, ResolutionResult.notAttempted("UNSUPPORTED_CAPABILITY"));
        probes.put(ResolutionStatus.NOT_APPLICABLE, new ResolutionResult<>(false, false,
                ResolutionStatus.NOT_APPLICABLE, null, List.of(), null, "NOT_A_REFERENCE", List.of()));
        probes.put(ResolutionStatus.EXCLUDED, new ResolutionResult<>(true, false, ResolutionStatus.EXCLUDED,
                null, List.of(), "p.Excluded", "SCOPE_POLICY", List.of()));
        probes.put(ResolutionStatus.FAILED, new ResolutionResult<>(true, true, ResolutionStatus.FAILED,
                null, List.of(), "p.Failed", "RESOLVER_FAILURE", List.of("diagnostic:failure")));

        assertThatCode(() -> FrontendTckMatrixAssertions.assertAllResolutionStates(probes))
                .doesNotThrowAnyException();
    }

    @Test void detectsSilentLossAndRequiresExplicitNormalizationDropKeys() {
        var conserved = new CandidateAccounting("declaration", 4L, 2, 1, 1, 0, 0, false);
        var unobservable = new CandidateAccounting("native-only", null, 0, 0, 0, 0, 0, true);
        assertThatCode(() -> FrontendTckMatrixAssertions.assertCandidateAccounting(
                List.of(conserved, unobservable))).doesNotThrowAnyException();
        assertThatCode(() -> FrontendTckMatrixAssertions.assertNormalizationDropsAccounted(
                List.of(conserved), List.of("file:a@12:DECL"))).doesNotThrowAnyException();

        var silent = new CandidateAccounting("invocation", 3L, 2, 0, 0, 0, 0, false);
        assertThatThrownBy(() -> FrontendTckMatrixAssertions.assertCandidateAccounting(List.of(silent)))
                .isInstanceOf(AssertionError.class).hasMessageContaining("Silent loss");
    }

    @Test void coversAllParseStatesAndRequiresDiagnosticsForPartialOrFailedParsing() {
        var diagnostic = DiagnosticFactory.create(DiagnosticCode.PARSE_RECOVERED, DiagnosticSeverity.WARNING,
                DiagnosticStage.PARSE, null, Map.of("cause", "probe"), List.of(),
                DiagnosticDisposition.FILE_PARTIAL);
        EnumMap<ParseStatus, ParsedUnit> probes = new EnumMap<>(ParseStatus.class);
        for (ParseStatus status : ParseStatus.values()) {
            probes.put(status, new ParsedUnit("file:" + status.name().toLowerCase(), status, List.of(), List.of(),
                    status == ParseStatus.PARSED_PARTIAL || status == ParseStatus.PARSED_FAILED
                            ? List.of(diagnostic) : List.of(),
                    Map.of("declaration", 0L, "invocation", 0L, "annotation", 0L, "comment", 0L)));
        }
        assertThatCode(() -> FrontendTckMatrixAssertions.assertAllParseStates(probes))
                .doesNotThrowAnyException();
    }

    @Test void unicodeAndMixedLineEndingsRemainByteAndSliceReversible() {
        String text = "α😀\r\nβ\nend";
        SourceDocument source = SourceDocument.decode("file:unicode", text.getBytes(StandardCharsets.UTF_8), "UTF-8");
        var emoji = source.coordinates().spanFromUtf16(source.fileId(), 1, 3);
        var beta = source.coordinates().spanFromUtf16(source.fileId(), 5, 6);
        var finalLine = source.coordinates().spanFromUtf16(source.fileId(), 7, 10);
        assertThatCode(() -> FrontendTckMatrixAssertions.assertSourceSlices(source,
                Map.of(emoji, "😀", beta, "β", finalLine, "end"))).doesNotThrowAnyException();
    }

    @Test void frontendDiagnosticsCloseAndNativeTokensStayOutsideIdentity() {
        String fact = "type:" + "1".repeat(64);
        var diagnostic = DiagnosticFactory.create(DiagnosticCode.INTERNAL_FAILURE, DiagnosticSeverity.ERROR,
                DiagnosticStage.ADAPTER, null, Map.of("cause", "probe"), List.of(fact),
                DiagnosticDisposition.RUN_ABORTED);
        assertThatCode(() -> FrontendTckMatrixAssertions.assertDiagnosticClosure(List.of(diagnostic), Set.of(fact)))
                .doesNotThrowAnyException();
        assertThatCode(() -> FrontendTckMatrixAssertions.assertNativeTokensAbsentFromScientificIdentity(
                List.of("m2m-id-v1|source-backed"), List.of("vendor-binding-42"))).doesNotThrowAnyException();
        assertThatThrownBy(() -> FrontendTckMatrixAssertions.assertNativeTokensAbsentFromScientificIdentity(
                List.of("type|vendor-binding-42"), List.of("vendor-binding-42")))
                .isInstanceOf(AssertionError.class).hasMessageContaining("leaked");
    }

    @Test void lexicalDenominatorPolicyIsExplicitAndConserves() {
        var lexical = new CandidateAccounting("lexical", 3L, 3, 0, 0, 0, 0, false);
        assertThatCode(() -> FrontendTckMatrixAssertions.assertLexicalDenominatorPolicy(
                LexicalDenominatorPolicy.SOURCE_BACKED_LEXICAL_OCCURRENCES, lexical))
                .doesNotThrowAnyException();
    }
}
