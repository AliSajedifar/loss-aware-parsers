package org.mono2micro.parser.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.repository.BuildSystem;
import org.mono2micro.parser.repository.DiscoveredBuildUnit;
import org.mono2micro.parser.scope.SourceOrigin;
import org.mono2micro.parser.scope.SourceRole;

class ProjectModelBuilderTest {
    @Test void createsDeterministicPerUnitIdentitiesAndKeepsDuplicateFqnUniversesSeparate() {
        var environment = new ResolutionEnvironment("jdk-21", List.of("a.jar", "b.jar"), List.of(),
                Map.of("--release", "21"), Completeness.COMPLETE);
        var discovered = List.of(
                new DiscoveredBuildUnit("z-module", BuildSystem.MAVEN, List.of("z-module/pom.xml"),
                        List.of("z-module/src/main/java")),
                new DiscoveredBuildUnit("a-module", BuildSystem.MAVEN, List.of("a-module/pom.xml"),
                        List.of("a-module/src/main/java", "a-module/src/test/java")));

        ProjectModel first = new ProjectModelBuilder(testIdentities()).build("snapshot:" + "1".repeat(64), discovered, 21,
                ignored -> environment);
        ProjectModel second = new ProjectModelBuilder(testIdentities()).build("snapshot:" + "1".repeat(64),
                discovered.reversed(), 21, ignored -> environment);

        assertThat(first).isEqualTo(second);
        assertThat(first.buildUnits()).extracting(BuildUnit::path).containsExactlyInAnyOrder("a-module", "z-module");
        assertThat(first.buildUnits()).extracting(BuildUnit::id).isSorted();
        assertThat(first.buildUnits()).extracting(BuildUnit::id).doesNotHaveDuplicates();
        assertThat(first.buildUnits().stream().filter(unit -> unit.path().equals("a-module")).findFirst().orElseThrow()
                .sourceRoots()).extracting(SourceRoot::role)
                .containsExactlyInAnyOrder(SourceRole.PRODUCTION, SourceRole.TEST);
        assertThat(environment.classpath()).containsExactly("a.jar", "b.jar");
    }

    @Test void rejectsDuplicateBuildUnitIdentity() {
        var environment = new ResolutionEnvironment("jdk-21", List.of(), List.of(), Map.of(), Completeness.COMPLETE);
        var unit = new BuildUnit("unit:" + "2".repeat(64), "module", BuildSystem.MANUAL, 21, List.of(), environment);
        assertThatThrownBy(() -> new ProjectModel(List.of(unit, unit), Set.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Duplicate BuildUnit id");
    }

    private ProjectIdentityAllocator testIdentities() {
        return new ProjectIdentityAllocator() {
            @Override public String buildUnitId(String snapshotId, BuildSystem buildSystem, String modulePath) {
                return "unit:" + Hashing.sha256Hex(snapshotId + "|" + buildSystem + "|" + modulePath);
            }

            @Override public String sourceRootId(String buildUnitId, String path, SourceRole role,
                                                 SourceOrigin origin) {
                return "root:" + Hashing.sha256Hex(buildUnitId + "|" + path + "|" + role + "|" + origin);
            }
        };
    }
}
