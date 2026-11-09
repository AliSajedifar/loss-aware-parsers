package org.mono2micro.parser.representation;

import java.util.List;
import org.mono2micro.parser.source.SourceSpan;

public record CommentFactRecord(String id, String semanticKey, String fileId, SourceSpan span,
                                String exactSourceSlice, String rawText, String commentKind,
                                String containmentOwnerId, String docTargetId,
                                List<String> adjacencyTargetIds, String associationStatus,
                                List<String> requirementRefs) implements Comparable<CommentFactRecord> {
    public CommentFactRecord {
        requireText(id, "id"); requireText(semanticKey, "semanticKey"); requireText(fileId, "fileId");
        requireText(exactSourceSlice, "exactSourceSlice"); requireText(rawText, "rawText");
        requireText(commentKind, "commentKind"); requireText(associationStatus, "associationStatus");
        if (span == null) throw new IllegalArgumentException("span is required");
        adjacencyTargetIds = adjacencyTargetIds.stream().distinct().sorted().toList();
        requirementRefs = requirementRefs.stream().distinct().sorted().toList();
    }
    @Override public int compareTo(CommentFactRecord other) { return id.compareTo(other.id); }
    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
    }
}
