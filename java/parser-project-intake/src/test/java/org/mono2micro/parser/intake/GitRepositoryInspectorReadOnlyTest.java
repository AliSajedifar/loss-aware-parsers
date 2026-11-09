package org.mono2micro.parser.intake;

import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitRepositoryInspectorReadOnlyTest {
    @Test void cleanInspectionPreservesIndexBytesAndPhysicalIdentityWithStaleStatCache(@TempDir Path root)
            throws Exception {
        git(root, "init");
        git(root, "config", "user.email", "neutral@example.invalid");
        git(root, "config", "user.name", "Neutral Fixture");
        Path source=Files.writeString(root.resolve("Neutral.java"), "class Neutral {}\n");
        git(root, "add", "."); git(root, "commit", "-m", "neutral fixture");
        String revision=git(root, "rev-parse", "HEAD");
        // Stale Git stat cache, identical source bytes: observation must not refresh the index.
        Files.setLastModifiedTime(source, FileTime.fromMillis(System.currentTimeMillis()-600_000));
        Path index=root.resolve(".git/index");
        byte[] before=Files.readAllBytes(index);
        Object fileKey=Files.readAttributes(index, BasicFileAttributes.class).fileKey();
        var snapshot=new GitRepositoryInspector().inspect(root, "fixture/neutral", revision, Duration.ofSeconds(30));
        assertThat(snapshot.commit()).isEqualTo(revision);
        assertThat(Files.readAllBytes(index)).containsExactly(before);
        assertThat(Files.readAttributes(index, BasicFileAttributes.class).fileKey()).isEqualTo(fileKey);
        assertThat(root.resolve(".git/index.lock")).doesNotExist();
    }
    private static String git(Path root, String... args) throws Exception {
        var command=new java.util.ArrayList<String>(java.util.List.of("git", "-C", root.toString()));
        command.addAll(java.util.List.of(args));
        var process=new ProcessBuilder(command).redirectErrorStream(true).start();
        String output=new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertThat(process.waitFor()).as(output).isZero();
        return output.strip();
    }
}
