package org.mono2micro.parser.orchestration;

import java.util.Map;
import org.mono2micro.parser.contract.AnalysisRequest;
import org.mono2micro.parser.contract.GeneratedSourceProvenanceManifest;
import org.mono2micro.parser.frontend.ParserFrontend;
import org.mono2micro.parser.project.BuildUnit;
import org.mono2micro.parser.representation.RepositorySnapshotRecord;
import org.mono2micro.parser.scope.ScopeDecision;
import org.mono2micro.parser.scope.ScopeManifest;
import org.mono2micro.parser.source.SourceDocument;

public record AnalysisInput(AnalysisRequest request, RepositorySnapshotRecord repositorySnapshot,
                            ScopeManifest scopeManifest, ScopeDecision scopeDecision,
                            BuildUnit buildUnit, SourceDocument source,
                            String repositoryRelativePath, String fileSemanticKey, ParserFrontend frontend,
                            Map<String, String> canonicalBinaryOrigins,
                            GeneratedSourceProvenanceManifest generatedSourceProvenance) {
    public AnalysisInput(AnalysisRequest request, RepositorySnapshotRecord repositorySnapshot,
                         ScopeManifest scopeManifest, ScopeDecision scopeDecision,
                         BuildUnit buildUnit, SourceDocument source,
                         String repositoryRelativePath, String fileSemanticKey,
                         ParserFrontend frontend) {
        this(request, repositorySnapshot, scopeManifest, scopeDecision, buildUnit, source,
                repositoryRelativePath, fileSemanticKey, frontend, Map.of(),
                GeneratedSourceProvenanceManifest.none());
    }

    public AnalysisInput {
        if (request == null || repositorySnapshot == null || scopeManifest == null || scopeDecision == null
                || buildUnit == null || source == null || frontend == null)
            throw new IllegalArgumentException("Analysis input objects are required");
        if (repositoryRelativePath == null || repositoryRelativePath.isBlank()
                || fileSemanticKey == null || fileSemanticKey.isBlank())
            throw new IllegalArgumentException("Path and file semantic key are required");
        if (!request.repositorySnapshotRef().equals(repositorySnapshot.id()))
            throw new IllegalArgumentException("Request snapshot does not match repository provenance");
        if (!request.scientificConfiguration().scopeManifestHash().equals(scopeManifest.checksum())
                || !scopeManifest.checksum().equals(scopeDecision.manifestChecksum()))
            throw new IllegalArgumentException("Scope manifest provenance does not match the request/decision");
        if (!repositoryRelativePath.replace('\\', '/').equals(scopeDecision.path()))
            throw new IllegalArgumentException("Scope decision path does not match the source path");
        if (!request.implementationConfiguration().equals(frontend.descriptor().implementationConfiguration()))
            throw new IllegalArgumentException("Implementation configuration must be derived from the frontend descriptor");
        canonicalBinaryOrigins = Map.copyOf(canonicalBinaryOrigins);
        if (!canonicalBinaryOrigins.isEmpty()
                && !canonicalBinaryOrigins.keySet().containsAll(buildUnit.environment().classpath()))
            throw new IllegalArgumentException("Canonical binary origins do not cover the build-unit classpath");
        if (generatedSourceProvenance == null)
            throw new IllegalArgumentException("Generated-source provenance is required");
    }
}
