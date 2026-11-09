package org.mono2micro.parser.validation.harness;

/** Forward canonical-fact to native-evidence link; EvidenceRecord carries the reverse link. */
public record EvidenceLink(String canonicalFactId, String evidenceReference) implements Comparable<EvidenceLink> {
    public EvidenceLink {
        require(canonicalFactId, "canonicalFactId");
        require(evidenceReference, "evidenceReference");
        if (!evidenceReference.matches("native-evidence:[0-9a-f]{64}"))
            throw new IllegalArgumentException("evidenceReference must be content-addressed");
    }

    String canonicalValue() { return canonicalFactId + "\t" + evidenceReference; }

    @Override public int compareTo(EvidenceLink other) {
        int fact = canonicalFactId.compareTo(other.canonicalFactId);
        return fact != 0 ? fact : evidenceReference.compareTo(other.evidenceReference);
    }

    private static void require(String value, String label) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(label + " is required");
    }
}
