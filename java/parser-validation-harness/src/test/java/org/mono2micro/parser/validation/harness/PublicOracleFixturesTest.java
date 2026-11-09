package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PublicOracleFixturesTest {
    @Test void reviewedBytesAreRequiredAndExtraFixtureMembersAreRejected(@TempDir Path temporary) throws Exception {
        Path source = PublicOracleFixtures.current().packageRoot().getParent();
        try (var entries = Files.walk(source)) {
            for (Path entry : entries.toList()) {
                Path target = temporary.resolve(source.relativize(entry));
                if (Files.isDirectory(entry)) Files.createDirectories(target);
                else Files.copy(entry, target);
            }
        }
        assertThat(PublicOracleFixtures.open(temporary).reviewer("B01")).isNotBlank();
        Path expected = temporary.resolve("package/fixtures/B01-incomplete-classpath/oracle/expected-facts.yaml");
        byte[] bytes = Files.readAllBytes(expected);
        Files.writeString(expected, "changed expected facts");
        assertThatThrownBy(() -> PublicOracleFixtures.open(temporary))
                .isInstanceOf(IOException.class).hasMessageContaining("hash mismatch");
        Files.write(expected, bytes);
        Files.delete(expected);
        assertThatThrownBy(() -> PublicOracleFixtures.open(temporary))
                .isInstanceOf(IOException.class).hasMessageContaining("hash mismatch");
        Files.write(expected, bytes);
        Path extra = temporary.resolve("package/fixtures/unreviewed.txt");
        Files.writeString(extra, "unreviewed");
        assertThatThrownBy(() -> PublicOracleFixtures.open(temporary))
                .isInstanceOf(IOException.class).hasMessageContaining("inventory differs");
        Files.delete(extra);
        assertThat(PublicOracleFixtures.open(temporary).reviewer("B01")).isNotBlank();
    }
}
