package org.mono2micro.parser.representation;

public record LiteralAnnotationValue(String kind, String literalKind, String canonicalValue)
        implements AnnotationNormalizedValue {
    public LiteralAnnotationValue(String literalKind, String canonicalValue) {
        this("LITERAL", literalKind, canonicalValue);
    }
    public LiteralAnnotationValue {
        if (!"LITERAL".equals(kind) || literalKind == null || literalKind.isBlank()
                || canonicalValue == null) throw new IllegalArgumentException("Invalid literal annotation value");
    }
}
