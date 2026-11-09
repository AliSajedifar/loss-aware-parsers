package org.mono2micro.parser.representation;

import java.util.List;
import org.mono2micro.parser.contract.resolution.SymbolReference;

public record NestedAnnotationValue(String kind, SymbolReference annotationType,
                                    List<AnnotationValueRecord> memberValues)
        implements AnnotationNormalizedValue {
    public NestedAnnotationValue(SymbolReference annotationType, List<AnnotationValueRecord> memberValues) {
        this("NESTED_ANNOTATION", annotationType, memberValues);
    }
    public NestedAnnotationValue {
        if (!"NESTED_ANNOTATION".equals(kind) || annotationType == null)
            throw new IllegalArgumentException("Invalid nested annotation value");
        memberValues = AnnotationMemberOrder.canonical(memberValues, "NestedAnnotationValue");
    }
}
