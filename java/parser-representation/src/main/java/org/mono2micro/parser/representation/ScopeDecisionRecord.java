package org.mono2micro.parser.representation;

import java.util.List;

public record ScopeDecisionRecord(String id, String semanticKey, String subjectId, String subjectKind,
                                  String path, String inclusionState, String sourceSetRole, String origin,
                                  String componentRole, String reason, List<String> evidenceRefs,
                                  List<String> requirementRefs) implements Comparable<ScopeDecisionRecord> {
    public ScopeDecisionRecord {
        requireText(id, "id"); requireText(semanticKey, "semanticKey"); requireText(subjectId, "subjectId");
        requireText(subjectKind, "subjectKind"); requireText(path, "path"); requireText(inclusionState, "inclusionState");
        requireText(sourceSetRole, "sourceSetRole"); requireText(origin, "origin"); requireText(componentRole, "componentRole");
        requireText(reason, "reason");
        evidenceRefs = evidenceRefs.stream().distinct().sorted().toList();
        requirementRefs = requirementRefs.stream().distinct().sorted().toList();
    }
    @Override public int compareTo(ScopeDecisionRecord other) { return id.compareTo(other.id); }
    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
    }
}
