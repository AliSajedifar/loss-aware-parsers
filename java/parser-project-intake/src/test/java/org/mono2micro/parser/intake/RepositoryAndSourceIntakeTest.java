package org.mono2micro.parser.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mono2micro.parser.identity.IdentityKeyBuilders;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.scope.SourceRole;

class RepositoryAndSourceIntakeTest {
    @TempDir Path temporary;

    @Test
    void repositoryIntakeIsDeterministicAndRejectsDirtyState() throws Exception {
        Path repository = repository();
        String commit = git(repository, "rev-parse", "HEAD").strip();
        GitRepositoryInspector inspector = new GitRepositoryInspector();

        RepositorySnapshotManifest first = inspector.inspect(repository, "example/repository", commit,
                Duration.ofSeconds(10));
        RepositorySnapshotManifest second = inspector.inspect(repository, "example/repository", commit,
                Duration.ofSeconds(10));

        assertThat(second).isEqualTo(first);
        Files.writeString(repository.resolve("untracked.txt"), "dirty");
        assertThatThrownBy(() -> inspector.inspect(repository, "example/repository", commit,
                Duration.ofSeconds(10))).hasMessageContaining("not clean");
    }

    @Test
    void sourceInventoryIsDeterministicAndClosedOverTrackedJavaFiles() throws Exception {
        Path repository = repository();
        String commit = git(repository, "rev-parse", "HEAD").strip();
        RepositorySnapshotManifest snapshot = new GitRepositoryInspector().inspect(repository,
                "example/repository", commit, Duration.ofSeconds(10));
        IdentityService ids = new IdentityService();
        String unitId = ids.register(IdentityKeyBuilders.buildUnit(snapshot.snapshotId(), "MAVEN", "."), "unit").value();
        String rootId = ids.register(IdentityKeyBuilders.sourceRoot(unitId, "src/main/java", "PRODUCTION",
                "DECLARED_BUILD"), "root").value();
        SourceScope scope = new SourceScope(List.of(new SourceRootSpec("src/main/java", SourceRole.PRODUCTION)),
                List.of("src/test/java"), "UTF-8");

        SourceInventoryBuilder.Result first = new SourceInventoryBuilder().build(repository, snapshot, scope,
                unitId, Map.of("src/main/java", rootId));
        SourceInventoryBuilder.Result second = new SourceInventoryBuilder().build(repository, snapshot, scope,
                unitId, Map.of("src/main/java", rootId));

        assertThat(second.manifest()).isEqualTo(first.manifest());
        assertThat(first.manifest().entries()).extracting(SourceInventoryEntry::path)
                .containsExactly("src/main/java/example/A.java", "src/main/java/example/Z.java");
        assertThat(first.sources()).extracting(IntakeSource::repositoryRelativePath)
                .containsExactly("src/main/java/example/A.java", "src/main/java/example/Z.java");
        assertThat(first.scopeLedger().discoveredJavaPaths()).isEqualTo(7);
        assertThat(first.scopeLedger().terminalCounts().values().stream().mapToLong(Long::longValue).sum())
                .isEqualTo(7);
        assertThat(first.scopeLedger().terminalCounts())
                .containsEntry("ADMITTED_PRODUCTION", 2L)
                .containsEntry("EXCLUDED_TEST", 1L)
                .containsEntry("EXCLUDED_GENERATED", 1L)
                .containsEntry("EXCLUDED_OPERATIONAL", 1L)
                .containsEntry("EXCLUDED_SHARED_OR_AUXILIARY", 1L)
                .containsEntry("UNSUPPORTED_SOURCE_ROLE", 1L);
        assertThat(first.scopeLedger().conserved()).isTrue();
    }

    @Test
    void admittedModuleDescriptorFailsClosedForTheSupportedProfile() throws Exception {
        Path repository = repository();
        Files.writeString(repository.resolve("src/main/java/module-info.java"), "module example {}\n");
        git(repository, "add", ".");
        git(repository, "commit", "-q", "-m", "add module descriptor");
        String commit = git(repository, "rev-parse", "HEAD").strip();
        RepositorySnapshotManifest snapshot = new GitRepositoryInspector().inspect(repository,
                "example/repository", commit, Duration.ofSeconds(10));
        IdentityService ids = new IdentityService();
        String unitId = ids.register(IdentityKeyBuilders.buildUnit(snapshot.snapshotId(), "MAVEN", "."), "unit").value();
        String rootId = ids.register(IdentityKeyBuilders.sourceRoot(unitId, "src/main/java", "PRODUCTION",
                "DECLARED_BUILD"), "root").value();
        SourceScope scope = new SourceScope(List.of(new SourceRootSpec("src/main/java", SourceRole.PRODUCTION)),
                List.of(), "UTF-8");

        assertThatThrownBy(() -> new SourceInventoryBuilder().build(repository, snapshot, scope,
                unitId, Map.of("src/main/java", rootId)))
                .hasMessage("JPMS_NOT_SUPPORTED_BY_PROFILE: src/main/java/module-info.java");
    }

    private Path repository() throws Exception {
        Path repository = temporary.resolve("repository");
        Files.createDirectories(repository.resolve("src/main/java/example"));
        Files.createDirectories(repository.resolve("src/test/java/example"));
        Files.createDirectories(repository.resolve("target/generated"));
        Files.createDirectories(repository.resolve("ops"));
        Files.createDirectories(repository.resolve("shared"));
        Files.createDirectories(repository.resolve("misc"));
        Files.writeString(repository.resolve("src/main/java/example/Z.java"), "package example; class Z {}\n");
        Files.writeString(repository.resolve("src/main/java/example/A.java"), "package example; class A {}\n");
        Files.writeString(repository.resolve("src/test/java/example/ATest.java"), "class ATest {}\n");
        Files.writeString(repository.resolve("target/generated/Generated.java"), "class Generated {}\n");
        Files.writeString(repository.resolve("ops/Operational.java"), "class Operational {}\n");
        Files.writeString(repository.resolve("shared/Shared.java"), "class Shared {}\n");
        Files.writeString(repository.resolve("misc/Unknown.java"), "class Unknown {}\n");
        Files.writeString(repository.resolve("pom.xml"), "<project/>\n");
        git(repository, "init", "-q");
        git(repository, "config", "user.name", "Intake Test");
        git(repository, "config", "user.email", "intake@example.invalid");
        git(repository, "add", ".");
        git(repository, "commit", "-q", "-m", "fixture");
        return repository;
    }

    private String git(Path repository, String... args) throws Exception {
        java.util.ArrayList<String> command = new java.util.ArrayList<>();
        command.add("git");
        command.add("-C");
        command.add(repository.toString());
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (process.waitFor() != 0) throw new IllegalStateException(output);
        return output;
    }
}
