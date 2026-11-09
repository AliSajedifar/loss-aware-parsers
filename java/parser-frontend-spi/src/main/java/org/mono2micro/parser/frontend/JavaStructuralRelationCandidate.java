package org.mono2micro.parser.frontend;

import java.util.Set;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.source.SourceSpan;

/** One JPR-REL-004 source occurrence, established before canonical mapping. */
public record JavaStructuralRelationCandidate(
        long token, String kind, long sourceDeclarationToken, String requestedTarget,
        ResolutionResult<SymbolReference> targetResolution, SourceSpan span) {
    public static final Set<String> ACTIVE_KINDS = Set.of("EXTENDS", "IMPLEMENTS", "FIELD_TYPE",
            "PARAMETER_TYPE", "RETURN_TYPE", "GENERAL_TYPE_REFERENCE", "CONSTRUCTS_TYPE",
            "REFERENCES_EXECUTABLE", "NESTED_TYPE");

    public JavaStructuralRelationCandidate {
        if (token < 0 || sourceDeclarationToken < 0 || !ACTIVE_KINDS.contains(kind)
                || requestedTarget == null || requestedTarget.isBlank() || targetResolution == null || span == null)
            throw new IllegalArgumentException("Invalid Java structural relation candidate");
    }
}
