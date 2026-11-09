package org.mono2micro.parser.frontend;

/** Result-neutral fingerprint of one native Java candidate observed before canonical mapping. */
public record JavaNativeCandidate(String family, String candidateSha256)
        implements Comparable<JavaNativeCandidate> {
    public JavaNativeCandidate {
        if (family == null || family.isBlank()
                || candidateSha256 == null || !candidateSha256.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("Invalid Java native candidate evidence");
    }

    @Override public int compareTo(JavaNativeCandidate other) {
        int compared = family.compareTo(other.family);
        return compared != 0 ? compared : candidateSha256.compareTo(other.candidateSha256);
    }
}
