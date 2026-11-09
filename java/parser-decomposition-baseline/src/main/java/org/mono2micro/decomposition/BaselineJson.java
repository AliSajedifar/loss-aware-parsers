package org.mono2micro.decomposition;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

final class BaselineJson {
    static final ObjectMapper JSON = new ObjectMapper()
            .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .disable(JsonGenerator.Feature.AUTO_CLOSE_TARGET);

    private BaselineJson() {}

    static List<JsonNode> readJsonLines(Path path) throws IOException {
        // Reads one line at a time; retaining every line of a large payload as a String list
        // before parsing doubled the peak footprint of reading it.
        List<JsonNode> rows = new ArrayList<>();
        int number = 0;
        try (java.io.BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                number++;
                if (line.isBlank()) continue;
                try {
                    rows.add(JSON.readTree(line));
                } catch (IOException exception) {
                    throw new IllegalArgumentException("Invalid JSONL at " + path + ":" + number, exception);
                }
            }
        }
        return List.copyOf(rows);
    }

    static void forEachJsonLine(Path path, JsonLineConsumer consumer) throws IOException {
        int number = 0;
        try (java.io.BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                number++;
                if (line.isBlank()) continue;
                try {
                    consumer.accept(JSON.readTree(line));
                } catch (IOException exception) {
                    throw new IllegalArgumentException("Invalid JSONL at " + path + ":" + number, exception);
                }
            }
        }
    }

    @FunctionalInterface
    interface JsonLineConsumer {
        void accept(JsonNode row);
    }

    static void writePrettyCreateOnce(Path path, Object value) throws IOException {
        // Streams the document instead of materialising its complete byte[] in heap; the emitted
        // bytes are identical to writeValueAsBytes for the same value.
        try (OutputStream output = Files.newOutputStream(path,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            JSON.writerWithDefaultPrettyPrinter().writeValue(output, value);
        }
    }

    static void writeJsonLinesCreateOnce(Path path, List<?> values) throws IOException {
        // Streams one record at a time; retaining the whole file as a StringBuilder exhausted the
        // heap on large subjects. Each line and separator is byte-identical to the buffered form.
        try (Writer output = Files.newBufferedWriter(path, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            for (Object value : values) {
                output.write(JSON.writeValueAsString(value));
                output.write('\n');
            }
        }
    }

    static String sha256(Path path) throws IOException {
        // Digests incrementally so files larger than the maximum byte[] length stay hashable.
        MessageDigest digest = sha256Digest();
        try (InputStream input = Files.newInputStream(path)) {
            byte[] buffer = new byte[1 << 16];
            int read;
            while ((read = input.read(buffer)) != -1) digest.update(buffer, 0, read);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    static String sha256(byte[] bytes) {
        return HexFormat.of().formatHex(sha256Digest().digest(bytes));
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static String stableHash(Iterable<String> values) {
        StringBuilder canonical = new StringBuilder();
        for (String value : values) canonical.append(value.length()).append(':').append(value).append('\n');
        return sha256(canonical.toString().getBytes(StandardCharsets.UTF_8));
    }

    static String executableHash(Class<?> owner) throws Exception {
        Path location = Path.of(owner.getProtectionDomain().getCodeSource().getLocation().toURI());
        if (Files.isRegularFile(location)) return sha256(location);
        List<Path> classes;
        try (var walk = Files.walk(location)) {
            classes = walk.filter(Files::isRegularFile)
                    .filter(file -> file.toString().endsWith(".class"))
                    .sorted(Comparator.comparing(file -> location.relativize(file).toString().replace('\\', '/')))
                    .toList();
        }
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (Path file : classes) {
            String relative = location.relativize(file).toString().replace('\\', '/');
            digest.update(relative.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(Files.readAllBytes(file));
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
