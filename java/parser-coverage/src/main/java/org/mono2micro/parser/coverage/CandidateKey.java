package org.mono2micro.parser.coverage;

import java.util.Objects;

public record CandidateKey(CoverageDimension dimension, String kind, String sourceKey)
        implements Comparable<CandidateKey> {
    public CandidateKey {
        Objects.requireNonNull(dimension, "dimension");
        requireText(kind, "kind");
        requireText(sourceKey, "sourceKey");
    }

    @Override
    public int compareTo(CandidateKey other) {
        int result = dimension.compareTo(other.dimension);
        if (result != 0) return result;
        result = kind.compareTo(other.kind);
        return result != 0 ? result : sourceKey.compareTo(other.sourceKey);
    }

    public String canonicalString() { return dimension + "|" + kind + "|" + sourceKey; }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
    }
}

