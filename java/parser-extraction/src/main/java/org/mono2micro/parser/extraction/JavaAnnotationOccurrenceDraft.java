package org.mono2micro.parser.extraction;

import java.util.List;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.source.SourceSpan;

/** Resolved annotation application whose target is represented by the Java extension. */
public record JavaAnnotationOccurrenceDraft(
        long token, long targetSemanticsToken, String targetKind, String annotationType,
        ResolutionResult<SymbolReference> typeResolution, SourceSpan span,
        List<AnnotationValueDraft> memberValues) {
    public JavaAnnotationOccurrenceDraft { memberValues = List.copyOf(memberValues); }
}
