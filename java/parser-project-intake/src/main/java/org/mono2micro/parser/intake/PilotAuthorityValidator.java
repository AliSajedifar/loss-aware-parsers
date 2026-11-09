package org.mono2micro.parser.intake;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import org.mono2micro.parser.contract.Hashing;

/** Generic executable-authority seal verifier. The seal hashes canonical JSON excluding authority_seal. */
public final class PilotAuthorityValidator {
    private final ObjectMapper yaml = new ObjectMapper(YAMLFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());
    private final ObjectMapper canonical = new ObjectMapper()
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    public Validation validate(Path authority) throws IOException {
        JsonNode root = yaml.readTree(Files.readAllBytes(authority));
        List<String> errors = new ArrayList<>();
        if (!root.isObject()) errors.add("Authority root must be an object");
        if (!"SEALED_EXECUTABLE".equals(root.path("status").asText()))
            errors.add("status must be SEALED_EXECUTABLE");
        if (!"ALLOW".equals(root.path("execution_gate").path("decision").asText()))
            errors.add("execution_gate.decision must be ALLOW");
        if (!root.path("execution_gate").path("blockers").isArray()
                || !root.path("execution_gate").path("blockers").isEmpty())
            errors.add("execution_gate.blockers must be an empty array");
        placeholders(root, "", errors);
        String expected = root.path("authority_seal").path("payload_sha256").asText();
        if (!expected.matches("[0-9a-f]{64}")) errors.add("authority_seal.payload_sha256 must be SHA-256");
        String actual = payloadHash(root);
        if (!expected.equals(actual)) errors.add("authority seal hash mismatch");
        return new Validation(errors.isEmpty(), actual, List.copyOf(errors));
    }

    public String payloadHash(Path authority) throws IOException {
        return payloadHash(yaml.readTree(Files.readAllBytes(authority)));
    }

    public String payloadHash(JsonNode root) throws IOException {
        JsonNode copy = root.deepCopy();
        if (copy instanceof ObjectNode object) object.remove("authority_seal");
        return Hashing.sha256Hex(canonical.writeValueAsBytes(sorted(copy)));
    }

    private JsonNode sorted(JsonNode node) {
        if (node.isObject()) {
            ObjectNode result = canonical.createObjectNode();
            TreeMap<String, JsonNode> fields = new TreeMap<>();
            node.fields().forEachRemaining(field -> fields.put(field.getKey(), field.getValue()));
            fields.forEach((key, value) -> result.set(key, sorted(value)));
            return result;
        }
        if (node.isArray()) {
            ArrayNode result = canonical.createArrayNode();
            node.forEach(value -> result.add(sorted(value)));
            return result;
        }
        return node.deepCopy();
    }

    private void placeholders(JsonNode node, String path, List<String> errors) {
        if (node.isTextual()) {
            String value = node.asText();
            if (value.contains("REQUIRED_BEFORE") || value.contains("REQUIRED_EXACT")
                    || value.contains("REQUIRED_CLEAN") || value.startsWith("DRAFT_"))
                errors.add("Unresolved placeholder at " + path + ": " + value);
            return;
        }
        if (node.isObject()) {
            node.fields().forEachRemaining(field -> placeholders(field.getValue(),
                    path + "/" + field.getKey(), errors));
        } else if (node.isArray()) {
            for (int index = 0; index < node.size(); index++) placeholders(node.get(index), path + "/" + index, errors);
        }
    }

    public record Validation(boolean valid, String actualPayloadSha256, List<String> errors) { }
}
