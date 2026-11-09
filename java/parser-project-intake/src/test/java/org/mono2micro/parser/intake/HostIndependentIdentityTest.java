package org.mono2micro.parser.intake;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mono2micro.parser.repository.BuildSystem;

class HostIndependentIdentityTest {
    @Test void relocatedClasspathDirectoriesHaveIdenticalContentAddressesWithoutHostPaths(
            @TempDir Path temporary) throws Exception {
        Path first = Files.createDirectories(temporary.resolve("host-a/cache/classes"));
        Path second = Files.createDirectories(temporary.resolve("host-b/elsewhere/classes"));
        Files.createDirectories(first.resolve("fixture"));
        Files.createDirectories(second.resolve("fixture"));
        Files.write(first.resolve("fixture/Type.class"), new byte[]{1, 2, 3, 4});
        Files.write(second.resolve("fixture/Type.class"), new byte[]{1, 2, 3, 4});

        String firstIdentity = CanonicalClasspathIdentity.resolve(metadata(first)).values()
                .iterator().next();
        String secondIdentity = CanonicalClasspathIdentity.resolve(metadata(second)).values()
                .iterator().next();
        assertThat(firstIdentity).isEqualTo(secondIdentity)
                .startsWith("directory:").contains("@sha256:");
        assertThat(firstIdentity).doesNotContain(temporary.toString(), "host-a", "host-b");
    }

    private static SemanticBuildMetadata metadata(Path classpath) {
        return new SemanticBuildMetadata(BuildSystem.GRADLE, "8.13", 21,
                List.of(classpath.toAbsolutePath().normalize().toString()),
                "0".repeat(64), "1".repeat(64), "2".repeat(64), 1, 1,
                Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of());
    }
}
