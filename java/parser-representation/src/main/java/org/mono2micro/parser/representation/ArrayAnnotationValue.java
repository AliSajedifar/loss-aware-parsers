package org.mono2micro.parser.representation;

import java.util.List;

public record ArrayAnnotationValue(String kind, List<AnnotationNormalizedValue> elements)
        implements AnnotationNormalizedValue {
    public ArrayAnnotationValue(List<AnnotationNormalizedValue> elements) { this("ARRAY", elements); }
    public ArrayAnnotationValue {
        if (!"ARRAY".equals(kind)) throw new IllegalArgumentException("Invalid array annotation value kind");
        elements = List.copyOf(elements);
    }
}
