package org.mono2micro.parser.orchestration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.mono2micro.parser.identity.IdentityKeyBuilders;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.repository.BuildSystem;
import org.mono2micro.parser.repository.DiscoveredBuildUnit;
import org.mono2micro.parser.project.Completeness;
import org.mono2micro.parser.project.ResolutionEnvironment;
import org.mono2micro.parser.scope.SourceOrigin;
import org.mono2micro.parser.scope.SourceRole;
import java.util.List;
import java.util.Map;

class CanonicalProjectIdentityAllocatorTest {
    @Test void allocatesBuildUnitAndRootIdsWithTheCentralIdentityScheme() {
        String snapshotId = "snapshot:" + "1".repeat(64);
        var allocator = new CanonicalProjectIdentityAllocator(new IdentityService());

        String unitId = allocator.buildUnitId(snapshotId, BuildSystem.MAVEN, "module-a");
        String rootId = allocator.sourceRootId(unitId, "module-a/src/main/java",
                SourceRole.PRODUCTION, SourceOrigin.DISCOVERED);

        var verification = new IdentityService();
        assertThat(unitId).isEqualTo(verification.register(
                IdentityKeyBuilders.buildUnit(snapshotId, "MAVEN", "module-a"), "unit").value());
        assertThat(rootId).isEqualTo(verification.register(
                IdentityKeyBuilders.sourceRoot(unitId, "module-a/src/main/java", "PRODUCTION", "DISCOVERED"),
                "root").value());
    }

    @Test void productionCompositionRootWiresCanonicalIdsIntoProjectModelConstruction() {
        String snapshotId = "snapshot:" + "2".repeat(64);
        var discovered = new DiscoveredBuildUnit("module-a", BuildSystem.MAVEN, List.of("module-a/pom.xml"),
                List.of("module-a/src/main/java"));

        var model = new ToolIndependentWiring().projectModelBuilder().build(snapshotId, List.of(discovered), 21,
                ignored -> new ResolutionEnvironment("jdk-21", List.of(), List.of(), Map.of(),
                        Completeness.COMPLETE));

        String expectedUnit = new IdentityService().idFor(
                IdentityKeyBuilders.buildUnit(snapshotId, "MAVEN", "module-a")).value();
        String expectedRoot = new IdentityService().idFor(IdentityKeyBuilders.sourceRoot(expectedUnit,
                "module-a/src/main/java", "PRODUCTION", "DISCOVERED")).value();
        assertThat(model.buildUnits().getFirst().id()).isEqualTo(expectedUnit);
        assertThat(model.buildUnits().getFirst().sourceRoots().getFirst().id()).isEqualTo(expectedRoot);
    }
}
