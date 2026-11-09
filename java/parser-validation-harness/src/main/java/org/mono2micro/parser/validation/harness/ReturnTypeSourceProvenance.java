package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

/** Independently replays source-backed executable return-type syntax from canonical source bytes. */
final class ReturnTypeSourceProvenance {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Map<String, SourceRecord> sources;
    private final Map<String, ExecutableRecord> executables;

    private ReturnTypeSourceProvenance(Map<String, SourceRecord> sources,
                                       Map<String, ExecutableRecord> executables) {
        this.sources = Map.copyOf(sources);
        this.executables = Map.copyOf(executables);
    }

    static ReturnTypeSourceProvenance from(JsonNode canonical) {
        Map<String, SourceRecord> sources = new HashMap<>();
        canonical.path("source_files").forEach(node -> {
            SourceRecord source = SourceRecord.from(node);
            putUnique(sources, source.fileId(), source, "source file");
        });
        Map<String, ExecutableRecord> executables = new HashMap<>();
        canonical.path("executables").forEach(node -> {
            ExecutableRecord executable = ExecutableRecord.from(node);
            putUnique(executables, executable.entityId(), executable, "executable");
        });
        return new ReturnTypeSourceProvenance(sources, executables);
    }

    static ReturnTypeSourceProvenance from(Path canonical) throws IOException {
        Map<String, SourceRecord> sources = new HashMap<>();
        Map<String, ExecutableRecord> executables = new HashMap<>();
        try (var input = Files.newInputStream(canonical);
             JsonParser parser = new JsonFactory().createParser(input)) {
            require(parser.nextToken() == JsonToken.START_OBJECT, "canonical root is not an object");
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                require(parser.currentToken() == JsonToken.FIELD_NAME, "canonical root field is malformed");
                String field = parser.currentName();
                JsonToken value = parser.nextToken();
                if ((field.equals("source_files") || field.equals("executables"))
                        && value == JsonToken.START_ARRAY) {
                    while (parser.nextToken() != JsonToken.END_ARRAY) {
                        JsonNode node = JSON.readTree(parser);
                        if (field.equals("source_files")) {
                            SourceRecord source = SourceRecord.from(node);
                            putUnique(sources, source.fileId(), source, "source file");
                        } else {
                            ExecutableRecord executable = ExecutableRecord.from(node);
                            putUnique(executables, executable.entityId(), executable, "executable");
                        }
                    }
                } else {
                    parser.skipChildren();
                }
            }
        }
        return new ReturnTypeSourceProvenance(sources, executables);
    }

    Set<JsonNode> verifyRoot(JsonNode canonical) {
        Set<JsonNode> verified = identitySet();
        verifySourceBackedLexical(canonical, verified);
        JsonNode extensions = canonical.path("extensions");
        if (extensions.isArray()) extensions.forEach(extension -> verifyExtension(extension, verified));
        return verified;
    }

    Set<JsonNode> verifyNode(JsonNode node, boolean extension) {
        Set<JsonNode> verified = identitySet();
        verifySourceBackedLexical(node, verified);
        if (extension) verifyExtension(node, verified);
        return verified;
    }

    private void verifySourceBackedLexical(JsonNode node, Set<JsonNode> verified) {
        if (node.isObject()) {
            JsonNode exactSlice = node.get("exact_source_slice");
            if (exactSlice != null && !exactSlice.isNull()) {
                require(exactSlice.isTextual(), "exact_source_slice is not textual");
                JsonNode spanNode = node.get("span");
                if (spanNode == null || spanNode.isNull()) spanNode = node.get("declaration_span");
                Span span = Span.from(spanNode, "source-backed lexical span");
                SourceRecord source = sources.get(span.fileId());
                require(source != null, "source-backed lexical span references an absent source file");
                byte[] expected = exactSlice.asText().getBytes(StandardCharsets.UTF_8);
                require(Arrays.equals(expected, source.sliceOriginal(span, "source-backed lexical")),
                        "exact_source_slice does not replay from the exact original-byte span");
                require(Arrays.equals(expected, source.sliceCanonicalUtf8(span, "source-backed lexical")),
                        "exact_source_slice does not replay from the exact UTF-8 span");
                verified.add(exactSlice);
                verifyEqualSourceField(node, exactSlice, "raw_text", true, verified);
                verifyEqualSourceField(node, exactSlice, "requested_target", false, verified);
            }
            node.forEach(child -> verifySourceBackedLexical(child, verified));
        } else if (node.isArray()) {
            node.forEach(child -> verifySourceBackedLexical(child, verified));
        }
    }

    private void verifyEqualSourceField(JsonNode node, JsonNode exactSlice, String field,
                                        boolean equalityRequired, Set<JsonNode> verified) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) return;
        require(value.isTextual(), field + " is not textual");
        if (value.asText().equals(exactSlice.asText())) verified.add(value);
        else require(!equalityRequired, field + " differs from its exact_source_slice");
    }

    private void verifyExtension(JsonNode extension, Set<JsonNode> verified) {
        JsonNode declarations = extension.at("/payload/declarations");
        if (!declarations.isArray()) return;
        declarations.forEach(declaration -> verifyDeclaration(declaration, verified));
    }

    private void verifyDeclaration(JsonNode declaration, Set<JsonNode> verified) {
        if (!"EXECUTABLE_DETAIL".equals(text(declaration, "kind", false))) return;
        String baseEntityId = text(declaration, "base_entity_id", true);
        ExecutableRecord executable = executables.get(baseEntityId);
        require(executable != null, "return-type declaration has no canonical executable owner");
        require(executable.ownerTypeId().equals(text(declaration, "owner_id", true)),
                "return-type declaration owner differs from its canonical executable");
        require(Set.of("METHOD", "CONSTRUCTOR", "STATIC_INITIALIZER", "INSTANCE_INITIALIZER")
                        .contains(executable.kind()),
                "return-type declaration has an invalid executable kind");

        JsonNode syntaxNode = declaration.get("return_type_syntax");
        JsonNode spanNode = declaration.get("return_type_span");
        boolean syntaxPresent = syntaxNode != null && !syntaxNode.isNull();
        boolean spanPresent = spanNode != null && !spanNode.isNull();
        require(syntaxPresent == spanPresent, "return_type_syntax and return_type_span are not paired");
        if (!syntaxPresent) return;

        require("METHOD".equals(executable.kind()) && !executable.implicit()
                        && !declaration.path("implicit").asBoolean(),
                "return_type_syntax is not owned by an explicit declared method");
        require(syntaxNode.isTextual() && !syntaxNode.asText().isBlank(),
                "return_type_syntax is not a non-empty lexical value");
        Span declarationSpan = Span.from(declaration.get("declaration_span"), "declaration_span");
        Span nameSpan = Span.from(declaration.get("name_span"), "name_span");
        Span returnSpan = Span.from(spanNode, "return_type_span");
        require(declarationSpan.equals(executable.declarationSpan()),
                "return-type declaration span differs from its canonical executable");
        require(returnSpan.fileId().equals(declarationSpan.fileId())
                        && returnSpan.startUtf8() >= declarationSpan.startUtf8()
                        && returnSpan.endUtf8() <= declarationSpan.endUtf8()
                        && returnSpan.startOriginal() >= declarationSpan.startOriginal()
                        && returnSpan.endOriginal() <= declarationSpan.endOriginal()
                        && returnSpan.endUtf8() <= nameSpan.startUtf8()
                        && returnSpan.endOriginal() <= nameSpan.startOriginal(),
                "return-type span is outside the declared return-type position");

        SourceRecord source = sources.get(returnSpan.fileId());
        require(source != null, "return-type span references an absent canonical source file");
        byte[] expected = syntaxNode.asText().getBytes(StandardCharsets.UTF_8);
        require(Arrays.equals(expected, source.sliceOriginal(returnSpan, "return-type")),
                "return_type_syntax does not replay from the exact original-byte span");
        require(Arrays.equals(expected, source.sliceCanonicalUtf8(returnSpan, "return-type")),
                "return_type_syntax does not replay from the exact UTF-8 span");
        verified.add(syntaxNode);
    }

    private static <T> void putUnique(Map<String, T> values, String key, T value, String kind) {
        require(values.putIfAbsent(key, value) == null, "duplicate canonical " + kind + ": " + key);
    }

    private static Set<JsonNode> identitySet() {
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }

    private static String text(JsonNode node, String field, boolean required) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            require(!required, "missing " + field + " in return-type provenance");
            return null;
        }
        require(value.isTextual() && !value.asText().isBlank(), "invalid " + field + " in return-type provenance");
        return value.asText();
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(
                "Invalid source-backed return-type provenance: " + message);
    }

    private record SourceRecord(String fileId, byte[] original, byte[] canonicalUtf8) {
        static SourceRecord from(JsonNode node) {
            String fileId = text(node, "id", true);
            String encoding = text(node, "encoding", true);
            require("UTF-8".equalsIgnoreCase(encoding), "return-type source is not UTF-8");
            String base64 = text(node, "original_content_base64", true);
            String canonical = text(node, "canonical_utf8_text", true);
            try {
                return new SourceRecord(fileId, Base64.getDecoder().decode(base64),
                        canonical.getBytes(StandardCharsets.UTF_8));
            } catch (IllegalArgumentException exception) {
                throw new IllegalArgumentException(
                        "Invalid source-backed return-type provenance: malformed source bytes", exception);
            }
        }

        byte[] sliceOriginal(Span span, String provenanceKind) {
            return slice(original, span.startOriginal(), span.endOriginal(), provenanceKind + " original");
        }

        byte[] sliceCanonicalUtf8(Span span, String provenanceKind) {
            return slice(canonicalUtf8, span.startUtf8(), span.endUtf8(), provenanceKind + " UTF-8");
        }

        private byte[] slice(byte[] bytes, long start, long end, String label) {
            require(start >= 0 && end >= start && end <= bytes.length,
                    label + " span is outside source bytes");
            return Arrays.copyOfRange(bytes, Math.toIntExact(start), Math.toIntExact(end));
        }
    }

    private record ExecutableRecord(String entityId, String ownerTypeId, String kind,
                                    boolean implicit, Span declarationSpan) {
        static ExecutableRecord from(JsonNode node) {
            JsonNode declaration = node.get("declaration_span");
            return new ExecutableRecord(text(node, "entity_id", true), text(node, "owner_type_id", true),
                    text(node, "executable_kind", true), node.path("implicit").asBoolean(),
                    declaration == null || declaration.isNull() ? null
                            : Span.from(declaration, "executable declaration_span"));
        }
    }

    private record Span(String fileId, long startUtf8, long endUtf8,
                        long startOriginal, long endOriginal) {
        static Span from(JsonNode node, String label) {
            require(node != null && node.isObject(), label + " is absent or invalid");
            String fileId = text(node, "file_id", true);
            long startUtf8 = number(node, "start_utf8_byte", label);
            long endUtf8 = number(node, "end_utf8_byte", label);
            long startOriginal = number(node, "start_original_byte", label);
            long endOriginal = number(node, "end_original_byte", label);
            require(startUtf8 >= 0 && endUtf8 >= startUtf8
                            && startOriginal >= 0 && endOriginal >= startOriginal,
                    label + " has invalid byte bounds");
            return new Span(fileId, startUtf8, endUtf8, startOriginal, endOriginal);
        }

        private static long number(JsonNode node, String field, String label) {
            JsonNode value = node.get(field);
            require(value != null && value.canConvertToLong(), label + " lacks " + field);
            return value.longValue();
        }
    }
}
