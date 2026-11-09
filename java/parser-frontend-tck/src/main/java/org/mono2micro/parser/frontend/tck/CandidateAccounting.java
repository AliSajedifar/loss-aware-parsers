package org.mono2micro.parser.frontend.tck;

/** Candidate-neutral accounting for one observable family or one unobservable denominator. */
public record CandidateAccounting(
        String family,
        Long nativeCandidateCount,
        long emitted,
        long emittedUnresolved,
        long explicitLoss,
        long classifiedFailure,
        long notAttempted,
        boolean unobservableDenominator) {

    public CandidateAccounting {
        if (family == null || family.isBlank()) throw new IllegalArgumentException("family is required");
        requireNonNegative(emitted, "emitted");
        requireNonNegative(emittedUnresolved, "emittedUnresolved");
        requireNonNegative(explicitLoss, "explicitLoss");
        requireNonNegative(classifiedFailure, "classifiedFailure");
        requireNonNegative(notAttempted, "notAttempted");
        long suppliedTerminalCount = emitted + emittedUnresolved + explicitLoss + classifiedFailure + notAttempted;
        if (unobservableDenominator) {
            if (nativeCandidateCount != null)
                throw new IllegalArgumentException("An unobservable denominator cannot invent a native count");
            if (suppliedTerminalCount != 0)
                throw new IllegalArgumentException("An unobservable denominator cannot invent occurrence keys");
        } else if (nativeCandidateCount == null || nativeCandidateCount < 0) {
            throw new IllegalArgumentException("Observable accounting requires a non-negative native count");
        }
    }

    public long terminalCount() {
        return emitted + emittedUnresolved + explicitLoss + classifiedFailure + notAttempted;
    }

    public long silentLossCount() {
        return nativeCandidateCount == null ? 0 : nativeCandidateCount - terminalCount();
    }

    private static void requireNonNegative(long value, String label) {
        if (value < 0) throw new IllegalArgumentException(label + " must be non-negative");
    }
}
