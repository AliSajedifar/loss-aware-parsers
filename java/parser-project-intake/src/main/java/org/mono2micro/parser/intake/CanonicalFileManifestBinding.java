package org.mono2micro.parser.intake;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/** Authority binding for one canonical TSV file manifest. */
public record CanonicalFileManifestBinding(
        Path file, String sha256, int entryCount, long totalBytes) {

    public CanonicalFileManifestBinding {
        file = Objects.requireNonNull(file, "file").toAbsolutePath().normalize();
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("Canonical manifest is absent: " + file);
        }
        sha256 = IntakeText.requireSha256(sha256, "sha256");
        if (entryCount < 0 || totalBytes < 0) {
            throw new IllegalArgumentException("Canonical manifest counts must be non-negative");
        }
    }
}
