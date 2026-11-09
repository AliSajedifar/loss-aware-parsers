package org.mono2micro.parser.scope;

import java.util.Objects;

public final class ScopeResolver {
    public ScopeDecision resolve(String path, ScopeManifest manifest, SourceOrigin origin) {
        Objects.requireNonNull(manifest, "manifest");
        String normalized = ScopeRule.normalize(path);
        return manifest.rules().stream()
                .filter(rule -> normalized.equals(rule.pathPrefix()) || normalized.startsWith(rule.pathPrefix() + "/"))
                .findFirst()
                .map(rule -> new ScopeDecision(normalized, rule.inclusion(), rule.role(), origin,
                        rule.reason(), manifest.checksum()))
                .orElseGet(() -> new ScopeDecision(normalized, ScopeInclusion.UNRESOLVED, SourceRole.UNKNOWN,
                        origin, "NO_MATCHING_SCOPE_RULE", manifest.checksum()));
    }
}
