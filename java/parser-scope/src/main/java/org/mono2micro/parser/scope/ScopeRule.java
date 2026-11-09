package org.mono2micro.parser.scope;

import java.util.Objects;

public record ScopeRule(String pathPrefix, ScopeInclusion inclusion, SourceRole role, String reason) {
    public ScopeRule {
        pathPrefix = normalize(pathPrefix);
        Objects.requireNonNull(inclusion, "inclusion");
        Objects.requireNonNull(role, "role");
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("reason is required");
    }

    static String normalize(String value) {
        Objects.requireNonNull(value, "path");
        String normalized = value.replace('\\', '/').replaceAll("^\\./", "").replaceAll("/+$", "");
        if (normalized.isBlank() || normalized.equals("..") || normalized.startsWith("../") || normalized.contains("/../")) {
            throw new IllegalArgumentException("Repository-relative path is required: " + value);
        }
        return normalized;
    }
}
