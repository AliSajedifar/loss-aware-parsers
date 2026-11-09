package org.mono2micro.parser.representation;

import java.util.List;
import org.mono2micro.parser.source.SourceSpan;

public record EntityRecord(String id, String semanticKey, String kind, String name,
                           String qualifiedName, String signature, String ownerId, String fileId,
                           SourceSpan span, String exactSourceSlice, String origin,
                           String inclusionState, List<String> requirementRefs,
                           List<String> extensionRefs) implements Comparable<EntityRecord> {
    public EntityRecord {
        requireText(id, "id"); requireText(semanticKey, "semanticKey"); requireText(name, "name");
        requireText(fileId, "fileId"); requireText(origin, "origin"); requireText(kind, "kind");
        requireText(inclusionState, "inclusionState");
        requirementRefs = requirementRefs.stream().distinct().sorted().toList();
        extensionRefs = extensionRefs.stream().distinct().sorted().toList();
        if ((span == null) != (exactSourceSlice == null))
            throw new IllegalArgumentException("Entity slice and span must be present together");
    }
    @Override public int compareTo(EntityRecord other) { return id.compareTo(other.id); }
    private static void requireText(String v, String n) { if (v == null || v.isBlank()) throw new IllegalArgumentException(n + " is required"); }
}
