package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.JsonNode;
import com.networknt.schema.Schema;
import com.networknt.schema.SpecificationVersion;
import java.io.InputStream;
import java.util.List;

/** Validator for the separate Stage 7 evidence schema (not Representation Schema 2.1). */
final class EvidenceSidecarSchema {
    private final Schema schema;

    EvidenceSidecarSchema() {
        InputStream stream = EvidenceSidecarSchema.class.getResourceAsStream(
                "/META-INF/mono2micro/stage-7/evidence-sidecar-v1.schema.json");
        if (stream == null) throw new IllegalStateException("Stage 7 evidence sidecar schema is missing");
        schema = com.networknt.schema.SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                .getSchema(stream);
    }

    void validate(JsonNode node) {
        List<String> errors = schema.validate(node).stream().map(Object::toString).sorted().toList();
        if (!errors.isEmpty()) throw new IllegalArgumentException("Evidence sidecar schema validation failed: " + errors);
    }
}
