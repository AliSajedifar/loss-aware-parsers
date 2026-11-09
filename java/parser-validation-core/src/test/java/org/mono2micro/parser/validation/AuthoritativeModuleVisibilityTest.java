package org.mono2micro.parser.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Replay-only controls for authoritative per-module visibility. Every answer must come from the
 * persisted caller module: never from a repository-wide classpath union, another module's
 * classpath, filesystem order, first matching binary, name similarity, or source proximity.
 */
class AuthoritativeModuleVisibilityTest {
    private static final String ALPHA = "artifact:alpha.jar@sha256:" + "a".repeat(64);
    private static final String BETA = "artifact:beta.jar@sha256:" + "b".repeat(64);

    @Test void mavenMultiModuleAnswersFromDeclaredDependenciesOnly() {
        var graph = maven();

        assertThat(graph.visible("file:a", "file:a")).isTrue();
        assertThat(graph.visible("file:c", "file:a")).isTrue();
        assertThat(graph.visible("file:c", "file:b")).isTrue();
        assertThat(graph.visible("file:b", "file:a")).isFalse();
        assertThat(graph.visible("file:a", "file:b")).isFalse();
        assertThat(graph.moduleOf("file:a")).isEqualTo("unit:a");
    }

    @Test void nullAndUnknownEndpointsFailClosedWithoutLosingPositiveVisibility() {
        var graph = maven();
        assertThat(graph.visible("file:c", "file:a")).isTrue();
        assertThat(graph.visible("file:c", null)).isFalse();
        assertThat(graph.visible(null, "file:a")).isFalse();
        assertThat(graph.visible(null, null)).isFalse();
        assertThat(graph.visible("file:c", "file:unknown")).isFalse();
        assertThat(graph.visible("file:unknown", "file:a")).isFalse();
        assertThat(graph.visible("file:c", "file:a")).isTrue();
    }

    @Test void gradleMultiProjectAnswersFromDeclaredDependenciesOnly() {
        var graph = AuthoritativeModuleVisibility.fromCanonical(
                Map.of("unit:lib", "lib", "unit:app", "app", "unit:tool", "tool"),
                Map.of("unit:lib", List.of(), "unit:tool", List.of(),
                        "unit:app", List.of("unit:app->unit:lib")),
                Map.of("root:lib", "unit:lib", "root:app", "unit:app", "root:tool", "unit:tool"),
                Map.of("file:lib", "root:lib", "file:app", "root:app", "file:tool", "root:tool"));

        assertThat(graph.visible("file:app", "file:lib")).isTrue();
        assertThat(graph.visible("file:app", "file:tool")).isFalse();
        assertThat(graph.visible("file:tool", "file:lib")).isFalse();
    }

    @Test void mixedBuildCrossBuildDependencyIsVisibleOnlyWhenDeclared() {
        var declared = AuthoritativeModuleVisibility.fromCanonical(
                Map.of("unit:maven", "services/orders", "unit:gradle", "platform/common"),
                Map.of("unit:maven", List.of("unit:maven->unit:gradle"),
                        "unit:gradle", List.of()),
                Map.of("root:maven", "unit:maven", "root:gradle", "unit:gradle"),
                Map.of("file:maven", "root:maven", "file:gradle", "root:gradle"));
        assertThat(declared.visible("file:maven", "file:gradle")).isTrue();
        assertThat(declared.visible("file:gradle", "file:maven")).isFalse();

        var undeclared = AuthoritativeModuleVisibility.fromCanonical(
                Map.of("unit:maven", "services/orders", "unit:gradle", "platform/common"),
                Map.of("unit:maven", List.of(), "unit:gradle", List.of()),
                Map.of("root:maven", "unit:maven", "root:gradle", "unit:gradle"),
                Map.of("file:maven", "root:maven", "file:gradle", "root:gradle"));
        assertThat(undeclared.visible("file:maven", "file:gradle")).isFalse();
        assertThat(undeclared.visible("file:gradle", "file:maven")).isFalse();
    }

    @Test void sealedExternalArtifactIsVisibleOnlyToItsOwnCallerModule() {
        var graph = AuthoritativeModuleVisibility.fromCanonical(
                Map.of("unit:a", "module-a", "unit:b", "module-b"),
                Map.of("unit:a", List.of("unit:a->unit:b"), "unit:b", List.of()),
                Map.of("unit:a", List.of(ALPHA), "unit:b", List.of(BETA)),
                Map.of("root:a", "unit:a", "root:b", "unit:b"),
                Map.of("file:a", "root:a", "file:b", "root:b"));

        assertThat(graph.externalOriginVisible("file:a", ALPHA)).isTrue();
        assertThat(graph.externalOriginVisible("file:b", BETA)).isTrue();
        // A dependency available only to another module must not resolve for this caller, even
        // when that module is a declared, reachable dependency.
        assertThat(graph.externalOriginVisible("file:a", BETA)).isFalse();
        assertThat(graph.externalOriginVisible("file:b", ALPHA)).isFalse();
        assertThat(graph.hasClasspathEvidence("file:a")).isTrue();
    }

    @Test void duplicateQualifiedArtifactOnDisjointClasspathsStaysSeparated() {
        String first = "artifact:collision.jar@sha256:" + "c".repeat(64);
        String second = "artifact:collision.jar@sha256:" + "d".repeat(64);
        var graph = AuthoritativeModuleVisibility.fromCanonical(
                Map.of("unit:a", "module-a", "unit:b", "module-b"),
                Map.of("unit:a", List.of(), "unit:b", List.of()),
                Map.of("unit:a", List.of(first), "unit:b", List.of(second)),
                Map.of("root:a", "unit:a", "root:b", "unit:b"),
                Map.of("file:a", "root:a", "file:b", "root:b"));

        assertThat(graph.externalOriginVisible("file:a", first)).isTrue();
        assertThat(graph.externalOriginVisible("file:a", second)).isFalse();
        assertThat(graph.externalOriginVisible("file:b", second)).isTrue();
        assertThat(graph.externalOriginVisible("file:b", first)).isFalse();
    }

    @Test void legalEmptyClasspathSeesOnlyTheFrozenPlatformAuthority() {
        String releasePlatform = "java-se-api:21@sha256:" + "e".repeat(64);
        var graph = AuthoritativeModuleVisibility.fromCanonical(
                Map.of("unit:a", "module-a"), Map.of("unit:a", List.of()),
                Map.of("unit:a", List.of()),
                Map.of("root:a", "unit:a"), Map.of("file:a", "root:a"));

        assertThat(graph.hasClasspathEvidence("file:a")).isTrue();
        assertThat(graph.externalOriginVisible("file:a", "java.base")).isTrue();
        assertThat(graph.externalOriginVisible("file:a", releasePlatform)).isTrue();
        assertThat(graph.externalOriginVisible("file:a", ALPHA)).isFalse();
        assertThat(graph.externalOriginVisible("file:a", null)).isFalse();
        assertThat(graph.externalOriginVisible("file:a", "")).isFalse();
    }

    @Test void absentClasspathEvidenceIsNotAnInventedUnion() {
        var graph = maven();

        assertThat(graph.hasClasspathEvidence("file:a")).isFalse();
        assertThat(graph.externalOriginVisible("file:a", ALPHA)).isTrue();
        assertThat(graph.externalOriginVisible("file:unknown", ALPHA)).isFalse();
    }

    @Test void unknownOwnershipAndUnknownEdgesFailClosed() {
        assertThatThrownBy(() -> AuthoritativeModuleVisibility.fromCanonical(
                Map.of("unit:a", "module-a"), Map.of("unit:a", List.of("unit:missing")),
                Map.of("root:a", "unit:a"), Map.of("file:a", "root:a")))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> AuthoritativeModuleVisibility.fromCanonical(
                Map.of("unit:a", "module-a"), Map.of("unit:a", List.of()),
                Map.of("unit:missing", List.of(ALPHA)),
                Map.of("root:a", "unit:a"), Map.of("file:a", "root:a")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unknown build unit");

        assertThatThrownBy(() -> AuthoritativeModuleVisibility.fromCanonical(
                Map.of("unit:a", "module-a"), Map.of("unit:a", List.of()),
                Map.of("root:a", "unit:a"), Map.of("file:a", "root:missing")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private AuthoritativeModuleVisibility.Graph maven() {
        return AuthoritativeModuleVisibility.fromCanonical(
                Map.of("unit:a", "module-a", "unit:b", "module-b", "unit:c", "module-c"),
                Map.of("unit:a", List.of(), "unit:b", List.of(),
                        "unit:c", List.of("unit:a", "unit:b")),
                Map.of("root:a", "unit:a", "root:b", "unit:b", "root:c", "unit:c"),
                Map.of("file:a", "root:a", "file:b", "root:b", "file:c", "root:c"));
    }
}
