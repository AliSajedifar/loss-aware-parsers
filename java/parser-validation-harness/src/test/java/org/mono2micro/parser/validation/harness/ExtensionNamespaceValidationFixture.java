package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.util.ArrayList;
import java.util.List;
import org.mono2micro.parser.representation.JavaStaticSemanticsExtension;
import org.mono2micro.parser.validation.JavaStaticSemanticsJsonValidator;
import org.mono2micro.parser.validation.JavaStaticSemanticsSchemaContract;

/** Original strict namespace helper retained without the historical publication replay CLI. */
final class ExtensionNamespaceValidationFixture {
    private static final ObjectMapper TYPED = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    static List<JavaStaticSemanticsExtension> validateExtensionPayloads(JsonNode canonical,
            JavaStaticSemanticsSchemaContract.LoadedContract schema, String executionId) throws Exception {
        new JavaStaticSemanticsJsonValidator().validate(canonical).throwIfInvalid();
        new org.mono2micro.parser.validation.JavaAnnotationOccurrenceJsonValidator()
                .validate(canonical).throwIfInvalid();
        List<JavaStaticSemanticsExtension> result = new ArrayList<>();
        for (JsonNode wrapper : array(canonical.get("extensions"), executionId + " extensions")) {
            String namespace = wrapper.path("namespace").asText();
            if (org.mono2micro.parser.representation.JavaAnnotationOccurrenceExtension.NAMESPACE.equals(namespace))
                continue; // Fully validated above, including its independent occurrence census.
            require("org.mono2micro.java.staticsemantics".equals(namespace),
                    executionId + " unsupported Java extension namespace: " + namespace);
            JsonNode payload = wrapper.path("payload");
            List<String> errors = schema.schema().validate(payload).stream()
                    .map(Object::toString).sorted().toList();
            require(errors.isEmpty(), executionId + " schema-r2 errors: " + errors);
            result.add(TYPED.treeToValue(payload, JavaStaticSemanticsExtension.class));
        }
        require(!result.isEmpty(), executionId + " lacks static-semantics payloads");
        return List.copyOf(result);
    }

    private static ArrayNode array(JsonNode value, String label) {
        require(value != null && value.isArray(), label + " is not an array");
        return (ArrayNode) value;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }

}
