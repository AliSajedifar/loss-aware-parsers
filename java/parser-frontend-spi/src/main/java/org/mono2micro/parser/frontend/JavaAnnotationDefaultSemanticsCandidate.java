package org.mono2micro.parser.frontend;

import org.mono2micro.parser.source.SourceSpan;

/** Source-declared default value on one annotation-type member. */
public record JavaAnnotationDefaultSemanticsCandidate(
        long declarationSemanticsToken, String memberName, SourceSpan memberNameSpan,
        SourceSpan valueSpan, SourceSpan declarationSpan, AnnotationValueCandidate value) {
    public JavaAnnotationDefaultSemanticsCandidate {
        if (declarationSemanticsToken < 0 || memberName == null || memberName.isBlank()
                || memberNameSpan == null || valueSpan == null || declarationSpan == null || value == null)
            throw new IllegalArgumentException("Invalid Java annotation default candidate");
        if (!"DEFAULT".equals(value.origin()))
            throw new IllegalArgumentException("Annotation default candidate requires DEFAULT origin");
    }
}
