package org.mono2micro.parser.extraction;

import java.util.List;
import org.mono2micro.parser.source.SourceSpan;

public record CommentDraft(long token, SourceSpan span, String commentKind,
                           Long containmentOwnerToken, Long docTargetToken,
                           List<Long> adjacencyTargetTokens, String associationStatus) {
    public CommentDraft { adjacencyTargetTokens = List.copyOf(adjacencyTargetTokens); }
}
