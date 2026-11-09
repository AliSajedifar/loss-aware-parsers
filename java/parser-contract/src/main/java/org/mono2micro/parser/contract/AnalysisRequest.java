package org.mono2micro.parser.contract;

import java.util.Objects;

public record AnalysisRequest(
        String repositorySnapshotRef,
        ScientificConfiguration scientificConfiguration,
        ImplementationConfiguration implementationConfiguration,
        SemanticEnvironmentManifest semanticEnvironment) {

    public AnalysisRequest {
        Objects.requireNonNull(repositorySnapshotRef, "repositorySnapshotRef");
        if (repositorySnapshotRef.isBlank()) {
            throw new IllegalArgumentException("repositorySnapshotRef must not be blank");
        }
        Objects.requireNonNull(scientificConfiguration, "scientificConfiguration");
        Objects.requireNonNull(implementationConfiguration, "implementationConfiguration");
        Objects.requireNonNull(semanticEnvironment, "semanticEnvironment");
    }
}

