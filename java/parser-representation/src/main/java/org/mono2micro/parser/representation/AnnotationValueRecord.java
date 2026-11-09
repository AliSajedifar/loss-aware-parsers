package org.mono2micro.parser.representation;

import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.SymbolReference;

public record AnnotationValueRecord(String memberName, String valueKind, String rawExpression,
                                    AnnotationNormalizedValue normalizedValue, String origin,
                                    ResolutionResult<SymbolReference> resolution) {
    public AnnotationValueRecord {
        requireText(memberName, "memberName"); requireText(valueKind, "valueKind");
        if (rawExpression != null && rawExpression.isBlank())
            throw new IllegalArgumentException("rawExpression must be absent or non-blank");
        if (normalizedValue == null) throw new IllegalArgumentException("normalizedValue is required");
        requireText(origin, "origin");
        if ("DEFAULT".equals(origin) && rawExpression != null)
            throw new IllegalArgumentException("Default-origin value cannot claim a use-site raw expression");
        if (resolution == null) throw new IllegalArgumentException("resolution is required");
    }
    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
    }
}
