package org.mono2micro.parser.representation;

import org.mono2micro.parser.contract.resolution.SymbolReference;

public record ClassLiteralAnnotationValue(String kind, SymbolReference typeReference)
        implements AnnotationNormalizedValue {
    public ClassLiteralAnnotationValue(SymbolReference typeReference) { this("CLASS_LITERAL", typeReference); }
    public ClassLiteralAnnotationValue {
        if (!"CLASS_LITERAL".equals(kind) || typeReference == null)
            throw new IllegalArgumentException("Invalid class-literal annotation value");
    }
}
