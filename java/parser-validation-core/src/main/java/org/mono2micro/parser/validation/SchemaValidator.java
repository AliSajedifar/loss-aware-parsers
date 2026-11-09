package org.mono2micro.parser.validation;

import com.fasterxml.jackson.databind.JsonNode;
import com.networknt.schema.Schema;
import com.networknt.schema.SpecificationVersion;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.mono2micro.parser.schema.SchemaRegistry;

public final class SchemaValidator {
    private final SchemaRegistry registry;
    private final Map<String, Schema> schemas = new HashMap<>();
    private final com.networknt.schema.SchemaRegistry networknt;

    public SchemaValidator(SchemaRegistry registry) {
        this.registry = registry;
        this.networknt = com.networknt.schema.SchemaRegistry
                .withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
    }

    public ValidationReport validate(JsonNode node) {
        List<String> errors = new ArrayList<>();
        String version = node.path("analysis").path("schema_version").asText();
        if (!SchemaRegistry.SUPPORTED_VERSIONS.contains(version)) {
            errors.add("Unsupported schema version: " + version);
            return new ValidationReport(errors);
        }
        Schema schema = schemas.computeIfAbsent(version,
                value -> networknt.getSchema(registry.openRootSchema(value)));
        schema.validate(node).forEach(error -> errors.add(error.toString()));
        rejectNativePayloadNames(node, "", errors);
        return new ValidationReport(errors);
    }

    private void rejectNativePayloadNames(JsonNode node, String path, List<String> errors) {
        if (node.isObject()) {
            node.fields().forEachRemaining(entry -> {
                String key = entry.getKey().toLowerCase(java.util.Locale.ROOT);
                if (key.equals("native_id") || key.equals("native_ast") || key.equals("binding_key")
                        || key.equals("native_handle")) errors.add(path + "/" + entry.getKey() + " is prohibited");
                rejectNativePayloadNames(entry.getValue(), path + "/" + entry.getKey(), errors);
            });
        } else if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) rejectNativePayloadNames(node.get(i), path + "/" + i, errors);
        }
    }
}
