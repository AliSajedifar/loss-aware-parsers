package org.mono2micro.parser.frontend;

import java.util.List;
import org.mono2micro.parser.source.SourceSpan;

public record AnnotationCandidate(long token, long targetToken, SourceSpan span,
                                  List<AnnotationValueCandidate> memberValues) {
    public AnnotationCandidate {
        if (token < 0 || targetToken < 0 || span == null) throw new IllegalArgumentException("Invalid annotation candidate");
        memberValues = List.copyOf(memberValues);
    }
}
