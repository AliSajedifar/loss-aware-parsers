package org.mono2micro.parser.intake;

import java.util.List;
import org.mono2micro.parser.project.ProjectModel;

/** The single validated input boundary accepted by semantic analysis, independent of build tool. */
public record SemanticProjectIntake(
        RepositorySnapshotManifest repositorySnapshot,
        SourceInventoryManifest sourceInventory,
        JavaPathScopeLedger javaPathScopeLedger,
        SemanticBuildMetadata buildMetadata,
        ProjectModel projectModel,
        List<IntakeSource> sources) {

    public SemanticProjectIntake {
        if (repositorySnapshot == null || sourceInventory == null || javaPathScopeLedger == null || buildMetadata == null
                || projectModel == null || sources == null) {
            throw new IllegalArgumentException("Semantic intake components are required");
        }
        sources = sources.stream().sorted().toList();
        if (sources.size() != sourceInventory.entries().size()) {
            throw new IllegalArgumentException(
                    "Source documents and semantic inventory have different sizes");
        }
        if (projectModel.buildUnits().isEmpty()) {
            throw new IllegalArgumentException("Semantic intake requires a build unit");
        }
        if (javaPathScopeLedger.admittedProductionCount() != sourceInventory.entries().size())
            throw new IllegalArgumentException("Scope ledger and semantic inventory have different admitted sizes");
    }

    /** Compatibility constructor for neutral unit fixtures that contain admitted inventory only. */
    public SemanticProjectIntake(RepositorySnapshotManifest repositorySnapshot,
                                 SourceInventoryManifest sourceInventory,
                                 SemanticBuildMetadata buildMetadata,
                                 ProjectModel projectModel,
                                 List<IntakeSource> sources) {
        this(repositorySnapshot, sourceInventory, JavaPathScopeLedger.admittedInventoryOnly(sourceInventory),
                buildMetadata, projectModel, sources);
    }
}
