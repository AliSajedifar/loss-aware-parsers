package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.representation.JavaAnnotationOccurrenceExtension;
import org.mono2micro.parser.validation.JavaStaticSemanticsSchemaContract;

class JavaExtensionNamespaceRevalidationTest {
    @Test void mixedJavaNamespacesRetainBothStrictContracts() throws Exception {
        JsonNode canonical = fixture();
        assertThat(ExtensionNamespaceValidationFixture.validateExtensionPayloads(canonical,
                JavaStaticSemanticsSchemaContract.loadBundledFinal(), "neutral")).hasSize(3);
        ObjectNode brokenAnnotation = (ObjectNode) canonical.deepCopy();
        payload(brokenAnnotation, JavaAnnotationOccurrenceExtension.NAMESPACE).remove("occurrence_terminals");
        assertRejected(brokenAnnotation);
        ObjectNode brokenStatic = (ObjectNode) canonical.deepCopy();
        payload(brokenStatic, "org.mono2micro.java.staticsemantics").put("schema_version", "obsolete");
        assertRejected(brokenStatic);
        ObjectNode missingAnnotation = (ObjectNode) canonical.deepCopy();
        var wrappers = (com.fasterxml.jackson.databind.node.ArrayNode) missingAnnotation.path("extensions");
        for (int i=wrappers.size()-1;i>=0;i--)
            if (JavaAnnotationOccurrenceExtension.NAMESPACE.equals(wrappers.get(i).path("namespace").asText())) wrappers.remove(i);
        assertRejected(missingAnnotation);
    }
    private static void assertRejected(JsonNode canonical) {
        assertThatThrownBy(() -> ExtensionNamespaceValidationFixture.validateExtensionPayloads(canonical,
                JavaStaticSemanticsSchemaContract.loadBundledFinal(), "neutral"))
                .isInstanceOf(IllegalArgumentException.class);
    }
    private static ObjectNode payload(JsonNode canonical, String namespace) {
        for (JsonNode wrapper : canonical.path("extensions"))
            if (namespace.equals(wrapper.path("namespace").asText())) return (ObjectNode) wrapper.path("payload");
        throw new AssertionError("Missing test wrapper");
    }
    private static JsonNode fixture() throws Exception {
        return new ObjectMapper().readTree(Path.of(
                "../fixtures/D04-profile-complete-neutral/generated/canonical-bundle-local-descriptors-v2.json").toFile());
    }
}
