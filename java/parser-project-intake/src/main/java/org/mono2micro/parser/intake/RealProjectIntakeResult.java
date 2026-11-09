package org.mono2micro.parser.intake;

import java.util.List;
import org.mono2micro.parser.project.ProjectModel;

/** Complete candidate-neutral intake result; it contains no frontend, fixture, or oracle data. */
public record RealProjectIntakeResult(
        RepositorySnapshotManifest repositorySnapshot,
        SourceInventoryManifest sourceInventory,
        JavaPathScopeLedger javaPathScopeLedger,
        MavenProjectManifest mavenProject,
        ProjectModel projectModel,
        List<IntakeSource> sources) {
    public RealProjectIntakeResult {
        if (repositorySnapshot == null || sourceInventory == null || javaPathScopeLedger == null
                || mavenProject == null || projectModel == null)
            throw new IllegalArgumentException("Intake result components are required");
        sources = sources.stream().sorted().toList();
        if (sources.size() != sourceInventory.entries().size())
            throw new IllegalArgumentException("Source documents and inventory have different sizes");
        if (javaPathScopeLedger.admittedProductionCount() != sourceInventory.entries().size())
            throw new IllegalArgumentException("Scope ledger and source inventory have different admitted sizes");
    }
}
