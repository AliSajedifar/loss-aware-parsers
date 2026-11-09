package org.mono2micro.parser.coverage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.List;
import org.junit.jupiter.api.Test;

class CoverageLedgerTest {
    @Test
    void closesObservedCandidatesExactlyOnce() {
        CoverageLedger ledger = new CoverageLedger();
        CandidateKey declaration = new CandidateKey(CoverageDimension.ENTITY, "TYPE", "file:1@0");
        ledger.observe(declaration);
        ledger.terminalize(declaration, TerminalState.EMITTED);

        CoverageSummary summary = ledger.freeze();
        assertThat(summary.conserved()).isTrue();
        assertThat(summary.observedCandidates()).isEqualTo(1);
    }

    @Test
    void rejectsSilentUnterminalizedLoss() {
        CoverageLedger ledger = new CoverageLedger();
        ledger.observe(new CandidateKey(CoverageDimension.RELATION, "INVOKES", "file:1@2"));
        assertThatThrownBy(ledger::freeze).isInstanceOf(CoverageInvariantException.class)
                .hasMessageContaining("CANDIDATE_NOT_TERMINALIZED");
    }

    @Test
    void rejectsDoubleTerminalization() {
        CoverageLedger ledger = new CoverageLedger();
        CandidateKey key = new CandidateKey(CoverageDimension.FILE, "JAVA", "A.java");
        ledger.observe(key);
        ledger.terminalize(key, TerminalState.EMITTED);
        assertThatThrownBy(() -> ledger.terminalize(key, TerminalState.CLASSIFIED_FAILURE))
                .isInstanceOf(CoverageInvariantException.class).hasMessageContaining("terminalized twice");
    }

    @Test
    void rejectsDuplicateObservationIncludingFileCandidates() {
        CoverageLedger ledger = new CoverageLedger();
        CandidateKey file = new CandidateKey(CoverageDimension.FILE, "source-file", "src/A.java");
        ledger.observe(file);

        assertThatThrownBy(() -> ledger.observe(file)).isInstanceOf(CoverageInvariantException.class)
                .hasMessageContaining("observed twice");
    }

    @Test
    void rejectsDuplicateExplicitDenominatorDeclarations() {
        CoverageLedger ledger = new CoverageLedger();
        ledger.declareDenominator(CoverageDimension.ENTITY, "declaration", 1);

        assertThatThrownBy(() -> ledger.declareDenominator(CoverageDimension.ENTITY, "declaration", 1))
                .isInstanceOf(CoverageInvariantException.class).hasMessageContaining("declared twice");
    }

    /** MAJOR-3: a declared denominator that was never fully observed is derived loss, not success. */
    @Test
    void derivesUnderObservedDenominatorAsSilentLossInsteadOfClaimingSatisfied() {
        CoverageLedger ledger = new CoverageLedger();
        ledger.declareDenominator(CoverageDimension.ENTITY, "declaration", 2);
        CandidateKey observed = new CandidateKey(CoverageDimension.ENTITY, "declaration", "file:1|a");
        ledger.observe(observed);
        ledger.terminalize(observed, TerminalState.EMITTED);

        CoverageAssessment assessment = ledger.assess();

        assertThat(assessment.satisfied()).isFalse();
        assertThat(assessment.summary().invariantStatus()).isEqualTo(CoverageInvariantStatus.VIOLATED);
        assertThat(assessment.summary().conserved()).isFalse();
        assertThat(assessment.summary().silentLossCount()).isEqualTo(1);
        assertThat(assessment.summary().observedCandidates()).isEqualTo(1);
        assertThat(assessment.summary().conservationChecks())
                .containsEntry("denominator_conservation", false)
                .containsEntry("candidate_terminalization", true);
        assertThat(assessment.findings())
                .anyMatch(finding -> finding.startsWith("DENOMINATOR_UNDER_OBSERVED: ENTITY/declaration"));
        assertThatThrownBy(ledger::freeze).isInstanceOf(CoverageInvariantException.class);
    }

    /** MAJOR-3: more candidates than the declared universe is also a denominator violation. */
    @Test
    void derivesOverObservedDenominatorAsAViolation() {
        CoverageLedger ledger = new CoverageLedger();
        ledger.declareDenominator(CoverageDimension.ANNOTATION, "annotation", 1);
        for (String key : List.of("file:1|a", "file:1|b")) {
            CandidateKey candidate = new CandidateKey(CoverageDimension.ANNOTATION, "annotation", key);
            ledger.observe(candidate);
            ledger.terminalize(candidate, TerminalState.EMITTED);
        }

        CoverageAssessment assessment = ledger.assess();

        assertThat(assessment.satisfied()).isFalse();
        assertThat(assessment.summary().silentLossCount()).isZero();
        assertThat(assessment.findings())
                .anyMatch(finding -> finding.startsWith("DENOMINATOR_OVER_OBSERVED: ANNOTATION/annotation"));
    }

    /** MAJOR-3: an observed-but-unterminalized candidate is derived as loss with attribution. */
    @Test
    void derivesMissingTerminalizationWithinADeclaredDenominator() {
        CoverageLedger ledger = new CoverageLedger();
        ledger.declareDenominator(CoverageDimension.RELATION, "invocation", 2);
        CandidateKey closed = new CandidateKey(CoverageDimension.RELATION, "invocation", "file:1|a");
        CandidateKey open = new CandidateKey(CoverageDimension.RELATION, "invocation", "file:1|b");
        ledger.observe(closed);
        ledger.observe(open);
        ledger.terminalize(closed, TerminalState.EMITTED);

        CoverageAssessment assessment = ledger.assess();

        assertThat(assessment.satisfied()).isFalse();
        assertThat(assessment.summary().observedCandidates()).isEqualTo(2);
        assertThat(assessment.summary().terminalCandidates()).isEqualTo(1);
        assertThat(assessment.summary().events()).hasSize(1);
        assertThat(assessment.summary().silentLossCount()).isEqualTo(1);
        assertThat(assessment.summary().conservationChecks())
                .containsEntry("candidate_terminalization", false)
                .containsEntry("denominator_conservation", false);
        assertThat(assessment.findings())
                .anyMatch(finding -> finding.contains("CANDIDATE_NOT_TERMINALIZED: RELATION|invocation|file:1|b"))
                .anyMatch(finding -> finding.startsWith("DENOMINATOR_NOT_TERMINALIZED: RELATION/invocation"));
    }

    /** MAJOR-3: the satisfied verdict is derived, including the derived buckets and denominators. */
    @Test
    void derivesTruthfulSatisfiedVerdictFromDeclaredAndObservedEvidence() {
        CoverageLedger ledger = new CoverageLedger();
        ledger.declareDenominator(CoverageDimension.ENTITY, "declaration", 2);
        ledger.declareDenominator(CoverageDimension.LEXICAL, "comment", 0);
        for (String key : List.of("file:1|a", "file:1|b")) {
            CandidateKey candidate = new CandidateKey(CoverageDimension.ENTITY, "declaration", key);
            ledger.observe(candidate);
            ledger.terminalize(candidate, TerminalState.EMITTED);
        }

        CoverageSummary summary = ledger.freeze();

        assertThat(summary.invariantStatus()).isEqualTo(CoverageInvariantStatus.SATISFIED);
        assertThat(summary.conserved()).isTrue();
        assertThat(summary.silentLossCount()).isZero();
        assertThat(summary.observedCandidates()).isEqualTo(2);
        assertThat(summary.terminalCandidates()).isEqualTo(2);
        assertThat(summary.terminalBuckets()).containsExactlyEntriesOf(
                java.util.Map.of("ENTITY/declaration/EMITTED", 2L));
        assertThat(summary.denominatorDefinitions())
                .containsEntry("ENTITY/declaration", "count=2")
                .containsEntry("LEXICAL/comment", "count=0");
        assertThat(summary.conservationChecks()).containsOnly(
                java.util.Map.entry("candidate_terminalization", true),
                java.util.Map.entry("bucket_sum", true),
                java.util.Map.entry("denominator_conservation", true));
    }

    /**
     * MAJOR-3: an explicitly unobservable denominator stays a legitimate conserving path. It is
     * counted so mode policy can refuse FULL, and it is never turned into false FULL confidence.
     */
    @Test
    void preservesExplicitlyUnobservableDenominatorAsConservingButNotFullConfidence() {
        CoverageLedger ledger = new CoverageLedger();
        CandidateKey candidate = new CandidateKey(CoverageDimension.NORMALIZATION, "native-denominator", "file:1");
        ledger.observe(candidate);
        ledger.terminalize(candidate, TerminalState.UNOBSERVABLE_DENOMINATOR, "UNOBSERVABLE_DENOMINATOR",
                List.of("diag:1"));

        CoverageSummary summary = ledger.freeze();

        assertThat(summary.invariantStatus()).isEqualTo(CoverageInvariantStatus.SATISFIED);
        assertThat(summary.conserved()).isTrue();
        assertThat(summary.silentLossCount()).isZero();
        assertThat(summary.unobservableDenominators()).isEqualTo(1);
    }

    /**
     * MAJOR-3: a dimension-scoped denominator covers every kind inside its dimension, which is how
     * the single resolution-candidate equation of JPR-COV-001 is accounted for.
     */
    @Test
    void derivesDimensionScopedDenominatorAcrossEveryCandidateKindInTheDimension() {
        CoverageLedger ledger = new CoverageLedger();
        ledger.declareDenominator(CoverageDimension.RESOLUTION, "attempt", 3, DenominatorScope.DIMENSION);
        for (String kind : List.of("declared-type", "declared-target", "annotation-value")) {
            CandidateKey candidate = new CandidateKey(CoverageDimension.RESOLUTION, kind, "file:1|" + kind);
            ledger.observe(candidate);
            ledger.terminalize(candidate, TerminalState.EMITTED);
        }

        CoverageSummary summary = ledger.freeze();

        assertThat(summary.conserved()).isTrue();
        assertThat(summary.denominatorDefinitions()).containsEntry("RESOLUTION/attempt", "count=3");
        assertThat(summary.terminalBuckets()).containsExactlyEntriesOf(java.util.Map.of(
                "RESOLUTION/annotation-value/EMITTED", 1L,
                "RESOLUTION/declared-target/EMITTED", 1L,
                "RESOLUTION/declared-type/EMITTED", 1L));
    }

    @Test
    void preservesTheSameTerminalStateAcrossDimensions() {
        CoverageLedger ledger = new CoverageLedger();
        ledger.declareDenominator(CoverageDimension.FILE, "file.parse", 1);
        ledger.declareDenominator(CoverageDimension.SCOPE, "scope.file", 1);
        CandidateKey file = new CandidateKey(CoverageDimension.FILE, "file.parse", "file:1");
        CandidateKey scope = new CandidateKey(CoverageDimension.SCOPE, "scope.file", "file:1");
        for (CandidateKey candidate : List.of(file, scope)) {
            ledger.observe(candidate);
            ledger.terminalize(candidate, TerminalState.EMITTED);
        }

        assertThat(ledger.freeze().terminalBuckets()).containsExactlyEntriesOf(java.util.Map.of(
                "FILE/file.parse/EMITTED", 1L,
                "SCOPE/scope.file/EMITTED", 1L));
    }

    @Test
    void explicitNormalizationDropMustBeInsideItsNativeFamilyDenominator() {
        CoverageLedger ledger = new CoverageLedger();
        ledger.declareDenominator(CoverageDimension.RELATION, "relation.invocation", 1);
        CandidateKey dropped = new CandidateKey(
                CoverageDimension.RELATION, "relation.invocation", "file:1|invocation|7:12");
        ledger.observe(dropped);
        ledger.terminalize(dropped, TerminalState.DROPPED_EXPLICIT,
                "UNSUPPORTED_INVOCATION_SHAPE", List.of("diag:1"));

        CoverageSummary summary = ledger.freeze();

        assertThat(summary.denominatorDefinitions())
                .containsExactly(java.util.Map.entry("relation.invocation", "count=1"));
        assertThat(summary.conservationChecks())
                .containsExactly(java.util.Map.entry("relation.invocation", true));
        assertThat(summary.events()).singleElement().satisfies(event -> {
            assertThat(event.candidate().dimension()).isEqualTo(CoverageDimension.RELATION);
            assertThat(event.candidate().kind()).isEqualTo("relation.invocation");
            assertThat(event.terminalState()).isEqualTo(TerminalState.DROPPED_EXPLICIT);
        });
        assertThat(summary.conserved()).isTrue();
        assertThat(summary.silentLossCount()).isZero();
    }

    @Test
    void rejectsForgedCanonicalVerdictFields() {
        CoverageEvent event = new CoverageEvent(
                new CandidateKey(CoverageDimension.RELATION, "relation.invocation", "site:1"),
                TerminalState.DROPPED_EXPLICIT, "CONTROLLED_DROP", List.of("diag:1"));

        CoverageSummary forged = new CoverageSummary("2.0.0", 0, 1,
                CoverageSummary.terminalBucketsFor(List.of(event)), 0, false, List.of(event),
                java.util.Map.of("relation.invocation", "count=1"),
                java.util.Map.of("relation.invocation", false), 1,
                CoverageInvariantStatus.VIOLATED, List.of("JPR-COV-001"));

        CoverageSummary.Derived derived = CoverageSummary.deriveCanonical(
                forged.events(), forged.denominatorDefinitions());
        assertThat(forged.observedCandidates()).isNotEqualTo(derived.observedNative());
    }

    @Test
    void rejectsAStateOnlyOrOtherwiseIncorrectSummaryAggregation() {
        CoverageEvent event = new CoverageEvent(
                new CandidateKey(CoverageDimension.ENTITY, "entity.declaration", "type:1"),
                TerminalState.EMITTED, null, List.of());

        assertThatThrownBy(() -> new CoverageSummary("2.0.0", 1, 1,
                java.util.Map.of("EMITTED", 1L), 0, true, List.of(event), java.util.Map.of(),
                java.util.Map.of("bucket_sum", true), 0, CoverageInvariantStatus.SATISFIED,
                List.of("JPR-COV-001")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("dimension/kind/status");
    }

    /** A kind-scoped denominator must not silently absorb a different kind in the same dimension. */
    @Test
    void kindScopedDenominatorDoesNotAbsorbAnotherKindInTheSameDimension() {
        CoverageLedger ledger = new CoverageLedger();
        ledger.declareDenominator(CoverageDimension.RESOLUTION, "declared-type", 1);
        CandidateKey other = new CandidateKey(CoverageDimension.RESOLUTION, "declared-target", "file:1|x");
        ledger.observe(other);
        ledger.terminalize(other, TerminalState.EMITTED);

        CoverageAssessment assessment = ledger.assess();

        assertThat(assessment.satisfied()).isFalse();
        assertThat(assessment.findings())
                .anyMatch(finding -> finding.startsWith("DENOMINATOR_UNDER_OBSERVED: RESOLUTION/declared-type"));
    }
}
