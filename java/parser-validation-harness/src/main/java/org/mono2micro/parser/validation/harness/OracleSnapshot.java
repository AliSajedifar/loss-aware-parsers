package org.mono2micro.parser.validation.harness;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import org.mono2micro.parser.contract.Hashing;

public record OracleSnapshot(Path oracleDirectory, Map<String, String> contentHashes) {
    public OracleSnapshot {
        oracleDirectory = oracleDirectory.toAbsolutePath().normalize();
        contentHashes = Map.copyOf(new TreeMap<>(contentHashes));
    }

    public static OracleSnapshot capture(Path directory) throws IOException {
        Path root = directory.toAbsolutePath().normalize();
        TreeMap<String, String> hashes = new TreeMap<>();
        if (Files.isDirectory(root)) {
            try (var stream = Files.walk(root)) {
                for (Path file : stream.filter(Files::isRegularFile).sorted().toList()) {
                    hashes.put(root.relativize(file).toString().replace('\\', '/'),
                            Hashing.sha256Hex(Files.readAllBytes(file)));
                }
            }
        }
        return new OracleSnapshot(root, hashes);
    }

    public void assertUnchanged() {
        try {
            OracleSnapshot current = capture(oracleDirectory);
            if (!contentHashes.equals(current.contentHashes))
                throw new IllegalStateException("Oracle files changed during verification: " + oracleDirectory);
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to verify read-only oracle snapshot", exception);
        }
    }
}
