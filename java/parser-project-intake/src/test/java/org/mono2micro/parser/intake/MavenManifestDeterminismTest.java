package org.mono2micro.parser.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.Hashing;

class MavenManifestDeterminismTest {
    private static final String HASH_A = Hashing.sha256Hex("artifact-a");
    private static final String HASH_B = Hashing.sha256Hex("artifact-b");
    private static final String EFFECTIVE = Hashing.sha256Hex("effective-pom");
    private static final String TREE = Hashing.sha256Hex("tree");

    @Test
    void classpathManifestIsDeterministicAndOrderSensitive() {
        MavenArtifactEntry first = artifact("g:a:jar:1", "g/a/1/a-1.jar", HASH_A, 0);
        MavenArtifactEntry second = artifact("g:b:jar:1", "g/b/1/b-1.jar", HASH_B, 1);
        List<MavenArtifactEntry> entries = List.of(first, second);
        String hash = MavenProjectManifest.calculateClasspathHash(entries);
        String resolution = MavenProjectManifest.calculateResolutionArtifactHash(List.of());
        String model = MavenProjectManifest.calculateModelHash("g:app:1", 17, "3.9.5", "17.0.17",
                "Eclipse Adoptium", EFFECTIVE, TREE, resolution);

        MavenProjectManifest left = manifest(entries, hash, model);
        MavenProjectManifest right = manifest(List.of(second, first), hash, model);

        assertThat(right).isEqualTo(left);
        MavenArtifactEntry reversedFirst = artifact("g:b:jar:1", "g/b/1/b-1.jar", HASH_B, 0);
        MavenArtifactEntry reversedSecond = artifact("g:a:jar:1", "g/a/1/a-1.jar", HASH_A, 1);
        assertThat(MavenProjectManifest.calculateClasspathHash(List.of(reversedFirst, reversedSecond)))
                .isNotEqualTo(hash);
    }

    @Test
    void rejectsAnUnboundClasspathHash() {
        MavenArtifactEntry entry = artifact("g:a:jar:1", "g/a/1/a-1.jar", HASH_A, 0);
        String resolution = MavenProjectManifest.calculateResolutionArtifactHash(List.of());
        String model = MavenProjectManifest.calculateModelHash("g:app:1", 17, "3.9.5", "17.0.17",
                "Eclipse Adoptium", EFFECTIVE, TREE, resolution);
        assertThatThrownBy(() -> manifest(List.of(entry), Hashing.sha256Hex("wrong"), model))
                .hasMessageContaining("classpath manifest hash mismatch");
    }

    private MavenProjectManifest manifest(List<MavenArtifactEntry> entries, String classpathHash, String modelHash) {
        return new MavenProjectManifest("pom.xml", "g:app:1", 17, "3.9.5", "17.0.17",
                "Eclipse Adoptium", Hashing.sha256Hex("wrapper-properties"),
                Hashing.sha256Hex("wrapper-jar"), "https://example.invalid/maven.zip",
                Hashing.sha256Hex("maven-distribution"), EFFECTIVE, TREE, modelHash, classpathHash, entries,
                MavenProjectManifest.calculateResolutionArtifactHash(List.of()), List.of());
    }

    private MavenArtifactEntry artifact(String coordinate, String path, String hash, int ordinal) {
        return new MavenArtifactEntry(coordinate, "compile", "central", path, "C:/controlled-m2/" + path,
                10, hash, ordinal);
    }
}
