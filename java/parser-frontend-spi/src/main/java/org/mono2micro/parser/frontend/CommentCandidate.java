package org.mono2micro.parser.frontend;

import java.util.List;
import org.mono2micro.parser.source.SourceSpan;

public record CommentCandidate(long token, SourceSpan span, String commentKind,
                               Long containmentOwnerToken, Long docTargetToken,
                               List<Long> adjacencyTargetTokens, String associationStatus) {
    public CommentCandidate {
        if (token < 0 || span == null || commentKind == null || commentKind.isBlank()
                || associationStatus == null || associationStatus.isBlank())
            throw new IllegalArgumentException("Invalid comment candidate");
        adjacencyTargetTokens = List.copyOf(adjacencyTargetTokens);
    }
}
