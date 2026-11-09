package org.mono2micro.parser.frontend;

/** A dropped normalized candidate identified only by a deterministic, source-derived key. */
public record NormalizationDrop(String family, String candidateKey, String causeCode) {
    public NormalizationDrop {
        require(family, "family"); require(candidateKey, "candidateKey"); require(causeCode, "causeCode");
    }
    private static void require(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
    }
}
