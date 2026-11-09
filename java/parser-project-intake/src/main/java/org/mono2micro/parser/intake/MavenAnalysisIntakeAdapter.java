package org.mono2micro.parser.intake;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import org.mono2micro.parser.repository.BuildSystem;

/** Stage 7 compatibility adapter from the existing Maven intake to the shared semantic boundary. */
public final class MavenAnalysisIntakeAdapter {
    public SemanticProjectIntake inspect(RepositoryIntakeRequest request, Path workingDirectory)
            throws IOException {
        return adapt(new RealProjectIntake().inspect(request, workingDirectory).result());
    }

    public SemanticProjectIntake adapt(RealProjectIntakeResult intake) {
        MavenProjectManifest maven = intake.mavenProject();
        SemanticBuildMetadata metadata = new SemanticBuildMetadata(
                BuildSystem.MAVEN,
                maven.mavenVersion(),
                maven.languageLevel(),
                maven.orderedClasspath(),
                maven.mavenModelHash(),
                maven.classpathManifestHash(),
                maven.resolutionArtifactManifestHash(),
                maven.compileClasspath().size(),
                maven.resolutionArtifacts().size(),
                Map.of(),
                Map.of(),
                Map.of(), Map.of(), Map.of(), Map.of(),
                classpathOrigins(maven));
        return new SemanticProjectIntake(intake.repositorySnapshot(), intake.sourceInventory(),
                intake.javaPathScopeLedger(),
                metadata, intake.projectModel(), intake.sources());
    }

    private static Map<String, String> classpathOrigins(MavenProjectManifest maven) {
        Map<String, String> result = new TreeMap<>();
        for (MavenArtifactEntry artifact : maven.compileClasspath()) {
            result.put(artifact.absolutePath(), artifact.coordinate()
                    + "@sha256:" + artifact.sha256());
        }
        return Map.copyOf(result);
    }
}
