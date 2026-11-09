package org.mono2micro.parser.serialization;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.schema.SchemaRegistry;
import org.mono2micro.parser.validation.SchemaValidator;

class RunScopedSchemaServiceTest {
    @Test void validInvalidValidAndInvalidValidHaveFreshTreesAndExactErrors() throws Exception {
        byte[] valid = Files.readAllBytes(fixture());
        ObjectNode invalid = (ObjectNode) new ObjectMapper().readTree(valid);
        invalid.put("native_ast", "forbidden");
        byte[] bad = new ObjectMapper().writeValueAsBytes(invalid);
        String expected = failure(new BundleSerializer(), bad);
        assertThat(expected).contains("native_ast");
        for (boolean invalidFirst : new boolean[] {false, true}) {
            BundleSerializer reused = new BundleSerializer();
            if (!invalidFirst) assertThat(reused.readValidated(valid))
                    .isEqualTo(new BundleSerializer().readValidated(valid));
            assertThat(failure(reused, bad)).isEqualTo(expected);
            JsonNode first = reused.readValidated(valid);
            assertThat(first).isEqualTo(new BundleSerializer().readValidated(valid));
            ((ObjectNode) first).put("native_ast", "caller mutation");
            assertThat(reused.readValidated(valid).has("native_ast")).isFalse();
            assertThat(cache(validator(reused))).hasSize(1);
        }
    }

    @Test void schemasStayPartitionedByVersionAndSeparateServiceLifetime() throws Exception {
        SchemaValidator reused = new SchemaValidator(new SchemaRegistry());
        ObjectNode tree = (ObjectNode) new ObjectMapper().readTree(Files.readAllBytes(fixture()));
        for (String version : new String[] {"2.1", "1.0", "2.0", "2.1", "unsupported", "1.0"}) {
            ((ObjectNode) tree.path("analysis")).put("schema_version", version);
            assertThat(reused.validate(tree).errors()).isEqualTo(
                    new SchemaValidator(new SchemaRegistry()).validate(tree).errors());
        }
        assertThat(cache(reused).keySet()).isEqualTo(java.util.Set.of("1.0", "2.0", "2.1"));
        SchemaValidator nextRun = validator(new BundleSerializer());
        assertThat(cache(nextRun)).isEmpty();
        assertThat(nextRun).isNotSameAs(reused);
    }

    private static String failure(BundleSerializer serializer, byte[] bytes) {
        return catchThrowable(() -> serializer.readValidated(bytes)).getMessage();
    }

    private static SchemaValidator validator(BundleSerializer serializer) throws Exception {
        var field = BundleSerializer.class.getDeclaredField("schemaValidator");
        field.setAccessible(true);
        return (SchemaValidator) field.get(serializer);
    }

    private static Map<?, ?> cache(SchemaValidator validator) throws Exception {
        var field = SchemaValidator.class.getDeclaredField("schemas");
        field.setAccessible(true);
        return (Map<?, ?>) field.get(validator);
    }

    private static Path fixture() {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("mvnw"))) root = root.getParent();
        if (root == null) throw new IllegalStateException("Repository fixture root unavailable");
        return root.resolve("fixtures/D04-profile-complete-neutral/generated/canonical-bundle-local-descriptors-v2.json");
    }
}
