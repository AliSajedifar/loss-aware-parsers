package org.mono2micro.parser.extraction;

import java.util.List;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.source.SourceSpan;

public record AnnotationDraft(long token, long targetToken, SourceSpan span,
                              ResolutionResult<SymbolReference> annotationType,
                              List<AnnotationValueDraft> memberValues) {
    public AnnotationDraft { memberValues = List.copyOf(memberValues); }
}
