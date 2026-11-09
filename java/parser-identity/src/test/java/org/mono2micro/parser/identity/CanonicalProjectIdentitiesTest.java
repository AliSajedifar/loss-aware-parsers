package org.mono2micro.parser.identity;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CanonicalProjectIdentitiesTest {
    private static final String SNAPSHOT_A = "snapshot:" + "a".repeat(64);
    private static final String SNAPSHOT_B = "snapshot:" + "b".repeat(64);

    @Test void gradleBuildUnitUsesTheCanonicalIdentityAllocator() {
        var identities = new CanonicalProjectIdentities(new IdentityService());

        String suppliedId = identities.buildUnitId(SNAPSHOT_A, "GRADLE", ".");

        assertThat(suppliedId).startsWith("unit:");
        assertThat(suppliedId).isEqualTo(new IdentityService().idFor(
                IdentityKeyBuilders.buildUnit(SNAPSHOT_A, "GRADLE", ".")).value());
    }

    @Test void suppliedBuildUnitIdEqualsItsSemanticKey() {
        var identities = new CanonicalProjectIdentities(new IdentityService());
        var semanticKey = IdentityKeyBuilders.buildUnit(SNAPSHOT_A, "GRADLE", ".");

        String suppliedId = identities.buildUnitId(SNAPSHOT_A, "GRADLE", ".");

        assertThat(new IdentityService().idFor(semanticKey).value()).isEqualTo(suppliedId);
    }

    @Test void mavenAndGradleModelsUseTheSameCanonicalBoundary() {
        var maven = new CanonicalProjectIdentities(new IdentityService());
        var gradle = new CanonicalProjectIdentities(new IdentityService());

        String mavenUnit = maven.buildUnitId(SNAPSHOT_A, "MAVEN", ".");
        String gradleUnit = gradle.buildUnitId(SNAPSHOT_A, "GRADLE", ".");

        assertThat(mavenUnit).isEqualTo(new IdentityService().idFor(
                IdentityKeyBuilders.buildUnit(SNAPSHOT_A, "MAVEN", ".")).value());
        assertThat(gradleUnit).isEqualTo(new IdentityService().idFor(
                IdentityKeyBuilders.buildUnit(SNAPSHOT_A, "GRADLE", ".")).value());
        assertThat(maven.sourceRootId(mavenUnit, "src/main/java", "PRODUCTION", "DECLARED_BUILD"))
                .isEqualTo(new IdentityService().idFor(IdentityKeyBuilders.sourceRoot(mavenUnit,
                        "src/main/java", "PRODUCTION", "DECLARED_BUILD")).value());
        assertThat(gradle.sourceRootId(gradleUnit, "src/main/java", "PRODUCTION", "DECLARED_BUILD"))
                .isEqualTo(new IdentityService().idFor(IdentityKeyBuilders.sourceRoot(gradleUnit,
                        "src/main/java", "PRODUCTION", "DECLARED_BUILD")).value());
    }

    @Test void differentGradleRepositorySnapshotsDoNotCollide() {
        var identities = new CanonicalProjectIdentities(new IdentityService());

        String first = identities.buildUnitId(SNAPSHOT_A, "GRADLE", ".");
        String second = identities.buildUnitId(SNAPSHOT_B, "GRADLE", ".");

        assertThat(first).isNotEqualTo(second);
    }

    @Test void moduleAndSourceRootIdentitiesDeriveFromBuildUnitIdentity() {
        var identities = new CanonicalProjectIdentities(new IdentityService());
        String unitId = identities.buildUnitId(SNAPSHOT_A, "GRADLE", ".");

        String moduleId = identities.buildModuleId(unitId, "orders/orders-main");
        String rootId = identities.sourceRootId(unitId, "orders/orders-main/src/main/java",
                "PRODUCTION", "DECLARED_BUILD");

        assertThat(moduleId).isEqualTo(new IdentityService().idFor(
                IdentityKeyBuilders.buildModule(unitId, "orders/orders-main")).value());
        assertThat(rootId).isEqualTo(new IdentityService().idFor(IdentityKeyBuilders.sourceRoot(unitId,
                "orders/orders-main/src/main/java", "PRODUCTION", "DECLARED_BUILD")).value());
    }
}
