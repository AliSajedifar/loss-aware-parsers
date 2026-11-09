package org.mono2micro.parser.serialization;

import com.fasterxml.jackson.databind.JsonNode;

/** A readback-validated canonical bundle and the digest accumulated while reading it. */
public record ValidatedBundleFile(JsonNode document, long byteLength, String sha256) {
    public ValidatedBundleFile {
        if (document == null) throw new IllegalArgumentException("document is required");
        if (byteLength < 0) throw new IllegalArgumentException("byteLength must not be negative");
        if (sha256 == null || !sha256.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("sha256 must be a lowercase SHA-256 value");
    }
}
