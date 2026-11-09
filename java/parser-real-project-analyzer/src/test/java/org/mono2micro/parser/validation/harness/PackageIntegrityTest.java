package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mono2micro.parser.contract.Hashing;

class PackageIntegrityTest {
    @Test void hardLinkedPackageMemberFailsClosed() throws Exception {
        Path outside = Files.writeString(temporary.resolve("outside.txt"), "external");
        Path root = Files.createDirectory(temporary.resolve("package-hardlink"));
        Files.createLink(root.resolve("member.txt"), outside);

        assertThatThrownBy(() -> PackageIntegrity.inventory(root))
                .hasMessageContaining("Hard-linked scientific input");
    }

    @TempDir Path temporary;

    @Test
    void inventoriesEveryFileWithRelativePathLengthAndStreamedDigest() throws Exception {
        Path root = publishedPackage();

        PackageIntegrity.Inventory inventory = PackageIntegrity.inventory(root);

        assertThat(inventory.entries()).extracting(PackageIntegrity.FileEntry::relativePath)
                .containsExactly("SHA256SUMS", "nested/SHA256SUMS", "nested/payload.jsonl",
                        "root.json");
        for (PackageIntegrity.FileEntry entry : inventory.entries()) {
            Path file = root.resolve(entry.relativePath());
            assertThat(entry.length()).isEqualTo(Files.size(file));
            assertThat(entry.sha256()).isEqualTo(Hashing.sha256HexOfFile(file));
        }
        assertThat(inventory.totalBytes())
                .isEqualTo(inventory.entries().stream().mapToLong(PackageIntegrity.FileEntry::length).sum());
        assertThat(inventory.largestRelativePath()).isEqualTo("nested/payload.jsonl");
    }

    @Test
    void publishedManifestCoversEveryFileExceptItselfAndRevalidates() throws Exception {
        Path root = publishedPackage();

        PackageIntegrity.ManifestReport report = PackageIntegrity.verifyManifest(
                root, root.resolve(PackageIntegrity.CHECKSUM_MANIFEST));

        assertThat(report.status()).isEqualTo("OK");
        assertThat(report.entriesVerified()).isEqualTo(3);
        assertThat(Files.readString(root.resolve(PackageIntegrity.CHECKSUM_MANIFEST)))
                .doesNotContain("  SHA256SUMS\n");
    }

    @Test
    void detectsAnyByteChangedAfterPublication() throws Exception {
        Path root = publishedPackage();
        Files.writeString(root.resolve("root.json"), "{\"changed\": true}\n");

        PackageIntegrity.ManifestReport report = PackageIntegrity.verifyManifest(
                root, root.resolve(PackageIntegrity.CHECKSUM_MANIFEST));

        assertThat(report.status()).isEqualTo("FAILED");
        assertThat(report.failures()).anySatisfy(failure ->
                assertThat(failure).contains("Digest changed").contains("root.json"));
        assertThatThrownBy(() -> PackageIntegrity.requireNestedManifestsValid(List.of(report)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("did not revalidate");
    }

    @Test
    void detectsAFileRemovedAfterPublication() throws Exception {
        Path root = publishedPackage();
        Files.delete(root.resolve("nested/payload.jsonl"));

        PackageIntegrity.ManifestReport report = PackageIntegrity.verifyManifest(
                root, root.resolve(PackageIntegrity.CHECKSUM_MANIFEST));

        assertThat(report.failures()).anySatisfy(failure ->
                assertThat(failure).contains("Missing manifest entry"));
    }

    @Test
    void verifiesEveryNestedManifestRelativeToItsOwnDirectory() throws Exception {
        Path root = publishedPackage();

        List<PackageIntegrity.ManifestReport> nested = PackageIntegrity.verifyNestedManifests(root);

        assertThat(nested).extracting(PackageIntegrity.ManifestReport::manifest)
                .containsExactly("SHA256SUMS", "nested/SHA256SUMS");
        PackageIntegrity.requireNestedManifestsValid(nested);
        assertThat(nested).allSatisfy(report -> assertThat(report.status()).isEqualTo("OK"));
    }

    @Test
    void describesAnInputPackageWithoutMutatingIt() throws Exception {
        Path root = publishedPackage();
        PackageIntegrity.Inventory before = PackageIntegrity.inventory(root);

        var manifest = PackageIntegrity.inputManifest(root, before,
                PackageIntegrity.verifyNestedManifests(root));

        assertThat(manifest).containsEntry("consumed_read_only", true)
                .containsEntry("mutated_by_this_package", false)
                .containsEntry("file_count", 4)
                .containsEntry("nested_manifest_status", "ALL_OK");
        assertThat(PackageIntegrity.inventory(root)).isEqualTo(before);
    }

    @Test
    void refusesToOverwriteAnAlreadyPublishedManifest() throws Exception {
        Path root = publishedPackage();

        assertThatThrownBy(() -> PackageIntegrity.writeChecksumManifest(root))
                .isInstanceOf(java.nio.file.FileAlreadyExistsException.class);
    }

    @Test
    void rejectsUnexpectedFilesAddedAfterPublication() throws Exception {
        Path root = publishedPackage();
        Files.writeString(root.resolve("unmanifested.json"), "{}\n", StandardCharsets.UTF_8);

        assertThat(PackageIntegrity.verifyManifest(root,
                root.resolve(PackageIntegrity.CHECKSUM_MANIFEST)).failures())
                .anyMatch(value -> value.contains("Unexpected unmanifested file")
                        && value.contains("unmanifested.json"));
    }

    @Test
    void rejectsTraversalDuplicateAndCaseCollidingManifestPaths() throws Exception {
        Path root = Files.createDirectories(temporary.resolve("attacks"));
        Path payload = root.resolve("payload.json");
        Files.writeString(payload, "{}\n", StandardCharsets.UTF_8);
        String digest = Hashing.sha256HexOfFile(payload);
        Files.writeString(root.resolve(PackageIntegrity.CHECKSUM_MANIFEST), String.join("\n",
                digest + "  payload.json",
                digest + "  payload.json",
                digest + "  PAYLOAD.JSON",
                digest + "  ../outside.json") + "\n", StandardCharsets.UTF_8);

        var failures = PackageIntegrity.verifyManifest(root,
                root.resolve(PackageIntegrity.CHECKSUM_MANIFEST)).failures();
        assertThat(failures).anyMatch(value -> value.contains("Duplicate manifest path"));
        assertThat(failures).anyMatch(value -> value.contains("Case-colliding manifest path"));
        assertThat(failures).anyMatch(value -> value.contains("Unsafe manifest path")
                || value.contains("escapes package"));
    }

    private Path publishedPackage() throws Exception {
        Path root = Files.createDirectories(temporary.resolve("package"));
        Path nested = Files.createDirectories(root.resolve("nested"));
        Files.writeString(root.resolve("root.json"), "{\"published\": true}\n",
                StandardCharsets.UTF_8);
        StringBuilder payloadRecords = new StringBuilder();
        for (int record = 0; record < 64; record++) {
            payloadRecords.append("{\"record\": ").append(record).append("}\n");
        }
        Files.writeString(nested.resolve("payload.jsonl"), payloadRecords.toString(),
                StandardCharsets.UTF_8);
        PackageIntegrity.writeChecksumManifest(nested);
        PackageIntegrity.writeChecksumManifest(root);
        return root;
    }
}
