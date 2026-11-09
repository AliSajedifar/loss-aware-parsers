package org.mono2micro.parser.frontend;

import java.util.Objects;

/** Checksum-bound implementation artifact; it is operational provenance, not scientific identity. */
public record FrontendArtifact(String coordinate, String sha256) implements Comparable<FrontendArtifact> {
    public FrontendArtifact {
        coordinate = requireText(coordinate, "coordinate");
        sha256 = requireText(sha256, "sha256");
        if (!sha256.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("sha256 must be a lowercase SHA-256 value");
    }

    public String configurationValue() {
        return coordinate + "@sha256:" + sha256;
    }

    @Override public int compareTo(FrontendArtifact other) {
        int coordinateOrder = coordinate.compareTo(other.coordinate);
        return coordinateOrder != 0 ? coordinateOrder : sha256.compareTo(other.sha256);
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }
}
