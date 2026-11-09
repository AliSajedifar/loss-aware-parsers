package org.mono2micro.parser.representation;

import java.util.List;
import org.mono2micro.parser.coverage.CoverageSummary;
import org.mono2micro.parser.diagnostics.DiagnosticRecord;

public record RepresentationBundle(AnalysisManifest analysis,
                                   List<RepositorySnapshotRecord> repositorySnapshots,
                                   List<BuildUnitRecord> buildUnits,
                                   List<SourceRootRecord> sourceRoots,
                                   List<ScopeDecisionRecord> scopeDecisions,
                                   List<SourceFileRecord> sourceFiles,
                                   List<EntityRecord> entities,
                                   List<JavaTypeRecord> javaTypes,
                                   List<ExecutableRecord> executables,
                                   List<FieldRecord> fields,
                                   List<AnnotationFactRecord> annotationFacts,
                                   List<LexicalFactRecord> lexicalFacts,
                                   List<CommentFactRecord> commentFacts,
                                   List<InvocationSiteRecord> invocationSites,
                                   List<RelationRecord> relations, List<DiagnosticRecord> diagnostics,
                                   CoverageSummary coverage, List<ExtensionRecord> extensions) {
    public RepresentationBundle {
        if (analysis == null || coverage == null) throw new IllegalArgumentException("analysis and coverage are required");
        repositorySnapshots = repositorySnapshots.stream().sorted().toList();
        buildUnits = buildUnits.stream().sorted().toList();
        sourceRoots = sourceRoots.stream().sorted().toList();
        scopeDecisions = scopeDecisions.stream().sorted().toList();
        sourceFiles = sourceFiles.stream().sorted().toList();
        entities = entities.stream().sorted().toList();
        javaTypes = javaTypes.stream().sorted().toList();
        executables = executables.stream().sorted().toList();
        fields = fields.stream().sorted().toList();
        annotationFacts = annotationFacts.stream().sorted().toList();
        lexicalFacts = lexicalFacts.stream().sorted().toList();
        commentFacts = commentFacts.stream().sorted().toList();
        invocationSites = invocationSites.stream().sorted().toList();
        relations = relations.stream().sorted().toList();
        diagnostics = diagnostics.stream().sorted().toList();
        extensions = extensions.stream().sorted().toList();
    }
}
