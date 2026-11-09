package org.mono2micro.parser.frontend;

import java.util.Set;
import org.mono2micro.parser.source.SourceSpan;

/** Exact source/synthetic member or value occurrence retained for independent assurance. */
public record JavaAnnotationOccurrenceCandidate(
        String family, String exactKind, long targetSemanticsToken, String ownerSuffix,
        SourceSpan span, String syntheticKind, String syntheticAnchor) {
    private static final Set<String> FAMILIES = Set.of("annotation.member", "annotation.value");

    public JavaAnnotationOccurrenceCandidate {
        if (!FAMILIES.contains(family) || exactKind == null || exactKind.isBlank()
                || targetSemanticsToken < 0 || ownerSuffix == null
                || ((span == null) == (syntheticKind == null)))
            throw new IllegalArgumentException("Invalid Java annotation occurrence candidate");
        if (span == null && (syntheticKind.isBlank() || syntheticAnchor == null
                || syntheticAnchor.isBlank()))
            throw new IllegalArgumentException("Synthetic annotation occurrence requires an anchor");
        if (span != null && (syntheticAnchor != null || syntheticKind != null))
            throw new IllegalArgumentException("Source annotation occurrence cannot be synthetic");
    }
}
