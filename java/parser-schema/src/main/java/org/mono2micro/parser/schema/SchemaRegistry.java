package org.mono2micro.parser.schema;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public final class SchemaRegistry {
    public static final String VERSION = "2.1";
    public static final Set<String> SUPPORTED_VERSIONS = Set.of("1.0", "2.0", "2.1");
    public static final String ROOT_PATH = "/META-INF/mono2micro/schema/2.1/bundle.schema.json";

    public InputStream openRootSchema() {
        return openRootSchema(VERSION);
    }

    public InputStream openRootSchema(String version) {
        if (!SUPPORTED_VERSIONS.contains(version)) throw new IllegalArgumentException("Unsupported schema version: " + version);
        String path = "/META-INF/mono2micro/schema/" + version + "/bundle.schema.json";
        InputStream stream = SchemaRegistry.class.getResourceAsStream(path);
        return Objects.requireNonNull(stream, "Missing schema resource " + path);
    }

    public byte[] rootSchemaBytes() {
        try (InputStream stream = openRootSchema()) {
            return stream.readAllBytes();
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to read root schema", exception);
        }
    }

    public void verifyLock() {
        Map<String, String> expected = Map.of(
                "index.json", "dddea10989ade518275af7cee78bc09b64353d7d93fca7d253bcc079c88dc5f8",
                "1.0/bundle.schema.json", "b023252f086befe544a48066127ee1493069a4016221bff997eda2a9ae814907",
                "2.0/bundle.schema.json", "d87d55dbf606d50a3416fca394575e4b39abcf09667f9411795fd1b1260ee522",
                "2.1/bundle.schema.json", "00e1d75fcb1d4a9b90d382203aa81f82de18d4eee45b7862564d327e5ddb363a");
        String lock;
        try (InputStream stream = Objects.requireNonNull(SchemaRegistry.class.getResourceAsStream(
                "/META-INF/mono2micro/schema/schema-lock.json"), "schema-lock.json")) {
            lock = new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to read schema lock", exception);
        }
        for (var entry : expected.entrySet()) {
            if (!lock.contains("\"" + entry.getKey() + "\":\"" + entry.getValue() + "\""))
                throw new IllegalStateException("Schema lock entry missing: " + entry.getKey());
            String resource = "/META-INF/mono2micro/schema/" + entry.getKey();
            try (InputStream stream = Objects.requireNonNull(SchemaRegistry.class.getResourceAsStream(resource), resource)) {
                String actual = sha256(stream.readAllBytes());
                if (!actual.equals(entry.getValue())) throw new IllegalStateException("Schema lock mismatch: " + entry.getKey());
            } catch (IOException exception) {
                throw new IllegalStateException("Unable to verify schema lock", exception);
            }
        }
    }

    private String sha256(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
