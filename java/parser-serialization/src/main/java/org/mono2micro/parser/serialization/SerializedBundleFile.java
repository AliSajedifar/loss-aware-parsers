package org.mono2micro.parser.serialization;

import java.nio.file.Path;

/**
 * A canonical bundle that was streamed to a file. It carries the same result hash a
 * {@link SerializedBundle} carries, without retaining the bytes.
 */
public record SerializedBundleFile(Path path, long byteLength, String resultHash) {
    public SerializedBundleFile {
        if (path == null) throw new IllegalArgumentException("path is required");
        if (byteLength < 0) throw new IllegalArgumentException("byteLength must not be negative");
        if (resultHash == null || !resultHash.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("resultHash must be a lowercase SHA-256 value");
    }
}
