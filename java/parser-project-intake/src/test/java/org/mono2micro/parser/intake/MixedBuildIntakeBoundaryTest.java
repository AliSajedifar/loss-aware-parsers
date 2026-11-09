package org.mono2micro.parser.intake;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.project.BuildUnit;
import org.mono2micro.parser.project.Completeness;
import org.mono2micro.parser.project.ProjectModel;
import org.mono2micro.parser.project.ResolutionEnvironment;
import org.mono2micro.parser.project.SourceRoot;
import org.mono2micro.parser.repository.BuildSystem;
import org.mono2micro.parser.scope.ScopeInclusion;
import org.mono2micro.parser.scope.SourceOrigin;
import org.mono2micro.parser.scope.SourceRole;
import org.mono2micro.parser.source.SourceDocument;

class MixedBuildIntakeBoundaryTest {
    private static final String SHA1 = "1".repeat(40);
    private static final String SHA256 = "2".repeat(64);

    @Test
    void derivesIndependentGradleRootFromItsWrapper() {
        assertEquals("services/accounts", AuthorityBoundGradleIntakeRequest.buildRoot(List.of(
                "services/accounts/build.gradle",
                "services/accounts/gradle/wrapper/gradle-wrapper.jar",
                "services/accounts/gradle/wrapper/gradle-wrapper.properties")));
        assertEquals(".", AuthorityBoundGradleIntakeRequest.buildRoot(List.of(
                "build.gradle",
                "gradle/wrapper/gradle-wrapper.jar",
                "gradle/wrapper/gradle-wrapper.properties")));
    }

    @Test
    void derivesSingletonMavenRootWithoutInventingAReactor() {
        AuthorityBoundMavenModule module = new AuthorityBoundMavenModule(
                "zipkin", "zipkin-server", "zipkin", "zipkin-server/src/main/java",
                List.of(), List.of(), AuthorityBoundMavenClasspathEntry.manifestSha256(List.of()));
        assertEquals("zipkin-server", AuthorityBoundMavenIntakeRequest.buildRoot(
                List.of("zipkin-server/pom.xml", "zipkin-server/src/it/fixture/pom.xml"),
                List.of(module)));
        AuthorityBoundMavenModule rootModule = new AuthorityBoundMavenModule(
                "root", "module", "root", "module/src/main/java", List.of(), List.of(),
                AuthorityBoundMavenClasspathEntry.manifestSha256(List.of()));
        assertEquals(".", AuthorityBoundMavenIntakeRequest.buildRoot(
                List.of("pom.xml"), List.of(rootModule)));
    }

    @Test
    void mergesExactMavenAndGradleSlicesWithoutLosingModuleClasspaths() {
        RepositorySnapshotManifest snapshot = snapshot();
        SemanticProjectIntake gradle = intake(snapshot, "accounts", BuildSystem.GRADLE,
                "4.6", "accounts/src/main/java/Account.java", "account-module", "account-service");
        SemanticProjectIntake maven = intake(snapshot, "zipkin-server", BuildSystem.MAVEN,
                "3.9.12", "zipkin-server/src/main/java/Zipkin.java", "zipkin-module", "zipkin-service");

        SemanticProjectIntake merged = SemanticProjectIntakes.merge(List.of(maven, gradle));

        assertEquals(BuildSystem.MIXED, merged.buildMetadata().buildSystem());
        assertEquals(2, merged.projectModel().buildUnits().size());
        assertEquals(2, merged.sources().size());
        assertEquals(merged.buildMetadata().moduleOwnership().keySet(),
                merged.buildMetadata().moduleClasspaths().keySet());
        assertThrows(IllegalArgumentException.class,
                () -> SemanticProjectIntakes.merge(List.of(gradle, gradle)));
    }

    private static RepositorySnapshotManifest snapshot() {
        List<RepositoryContentEntry> entries = List.of(
                content("accounts/src/main/java/Account.java"),
                content("zipkin-server/src/main/java/Zipkin.java"));
        return new RepositorySnapshotManifest("snapshot", "repository", SHA1, SHA1, SHA256,
                RepositorySnapshotManifest.calculateContentHash(entries), true, entries);
    }

    private static RepositoryContentEntry content(String path) {
        byte[] bytes = sourceBytes(path);
        return new RepositoryContentEntry(path, "100644", SHA1, bytes.length,
                Hashing.sha256Hex(bytes));
    }

    private static SemanticProjectIntake intake(RepositorySnapshotManifest snapshot, String root,
                                                BuildSystem system, String toolVersion,
                                                String sourcePath, String module, String service) {
        byte[] bytes = sourceBytes(sourcePath);
        String fileId = "file:" + sourcePath;
        String sourceRootPath = sourcePath.substring(0, sourcePath.lastIndexOf('/'));
        SourceInventoryEntry entry = new SourceInventoryEntry(fileId, sourcePath, sourceRootPath,
                SourceRole.PRODUCTION, "UTF-8", bytes.length, Hashing.sha256Hex(bytes));
        SourceInventoryManifest inventory = new SourceInventoryManifest(
                SourceInventoryManifest.calculateHash(List.of(entry)), List.of(entry));
        SourceDocument document = SourceDocument.decode(fileId, bytes, "UTF-8");
        String unit = system.name().toLowerCase() + ":" + root;
        String sourceRootId = "root:" + root;
        String classpath = "cache/" + root + "/dependency.jar";
        ResolutionEnvironment environment = new ResolutionEnvironment("jdk:8", List.of(classpath),
                List.of(), Map.of("release", "8"), Completeness.COMPLETE);
        SourceRoot sourceRoot = new SourceRoot(sourceRootId, sourceRootPath, SourceRole.PRODUCTION,
                SourceOrigin.DECLARED_BUILD, ScopeInclusion.INCLUDED);
        BuildUnit buildUnit = new BuildUnit(unit, root, system, 8, List.of(sourceRoot), environment);
        SemanticBuildMetadata metadata = new SemanticBuildMetadata(system, toolVersion, 8,
                List.of(classpath), SHA256, SHA256, SHA256, 1, 1,
                Map.of(module, service), Map.of(fileId, module), Map.of("compile", unit),
                Map.of(module, List.of()), Map.of(module, List.of(classpath)));
        JavaPathScopeLedger scope = JavaPathScopeLedger.of(snapshot.entries().stream()
                .map(content -> new JavaPathScopeEntry(content.path(),
                        content.path().equals(sourcePath)
                                ? JavaPathScopeTerminal.ADMITTED_PRODUCTION
                                : JavaPathScopeTerminal.RESOLUTION_ONLY,
                        content.path().equals(sourcePath)
                                ? "sealed-build-root-source"
                                : "other-sealed-build-root"))
                .toList());
        return new SemanticProjectIntake(snapshot, inventory, scope, metadata,
                new ProjectModel(List.of(buildUnit), Set.of()),
                List.of(new IntakeSource(sourcePath, unit, sourceRootId, document)));
    }

    private static byte[] sourceBytes(String path) {
        return ("class " + (path.contains("Account") ? "Account" : "Zipkin") + " {}\n")
                .getBytes(StandardCharsets.UTF_8);
    }
}
