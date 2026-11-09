package org.mono2micro.parser.representation;

import java.util.List;
import org.mono2micro.parser.source.SourceSpan;

public record ExecutableRecord(String entityId, String ownerTypeId, String executableKind,
                               String declarationSignature, String syntacticSignature,
                               List<String> sourceParameterTypes, int typeParameterCount, boolean varargs,
                               String origin, boolean implicit, SourceSpan declarationSpan,
                               SourceSpan bodySpan, String exactSourceSlice, List<String> requirementRefs)
        implements Comparable<ExecutableRecord> {
    public ExecutableRecord {
        requireText(entityId, "entityId"); requireText(ownerTypeId, "ownerTypeId");
        requireText(executableKind, "executableKind"); requireText(declarationSignature, "declarationSignature");
        requireText(syntacticSignature, "syntacticSignature"); requireText(origin, "origin");
        sourceParameterTypes = List.copyOf(sourceParameterTypes);
        requirementRefs = requirementRefs.stream().distinct().sorted().toList();
        if (typeParameterCount < 0) throw new IllegalArgumentException("typeParameterCount must be non-negative");
        if (!implicit && declarationSpan == null) throw new IllegalArgumentException("Explicit executable requires a declaration span");
        if (implicit && declarationSpan != null) throw new IllegalArgumentException("Implicit executable cannot claim a declaration span");
        if ((declarationSpan == null) != (exactSourceSlice == null))
            throw new IllegalArgumentException("Executable slice and declaration span must be present together");
    }
    @Override public int compareTo(ExecutableRecord other) { return entityId.compareTo(other.entityId); }
    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
    }
}
