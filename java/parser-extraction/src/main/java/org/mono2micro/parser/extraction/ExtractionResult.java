package org.mono2micro.parser.extraction;

import java.util.List;
import java.util.Map;
import org.mono2micro.parser.diagnostics.DiagnosticRecord;
import org.mono2micro.parser.frontend.JavaStaticSemanticsCandidates;

public record ExtractionResult(List<EntityDraft> entities, List<FieldDraft> fields,
                               List<DeclarationRelationDraft> declarationRelations,
                               List<RelationDraft> relations, List<AnnotationDraft> annotations,
                               List<CommentDraft> comments, List<LexicalDraft> lexicalFacts,
                               List<DiagnosticRecord> diagnostics,
                               JavaStaticSemanticsCandidates javaStaticSemantics,
                               IndependentOccurrenceAssuranceReport independentOccurrenceAssurance,
                               List<JavaAnnotationOccurrenceDraft> javaAnnotationOccurrences,
                               List<JavaAnnotationDefaultDraft> javaAnnotationDefaults,
                               Map<String, String> localReferenceAliases) {
    public ExtractionResult(List<EntityDraft> entities, List<FieldDraft> fields,
                            List<DeclarationRelationDraft> declarationRelations,
                            List<RelationDraft> relations, List<AnnotationDraft> annotations,
                            List<CommentDraft> comments, List<LexicalDraft> lexicalFacts,
                            List<DiagnosticRecord> diagnostics,
                            JavaStaticSemanticsCandidates javaStaticSemantics,
                            IndependentOccurrenceAssuranceReport independentOccurrenceAssurance,
                            List<JavaAnnotationOccurrenceDraft> javaAnnotationOccurrences,
                            List<JavaAnnotationDefaultDraft> javaAnnotationDefaults) {
        this(entities, fields, declarationRelations, relations, annotations, comments, lexicalFacts,
                diagnostics, javaStaticSemantics, independentOccurrenceAssurance,
                javaAnnotationOccurrences, javaAnnotationDefaults, Map.of());
    }
    public ExtractionResult(List<EntityDraft> entities, List<FieldDraft> fields,
                            List<DeclarationRelationDraft> declarationRelations,
                            List<RelationDraft> relations, List<AnnotationDraft> annotations,
                            List<CommentDraft> comments, List<LexicalDraft> lexicalFacts,
                            List<DiagnosticRecord> diagnostics,
                            JavaStaticSemanticsCandidates javaStaticSemantics,
                            IndependentOccurrenceAssuranceReport independentOccurrenceAssurance) {
        this(entities, fields, declarationRelations, relations, annotations, comments, lexicalFacts,
                diagnostics, javaStaticSemantics, independentOccurrenceAssurance, List.of(), List.of());
    }
    public ExtractionResult(List<EntityDraft> entities, List<FieldDraft> fields,
                            List<DeclarationRelationDraft> declarationRelations,
                            List<RelationDraft> relations, List<AnnotationDraft> annotations,
                            List<CommentDraft> comments, List<LexicalDraft> lexicalFacts,
                            List<DiagnosticRecord> diagnostics,
                            JavaStaticSemanticsCandidates javaStaticSemantics) {
        this(entities, fields, declarationRelations, relations, annotations, comments, lexicalFacts,
                diagnostics, javaStaticSemantics, IndependentOccurrenceAssuranceReport.NOT_AVAILABLE);
    }
    public ExtractionResult(List<EntityDraft> entities, List<FieldDraft> fields,
                            List<DeclarationRelationDraft> declarationRelations,
                            List<RelationDraft> relations, List<AnnotationDraft> annotations,
                            List<CommentDraft> comments, List<LexicalDraft> lexicalFacts,
                            List<DiagnosticRecord> diagnostics) {
        this(entities, fields, declarationRelations, relations, annotations, comments, lexicalFacts,
                diagnostics, JavaStaticSemanticsCandidates.EMPTY);
    }
    public ExtractionResult(List<EntityDraft> entities, List<RelationDraft> relations) {
        this(entities, List.of(), List.of(), relations, List.of(), List.of(), List.of(), List.of());
    }
    public ExtractionResult {
        entities = List.copyOf(entities);
        fields = List.copyOf(fields);
        declarationRelations = List.copyOf(declarationRelations);
        relations = List.copyOf(relations);
        annotations = List.copyOf(annotations);
        comments = List.copyOf(comments);
        lexicalFacts = List.copyOf(lexicalFacts);
        diagnostics = List.copyOf(diagnostics);
        if (javaStaticSemantics == null) javaStaticSemantics = JavaStaticSemanticsCandidates.EMPTY;
        if (independentOccurrenceAssurance == null)
            independentOccurrenceAssurance = IndependentOccurrenceAssuranceReport.NOT_AVAILABLE;
        javaAnnotationOccurrences = List.copyOf(javaAnnotationOccurrences);
        javaAnnotationDefaults = List.copyOf(javaAnnotationDefaults);
        localReferenceAliases = Map.copyOf(localReferenceAliases);
        // Exact-identity direction: one alias must never denote two canonical entities. The map
        // itself guarantees that, and the extractor rejects a colliding registration before this
        // point. The inverse is deliberately not constrained: JDT presents one authoritative
        // declaration under more than one exact alias view -- a compiler-created constructor
        // carries its synthetic default/canonical view inside its declaring unit and only its
        // plain binding key at a use site reached through the source path -- and every such view
        // must be registered against the one canonical entity rather than leaving a use site to
        // fall back to a descriptor, a name, an arity, or source proximity.
        localReferenceAliases.forEach((alias, canonicalId) -> {
            if (alias == null || !alias.matches("external:[0-9a-f]{64}"))
                throw new IllegalArgumentException("Invalid opaque local-reference alias");
            if (canonicalId == null || canonicalId.isBlank())
                throw new IllegalArgumentException("Opaque local-reference alias has no canonical entity");
        });
    }
}
