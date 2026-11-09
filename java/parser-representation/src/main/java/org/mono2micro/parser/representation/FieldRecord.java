package org.mono2micro.parser.representation;

import java.util.List;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.source.SourceSpan;

/** B01-active source field contract; it deliberately excludes broader P1 field analysis. */
public record FieldRecord(String entityId, String ownerTypeId, int sourceOrderOrdinal,
                          String declaredTypeSyntax,
                          ResolutionResult<SymbolReference> declaredType,
                          SourceSpan declarationSpan, String exactSourceSlice, String origin,
                          List<String> requirementRefs) implements Comparable<FieldRecord> {
    public FieldRecord {
        requireText(entityId, "entityId"); requireText(ownerTypeId, "ownerTypeId");
        requireText(declaredTypeSyntax, "declaredTypeSyntax"); requireText(exactSourceSlice, "exactSourceSlice");
        requireText(origin, "origin");
        if (sourceOrderOrdinal < 0 || declaredType == null || declarationSpan == null)
            throw new IllegalArgumentException("Field ordinal, type resolution, and span are required");
        requirementRefs = requirementRefs.stream().distinct().sorted().toList();
    }
    @Override public int compareTo(FieldRecord other) { return entityId.compareTo(other.entityId); }
    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
    }
}
