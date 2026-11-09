package org.mono2micro.parser.validation.harness;

import org.mono2micro.parser.contract.M2mCanonical;

/** Preserved failure/crash/timeout evidence; it is operational evidence, never a scientific fact. */
public record EvidenceFailure(String category, String stage, String causeCode, String message,
                              Integer exitCode, boolean timedOut, boolean crashed)
        implements Comparable<EvidenceFailure> {
    public EvidenceFailure {
        require(category, "category");
        require(stage, "stage");
        require(causeCode, "causeCode");
        require(message, "message");
        if (exitCode != null && exitCode < 0) throw new IllegalArgumentException("exitCode must be non-negative");
        if (timedOut && crashed) throw new IllegalArgumentException("A failure cannot be both timed out and crashed");
    }

    String canonicalValue() {
        return String.join("|", M2mCanonical.segment("category", category),
                M2mCanonical.segment("stage", stage), M2mCanonical.segment("cause", causeCode),
                M2mCanonical.segment("message", message),
                M2mCanonical.segment("exit", exitCode == null ? "" : exitCode.toString()),
                M2mCanonical.segment("timedOut", Boolean.toString(timedOut)),
                M2mCanonical.segment("crashed", Boolean.toString(crashed)));
    }

    @Override public int compareTo(EvidenceFailure other) { return canonicalValue().compareTo(other.canonicalValue()); }

    private static void require(String value, String label) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(label + " is required");
    }
}
