package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Guards the operational checkpoint boundary. Each checkpoint must refuse to start unless its
 * predecessor was actually published and still matches the bytes it published, and must never
 * publish into a root that already exists.
 */
class CheckpointPackageTest {
    @TempDir Path temporary;

    private SubjectAuthority authority;

    @BeforeEach
    void prepare() throws Exception {
        authority = SubjectAuthority.load(new SealedAuthorityFixture(temporary)
                .sealedAuthority(false, SealedAuthorityFixture.CHECKPOINTS));
    }

    @Test
    void downstreamCheckpointRefusesAnAbsentPredecessorAndCreatesNoOutput() {
        assertThatThrownBy(() -> new RealProjectAnalyzer()
                .runCheckpoint(authority, Stage7Checkpoint.RECEIVER_PROJECTION_PACKAGE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not a directory");
        assertThat(authority.checkpointRoot(Stage7Checkpoint.RECEIVER_PROJECTION_PACKAGE))
                .doesNotExist();
    }

    @Test
    void downstreamCheckpointRefusesAPredecessorThatWasNeverPublished() throws Exception {
        Path analysis = Files.createDirectories(
                authority.checkpointRoot(Stage7Checkpoint.VALIDATED_ANALYSIS_PACKAGE));
        Files.writeString(analysis.resolve("partial.json"), "{}\n", StandardCharsets.UTF_8);

        assertThatThrownBy(() -> new RealProjectAnalyzer()
                .runCheckpoint(authority, Stage7Checkpoint.RECEIVER_PROJECTION_PACKAGE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("never published");
        assertThat(authority.checkpointRoot(Stage7Checkpoint.RECEIVER_PROJECTION_PACKAGE))
                .doesNotExist();
    }

    @Test
    void downstreamCheckpointRefusesAPredecessorWithoutAChecksumManifest() throws Exception {
        Path analysis = Files.createDirectories(
                authority.checkpointRoot(Stage7Checkpoint.VALIDATED_ANALYSIS_PACKAGE));
        Files.writeString(analysis.resolve("analysis-package.json"), "{}\n", StandardCharsets.UTF_8);

        assertThatThrownBy(() -> new RealProjectAnalyzer()
                .runCheckpoint(authority, Stage7Checkpoint.RECEIVER_PROJECTION_PACKAGE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no checksum manifest");
    }

    @Test
    void integrityCheckpointFailsClosedWhenAPublishedPackageChangedAfterPublication()
            throws Exception {
        publish(Stage7Checkpoint.VALIDATED_ANALYSIS_PACKAGE, "analysis-package.json");
        publish(Stage7Checkpoint.RECEIVER_PROJECTION_PACKAGE, "projection-package.json");
        publish(Stage7Checkpoint.DECOMPOSITION_PACKAGE, "decomposition-package.json");
        Path tampered = authority.checkpointRoot(Stage7Checkpoint.DECOMPOSITION_PACKAGE)
                .resolve("payload/records.jsonl");
        Files.writeString(tampered, "{\"record\": \"changed\"}\n", StandardCharsets.UTF_8);

        assertThatThrownBy(() -> new RealProjectAnalyzer()
                .runCheckpoint(authority, Stage7Checkpoint.POST_RUN_INTEGRITY_PACKAGE))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("did not revalidate");
        assertThat(authority.checkpointRoot(Stage7Checkpoint.POST_RUN_INTEGRITY_PACKAGE))
                .doesNotExist();
    }

    @Test
    void projectionCheckpointVerifiesPredecessorBeforeCreatingDestination() throws Exception {
        publish(Stage7Checkpoint.VALIDATED_ANALYSIS_PACKAGE, "analysis-package.json");
        Files.writeString(authority.checkpointRoot(Stage7Checkpoint.VALIDATED_ANALYSIS_PACKAGE)
                .resolve("payload/records.jsonl"), "{\"changed\": true}\n", StandardCharsets.UTF_8);

        assertThatThrownBy(() -> new RealProjectAnalyzer()
                .runCheckpoint(authority, Stage7Checkpoint.RECEIVER_PROJECTION_PACKAGE))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("did not revalidate");
        assertThat(authority.checkpointRoot(Stage7Checkpoint.RECEIVER_PROJECTION_PACKAGE))
                .doesNotExist();
    }

    @Test
    void integrityCheckpointHashesEveryPublishedPackageByStreamingAndPublishesItsOwnManifest()
            throws Exception {
        publish(Stage7Checkpoint.VALIDATED_ANALYSIS_PACKAGE, "analysis-package.json");
        publish(Stage7Checkpoint.RECEIVER_PROJECTION_PACKAGE, "projection-package.json");
        publish(Stage7Checkpoint.DECOMPOSITION_PACKAGE, "decomposition-package.json");

        new RealProjectAnalyzer().runCheckpoint(authority,
                Stage7Checkpoint.POST_RUN_INTEGRITY_PACKAGE);

        Path closure = authority.checkpointRoot(Stage7Checkpoint.POST_RUN_INTEGRITY_PACKAGE);
        assertThat(closure.resolve("integrity-closure.json")).exists();
        assertThat(closure.resolve(PackageIntegrity.CHECKSUM_MANIFEST)).exists();
        for (Stage7Checkpoint checkpoint : new Stage7Checkpoint[] {
                Stage7Checkpoint.VALIDATED_ANALYSIS_PACKAGE,
                Stage7Checkpoint.RECEIVER_PROJECTION_PACKAGE,
                Stage7Checkpoint.DECOMPOSITION_PACKAGE}) {
            assertThat(closure.resolve(checkpoint.authorityKey() + "-inventory.tsv")).exists();
            assertThat(closure.resolve(checkpoint.authorityKey() + "-SHA256SUMS")).exists();
        }
        assertThat(Files.readString(closure.resolve("integrity-closure.json")))
                .contains("CHECKPOINT_PACKAGES_INTACT_AND_FULLY_HASHED")
                .contains("STREAMING_FIXED_BUFFER");
        assertThat(PackageIntegrity.verifyManifest(closure,
                closure.resolve(PackageIntegrity.CHECKSUM_MANIFEST)).status()).isEqualTo("OK");
    }

    @Test
    void checkpointRefusesToPublishIntoARootThatAlreadyExists() throws Exception {
        publish(Stage7Checkpoint.VALIDATED_ANALYSIS_PACKAGE, "analysis-package.json");
        publish(Stage7Checkpoint.RECEIVER_PROJECTION_PACKAGE, "projection-package.json");
        publish(Stage7Checkpoint.DECOMPOSITION_PACKAGE, "decomposition-package.json");
        Files.createDirectories(
                authority.checkpointRoot(Stage7Checkpoint.POST_RUN_INTEGRITY_PACKAGE));

        assertThatThrownBy(() -> new RealProjectAnalyzer()
                .runCheckpoint(authority, Stage7Checkpoint.POST_RUN_INTEGRITY_PACKAGE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Create-once output already exists");
    }

    private void publish(Stage7Checkpoint checkpoint, String descriptor) throws Exception {
        Path root = Files.createDirectories(authority.checkpointRoot(checkpoint));
        Path payload = Files.createDirectories(root.resolve("payload"));
        Files.writeString(root.resolve(descriptor),
                "{\n  \"checkpoint\": \"" + checkpoint.name() + "\",\n  \"phases\": []\n}\n",
                StandardCharsets.UTF_8);
        Files.writeString(payload.resolve("records.jsonl"), "{\"record\": 1}\n",
                StandardCharsets.UTF_8);
        PackageIntegrity.writeChecksumManifest(payload);
        PackageIntegrity.writeChecksumManifest(root);
    }
}
