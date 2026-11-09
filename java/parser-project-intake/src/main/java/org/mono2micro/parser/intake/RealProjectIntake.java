package org.mono2micro.parser.intake;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.mono2micro.parser.identity.CanonicalProjectIdentities;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.project.BuildUnit;
import org.mono2micro.parser.project.Completeness;
import org.mono2micro.parser.project.ProjectModel;
import org.mono2micro.parser.project.ResolutionEnvironment;
import org.mono2micro.parser.project.SourceRoot;
import org.mono2micro.parser.repository.BuildSystem;
import org.mono2micro.parser.scope.ScopeInclusion;
import org.mono2micro.parser.scope.SourceOrigin;

/** Candidate-neutral, non-executing repository intake entry point. */
public final class RealProjectIntake {
    public IntakeExecution inspect(RepositoryIntakeRequest request, Path workingDirectory) throws IOException {
        RepositorySnapshotManifest snapshot = new GitRepositoryInspector().inspect(request.repositoryPath(),
                request.repositoryKey(), request.expectedCommit(),
                Duration.ofMillis(request.environment().timeoutMillis()));
        MavenIntakeEvidence mavenEvidence = new MavenProjectIntake().inspect(request, workingDirectory);
        MavenProjectManifest maven = mavenEvidence.manifest();

        var identities = new CanonicalProjectIdentities(new IdentityService());
        String unitId = identities.buildUnitId(snapshot.snapshotId(), BuildSystem.MAVEN.name(), ".");
        Map<String, String> rootIds = new LinkedHashMap<>();
        List<SourceRoot> roots = new ArrayList<>();
        for (SourceRootSpec spec : request.sourceScope().includedRoots()) {
            String rootId = identities.sourceRootId(unitId, spec.path(), spec.role().name(),
                    SourceOrigin.DECLARED_BUILD.name());
            rootIds.put(spec.path(), rootId);
            roots.add(new SourceRoot(rootId, spec.path(), spec.role(), SourceOrigin.DECLARED_BUILD,
                    ScopeInclusion.INCLUDED));
        }
        SourceInventoryBuilder.Result inventory = new SourceInventoryBuilder().build(request.repositoryPath(),
                snapshot, request.sourceScope(), unitId, rootIds);
        ResolutionEnvironment environment = new ResolutionEnvironment(
                maven.javaVendor() + ":" + maven.javaRuntimeVersion(), maven.orderedClasspath(), List.of(),
                Map.of("maven.compiler.release", Integer.toString(maven.languageLevel()),
                        "file.encoding", request.environment().filesystemEncoding()), Completeness.COMPLETE);
        BuildUnit buildUnit = new BuildUnit(unitId, ".", BuildSystem.MAVEN, maven.languageLevel(), roots,
                environment);
        ProjectModel projectModel = new ProjectModel(List.of(buildUnit), Set.of());
        RealProjectIntakeResult result = new RealProjectIntakeResult(snapshot, inventory.manifest(),
                inventory.scopeLedger(), maven,
                projectModel, inventory.sources());
        return new IntakeExecution(result, mavenEvidence);
    }

    public record IntakeExecution(RealProjectIntakeResult result, MavenIntakeEvidence mavenEvidence) {
        public IntakeExecution {
            if (result == null || mavenEvidence == null) throw new IllegalArgumentException("Execution is required");
        }
    }
}
