package org.mono2micro.parser.frontend;

import java.util.List;
import java.util.Set;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.source.SourceSpan;

/** Annotation occurrence whose legal target is represented by the Java extension. */
public record JavaAnnotationSemanticsCandidate(
        long token, long targetSemanticsToken, String targetKind, String annotationType,
        ResolutionResult<SymbolReference> typeResolution, SourceSpan span,
        List<AnnotationValueCandidate> memberValues) {
    private static final Set<String> TARGETS = Set.of("PARAMETER", "LOCAL", "PACKAGE", "TYPE_USE",
            "RECORD_COMPONENT");

    public JavaAnnotationSemanticsCandidate(
            long token, long targetSemanticsToken, String targetKind, String annotationType,
            ResolutionResult<SymbolReference> typeResolution, SourceSpan span) {
        this(token, targetSemanticsToken, targetKind, annotationType, typeResolution, span, List.of());
    }

    public JavaAnnotationSemanticsCandidate {
        if (token < 0 || targetSemanticsToken < 0 || !TARGETS.contains(targetKind)
                || annotationType == null || annotationType.isBlank() || typeResolution == null || span == null)
            throw new IllegalArgumentException("Invalid Java extension annotation candidate");
        memberValues = List.copyOf(memberValues);
    }
}
