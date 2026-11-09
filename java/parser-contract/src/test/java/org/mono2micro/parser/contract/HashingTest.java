package org.mono2micro.parser.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Checksum manifests cover published artifacts whose size is bounded only by subject evidence
 * volume, so file digests must stream rather than read each file into a single array.
 */
class HashingTest {
    @TempDir Path directory;

    @Test
    void fileDigestMatchesTheArrayDigestForTheSameContent() throws IOException {
        Path file = directory.resolve("payload.json");
        byte[] payload = "{\"cluster_id\":\"cluster:1\"}\n".repeat(5_000).getBytes(StandardCharsets.UTF_8);
        Files.write(file, payload);

        assertThat(Hashing.sha256HexOfFile(file)).isEqualTo(Hashing.sha256Hex(payload));
    }

    @Test
    void fileDigestSpansManyBufferRefills() throws IOException {
        // Content deliberately crosses the internal buffer boundary and ends on a partial read.
        byte[] payload = new byte[(1 << 16) * 4 + 251];
        for (int index = 0; index < payload.length; index++) payload[index] = (byte) (index % 253);
        Path file = directory.resolve("large.bin");
        Files.write(file, payload);

        assertThat(Hashing.sha256HexOfFile(file)).isEqualTo(Hashing.sha256Hex(payload));
    }

    @Test
    void emptyFileDigestMatchesTheEmptyArrayDigest() throws IOException {
        Path file = directory.resolve("empty.bin");
        Files.write(file, new byte[0]);

        assertThat(Hashing.sha256HexOfFile(file)).isEqualTo(Hashing.sha256Hex(new byte[0]));
    }

    @Test
    void fileDigestIsStableAcrossRepeatedReads() throws IOException {
        Path file = directory.resolve("stable.bin");
        Files.write(file, "repeatable".repeat(1_000).getBytes(StandardCharsets.UTF_8));

        assertThat(Hashing.sha256HexOfFile(file)).isEqualTo(Hashing.sha256HexOfFile(file));
    }

    @Test
    void missingFileFailsClosed() {
        assertThatThrownBy(() -> Hashing.sha256HexOfFile(directory.resolve("absent.bin")))
                .isInstanceOf(NoSuchFileException.class);
    }
}
