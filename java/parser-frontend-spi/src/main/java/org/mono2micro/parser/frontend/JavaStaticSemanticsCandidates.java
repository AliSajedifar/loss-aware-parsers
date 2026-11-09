package org.mono2micro.parser.frontend;

import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.mono2micro.parser.contract.Hashing;

/** Complete per-compilation-unit candidate input for java-static-semantics-extension-v1. */
public record JavaStaticSemanticsCandidates(
        List<JavaDeclarationSemanticsCandidate> declarations,
        List<JavaStructuralRelationCandidate> structuralRelations,
        List<JavaAnnotationSemanticsCandidate> annotations,
        List<JavaInvocationSemanticsCandidate> invocations,
        List<JavaAnnotationDefaultSemanticsCandidate> annotationDefaults,
        List<JavaAnnotationOccurrenceCandidate> annotationOccurrences,
        List<JavaNativeCandidate> nativeCandidateUniverse) {
    public static final JavaStaticSemanticsCandidates EMPTY = new JavaStaticSemanticsCandidates(
            List.of(), List.of(), List.of(), List.of(), List.of(), List.of());

    public JavaStaticSemanticsCandidates(
            List<JavaDeclarationSemanticsCandidate> declarations,
            List<JavaStructuralRelationCandidate> structuralRelations,
            List<JavaAnnotationSemanticsCandidate> annotations,
            List<JavaInvocationSemanticsCandidate> invocations) {
        this(declarations, structuralRelations, annotations, invocations,
                List.of(), List.of(), nativeCandidates(declarations, structuralRelations, annotations,
                        invocations, List.of(), List.of()));
    }

    public JavaStaticSemanticsCandidates(
            List<JavaDeclarationSemanticsCandidate> declarations,
            List<JavaStructuralRelationCandidate> structuralRelations,
            List<JavaAnnotationSemanticsCandidate> annotations,
            List<JavaInvocationSemanticsCandidate> invocations,
            List<JavaAnnotationDefaultSemanticsCandidate> annotationDefaults) {
        this(declarations, structuralRelations, annotations, invocations, annotationDefaults,
                List.of(), nativeCandidates(declarations, structuralRelations, annotations, invocations,
                        annotationDefaults, List.of()));
    }

    public JavaStaticSemanticsCandidates(
            List<JavaDeclarationSemanticsCandidate> declarations,
            List<JavaStructuralRelationCandidate> structuralRelations,
            List<JavaAnnotationSemanticsCandidate> annotations,
            List<JavaInvocationSemanticsCandidate> invocations,
            List<JavaAnnotationDefaultSemanticsCandidate> annotationDefaults,
            List<JavaAnnotationOccurrenceCandidate> annotationOccurrences) {
        this(declarations, structuralRelations, annotations, invocations, annotationDefaults,
                annotationOccurrences, nativeCandidates(declarations, structuralRelations, annotations,
                        invocations, annotationDefaults, annotationOccurrences));
    }

    public JavaStaticSemanticsCandidates {
        declarations = declarations.stream().sorted(Comparator.comparingLong(
                JavaDeclarationSemanticsCandidate::token)).toList();
        structuralRelations = structuralRelations.stream().sorted(Comparator.comparingLong(
                JavaStructuralRelationCandidate::token)).toList();
        annotations = annotations.stream().sorted(Comparator.comparingLong(
                JavaAnnotationSemanticsCandidate::token)).toList();
        invocations = invocations.stream().sorted(Comparator.comparingLong(
                JavaInvocationSemanticsCandidate::invocationToken)).toList();
        annotationDefaults = annotationDefaults.stream().sorted(Comparator.comparingLong(
                JavaAnnotationDefaultSemanticsCandidate::declarationSemanticsToken)).toList();
        annotationOccurrences = annotationOccurrences.stream().sorted(Comparator
                .comparing(JavaAnnotationOccurrenceCandidate::family)
                .thenComparingLong(JavaAnnotationOccurrenceCandidate::targetSemanticsToken)
                .thenComparing(value -> value.span() == null ? Long.MAX_VALUE
                        : value.span().startUtf8Byte())
                .thenComparing(JavaAnnotationOccurrenceCandidate::ownerSuffix)).toList();
        nativeCandidateUniverse = nativeCandidateUniverse.stream().sorted().toList();
        List<JavaNativeCandidate> expected = nativeCandidates(
                declarations, structuralRelations, annotations, invocations, annotationDefaults,
                annotationOccurrences);
        if (!nativeCandidateUniverse.equals(expected))
            throw new IllegalArgumentException(
                    "Native candidate universe differs from pre-mapping Java candidates");
    }

    private static List<JavaNativeCandidate> nativeCandidates(
            List<JavaDeclarationSemanticsCandidate> declarations,
            List<JavaStructuralRelationCandidate> relations,
            List<JavaAnnotationSemanticsCandidate> annotations,
            List<JavaInvocationSemanticsCandidate> invocations,
            List<JavaAnnotationDefaultSemanticsCandidate> annotationDefaults,
            List<JavaAnnotationOccurrenceCandidate> annotationOccurrences) {
        return Stream.of(
                declarations.stream().map(value -> nativeCandidate("declaration." + value.kind(),
                        value.token() + "|" + value.kind() + "|" + value.name() + "|"
                                + span(value.declarationSpan()))),
                relations.stream().map(value -> nativeCandidate("relation." + value.kind(),
                        value.token() + "|" + value.sourceDeclarationToken() + "|"
                                + value.requestedTarget() + "|" + span(value.span()))),
                annotations.stream().map(value -> nativeCandidate("annotation.target",
                        value.token() + "|" + value.targetSemanticsToken() + "|"
                                + value.targetKind() + "|" + value.annotationType() + "|"
                                + span(value.span()))),
                invocations.stream().map(value -> nativeCandidate("invocation.detail",
                        value.invocationToken() + "|" + value.exactKind() + "|"
                                + String.valueOf(value.constructedTypeSyntax()) + "|"
                                + span(value.typeSpan()))))
                .flatMap(value -> value).sorted().toList();
    }

    private static JavaNativeCandidate nativeCandidate(String family, String ingredients) {
        return new JavaNativeCandidate(family,
                Hashing.sha256Hex("java-native-candidate-v1\n" + family + "\n" + ingredients));
    }

    private static String span(org.mono2micro.parser.source.SourceSpan value) {
        return value == null ? "<implicit>" : value.fileId() + ':' + value.startUtf8Byte()
                + ':' + value.endUtf8Byte();
    }
}
