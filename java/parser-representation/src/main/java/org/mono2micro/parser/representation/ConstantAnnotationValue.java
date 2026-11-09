package org.mono2micro.parser.representation;

import org.mono2micro.parser.contract.resolution.SymbolReference;

public record ConstantAnnotationValue(String kind, SymbolReference constantReference,
                                      AnnotationNormalizedValue value)
        implements AnnotationNormalizedValue {
    public ConstantAnnotationValue(SymbolReference constantReference, AnnotationNormalizedValue value) {
        this("CONSTANT", constantReference, value);
    }
    public ConstantAnnotationValue {
        if (!"CONSTANT".equals(kind) || constantReference == null || value == null)
            throw new IllegalArgumentException("Invalid constant-derived annotation value");
    }
}
