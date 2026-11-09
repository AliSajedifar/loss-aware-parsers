package org.mono2micro.parser.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mono2micro.parser.repository.BuildSystem;

/** Neutral production-intake fixture: root Gradle + nested Gradle + nested Maven. */
class ProductionMixedBuildSemanticEntryTest {
    @TempDir Path temporary;
    private Path repository;
    private Path classpaths;
    private String commit;
    private String tree;

    @BeforeEach
    void fixture() throws Exception {
        repository = temporary.resolve("mixed-subject");
        classpaths = temporary.resolve("isolated-classpaths");
        Files.createDirectories(repository.resolve("src/main/java/duplicate"));
        Files.createDirectories(repository.resolve("gradle-b/src/main/java/duplicate"));
        Files.createDirectories(repository.resolve("maven-c/src/main/java/fixture"));
        Files.createDirectories(repository.resolve("custom-code/fixture"));
        Files.writeString(repository.resolve("settings.gradle"), "rootProject.name='root-a'\n");
        Files.writeString(repository.resolve("build.gradle"), "plugins { id 'java' }\n");
        Files.writeString(repository.resolve("gradle-b/settings.gradle"), "rootProject.name='b'\n");
        Files.writeString(repository.resolve("gradle-b/build.gradle"), "plugins { id 'java' }\n");
        Files.writeString(repository.resolve("maven-c/pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion><groupId>x</groupId>"
                        + "<artifactId>c</artifactId><version>1</version></project>\n");
        // Duplicate qualified names are retained as two owned sources; composition never chooses
        // a target by root or encounter order.
        Files.writeString(repository.resolve("src/main/java/duplicate/Target.java"),
                "package duplicate; public class Target {}\n");
        Files.writeString(repository.resolve("gradle-b/src/main/java/duplicate/Target.java"),
                "package duplicate; public class Target {}\n");
        Files.writeString(repository.resolve("maven-c/src/main/java/fixture/Caller.java"),
                "package fixture; public class Caller {}\n");
        Files.writeString(repository.resolve("custom-code/fixture/Custom.java"),
                "package fixture; public class Custom {}\n");
        for (String root : List.of("root-a", "gradle-b", "maven-c")) {
            Files.createDirectories(classpaths.resolve(root));
            Files.writeString(classpaths.resolve(root + "/only-" + root + ".jar"), root);
        }
        git("init"); git("config", "user.email", "fixture@example.invalid");
        git("config", "user.name", "Fixture"); git("add", "."); git("commit", "-m", "fixture");
        commit = git("rev-parse", "HEAD"); tree = git("rev-parse", "HEAD^{tree}");
    }

    @Test
    void productionIntakesRetainEveryRootExactClasspathsAndOnlyDeclaredCrossVisibility()
            throws Exception {
        var root = new AuthorityBoundGradleIntake().inspect(request(
                ".", BuildSystem.GRADLE, "8.13", "module:root", ".", "service-root",
                "src/main/java", "src/main/java/duplicate/Target.java", "settings.gradle",
                "root-a"));
        var gradle = new AuthorityBoundGradleIntake().inspect(request(
                "gradle-b", BuildSystem.GRADLE, "8.13", "module:b", "gradle-b", "service-b",
                "gradle-b/src/main/java", "gradle-b/src/main/java/duplicate/Target.java",
                "gradle-b/settings.gradle", "gradle-b"));
        var maven = new AuthorityBoundMavenIntake().inspect(request(
                "maven-c", BuildSystem.MAVEN, "3.9.12", "module:c", "maven-c", "service-c",
                "maven-c/src/main/java", "maven-c/src/main/java/fixture/Caller.java",
                "maven-c/pom.xml", "maven-c"));
        String rootModule = root.authorityToCanonicalModuleIds().get("module:root");
        String mavenModule = maven.authorityToCanonicalModuleIds().get("module:c");
        var merged = SemanticProjectIntakes.merge(List.of(root.intake(), gradle.intake(), maven.intake()),
                List.of(new SemanticProjectIntakes.DeclaredCrossBuildDependency(
                        mavenModule, rootModule)));

        assertThat(merged.projectModel().buildUnits()).hasSize(3);
        assertThat(merged.sources()).extracting(IntakeSource::repositoryRelativePath)
                .containsExactlyInAnyOrder("src/main/java/duplicate/Target.java",
                        "gradle-b/src/main/java/duplicate/Target.java",
                        "maven-c/src/main/java/fixture/Caller.java");
        assertThat(merged.buildMetadata().moduleDependencies().get(mavenModule))
                .containsExactly(rootModule);
        assertThat(merged.buildMetadata().moduleDependencies()
                .get(gradle.authorityToCanonicalModuleIds().get("module:b"))).isEmpty();
        assertThat(merged.buildMetadata().moduleClasspaths()).allSatisfy((module, entries) -> {
            assertThat(entries).hasSize(1);
            assertThat(entries.getFirst()).contains("only-");
        });
        assertThat(merged.buildMetadata().moduleClasspaths().get(mavenModule).getFirst())
                .endsWith("only-maven-c.jar");

        SemanticModuleVisibilityV1.Contract visibility = SemanticModuleVisibilityV1.produce(
                "JAVA_TEN_SUBJECT_VALIDATED_PROFILE_V1", "analysis:neutral", merged);
        Path member = temporary.resolve(SemanticModuleVisibilityV1.FILE_NAME);
        SemanticModuleVisibilityV1.writeNew(member, visibility);
        assertThat(SemanticModuleVisibilityV1.read(member)).isEqualTo(visibility);
        assertThat(visibility.modules()).hasSize(3);
        assertThat(visibility.modules().stream()
                .filter(module -> module.semanticModuleId().equals(mavenModule)).findFirst()
                .orElseThrow().admittedCrossBuildDependencies()).containsExactly(rootModule);
        assertThat(visibility.modules()).allSatisfy(module -> {
            assertThat(module.semanticKey()).startsWith("semantic-module:");
            assertThat(module.modulePath()).doesNotContain(temporary.toString());
            assertThat(module.externalClasspath()).hasSize(1);
            assertThat(module.externalClasspath().getFirst().artifactSha256()).hasSize(64);
        });
    }

    @Test
    void analysisBridgeReusesSealedIntakeAndRejectsWrongKindRootIdentityAndScope() throws Exception {
        var request = request(".", BuildSystem.GRADLE, "8.13", "module:root", ".", "service-root",
                "src/main/java", "src/main/java/duplicate/Target.java", "settings.gradle", "root-a");
        var scope = new SourceScope(List.of(new SourceRootSpec("src/main/java",
                org.mono2micro.parser.scope.SourceRole.PRODUCTION)), List.of(), "UTF-8");
        var bridge = new SealedBuildRootAnalysisIntakeAdapter();
        var result = bridge.inspect(request, repository, "fixture/repository", commit, tree,
                "settings.gradle", BuildSystem.GRADLE, scope);
        assertThat(result.buildMetadata()).isEqualTo(new AuthorityBoundGradleIntake().inspect(request).intake().buildMetadata());
        assertThat(result.sources()).hasSize(1);
        assertThatThrownBy(() -> bridge.inspect(request, repository, "fixture/repository", commit, tree,
                "settings.gradle", BuildSystem.MAVEN, scope)).hasMessageContaining("wrong build kind");
        assertThatThrownBy(() -> bridge.inspect(request, repository, "fixture/repository", commit, tree,
                "gradle-b/settings.gradle", BuildSystem.GRADLE, scope)).hasMessageContaining("wrong descriptor root");
        assertThatThrownBy(() -> bridge.inspect(request, repository, "fixture/repository", "b".repeat(40), tree,
                "settings.gradle", BuildSystem.GRADLE, scope)).hasMessageContaining("subject identity");
        var wrongScope = new SourceScope(List.of(new SourceRootSpec("custom-code",
                org.mono2micro.parser.scope.SourceRole.PRODUCTION)), List.of(), "UTF-8");
        assertThatThrownBy(() -> bridge.inspect(request, repository, "fixture/repository", commit, tree,
                "settings.gradle", BuildSystem.GRADLE, wrongScope)).hasMessageContaining("source scope");
    }

    @Test
    void visibilityCodecRejectsMissingDuplicateCrossAnalysisUnionAndAbsoluteSubstitutions()
            throws Exception {
        var root = new AuthorityBoundGradleIntake().inspect(request(
                ".", BuildSystem.GRADLE, "8.13", "module:root", ".", "service-root",
                "src/main/java", "src/main/java/duplicate/Target.java", "settings.gradle",
                "root-a"));
        SemanticModuleVisibilityV1.Contract valid = SemanticModuleVisibilityV1.produce(
                "JAVA_TEN_SUBJECT_VALIDATED_PROFILE_V1", "analysis:neutral", root.intake());
        var module = valid.modules().getFirst();

        assertThatThrownBy(() -> SemanticModuleVisibilityV1.validate(
                new SemanticModuleVisibilityV1.Contract(valid.contractVersion(), valid.profileId(),
                        valid.baseAnalysisId(), valid.repositorySnapshotId(), valid.repositoryCommit(),
                        valid.repositoryTree(), List.of())))
                .hasMessageContaining("no modules");
        assertThatThrownBy(() -> SemanticModuleVisibilityV1.validate(
                new SemanticModuleVisibilityV1.Contract(valid.contractVersion(), valid.profileId(),
                        valid.baseAnalysisId(), valid.repositorySnapshotId(), valid.repositoryCommit(),
                        valid.repositoryTree(), List.of(module, module))))
                .hasMessageContaining("unique");

        var absolute = new SemanticModuleVisibilityV1.SemanticModule(
                module.semanticModuleId(), module.semanticKey(), module.owningBuildUnitId(),
                temporary.toAbsolutePath().toString(), module.buildSystem(), module.javaLevel(),
                module.compilerLevel(), module.admittedSourceRoots(), module.resolutionOnlyRoots(),
                module.sourceFileIds(), module.directSameBuildDependencies(),
                module.admittedCrossBuildDependencies(), module.externalClasspath(),
                module.provenanceReferences());
        assertThatThrownBy(() -> SemanticModuleVisibilityV1.validate(
                new SemanticModuleVisibilityV1.Contract(valid.contractVersion(), valid.profileId(),
                        valid.baseAnalysisId(), valid.repositorySnapshotId(), valid.repositoryCommit(),
                        valid.repositoryTree(), List.of(absolute))))
                .hasMessageContaining("repository-relative");

        var union = new SemanticModuleVisibilityV1.SemanticModule(
                module.semanticModuleId(), module.semanticKey(), module.owningBuildUnitId(),
                module.modulePath(), module.buildSystem(), module.javaLevel(), module.compilerLevel(),
                module.admittedSourceRoots(), module.resolutionOnlyRoots(), module.sourceFileIds(),
                module.directSameBuildDependencies(), module.admittedCrossBuildDependencies(),
                List.of(), module.provenanceReferences());
        assertThatThrownBy(() -> SemanticModuleVisibilityV1.validate(
                new SemanticModuleVisibilityV1.Contract(valid.contractVersion(), valid.profileId(),
                        "analysis:substituted", valid.repositorySnapshotId(), valid.repositoryCommit(),
                        valid.repositoryTree(), List.of(union))))
                .hasMessageContaining("key differs");
    }

    @Test
    void failsClosedForDuplicateBuildUnitMissingCrossModuleAndSemanticKeyMismatch() throws Exception {
        var root = new AuthorityBoundGradleIntake().inspect(request(
                ".", BuildSystem.GRADLE, "8.13", "module:root", ".", "service-root",
                "src/main/java", "src/main/java/duplicate/Target.java", "settings.gradle",
                "root-a"));
        var gradle = new AuthorityBoundGradleIntake().inspect(request(
                "gradle-b", BuildSystem.GRADLE, "8.13", "module:b", "gradle-b", "service-b",
                "gradle-b/src/main/java", "gradle-b/src/main/java/duplicate/Target.java",
                "gradle-b/settings.gradle", "gradle-b"));
        assertThatThrownBy(() -> SemanticProjectIntakes.merge(
                List.of(root.intake(), root.intake()))).hasMessageContaining("collision");
        assertThatThrownBy(() -> SemanticProjectIntakes.merge(List.of(root.intake(), gradle.intake()),
                List.of(new SemanticProjectIntakes.DeclaredCrossBuildDependency(
                        root.authorityToCanonicalModuleIds().get("module:root"), "missing"))))
                .hasMessageContaining("missing");
        AuthorityBoundBuildRootSliceRequest valid = request(
                ".", BuildSystem.GRADLE, "8.13", "module:root", ".", "service-root",
                "src/main/java", "src/main/java/duplicate/Target.java", "settings.gradle", "root-a");
        var changed = new AuthorityBoundBuildRootSliceRequest(valid.repositoryPath(),
                valid.repositoryKey(), valid.expectedCommit(), valid.expectedGitTree(),
                valid.buildRoot(), valid.buildSystem(), valid.buildToolVersion(), valid.languageLevel(),
                valid.descriptors(), valid.modules(), valid.sources(), valid.classpathRoot(),
                valid.classpath(), valid.generatedSourcePolicy(), "0".repeat(64));
        assertThatThrownBy(() -> new AuthorityBoundGradleIntake().inspect(changed))
                .hasMessageContaining("semantic key");
    }

    @Test
    void explicitCustomSourceRootModuleReleaseAndEmptyClasspathRemainExact() throws Exception {
        Path descriptorFile = repository.resolve("settings.gradle");
        Path sourceFile = repository.resolve("custom-code/fixture/Custom.java");
        var descriptors = List.of(new AuthorityBoundBuildRootSliceRequest.SealedFile(
                "settings.gradle", Files.size(descriptorFile), hash(descriptorFile)));
        var modules = List.of(new AuthorityBoundBuildRootSliceRequest.Module(
                "module:custom", ".", "service-custom", List.of("custom-code"), 8, List.of()));
        var sources = List.of(new AuthorityBoundBuildRootSliceRequest.SealedSource(
                "custom-code/fixture/Custom.java", "module:custom", Files.size(sourceFile), hash(sourceFile)));
        var provisional = new AuthorityBoundBuildRootSliceRequest(repository, "fixture/repository",
                commit, tree, ".", BuildSystem.GRADLE, "8.13", 17, descriptors, modules, sources,
                classpaths, List.of(), AuthorityBoundBuildRootSliceRequest.GENERATED_SOURCE_POLICY,
                "0".repeat(64));
        var request = new AuthorityBoundBuildRootSliceRequest(repository, "fixture/repository",
                commit, tree, ".", BuildSystem.GRADLE, "8.13", 17, descriptors, modules, sources,
                classpaths, List.of(), AuthorityBoundBuildRootSliceRequest.GENERATED_SOURCE_POLICY,
                AuthorityBoundBuildRootSliceIntake.semanticKey(provisional));

        var execution = new AuthorityBoundGradleIntake().inspect(request);
        String module = execution.authorityToCanonicalModuleIds().get("module:custom");
        assertThat(execution.intake().sources()).extracting(IntakeSource::repositoryRelativePath)
                .containsExactly("custom-code/fixture/Custom.java");
        assertThat(execution.intake().buildMetadata().moduleLanguageLevels()).containsEntry(module, 8);
        assertThat(execution.intake().buildMetadata().moduleClasspaths()).containsEntry(module, List.of());
        assertThat(execution.intake().buildMetadata().classpathOrigins()).isEmpty();
    }

    @Test
    void separatelyAuthorizedIdenticalClasspathsAreAcceptedButTamperedBytesAreRejected() throws Exception {
        var rootRequest = request(
                ".", BuildSystem.GRADLE, "8.13", "module:root", ".", "service-root",
                "src/main/java", "src/main/java/duplicate/Target.java", "settings.gradle", "root-a");
        var nestedRequest = request(
                "gradle-b", BuildSystem.GRADLE, "8.13", "module:b", "gradle-b", "service-b",
                "gradle-b/src/main/java", "gradle-b/src/main/java/duplicate/Target.java",
                "gradle-b/settings.gradle", "root-a");
        var root = new AuthorityBoundGradleIntake().inspect(rootRequest);
        var nested = new AuthorityBoundGradleIntake().inspect(nestedRequest);
        var merged = SemanticProjectIntakes.merge(List.of(root.intake(), nested.intake()));
        assertThat(merged.buildMetadata().moduleClasspaths().values()).allSatisfy(entries ->
                assertThat(entries).containsExactly(
                        classpaths.resolve("root-a/only-root-a.jar").toAbsolutePath().toString()));

        Files.writeString(classpaths.resolve("root-a/only-root-a.jar"), "injected",
                java.nio.file.StandardOpenOption.APPEND);
        assertThatThrownBy(() -> new AuthorityBoundGradleIntake().inspect(rootRequest))
                .hasMessageContaining("Sealed classpath entry differs");
    }

    @Test
    void rejectsTestAndGeneratedSourceLeakage() throws Exception {
        AuthorityBoundBuildRootSliceRequest valid = request(
                ".", BuildSystem.GRADLE, "8.13", "module:root", ".", "service-root",
                "src/main/java", "src/main/java/duplicate/Target.java", "settings.gradle", "root-a");
        assertThatThrownBy(() -> new AuthorityBoundBuildRootSliceRequest(
                valid.repositoryPath(), valid.repositoryKey(), valid.expectedCommit(),
                valid.expectedGitTree(), valid.buildRoot(), valid.buildSystem(),
                valid.buildToolVersion(), valid.languageLevel(), valid.descriptors(), valid.modules(),
                List.of(new AuthorityBoundBuildRootSliceRequest.SealedSource(
                        "src/test/java/Bad.java", "module:root", 0, "0".repeat(64))), valid.classpathRoot(),
                valid.classpath(), valid.generatedSourcePolicy(), valid.semanticKey()))
                .hasMessageContaining("production ownership boundary");
        assertThatThrownBy(() -> new AuthorityBoundBuildRootSliceRequest.SealedSource(
                "src/main/java/generated/Bad.java", "module:root", 0, "0".repeat(64),
                "GENERATED_BUILD_OUTPUT"))
                .hasMessageContaining("source provenance");
    }

    @Test
    void resolutionOnlyRootUsesTheExactCanonicalEmptySourceInventory() {
        String emptyHash = SourceInventoryManifest.calculateHash(List.of());
        assertThat(new SourceInventoryManifest(emptyHash, List.of()).entries()).isEmpty();
        assertThatThrownBy(() -> new SourceInventoryManifest("0".repeat(64), List.of()))
                .hasMessageContaining("hash mismatch");
    }

    private AuthorityBoundBuildRootSliceRequest request(
            String buildRoot, BuildSystem system, String version, String moduleId,
            String modulePath, String service, String sourceRoot, String source,
            String descriptor, String classpathName) throws Exception {
        Path descriptorFile = repository.resolve(descriptor);
        Path sourceFile = repository.resolve(source);
        Path classpathFile = classpaths.resolve(classpathName + "/only-" + classpathName + ".jar");
        var descriptors = List.of(new AuthorityBoundBuildRootSliceRequest.SealedFile(
                descriptor, Files.size(descriptorFile), hash(descriptorFile)));
        var modules = List.of(new AuthorityBoundBuildRootSliceRequest.Module(
                moduleId, modulePath, service, List.of(sourceRoot)));
        var sources = List.of(new AuthorityBoundBuildRootSliceRequest.SealedSource(
                source, moduleId, Files.size(sourceFile), hash(sourceFile)));
        var classpath = List.of(new AuthorityBoundBuildRootSliceRequest.ClasspathEntry(
                0, classpathFile.getFileName().toString(), Files.size(classpathFile), hash(classpathFile)));
        var provisional = new AuthorityBoundBuildRootSliceRequest(repository, "fixture/repository",
                commit, tree, buildRoot, system, version, 17, descriptors, modules, sources,
                classpathFile.getParent(), classpath,
                AuthorityBoundBuildRootSliceRequest.GENERATED_SOURCE_POLICY, "0".repeat(64));
        return new AuthorityBoundBuildRootSliceRequest(repository, "fixture/repository",
                commit, tree, buildRoot, system, version, 17, descriptors, modules, sources,
                classpathFile.getParent(), classpath,
                AuthorityBoundBuildRootSliceRequest.GENERATED_SOURCE_POLICY,
                AuthorityBoundBuildRootSliceIntake.semanticKey(provisional));
    }

    private String git(String... args) throws Exception {
        List<String> command = new ArrayList<>(); command.add("git"); command.add("-C");
        command.add(repository.toString()); command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        if (process.waitFor() != 0) throw new IllegalStateException(output);
        return output;
    }

    private static String hash(Path file) throws Exception {
        return java.util.HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    }
}
