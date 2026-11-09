package org.mono2micro.parser.validation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.representation.AnnotationRepresentationCoverage;
import org.mono2micro.parser.representation.JavaAnnotationOccurrenceExtension;

/** JSON-native reconstruction, independent of the typed projection builder. */
final class AnnotationRepresentationJsonValidator {
    private record Root(String id, String target, JsonNode span, JsonNode values, boolean defaultValue) { }
    List<String> validate(JsonNode bundle) {
        List<String> errors = new ArrayList<>();
        Map<String, JsonNode> targetSpans = new HashMap<>();
        bundle.path("entities").forEach(value -> targetSpans.put(value.path("id").asText(), value.path("span")));
        for (var extension : bundle.path("extensions")) if ("org.mono2micro.java.staticsemantics".equals(extension.path("namespace").asText()))
            extension.path("payload").path("declarations").forEach(value -> targetSpans.put(
                    value.path("id").asText(), "LOCAL".equals(value.path("kind").asText())
                            ? targetSpans.get(value.path("owner_id").asText()) : value.path("declaration_span")));
        for (var extension : bundle.path("extensions")) {
            if (!JavaAnnotationOccurrenceExtension.NAMESPACE.equals(extension.path("namespace").asText())
                    || !"1.1.0".equals(extension.path("version").asText())) continue;
            try {
                JsonNode payload = extension.path("payload");
                if (!AnnotationRepresentationCoverage.CONTRACT.equals(payload.path("representation_contract").asText()))
                    throw new IllegalArgumentException("Unknown annotation representation contract");
                String file = payload.path("source_file_id").asText();
                Map<String, ObjectNode> expected = new TreeMap<>();
                List<Root> roots = new ArrayList<>();
                for (var fact : bundle.path("annotation_facts")) if (file.equals(fact.path("file_id").asText())) {
                    roots.add(new Root(fact.path("id").asText(), fact.path("target_id").asText(), fact.path("span"), fact.path("member_values"), false));
                    add(expected, file, fact.path("span"), fact.path("exact_source_slice"), "BASE_RECORD", fact.path("id").asText(), fact.path("target_id").asText(), "", fact.path("member_values"));
                }
                for (var fact : payload.path("application_values")) {
                    roots.add(new Root(fact.path("id").asText(), fact.path("target_id").asText(), fact.path("span"), fact.path("member_values"), false));
                    add(expected, file, fact.path("span"), fact.path("exact_source_slice"), "TYPED_APPLICATION", fact.path("id").asText(), fact.path("target_id").asText(), "", fact.path("member_values"));
                }
                for (var fact : payload.path("default_values")) roots.add(new Root(fact.path("id").asText(),
                        fact.path("declaration_id").asText(), fact.path("declaration_span"),
                        JsonNodeFactory.instance.arrayNode().add(fact.path("value")), true));
                JsonNode terminals = payload.path("occurrence_terminals");
                for (var terminal : terminals) {
                    if (!"NESTED_ANNOTATION".equals(terminal.path("exact_kind").asText())) continue;
                    String target = terminal.path("target_id").asText();
                    String path = terminal.path("owner_suffix").asText();
                    var owners = roots.stream().filter(root -> root.target.equals(target)
                            && contains(root.span, terminal.path("span")) && selectsNested(root, path)).toList();
                    if (owners.size() != 1) throw new IllegalArgumentException("Nested annotation enclosing representation is absent or ambiguous");
                    Root root = owners.getFirst();
                    if (!path.startsWith("|")) throw new IllegalArgumentException("Nested annotation member path is absent");
                    JsonNode nested = at(root.values, path.substring(1), root.defaultValue);
                    if (!"NESTED_ANNOTATION".equals(nested.path("kind").asText()))
                        throw new IllegalArgumentException("Nested annotation path selects the wrong value");
                    for (var member : nested.path("member_values")) if ("EXPLICIT".equals(member.path("origin").asText())) {
                        List<JsonNode> children = new ArrayList<>();
                        for (var child : terminals) if (target.equals(child.path("target_id").asText())
                                && (path + "." + member.path("member_name").asText()).equals(child.path("owner_suffix").asText())
                                && "annotation.value".equals(child.path("family").asText())
                                && contains(terminal.path("span"), child.path("span"))) children.add(child);
                        if (children.size() != 1 || !children.getFirst().path("exact_source_slice").equals(member.path("raw_expression")))
                            throw new IllegalArgumentException("Nested annotation value span/order disagrees with member path");
                    }
                    add(expected, file, terminal.path("span"), terminal.path("exact_source_slice"), "NESTED_VALUE", root.id, target, path, nested.path("member_values"));
                }
                var rows = JsonNodeFactory.instance.arrayNode();
                for (var row : expected.values()) {
                    List<JsonNode> refs = new ArrayList<>(); row.path("representations").forEach(refs::add);
                    refs.sort(Comparator.comparing(ref -> ref.path("view").asText() + ref.path("representation_id").asText()
                            + ref.path("target_id").asText() + ref.path("member_path").asText()));
                    var array = row.putArray("representations"); refs.forEach(array::add); rows.add(row);
                    for (var ref : refs) if (!"NESTED_VALUE".equals(ref.path("view").asText())
                            && !contains(targetSpans.get(ref.path("target_id").asText()), row.path("span")))
                        throw new IllegalArgumentException("Annotation representation target span does not own its application");
                }
                if (!rows.equals(payload.path("representation_coverage"))) errors.add("Annotation representation coverage does not close");
            } catch (RuntimeException invalid) { errors.add("Annotation representation coverage is invalid: " + invalid.getMessage()); }
        }
        return errors;
    }
    private void add(Map<String, ObjectNode> rows, String file, JsonNode span, JsonNode slice,
            String view, String id, String target, String path, JsonNode values) {
        if (!span.isObject() || !slice.isTextual()) throw new IllegalArgumentException("Annotation representation source evidence is absent");
        String key = Hashing.sha256Hex(AnnotationRepresentationCoverage.CONTRACT + "\n" + file + "\n"
                + span.path("start_utf8_byte").asLong() + ":" + span.path("end_utf8_byte").asLong());
        ObjectNode row = rows.computeIfAbsent(key, ignored -> {
            var value = JsonNodeFactory.instance.objectNode(); value.put("candidate_key", key);
            value.set("span", span); value.set("exact_source_slice", slice);
            value.put("base_view_available", false); value.putArray("representations"); return value;
        });
        if (view.equals("BASE_RECORD")) row.put("base_view_available", true);
        var ref = JsonNodeFactory.instance.objectNode(); ref.put("view", view); ref.put("representation_id", id);
        ref.put("target_id", target); ref.put("member_path", path);
        ref.put("value_digest", Hashing.sha256Hex("annotation-member-values-v1\n" + members(values)));
        for (var present : row.path("representations")) if (present.equals(ref))
            throw new IllegalArgumentException("Duplicate annotation representation path");
        row.withArray("representations").add(ref);
    }
    private boolean selectsNested(Root root, String path) {
        if (!path.startsWith("|")) return false;
        try { return "NESTED_ANNOTATION".equals(at(root.values, path.substring(1), root.defaultValue).path("kind").asText()); }
        catch (IllegalArgumentException missing) { return false; }
    }

    private String members(JsonNode values) {
        List<String> members = new ArrayList<>();
        for (var value : values) members.add(part(value.path("member_name")) + part(value.path("value_kind"))
                + part(value.path("origin")) + part(value.path("raw_expression")) + normalized(value.path("normalized_value")));
        return org.mono2micro.parser.contract.M2mCanonical.list(members);
    }
    private String part(JsonNode value) { return value.isMissingNode() || value.isNull() ? "null;" : part(value.asText()); }
    private String part(String value) { return org.mono2micro.parser.contract.M2mCanonical.segment("v", value); }
    private String normalized(JsonNode value) {
        String kind = value.path("kind").asText();
        return switch (kind) {
            case "LITERAL" -> part(kind) + part(value.path("literal_kind")) + part(value.path("canonical_value"));
            case "ARRAY" -> {
                List<String> elements = new ArrayList<>(); value.path("elements").forEach(item -> elements.add(normalized(item)));
                yield part(kind) + org.mono2micro.parser.contract.M2mCanonical.list(elements);
            }
            case "NESTED_ANNOTATION" -> part(kind) + members(value.path("member_values"));
            case "ENUM_CONSTANT" -> part(kind) + part(value.path("constant_name"));
            case "CLASS_LITERAL" -> part(kind);
            case "CONSTANT" -> part(kind) + normalized(value.path("value"));
            default -> throw new IllegalArgumentException("Unknown normalized annotation value kind");
        };
    }

    private JsonNode at(JsonNode values, String path, boolean defaultValue) {
        int end = 0; while (end < path.length() && Character.isJavaIdentifierPart(path.charAt(end))) end++;
        String member = path.substring(0, end); List<JsonNode> matches = new ArrayList<>();
        for (var value : values) if ((defaultValue && member.equals("default")) || member.equals(value.path("member_name").asText())) matches.add(value);
        if (matches.size() != 1) throw new IllegalArgumentException("Annotation member path is absent or ambiguous");
        JsonNode value = matches.getFirst().path("normalized_value"); String tail = path.substring(end);
        while (!tail.isEmpty()) {
            if (tail.charAt(0) == '[') {
                int close = tail.indexOf(']');
                if (!"ARRAY".equals(value.path("kind").asText()) || close < 2) throw new IllegalArgumentException("Annotation array path is invalid");
                int index = Integer.parseInt(tail.substring(1, close)); value = value.path("elements").path(index);
                if (value.isMissingNode()) throw new IllegalArgumentException("Annotation array path is outside its value");
                tail = tail.substring(close + 1);
            } else if (tail.charAt(0) == '.' && "NESTED_ANNOTATION".equals(value.path("kind").asText()))
                return at(value.path("member_values"), tail.substring(1), false);
            else throw new IllegalArgumentException("Annotation member path is invalid");
        }
        return value;
    }
    private boolean contains(JsonNode outer, JsonNode inner) {
        return outer != null && outer.isObject() && inner.isObject()
                && outer.path("file_id").equals(inner.path("file_id"))
                && outer.path("start_utf8_byte").asLong() <= inner.path("start_utf8_byte").asLong()
                && outer.path("end_utf8_byte").asLong() >= inner.path("end_utf8_byte").asLong();
    }
}
