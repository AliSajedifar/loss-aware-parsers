package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FailedCheckpointRetentionTest {
    @TempDir Path temporary;

    @Test void preservesFailureEvidenceWithoutPublishingSuccess() throws Exception {
        Path destination = temporary.resolve("attempt-1");
        Path staged;
        try (var transaction = new RealProjectAnalyzer.CheckpointTransaction(destination, "a".repeat(64), true)) {
            staged = transaction.staging();
            Files.writeString(staged.resolve("stderr.log"), "demonstrated failure");
        }
        assertThat(destination).doesNotExist();
        assertThat(staged.resolve("stderr.log")).hasContent("demonstrated failure");
    }

    @Test void refusesExistingOutputEvenWhenPreservingFailures() throws Exception {
        Path destination = Files.createDirectory(temporary.resolve("existing"));
        assertThatThrownBy(() -> new RealProjectAnalyzer.CheckpointTransaction(destination, "a".repeat(64), true))
                .hasMessageContaining("Create-once output already exists");
    }
}
