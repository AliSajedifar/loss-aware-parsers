package org.mono2micro.parser.frontend;

import org.mono2micro.parser.source.SourceSpan;

public record AnnotationValueCandidate(String memberName, String valueKind, String rawExpression,
                                       NormalizedAnnotationValueCandidate normalizedValue, String origin,
                                       long resolutionToken, String sourceKind,
                                       SourceSpan memberSpan, SourceSpan valueSpan,
                                       String syntheticMemberAnchor) {
    public AnnotationValueCandidate(String memberName, String valueKind, String rawExpression,
                                    NormalizedAnnotationValueCandidate normalizedValue, String origin,
                                    long resolutionToken) {
        this(memberName, valueKind, rawExpression, normalizedValue, origin, resolutionToken,
                valueKind, null, null, null);
    }

    public AnnotationValueCandidate {
        if (memberName == null || memberName.isBlank() || valueKind == null || valueKind.isBlank()
                || origin == null || origin.isBlank() || normalizedValue == null || resolutionToken < 0
                || sourceKind == null || sourceKind.isBlank())
            throw new IllegalArgumentException("Annotation value candidate fields are required");
        if ("DEFAULT".equals(origin) && rawExpression != null)
            throw new IllegalArgumentException("Default annotation value cannot claim a use-site expression");
        if ((memberSpan != null ? 1 : 0) + (syntheticMemberAnchor != null ? 1 : 0) > 1)
            throw new IllegalArgumentException("Annotation member occurrence cannot be both source and synthetic");
        if (valueSpan != null && rawExpression != null && !valueSpan.fileId().equals(memberSpan == null
                ? valueSpan.fileId() : memberSpan.fileId()))
            throw new IllegalArgumentException("Annotation member/value spans must share one file");
    }
}
