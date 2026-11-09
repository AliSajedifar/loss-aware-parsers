package org.mono2micro.parser.representation;

import java.util.List;
import org.mono2micro.parser.source.SourceSpan;
import java.util.Set;

public record LexicalFactRecord(String id, String semanticKey, String targetId, String fileId,
                                SourceSpan span, String exactSourceSlice, String identifierRole,
                                String rawText, List<String> requirementRefs)
        implements Comparable<LexicalFactRecord> {
    private static final Set<String> ROLES = Set.of("TYPE", "METHOD", "FIELD", "PARAMETER", "LOCAL");
    public LexicalFactRecord {
        requireText(id, "id"); requireText(semanticKey, "semanticKey"); requireText(targetId, "targetId");
        requireText(fileId, "fileId"); requireText(exactSourceSlice, "exactSourceSlice");
        requireText(identifierRole, "identifierRole"); requireText(rawText, "rawText");
        if (!ROLES.contains(identifierRole)) throw new IllegalArgumentException("Unsupported identifierRole");
        if (span == null) throw new IllegalArgumentException("span is required");
        requirementRefs = requirementRefs.stream().distinct().sorted().toList();
    }
    @Override public int compareTo(LexicalFactRecord other) { return id.compareTo(other.id); }
    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
    }
}
