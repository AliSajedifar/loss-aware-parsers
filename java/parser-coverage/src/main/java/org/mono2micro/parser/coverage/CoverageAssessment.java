package org.mono2micro.parser.coverage;

import java.util.List;
import java.util.Objects;

/**
 * The ledger's derived verdict together with the evidence that produced it.
 *
 * <p>{@link CoverageLedger#assess()} returns this without throwing so that a non-conserving ledger
 * can be inspected as data. {@link CoverageLedger#freeze()} derives the same assessment and then
 * enforces JPR-COV-001, which classifies a non-conserving ledger as COVERAGE_INVARIANT_FAILURE.
 */
public record CoverageAssessment(CoverageSummary summary, List<String> findings) {
    public CoverageAssessment {
        Objects.requireNonNull(summary, "summary");
        findings = List.copyOf(Objects.requireNonNull(findings, "findings"));
    }

    /** True only when every derived conservation check and the derived silent-loss count agree. */
    public boolean satisfied() {
        return summary.invariantStatus() == CoverageInvariantStatus.SATISFIED;
    }
}
