package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SyntheticFixtureManifestValidationTest {
    @TempDir Path temporary;

    @Test void unknownTopLevelManifestFieldIsRejectedInsteadOfIgnored() throws Exception {
        Path source = Path.of("..", "fixtures", "B03-calls-entities-identity").toAbsolutePath().normalize();
        Path copy = temporary.resolve("B03-copy");
        try (var paths = Files.walk(source)) {
            for (Path path : paths.toList()) {
                Path target = copy.resolve(source.relativize(path).toString());
                if (Files.isDirectory(path)) Files.createDirectories(target);
                else Files.copy(path, target);
            }
        }
        Files.writeString(copy.resolve("fixture.yaml"), "\nunknown_scientific_switch: true\n",
                StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.APPEND);

        assertThatThrownBy(() -> new SyntheticFixtureLoader().load(copy))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unknown fixture manifest field: unknown_scientific_switch");
    }
}
