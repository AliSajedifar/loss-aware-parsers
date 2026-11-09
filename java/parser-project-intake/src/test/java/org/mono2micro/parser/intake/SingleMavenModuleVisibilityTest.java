package org.mono2micro.parser.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mono2micro.parser.project.*;
import org.mono2micro.parser.repository.BuildSystem;
import org.mono2micro.parser.scope.*;

class SingleMavenModuleVisibilityTest {
    @Test void declaredRootsAndExactClasspathSurviveWithoutEmittedSources(@TempDir Path directory)
            throws Exception {
        Path first = Files.writeString(directory.resolve("first.jar"), "first");
        Path second = Files.writeString(directory.resolve("second.jar"), "second");
        var classpath = List.of(second.toString(), first.toString());
        var unit = unit("unit:one", classpath);
        var intake = intake(List.of(unit), classpath);
        assertThatThrownBy(() -> SemanticModuleVisibilityV1.produce("profile", "analysis", intake))
                .hasMessageContaining("inventory is empty");
        var contract = SemanticModuleVisibilityV1.produceSingleMavenUnit("profile", "analysis", intake);
        assertThat(contract.repositoryCommit()).isEqualTo(intake.repositorySnapshot().commit());
        assertThat(contract.modules()).singleElement().satisfies(module -> {
            assertThat(module.sourceFileIds()).isEmpty();
            assertThat(module.admittedSourceRoots()).extracting(SemanticModuleVisibilityV1.Root::path)
                    .containsExactly("src/main/java");
            assertThat(module.externalClasspath()).extracting(SemanticModuleVisibilityV1.ClasspathEntry::origin)
                    .containsExactly("artifact:second.jar", "artifact:first.jar");
        });
        Path member = directory.resolve(SemanticModuleVisibilityV1.FILE_NAME);
        SemanticModuleVisibilityV1.writeNew(member, contract);
        assertThat(SemanticModuleVisibilityV1.read(member)).isEqualTo(contract);
        assertThatThrownBy(() -> SemanticModuleVisibilityV1.produceSingleMavenUnit("profile", "analysis",
                intake(List.of(unit, unit("unit:two", classpath)), classpath)))
                .hasMessageContaining("exact legacy single-unit inventory");
        assertThatThrownBy(() -> SemanticModuleVisibilityV1.produceSingleMavenUnit("profile", "analysis",
                intake(List.of(unit), List.of(first.toString(), second.toString()))))
                .hasMessageContaining("declared build environment");
        assertThat(intake.buildMetadata().moduleOwnership()).isEmpty();
    }

    private static BuildUnit unit(String id, List<String> classpath) {
        var root = new SourceRoot("root:" + id, "src/main/java", SourceRole.PRODUCTION,
                SourceOrigin.DECLARED_BUILD, ScopeInclusion.INCLUDED);
        return new BuildUnit(id, ".", BuildSystem.MAVEN, 17, List.of(root),
                new ResolutionEnvironment("neutral-jdk", classpath, List.of(), Map.of(), Completeness.COMPLETE));
    }
    private static SemanticProjectIntake intake(List<BuildUnit> units, List<String> classpath) {
        String hash = "1".repeat(64);
        var entries = List.of(new RepositoryContentEntry("pom.xml", "100644", "1".repeat(40), 0, hash));
        var snapshot = new RepositorySnapshotManifest("snapshot:neutral", "neutral", "1".repeat(40),
                "2".repeat(40), hash, RepositorySnapshotManifest.calculateContentHash(entries), true, entries);
        var inventory = new SourceInventoryManifest(SourceInventoryManifest.calculateHash(List.of()), List.of());
        var metadata = new SemanticBuildMetadata(BuildSystem.MAVEN, "neutral", 17, classpath,
                hash, hash, hash, classpath.size(), classpath.size(), Map.of(), Map.of(), Map.of());
        return new SemanticProjectIntake(snapshot, inventory, metadata, new ProjectModel(units, Set.of()), List.of());
    }
}
