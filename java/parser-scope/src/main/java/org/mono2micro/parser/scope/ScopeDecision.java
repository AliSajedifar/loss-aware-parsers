package org.mono2micro.parser.scope;

import java.util.Objects;

public record ScopeDecision(String path, ScopeInclusion inclusion, SourceRole role,
                            SourceOrigin origin, String reason, String manifestChecksum) {
    public ScopeDecision {
        path = ScopeRule.normalize(path);
        Objects.requireNonNull(inclusion, "inclusion");
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(origin, "origin");
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("reason is required");
        if (manifestChecksum == null || manifestChecksum.isBlank()) throw new IllegalArgumentException("manifestChecksum is required");
    }
}
