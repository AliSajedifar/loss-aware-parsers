package org.mono2micro.parser.representation;

import java.util.List;

public record JavaTypeRecord(String entityId, String declarationKind, String nestingKind,
                             String enclosingTypeId, String enclosingExecutableId,
                             List<String> modifiers, List<String> requirementRefs)
        implements Comparable<JavaTypeRecord> {
    public JavaTypeRecord {
        requireText(entityId, "entityId"); requireText(declarationKind, "declarationKind");
        requireText(nestingKind, "nestingKind");
        modifiers = modifiers.stream().distinct().toList();
        requirementRefs = requirementRefs.stream().distinct().sorted().toList();
    }
    @Override public int compareTo(JavaTypeRecord other) { return entityId.compareTo(other.entityId); }
    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
    }
}
