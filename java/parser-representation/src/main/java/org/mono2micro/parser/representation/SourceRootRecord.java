package org.mono2micro.parser.representation;

import java.util.List;

public record SourceRootRecord(String id, String semanticKey, String buildUnitId, String path,
                               String sourceSetRole, String origin, String inclusionState,
                               List<String> requirementRefs) implements Comparable<SourceRootRecord> {
    public SourceRootRecord {
        requireText(id, "id"); requireText(semanticKey, "semanticKey"); requireText(buildUnitId, "buildUnitId");
        requireText(path, "path"); requireText(sourceSetRole, "sourceSetRole"); requireText(origin, "origin");
        requireText(inclusionState, "inclusionState");
        requirementRefs = requirementRefs.stream().distinct().sorted().toList();
    }
    @Override public int compareTo(SourceRootRecord other) { return id.compareTo(other.id); }
    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
    }
}
