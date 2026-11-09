package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonToken;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.frontend.NativeEvidence;

/** Rejects raw vendor handles/tokens from fields that participate in canonical scientific identity. */
public final class NativeEvidenceLeakageGuard {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> ONE_CHARACTER_LEXICAL_TYPE_FIELDS = Set.of(
            "declared_type_syntax", "source_parameter_types");

    public void validate(JsonNode canonicalBundle, EvidenceSidecar sidecar) {
        ReturnTypeSourceProvenance provenance = ReturnTypeSourceProvenance.from(canonicalBundle);
        scan(canonicalBundle, "", new MultiPatternMatcher(rawTokens(sidecar)),
                provenance.verifyRoot(canonicalBundle));
    }

    /** Bounded canonical-file leakage scan used by accepted-scale publication paths. */
    public void validate(Path canonicalBundle, EvidenceSidecar sidecar) {
        MultiPatternMatcher matcher = new MultiPatternMatcher(rawTokens(sidecar));
        ReturnTypeSourceProvenance provenance;
        try {
            provenance = ReturnTypeSourceProvenance.from(canonicalBundle);
        } catch (IOException exception) {
            throw new IllegalArgumentException("Canonical return-type provenance scan failed", exception);
        }
        try (var input = Files.newInputStream(canonicalBundle);
             var parser = new JsonFactory().createParser(input)) {
            if (parser.nextToken() != JsonToken.START_OBJECT)
                throw new IllegalArgumentException("Canonical bundle root is not an object");
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                if (parser.currentToken() != JsonToken.FIELD_NAME)
                    throw new IllegalArgumentException("Canonical bundle root field is malformed");
                String fieldName = parser.currentName().toLowerCase(Locale.ROOT);
                JsonToken value = parser.nextToken();
                if (value == JsonToken.START_ARRAY) {
                    while (parser.nextToken() != JsonToken.END_ARRAY) {
                        JsonNode node = JSON.readTree(parser);
                        Set<JsonNode> verified = provenance.verifyNode(node, fieldName.equals("extensions"));
                        scan(node, fieldName, matcher, verified);
                    }
                } else if (value == JsonToken.START_OBJECT) {
                    JsonNode node = JSON.readTree(parser);
                    scan(node, fieldName, matcher, Set.of());
                } else if (value == JsonToken.VALUE_STRING
                        && !"native_evidence_reference".equals(fieldName)) {
                    rejectLeak(fieldName, parser.getText(), matcher);
                } else {
                    parser.skipChildren();
                }
            }
        } catch (IOException exception) {
            throw new IllegalArgumentException("Canonical native-evidence scan failed", exception);
        }
    }

    private Set<String> rawTokens(EvidenceSidecar sidecar) {
        Set<String> rawTokens = new HashSet<>();
        sidecar.records().stream().filter(record -> record.kind() == EvidenceKind.NATIVE_HANDLE_REFERENCE)
                .forEach(record -> {
                    rawTokens.add(record.content());
                    record.attributes().forEach((key, value) -> {
                        String normalized = key.toLowerCase(Locale.ROOT);
                        if (normalized.equals("native_token") || normalized.equals("native_handle")
                                || normalized.equals("binding_key")
                                || NativeEvidence.isOperationalLocationAttribute(key))
                            rawTokens.add(value);
                    });
                });
        return rawTokens;
    }

    private void scan(JsonNode node, String fieldName, MultiPatternMatcher matcher,
                      Set<JsonNode> verifiedSourceBackedValues) {
        if (node.isObject()) {
            node.fields().forEachRemaining(entry -> {
                String key = entry.getKey().toLowerCase(Locale.ROOT);
                if (key.equals("native_handle") || key.equals("binding_key") || key.equals("native_ast"))
                    throw new IllegalArgumentException("Raw native field entered the canonical bundle: " + key);
                scan(entry.getValue(), key, matcher, verifiedSourceBackedValues);
            });
        } else if (node.isArray()) {
            node.forEach(value -> scan(value, fieldName, matcher, verifiedSourceBackedValues));
        } else if (node.isTextual() && !fieldName.equals("native_evidence_reference")
                && !verifiedSourceBackedValues.contains(node)) {
            rejectLeak(fieldName, node.asText(), matcher);
        }
    }

    private void rejectLeak(String fieldName, String value, MultiPatternMatcher matcher) {
        String token = matcher.firstLeak(fieldName, value);
        if (token != null)
            throw new IllegalArgumentException("Raw native token entered canonical field "
                    + fieldName + " (token_length=" + token.length() + ", token_sha256="
                    + Hashing.sha256Hex(token)
                    + "); scientific identity/native evidence boundaries are violated");
    }

    private static boolean leaksNativeTokenAt(String fieldName, String canonicalValue,
                                               String nativeToken, int index) {
        if (canonicalValue.equals(nativeToken)) {
            if (ONE_CHARACTER_LEXICAL_TYPE_FIELDS.contains(fieldName)
                    && nativeToken.codePointCount(0, nativeToken.length()) == 1
                    && Character.isJavaIdentifierStart(nativeToken.codePointAt(0))) return false;
            return true;
        }
        if (nativeToken.codePointCount(0, nativeToken.length()) <= 1) return false;
        int end = index + nativeToken.length();
        boolean identifierPrefix = Character.isJavaIdentifierPart(nativeToken.charAt(0))
                && index > 0 && Character.isJavaIdentifierPart(canonicalValue.charAt(index - 1));
        boolean identifierSuffix = Character.isJavaIdentifierPart(
                nativeToken.charAt(nativeToken.length() - 1))
                && end < canonicalValue.length()
                && Character.isJavaIdentifierPart(canonicalValue.charAt(end));
        return !identifierPrefix && !identifierSuffix;
    }

    /** Deterministic Aho-Corasick matcher over the exact UTF-16 substring semantics used previously. */
    private static final class MultiPatternMatcher {
        private final List<Node> nodes = new ArrayList<>();

        MultiPatternMatcher(Set<String> values) {
            nodes.add(new Node());
            values.stream().filter(value -> value != null && !value.isBlank()).distinct().sorted()
                    .forEach(this::add);
            buildFailures();
        }

        String firstLeak(String fieldName, String value) {
            int state = 0;
            for (int index = 0; index < value.length(); index++) {
                char symbol = value.charAt(index);
                while (state != 0 && !nodes.get(state).transitions.containsKey(symbol))
                    state = nodes.get(state).failure;
                state = nodes.get(state).transitions.getOrDefault(symbol, 0);
                for (String token : nodes.get(state).outputs) {
                    int start = index - token.length() + 1;
                    if (leaksNativeTokenAt(fieldName, value, token, start)) return token;
                }
            }
            return null;
        }

        private void add(String pattern) {
            int state = 0;
            for (int index = 0; index < pattern.length(); index++) {
                char symbol = pattern.charAt(index);
                Integer next = nodes.get(state).transitions.get(symbol);
                if (next == null) {
                    next = nodes.size();
                    nodes.add(new Node());
                    nodes.get(state).transitions.put(symbol, next);
                }
                state = next;
            }
            nodes.get(state).outputs.add(pattern);
        }

        private void buildFailures() {
            ArrayDeque<Integer> queue = new ArrayDeque<>();
            nodes.getFirst().transitions.values().forEach(child -> {
                nodes.get(child).failure = 0;
                queue.add(child);
            });
            while (!queue.isEmpty()) {
                int state = queue.removeFirst();
                for (Map.Entry<Character, Integer> edge : nodes.get(state).transitions.entrySet()) {
                    char symbol = edge.getKey();
                    int child = edge.getValue();
                    int failure = nodes.get(state).failure;
                    while (failure != 0 && !nodes.get(failure).transitions.containsKey(symbol))
                        failure = nodes.get(failure).failure;
                    nodes.get(child).failure = nodes.get(failure).transitions.getOrDefault(symbol, 0);
                    nodes.get(child).outputs.addAll(nodes.get(nodes.get(child).failure).outputs);
                    nodes.get(child).outputs.sort(Comparator.comparingInt(String::length).reversed()
                            .thenComparing(Comparator.naturalOrder()));
                    queue.addLast(child);
                }
            }
        }
    }

    private static final class Node {
        private final Map<Character, Integer> transitions = new TreeMap<>();
        private final List<String> outputs = new ArrayList<>();
        private int failure;
    }
}
