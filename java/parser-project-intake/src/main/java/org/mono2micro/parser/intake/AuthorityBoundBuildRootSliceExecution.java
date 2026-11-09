package org.mono2micro.parser.intake;

import java.util.Map;

/** Result of one real, independently admitted Maven or Gradle root intake. */
public record AuthorityBoundBuildRootSliceExecution(
        SemanticProjectIntake intake,
        Map<String, String> authorityToCanonicalModuleIds,
        String buildRoot,
        String semanticKey) {
    public AuthorityBoundBuildRootSliceExecution {
        if (intake == null || authorityToCanonicalModuleIds == null
                || authorityToCanonicalModuleIds.isEmpty() || buildRoot == null
                || buildRoot.isBlank() || semanticKey == null || semanticKey.isBlank()) {
            throw new IllegalArgumentException("Build-root slice execution is incomplete");
        }
        authorityToCanonicalModuleIds = Map.copyOf(authorityToCanonicalModuleIds);
    }
}
