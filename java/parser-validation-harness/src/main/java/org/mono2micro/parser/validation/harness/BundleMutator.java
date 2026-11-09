package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

public final class BundleMutator {
    private static final String DANGLING_TYPE = "type:" + "0".repeat(64);
    private static final String DANGLING_ROOT = "root:" + "0".repeat(64);

    public JsonNode mutate(JsonNode original, BundleMutation mutation) {
        ObjectNode copy = original.deepCopy();
        switch (mutation) {
            case CORRUPT_STABLE_IDENTITY -> object(copy.at("/entities/0"), mutation)
                    .put("semantic_key", "m2m-id-v1|corrupt=1:x");
            case DUPLICATE_STABLE_IDENTITY -> array(copy, "/entities", mutation)
                    .add(copy.at("/entities/0").deepCopy());
            case DELETE_REPOSITORY_PROVENANCE -> array(copy, "/repository_snapshots", mutation).removeAll();
            case CORRUPT_SOURCE_PROVENANCE -> object(copy.at("/source_files/0"), mutation)
                    .put("source_root_id", DANGLING_ROOT);
            case DELETE_REQUIRED_SPAN -> object(copy.at("/entities/0"), mutation).remove("span");
            case MOVE_SPAN_OUTSIDE_SOURCE -> object(object(copy.at("/entities/0"), mutation).path("span"), mutation)
                    .put("end_utf8_byte", copy.at("/source_files/0/canonical_utf8_length").asLong() + 1);
            case CORRUPT_EXACT_SLICE -> object(firstWith(copy.path("entities"), "exact_source_slice"), mutation)
                    .put("exact_source_slice", "corrupted-source-slice");
            case CORRUPT_ENTITY_OWNERSHIP -> object(firstWithValue(copy.path("entities"), "kind", "EXECUTABLE"), mutation)
                    .put("owner_id", DANGLING_TYPE);
            case CORRUPT_RELATION_SOURCE -> object(copy.at("/relations/0"), mutation).put("source_id", DANGLING_TYPE);
            case CORRUPT_RELATION_TARGET -> corruptRelationTarget(copy, mutation);
            case DELETE_RESOLUTION_EVIDENCE -> object(object(firstIncompleteResolution(copy.path("relations")), mutation)
                    .path("declared_target"), mutation).putArray("diagnostic_ids");
            case DELETE_REQUIRED_DIAGNOSTIC -> removeDiagnostic(copy, "M2M-MODE-DOWNGRADED", mutation);
            case CORRUPT_COVERAGE -> array(copy, "/coverage/events", mutation).remove(0);
            case CORRUPT_REQUESTED_ACHIEVED_MODE -> {
                ObjectNode analysis = object(copy.path("analysis"), mutation);
                analysis.put("requested_mode", "DEGRADED");
                analysis.put("achieved_mode", "FULL");
            }
            case DELETE_OCCURRENCE_RELATION -> array(copy, "/relations", mutation).remove(0);
            case CORRUPT_TYPE_KIND_NESTING -> object(firstWithValue(copy.path("java_types"), "nesting_kind", "MEMBER"), mutation)
                    .put("nesting_kind", "TOP_LEVEL");
            case CORRUPT_IMPLICITNESS -> {
                ObjectNode executable = object(firstWithValue(copy.path("executables"), "implicit", true), mutation);
                executable.put("implicit", false); executable.put("origin", "HANDWRITTEN");
            }
            case DELETE_ANNOTATION_PROVENANCE -> object(copy.at("/annotation_facts/0/member_values/0"), mutation)
                    .remove("origin");
            case CORRUPT_COMMENT_OWNERSHIP -> object(copy.at("/comment_facts/0"), mutation)
                    .put("containment_owner_id", DANGLING_TYPE);
            case CORRUPT_EXTENSION_REFERENCE -> object(copy.at("/entities/0"), mutation)
                    .putArray("extension_refs").add("extension:" + "0".repeat(64));
            case CORRUPT_EXECUTABLE_BODY_SPAN -> corruptExecutableBody(copy, mutation);
            case CORRUPT_DIAGNOSTIC_CATEGORY -> object(copy.at("/diagnostics/0"), mutation)
                    .put("category", "SOURCE");
            case DISAGREE_SITE_RELATION_TARGET -> disagreeSiteRelation(copy, mutation);
            case DUPLICATE_COVERAGE_TERMINALIZATION -> array(copy, "/coverage/events", mutation)
                    .add(copy.at("/coverage/events/0").deepCopy());
            case SILENT_ENTITY_LOSS -> silentlyRemoveAnonymousEntity(copy, mutation);
            case SILENT_RELATION_LOSS -> removeFirstInvocationRelation(copy, mutation);
            case SILENT_FIELD_LOSS -> silentlyRemoveField(copy, mutation);
            case CORRUPT_BUILD_EVIDENCE -> {
                ObjectNode unit = object(copy.at("/build_units/0"), mutation);
                unit.put("completeness_status", "INCOMPLETE");
                unit.putArray("diagnostic_ids");
            }
            case CORRUPT_FAMILY_REQUIREMENT_LINK -> object(copy.at("/fields/0"), mutation)
                    .putArray("requirement_refs").add("JPR-ANN-001");
        }
        return copy;
    }

    private void corruptExecutableBody(ObjectNode bundle, BundleMutation mutation) {
        JsonNode executable = firstWith(bundle.path("executables"), "body_span");
        ObjectNode value = object(executable, mutation);
        object(value.path("body_span"), mutation).put("end_utf8_byte",
                value.path("declaration_span").path("end_utf8_byte").asLong() + 1);
    }

    private void disagreeSiteRelation(ObjectNode bundle, BundleMutation mutation) {
        JsonNode relation = firstWithValue(bundle.path("relations"), "kind", "INVOKES_DECLARED");
        ObjectNode target = object(object(relation, mutation).path("target_reference"), mutation);
        target.removeAll();
        target.put("reference_kind", "UNRESOLVED");
        target.put("descriptor", "different()");
        target.put("expected_kind", "EXECUTABLE");
    }

    private void silentlyRemoveAnonymousEntity(ObjectNode bundle, BundleMutation mutation) {
        JsonNode type = firstWithValue(bundle.path("java_types"), "nesting_kind", "ANONYMOUS");
        String id = object(type, mutation).path("entity_id").asText();
        removeMatching(array(bundle, "/java_types", mutation), "entity_id", id);
        removeMatching(array(bundle, "/entities", mutation), "id", id);
        removeRelationTarget(array(bundle, "/relations", mutation), id);
    }

    private void silentlyRemoveField(ObjectNode bundle, BundleMutation mutation) {
        String id = object(bundle.at("/fields/0"), mutation).path("entity_id").asText();
        removeMatching(array(bundle, "/fields", mutation), "entity_id", id);
        removeMatching(array(bundle, "/entities", mutation), "id", id);
        removeRelationTarget(array(bundle, "/relations", mutation), id);
        for (JsonNode comment : bundle.path("comment_facts")) {
            ArrayNode adjacency = (ArrayNode) comment.path("adjacency_target_ids");
            for (int index = adjacency.size() - 1; index >= 0; index--)
                if (id.equals(adjacency.get(index).asText())) adjacency.remove(index);
        }
    }

    private void removeFirstInvocationRelation(ObjectNode bundle, BundleMutation mutation) {
        ArrayNode relations = array(bundle, "/relations", mutation);
        for (int index = 0; index < relations.size(); index++) {
            if ("INVOKES_DECLARED".equals(relations.get(index).path("kind").asText())) {
                relations.remove(index);
                return;
            }
        }
        throw unavailable(mutation);
    }

    private void removeRelationTarget(ArrayNode relations, String id) {
        for (int index = relations.size() - 1; index >= 0; index--)
            if (id.equals(relations.get(index).path("target_reference").path("stable_id").asText()))
                relations.remove(index);
    }

    private void removeMatching(ArrayNode array, String field, String value) {
        for (int index = array.size() - 1; index >= 0; index--)
            if (value.equals(array.get(index).path(field).asText())) array.remove(index);
    }

    private void corruptRelationTarget(ObjectNode bundle, BundleMutation mutation) {
        JsonNode relationNode = firstIncompleteResolution(bundle.path("relations"));
        ObjectNode relation = object(relationNode, mutation);
        ObjectNode target = object(relation.path("declared_target"), mutation);
        target.put("status", "RESOLVED_LOCAL");
        target.put("requested", true); target.put("attempted", true);
        target.putArray("candidates"); target.putArray("diagnostic_ids");
        ObjectNode reference = target.putObject("target");
        reference.put("reference_kind", "LOCAL"); reference.put("stable_id", DANGLING_TYPE);
        String siteId = relation.path("site_id").asText();
        for (JsonNode site : bundle.path("invocation_sites")) {
            if (site.path("id").asText().equals(siteId)) {
                ObjectNode siteTarget = object(object(site, mutation).path("declared_target"), mutation);
                siteTarget.setAll(target.deepCopy());
            }
        }
    }

    private void removeDiagnostic(ObjectNode bundle, String code, BundleMutation mutation) {
        ArrayNode diagnostics = array(bundle, "/diagnostics", mutation);
        for (int i = 0; i < diagnostics.size(); i++) {
            if (code.equals(diagnostics.get(i).path("code").asText())) { diagnostics.remove(i); return; }
        }
        throw unavailable(mutation);
    }

    private JsonNode firstIncompleteResolution(JsonNode relations) {
        for (JsonNode relation : relations) {
            String status = relation.path("declared_target").path("status").asText();
            if (java.util.Set.of("RECOVERED_PARTIAL", "AMBIGUOUS", "UNRESOLVED", "NOT_ATTEMPTED", "FAILED")
                    .contains(status)) return relation;
        }
        return null;
    }

    private JsonNode firstWith(JsonNode array, String field) {
        for (JsonNode node : array) if (node.has(field)) return node;
        return null;
    }

    private JsonNode firstWithValue(JsonNode array, String field, String value) {
        for (JsonNode node : array) if (value.equals(node.path(field).asText())) return node;
        return null;
    }

    private JsonNode firstWithValue(JsonNode array, String field, boolean value) {
        for (JsonNode node : array) if (node.has(field) && value == node.path(field).asBoolean()) return node;
        return null;
    }

    private ObjectNode object(JsonNode node, BundleMutation mutation) {
        if (node instanceof ObjectNode object) return object;
        throw unavailable(mutation);
    }

    private ArrayNode array(JsonNode root, String pointer, BundleMutation mutation) {
        JsonNode node = root.at(pointer);
        if (node instanceof ArrayNode array) return array;
        throw unavailable(mutation);
    }

    private IllegalArgumentException unavailable(BundleMutation mutation) {
        return new IllegalArgumentException("Mutation " + mutation + " is not applicable to this bundle");
    }
}
