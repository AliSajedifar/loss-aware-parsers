package org.mono2micro.parser.representation;

import java.util.List;
import java.util.Map;

public record ExtensionRecord(String id, String namespace, String version, String profileId,
                              boolean requiredSemantics, List<String> subjects, String provenance,
                              List<String> requirementRefs, Map<String, Object> payload)
        implements Comparable<ExtensionRecord> {
    public ExtensionRecord {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("id is required");
        if (namespace == null || namespace.isBlank() || !namespace.contains("."))
            throw new IllegalArgumentException("Reverse-DNS namespace is required");
        if (version == null || version.isBlank() || profileId == null || profileId.isBlank())
            throw new IllegalArgumentException("version and profileId are required");
        if (provenance == null || provenance.isBlank()) throw new IllegalArgumentException("provenance is required");
        subjects = subjects.stream().distinct().sorted().toList();
        requirementRefs = requirementRefs.stream().distinct().sorted().toList();
        payload = Map.copyOf(payload);
    }
    @Override public int compareTo(ExtensionRecord o) {
        int c = namespace.compareTo(o.namespace); return c != 0 ? c : profileId.compareTo(o.profileId);
    }
}
