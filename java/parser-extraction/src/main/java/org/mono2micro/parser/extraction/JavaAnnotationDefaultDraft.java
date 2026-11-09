package org.mono2micro.parser.extraction;

import org.mono2micro.parser.source.SourceSpan;

/** Resolved source-declared annotation member default. */
public record JavaAnnotationDefaultDraft(
        long declarationSemanticsToken, String memberName, SourceSpan memberNameSpan,
        SourceSpan valueSpan, SourceSpan declarationSpan, AnnotationValueDraft value) { }
