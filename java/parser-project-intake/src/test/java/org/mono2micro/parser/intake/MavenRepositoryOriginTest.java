package org.mono2micro.parser.intake;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class MavenRepositoryOriginTest {
    @TempDir Path temporary;

    @Test
    void classifiesMavenLocalInstallMarkerWithoutInventingRemoteOrigin() throws Exception {
        Path artifact = artifact("local.jar");
        Files.writeString(artifact.getParent().resolve("_remote.repositories"), """
                # Maven Resolver tracking file
                local.jar>=
                """);

        assertThat(new MavenProjectIntake().repositoryOrigin(artifact))
                .isEqualTo("LOCAL_REACTOR_INSTALL");
    }

    @Test
    void preservesNamedRemoteRepositoryOrigin() throws Exception {
        Path artifact = artifact("remote.jar");
        Files.writeString(artifact.getParent().resolve("_remote.repositories"), "remote.jar>central=\n");

        assertThat(new MavenProjectIntake().repositoryOrigin(artifact)).isEqualTo("central");
    }

    @Test
    void retainsExplicitUnknownStateWhenTrackingMetadataIsAbsent() throws Exception {
        Path artifact = artifact("unknown.jar");

        assertThat(new MavenProjectIntake().repositoryOrigin(artifact)).isEqualTo("UNKNOWN_LOCAL_ORIGIN");
    }

    private Path artifact(String name) throws Exception {
        Path artifact = temporary.resolve("repository/group/artifact/1.0").resolve(name);
        Files.createDirectories(artifact.getParent());
        Files.write(artifact, new byte[] {1});
        return artifact;
    }
}
