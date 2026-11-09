package org.mono2micro.parser.representation;

import java.util.List;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.source.SourceSpan;

public record AnnotationFactRecord(String id, String semanticKey, String targetId, String fileId,
                                   SourceSpan span, String exactSourceSlice,
                                   ResolutionResult<SymbolReference> annotationType,
                                   List<AnnotationValueRecord> memberValues,
                                   List<String> requirementRefs) implements Comparable<AnnotationFactRecord> {
    public AnnotationFactRecord {
        requireText(id, "id"); requireText(semanticKey, "semanticKey"); requireText(targetId, "targetId");
        requireText(fileId, "fileId"); requireText(exactSourceSlice, "exactSourceSlice");
        if (span == null || annotationType == null) throw new IllegalArgumentException("span and annotationType are required");
        memberValues = AnnotationMemberOrder.canonical(memberValues, "AnnotationFactRecord");
        requirementRefs = requirementRefs.stream().distinct().sorted().toList();
    }
    @Override public int compareTo(AnnotationFactRecord other) { return id.compareTo(other.id); }
    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
    }
}
