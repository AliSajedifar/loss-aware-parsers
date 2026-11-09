package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Create-once writer. An existing evidence path is never replaced or silently updated. */
public final class EvidenceSidecarWriter {
    private final ObjectMapper mapper = mapper();
    private final EvidenceSidecarSchema schema = new EvidenceSidecarSchema();

    public void writeNew(Path path, EvidenceSidecar sidecar) throws IOException {
        var tree = mapper.valueToTree(sidecar);
        schema.validate(tree);
        byte[] bytes = mapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(tree);
        Path normalized = path.toAbsolutePath().normalize();
        Path parent = normalized.getParent();
        if (parent != null) Files.createDirectories(parent);
        Files.write(normalized, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    static ObjectMapper mapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
        mapper.setSerializationInclusion(JsonInclude.Include.ALWAYS);
        mapper.enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
        mapper.enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY);
        return mapper;
    }
}
