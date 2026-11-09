package org.mono2micro.parser.frontend;

import java.util.Set;
import org.mono2micro.parser.source.SourceSpan;

/** Tool-neutral identifier-token observation. */
public record LexicalCandidate(long targetToken, String role, SourceSpan span) {
    private static final Set<String> ROLES = Set.of("TYPE", "METHOD", "FIELD", "PARAMETER", "LOCAL");

    public LexicalCandidate {
        if (targetToken < 0) throw new IllegalArgumentException("targetToken must be non-negative");
        if (!ROLES.contains(role)) throw new IllegalArgumentException("Unsupported lexical role: " + role);
        if (span == null) throw new IllegalArgumentException("Lexical candidate requires a span");
    }
}
