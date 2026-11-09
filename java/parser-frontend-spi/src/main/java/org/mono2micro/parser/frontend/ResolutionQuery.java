package org.mono2micro.parser.frontend;

import java.util.Objects;

public record ResolutionQuery(long candidateToken, String semanticOperation) {
    public ResolutionQuery {
        if (candidateToken < 0) throw new IllegalArgumentException("candidateToken must be non-negative");
        Objects.requireNonNull(semanticOperation, "semanticOperation");
    }
}
