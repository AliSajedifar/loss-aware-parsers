package org.mono2micro.parser.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mono2micro.parser.contract.Hashing;

class PinnedMavenExecutionTest {
    @TempDir Path temporary;

    @Test void directLauncherAcceptsExactPinsAndRejectsChangedBytes() throws Exception {
        Path file = temporary.resolve("launcher with spaces.cmd");
        Files.writeString(file, "metadata-only");
        String hash = Hashing.sha256HexOfFile(file);
        assertThat(new PinnedMavenExecution(file, hash, file, hash, file, hash, file, hash)
                .executable()).isEqualTo(file.toAbsolutePath());
        Files.writeString(file, "changed");
        assertThatThrownBy(() -> new PinnedMavenExecution(file, hash, file, hash, file, hash, file, hash))
                .hasMessageContaining("hash mismatch");
    }

    @Test void discoversNestedDescriptorWrapperAndRefusesUnpinnedRepository() throws Exception {
        Path module = temporary.resolve("module");
        Files.createDirectories(module.resolve(".mvn/wrapper"));
        Path pin = module.resolve(".mvn/wrapper/maven-wrapper.properties");
        Files.writeString(pin, "distributionType=only-script\n");
        assertThat(MavenProjectIntake.wrapperRoot(temporary, module.resolve("pom.xml"))).isEqualTo(module);
        Files.delete(pin);
        assertThatThrownBy(() -> MavenProjectIntake.wrapperRoot(temporary, module.resolve("pom.xml")))
                .hasMessageContaining("No pinned Maven wrapper properties");
    }

    @Test void wrapperDiscoveryCannotEscapeTheRepository() throws Exception {
        Files.createDirectories(temporary.resolve(".mvn/wrapper"));
        Files.writeString(temporary.resolve(".mvn/wrapper/maven-wrapper.properties"), "pin");
        Path child = Files.createDirectory(temporary.resolve("child"));
        assertThatThrownBy(() -> MavenProjectIntake.wrapperRoot(child, child.resolve("pom.xml")))
                .hasMessageContaining("No pinned Maven wrapper properties");
    }

    @Test void absentWrapperJarIsAllowedOnlyWithVerifiedDirectLauncher() throws Exception {
        Path file = Files.writeString(temporary.resolve("pinned"), "exact launcher evidence");
        String hash = Hashing.sha256HexOfFile(file);
        var direct = new PinnedMavenExecution(file, hash, file, hash, file, hash, file, hash);
        assertThat(manifest(hash, direct).wrapperJarSha256()).isNull();
        assertThatThrownBy(() -> manifest(hash, null)).isInstanceOf(NullPointerException.class)
                .hasMessage("wrapperJarSha256");
        assertThatThrownBy(() -> manifest("0".repeat(64), direct))
                .hasMessageContaining("distribution hash differs");
    }

    private MavenProjectManifest manifest(String hash, PinnedMavenExecution direct) {
        var artifacts = java.util.List.<MavenArtifactEntry>of();
        var resolution = java.util.List.<MavenResolutionArtifactEntry>of();
        String closure = MavenProjectManifest.calculateResolutionArtifactHash(resolution);
        String model = MavenProjectManifest.calculateModelHash("g:a:1", 17, "3.9.16", "21", "vendor",
                hash, hash, closure);
        return new MavenProjectManifest("module/pom.xml", "g:a:1", 17, "3.9.16", "21", "vendor",
                hash, null, "https://example.invalid/pinned.zip", hash, hash, hash, model,
                MavenProjectManifest.calculateClasspathHash(artifacts), artifacts, closure, resolution, direct);
    }
}
