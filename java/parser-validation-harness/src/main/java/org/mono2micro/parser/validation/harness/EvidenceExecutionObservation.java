package org.mono2micro.parser.validation.harness;

import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.mono2micro.parser.contract.M2mCanonical;
import org.mono2micro.parser.frontend.NativeEvidence;

/** One raw execution observation retained beneath a version-three semantic evidence identity. */
public record EvidenceExecutionObservation(Map<String, String> attributes)
        implements Comparable<EvidenceExecutionObservation> {

    public EvidenceExecutionObservation {
        TreeMap<String, String> sorted = new TreeMap<>();
        Objects.requireNonNull(attributes, "attributes").forEach((key, value) -> {
            if (key == null || key.isBlank() || value == null || value.isBlank()) {
                throw new IllegalArgumentException("Execution observations require non-blank attributes");
            }
            if (!NativeEvidence.isExecutionEvidenceAttribute(key)) {
                throw new IllegalArgumentException("Execution observation contains a semantic attribute: " + key);
            }
            sorted.put(key, value);
        });
        if (sorted.isEmpty()) throw new IllegalArgumentException("Execution observation must not be empty");
        attributes = Map.copyOf(sorted);
    }

    String canonicalValue() {
        return M2mCanonical.map(attributes);
    }

    @Override public int compareTo(EvidenceExecutionObservation other) {
        return M2mCanonical.utf8Order().compare(canonicalValue(), other.canonicalValue());
    }
}
