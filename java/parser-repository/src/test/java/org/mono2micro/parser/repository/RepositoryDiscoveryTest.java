package org.mono2micro.parser.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RepositoryDiscoveryTest {
    @TempDir Path directory;

    @Test void discoversDescriptorsAndRootsWithoutRequiringBuildSuccess() throws Exception {
        Files.writeString(directory.resolve("pom.xml"), "<intentionally-broken>");
        Files.createDirectories(directory.resolve("src/main/java"));
        Files.createDirectories(directory.resolve("module/src/test/java"));
        Files.writeString(directory.resolve("module/build.gradle.kts"), "this is not executable gradle");

        var discovered = new RepositoryDiscovery().discover(directory);

        assertThat(discovered).extracting(DiscoveredBuildUnit::path).containsExactly(".", "module");
        assertThat(discovered).extracting(DiscoveredBuildUnit::buildSystem)
                .containsExactly(BuildSystem.MAVEN, BuildSystem.GRADLE);
        assertThat(discovered.get(0).sourceRoots()).containsExactly("src/main/java");
        assertThat(discovered.get(1).sourceRoots()).containsExactly("module/src/test/java");
    }
}
