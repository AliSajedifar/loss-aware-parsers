package org.mono2micro.parser.representation;

/** Closed typed annotation-value union. Raw source expressions remain on AnnotationValueRecord. */
public sealed interface AnnotationNormalizedValue permits LiteralAnnotationValue, EnumAnnotationValue,
        ClassLiteralAnnotationValue, ArrayAnnotationValue, NestedAnnotationValue, ConstantAnnotationValue {
    String kind();
}
