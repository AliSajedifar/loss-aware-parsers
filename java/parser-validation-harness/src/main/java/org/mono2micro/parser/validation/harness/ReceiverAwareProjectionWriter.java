package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;

/** Deterministic, create-once JSONL writer for receiver-aware projections. */
public final class ReceiverAwareProjectionWriter {
    public static final List<String> FILE_NAMES = List.of(
            "receiver-dependencies.jsonl",
            "receiver-class-dependencies.jsonl",
            "receiver-package-dependencies.jsonl",
            "architectural-dependencies.jsonl",
            "architectural-class-dependencies.jsonl",
            "architectural-package-dependencies.jsonl");

    private final ObjectMapper json = new ObjectMapper()
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    public void writeCreateOnce(Path directory, ReceiverAwareProjection projection) throws IOException {
        Path root = directory.toAbsolutePath().normalize();
        Files.createDirectories(root);
        List<List<Map<String, Object>>> rows = List.of(
                projection.receiverDependencies(), projection.receiverClassDependencies(),
                projection.receiverPackageDependencies(), projection.architecturalDependencies(),
                projection.architecturalClassDependencies(), projection.architecturalPackageDependencies());
        for (int index = 0; index < FILE_NAMES.size(); index++)
            writeJsonLines(root.resolve(FILE_NAMES.get(index)), rows.get(index));
    }

    private void writeJsonLines(Path path, List<Map<String, Object>> rows) throws IOException {
        try (java.io.Writer output = Files.newBufferedWriter(path, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            for (Map<String, Object> row : rows) {
                output.write(json.writeValueAsString(row));
                output.write('\n');
            }
        }
    }
}
