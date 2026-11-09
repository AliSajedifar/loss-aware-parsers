package org.mono2micro.parser.validation;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.representation.EntityRecord;
import org.mono2micro.parser.representation.EnumAnnotationValue;

class JavaEnumResolutionOwnerValidationTest {
    private static final String ENUM_TYPE = "type:" + "1".repeat(64);
    private static final String WRONG_OWNER = "type:" + "2".repeat(64);
    private static final String CONSTANT = "field:" + "3".repeat(64);
    private static final String FILE = "file:" + "4".repeat(64);

    @Test void typedValidatorsRejectSameDescriptorLocalFieldWithWrongCanonicalOwner()
            throws Exception {
        SymbolReference.Local enumType = new SymbolReference.Local(ENUM_TYPE, "sample.Mode");
        SymbolReference.Local deceptiveConstant = new SymbolReference.Local(
                CONSTANT, "sample.Mode.FAST");
        EnumAnnotationValue normalized = new EnumAnnotationValue(enumType, "FAST");
        Map<String, EntityRecord> validEntities = Map.of(
                ENUM_TYPE, entity(ENUM_TYPE, "TYPE", "Mode", null),
                CONSTANT, entity(CONSTANT, "FIELD", "FAST", ENUM_TYPE));
        Map<String, EntityRecord> entities = Map.of(
                ENUM_TYPE, entity(ENUM_TYPE, "TYPE", "Mode", null),
                WRONG_OWNER, entity(WRONG_OWNER, "TYPE", "Other", null),
                CONSTANT, entity(CONSTANT, "FIELD", "FAST", WRONG_OWNER));

        assertThat(invokeTyped(new JavaStaticSemanticsTypedValidator(),
                deceptiveConstant, normalized, validEntities)).isTrue();
        assertThat(invokeTyped(new JavaAnnotationOccurrenceTypedValidator(),
                deceptiveConstant, normalized, validEntities)).isTrue();
        assertThat(invokeTyped(new JavaStaticSemanticsTypedValidator(),
                deceptiveConstant, normalized, entities)).isFalse();
        assertThat(invokeTyped(new JavaAnnotationOccurrenceTypedValidator(),
                deceptiveConstant, normalized, entities)).isFalse();
    }

    @Test void jsonValidatorsRejectSameDescriptorLocalFieldWithWrongCanonicalOwner()
            throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode enumType = localReference(mapper, ENUM_TYPE, "sample.Mode");
        ObjectNode deceptiveConstant = localReference(
                mapper, CONSTANT, "sample.Mode.FAST");
        ObjectNode normalized = mapper.createObjectNode();
        normalized.put("kind", "ENUM_CONSTANT");
        normalized.set("enum_type", enumType);
        normalized.put("constant_name", "FAST");
        Map<String, JsonNode> validEntities = Map.of(
                ENUM_TYPE, jsonEntity(mapper, ENUM_TYPE, "TYPE", "Mode", null),
                CONSTANT, jsonEntity(mapper, CONSTANT, "FIELD", "FAST", ENUM_TYPE));
        Map<String, JsonNode> entities = Map.of(
                ENUM_TYPE, jsonEntity(mapper, ENUM_TYPE, "TYPE", "Mode", null),
                WRONG_OWNER, jsonEntity(mapper, WRONG_OWNER, "TYPE", "Other", null),
                CONSTANT, jsonEntity(mapper, CONSTANT, "FIELD", "FAST", WRONG_OWNER));

        assertThat(invokeJson(new JavaStaticSemanticsJsonValidator(),
                deceptiveConstant, normalized, validEntities)).isTrue();
        assertThat(invokeJson(new JavaAnnotationOccurrenceJsonValidator(),
                deceptiveConstant, normalized, validEntities)).isTrue();
        assertThat(invokeJson(new JavaStaticSemanticsJsonValidator(),
                deceptiveConstant, normalized, entities)).isFalse();
        assertThat(invokeJson(new JavaAnnotationOccurrenceJsonValidator(),
                deceptiveConstant, normalized, entities)).isFalse();
    }

    private boolean invokeTyped(
            Object validator, SymbolReference actual, EnumAnnotationValue normalized,
            Map<String, EntityRecord> entities) throws Exception {
        Method method = validator.getClass().getDeclaredMethod(
                "enumResolutionConsistent", SymbolReference.class,
                EnumAnnotationValue.class, Map.class);
        method.setAccessible(true);
        return (boolean) method.invoke(validator, actual, normalized, entities);
    }

    private boolean invokeJson(
            Object validator, JsonNode actual, JsonNode normalized,
            Map<String, JsonNode> entities) throws Exception {
        Method method = validator.getClass().getDeclaredMethod(
                "enumResolutionConsistent", JsonNode.class, JsonNode.class, Map.class);
        method.setAccessible(true);
        return (boolean) method.invoke(validator, actual, normalized, entities);
    }

    private EntityRecord entity(
            String id, String kind, String name, String ownerId) {
        return new EntityRecord(id, "semantic-key-" + id, kind, name,
                "sample." + name, null, ownerId, FILE, null, null,
                "SOURCE", "INCLUDED", List.of(), List.of());
    }

    private ObjectNode localReference(
            ObjectMapper mapper, String stableId, String descriptor) {
        ObjectNode reference = mapper.createObjectNode();
        reference.put("reference_kind", "LOCAL");
        reference.put("stable_id", stableId);
        reference.put("descriptor", descriptor);
        return reference;
    }

    private ObjectNode jsonEntity(
            ObjectMapper mapper, String id, String kind, String name, String ownerId) {
        ObjectNode entity = mapper.createObjectNode();
        entity.put("id", id);
        entity.put("kind", kind);
        entity.put("name", name);
        if (ownerId == null) entity.putNull("owner_id");
        else entity.put("owner_id", ownerId);
        return entity;
    }
}
