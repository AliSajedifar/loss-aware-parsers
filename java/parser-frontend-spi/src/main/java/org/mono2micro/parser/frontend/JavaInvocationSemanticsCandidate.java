package org.mono2micro.parser.frontend;

import java.util.Set;
import org.mono2micro.parser.source.SourceSpan;

/** Exact invocation/reference classification linked to the Schema 2.1 InvocationSite. */
public record JavaInvocationSemanticsCandidate(
        long invocationToken, String exactKind, String constructedTypeSyntax, SourceSpan typeSpan) {
    private static final Set<String> KINDS = Set.of("METHOD_INVOCATION", "CONSTRUCTOR_INVOCATION",
            "EXPLICIT_CONSTRUCTOR_INVOCATION", "METHOD_REFERENCE", "CONSTRUCTOR_REFERENCE",
            "ENUM_CONSTANT_CONSTRUCTION");

    public JavaInvocationSemanticsCandidate {
        if (invocationToken < 0 || !KINDS.contains(exactKind))
            throw new IllegalArgumentException("Invalid exact invocation kind");
        if ((constructedTypeSyntax == null) != (typeSpan == null))
            throw new IllegalArgumentException("Constructed type syntax and span must be present together");
    }
}
