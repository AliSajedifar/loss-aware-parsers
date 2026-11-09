package org.mono2micro.parser.frontend;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.mono2micro.parser.diagnostics.DiagnosticRecord;

public record ParsedUnit(String sourceId, String packageName, ParseStatus status, List<DeclarationCandidate> declarations,
                         List<InvocationCandidate> invocations, List<AnnotationCandidate> annotations,
                         List<CommentCandidate> comments, List<DiagnosticRecord> diagnostics,
                         Map<String, Long> nativeCandidateCounts, List<NormalizationDrop> normalizationDrops,
                         List<LexicalCandidate> lexicalFacts,
                         JavaStaticSemanticsCandidates javaStaticSemantics,
                         IndependentJavaOccurrenceCensus independentOccurrenceCensus,
                         Map<String, Long> localReferenceDeclarationTokens) {
    public ParsedUnit(String sourceId, String packageName, ParseStatus status,
                      List<DeclarationCandidate> declarations, List<InvocationCandidate> invocations,
                      List<AnnotationCandidate> annotations, List<CommentCandidate> comments,
                      List<DiagnosticRecord> diagnostics, Map<String, Long> nativeCandidateCounts,
                      List<NormalizationDrop> normalizationDrops, List<LexicalCandidate> lexicalFacts,
                      JavaStaticSemanticsCandidates javaStaticSemantics,
                      IndependentJavaOccurrenceCensus independentOccurrenceCensus) {
        this(sourceId, packageName, status, declarations, invocations, annotations, comments, diagnostics,
                nativeCandidateCounts, normalizationDrops, lexicalFacts, javaStaticSemantics,
                independentOccurrenceCensus, Map.of());
    }
    public ParsedUnit(String sourceId, String packageName, ParseStatus status,
                      List<DeclarationCandidate> declarations, List<InvocationCandidate> invocations,
                      List<AnnotationCandidate> annotations, List<CommentCandidate> comments,
                      List<DiagnosticRecord> diagnostics, Map<String, Long> nativeCandidateCounts,
                      List<NormalizationDrop> normalizationDrops, List<LexicalCandidate> lexicalFacts,
                      JavaStaticSemanticsCandidates javaStaticSemantics) {
        this(sourceId, packageName, status, declarations, invocations, annotations, comments, diagnostics,
                nativeCandidateCounts, normalizationDrops, lexicalFacts, javaStaticSemantics, null);
    }
    public ParsedUnit(String sourceId, String packageName, ParseStatus status,
                      List<DeclarationCandidate> declarations, List<InvocationCandidate> invocations,
                      List<AnnotationCandidate> annotations, List<CommentCandidate> comments,
                      List<DiagnosticRecord> diagnostics, Map<String, Long> nativeCandidateCounts,
                      List<NormalizationDrop> normalizationDrops, List<LexicalCandidate> lexicalFacts) {
        this(sourceId, packageName, status, declarations, invocations, annotations, comments, diagnostics,
                nativeCandidateCounts, normalizationDrops, lexicalFacts, JavaStaticSemanticsCandidates.EMPTY);
    }
    public ParsedUnit(String sourceId, String packageName, ParseStatus status,
                      List<DeclarationCandidate> declarations, List<InvocationCandidate> invocations,
                      List<AnnotationCandidate> annotations, List<CommentCandidate> comments,
                      List<DiagnosticRecord> diagnostics, Map<String, Long> nativeCandidateCounts,
                      List<NormalizationDrop> normalizationDrops) {
        this(sourceId, packageName, status, declarations, invocations, annotations, comments, diagnostics,
                nativeCandidateCounts, normalizationDrops, List.of());
    }
    public ParsedUnit(String sourceId, ParseStatus status, List<DeclarationCandidate> declarations,
                      List<InvocationCandidate> invocations, List<DiagnosticRecord> diagnostics,
                      Map<String, Long> nativeCandidateCounts) {
        this(sourceId, "", status, declarations, invocations, List.of(), List.of(), diagnostics,
                nativeCandidateCounts, List.of(), List.of());
    }

    public ParsedUnit(String sourceId, String packageName, ParseStatus status,
                      List<DeclarationCandidate> declarations, List<InvocationCandidate> invocations,
                      List<DiagnosticRecord> diagnostics, Map<String, Long> nativeCandidateCounts) {
        this(sourceId, packageName, status, declarations, invocations, List.of(), List.of(), diagnostics,
                nativeCandidateCounts, List.of(), List.of());
    }

    public ParsedUnit(String sourceId, ParseStatus status, List<DeclarationCandidate> declarations,
                      List<InvocationCandidate> invocations, List<DiagnosticRecord> diagnostics,
                      Map<String, Long> nativeCandidateCounts, List<NormalizationDrop> normalizationDrops) {
        this(sourceId, "", status, declarations, invocations, List.of(), List.of(), diagnostics,
                nativeCandidateCounts, normalizationDrops, List.of());
    }

    public ParsedUnit {
        if (sourceId == null || sourceId.isBlank()) throw new IllegalArgumentException("sourceId is required");
        packageName = Objects.requireNonNull(packageName, "packageName");
        if (!packageName.equals(packageName.trim()))
            throw new IllegalArgumentException("packageName must not contain surrounding whitespace");
        Objects.requireNonNull(status, "status");
        declarations = declarations.stream().sorted(Comparator.comparingLong(DeclarationCandidate::token)).toList();
        invocations = invocations.stream().sorted(Comparator.comparingLong(InvocationCandidate::token)).toList();
        annotations = annotations.stream().sorted(Comparator.comparingLong(AnnotationCandidate::token)).toList();
        comments = comments.stream().sorted(Comparator.comparingLong(CommentCandidate::token)).toList();
        diagnostics = List.copyOf(diagnostics);
        nativeCandidateCounts = Map.copyOf(nativeCandidateCounts);
        normalizationDrops = normalizationDrops.stream()
                .sorted(Comparator.comparing(NormalizationDrop::family)
                        .thenComparing(NormalizationDrop::candidateKey)).toList();
        lexicalFacts = lexicalFacts.stream().sorted(Comparator
                .comparingLong((LexicalCandidate value) -> value.span().startUtf8Byte())
                .thenComparingLong(value -> value.span().endUtf8Byte())
                .thenComparing(LexicalCandidate::role)
                .thenComparingLong(LexicalCandidate::targetToken)).toList();
        javaStaticSemantics = Objects.requireNonNull(javaStaticSemantics, "javaStaticSemantics");
        localReferenceDeclarationTokens = Map.copyOf(Objects.requireNonNull(
                localReferenceDeclarationTokens, "localReferenceDeclarationTokens"));
        var declarationTokens = declarations.stream().map(DeclarationCandidate::token)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        localReferenceDeclarationTokens.forEach((referenceId, declarationToken) -> {
            if (referenceId == null || referenceId.isBlank())
                throw new IllegalArgumentException("Local reference ID must not be blank");
            if (declarationToken == null || !declarationTokens.contains(declarationToken))
                throw new IllegalArgumentException(
                        "Local reference registry must identify an observed declaration token");
        });
        nativeCandidateCounts.forEach((family, count) -> {
            if (count == null || count < 0) throw new IllegalArgumentException("Native candidate counts must be non-negative");
        });
    }
}
