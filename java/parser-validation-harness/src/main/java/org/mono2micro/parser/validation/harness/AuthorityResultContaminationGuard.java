package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Rejects downstream derivation results and predictions embedded in a subject authority. */
public final class AuthorityResultContaminationGuard {
    private static final Set<String> DIRECT_RESULT_FIELDS = Set.of(
            "edge", "edges", "edge_list", "relationship", "relationships",
            "service_pair", "service_pairs", "terminal", "terminals",
            "terminal_nodes", "candidate", "candidates", "graph", "graphs",
            "cluster", "clusters", "decomposition", "adapter_output",
            "adapter_outputs", "ranking", "rankings", "analysis_result",
            "analysis_results", "derivation_result", "derivation_results");
    private static final Set<String> DERIVATION_NOUNS = Set.of(
            "edge", "edges", "relationship", "relationships", "pair", "pairs",
            "terminal", "terminals", "candidate", "candidates", "graph", "graphs",
            "cluster", "clusters", "decomposition", "adapter", "ranking", "rankings");
    private static final Pattern ENCODED_FIELD = Pattern.compile(
            "(?i)(?:expected|predicted|precomputed)[_\\s:-]*(?:edges?|relationships?|"
                    + "service[_\\s-]*pairs?|terminals?|candidates?|graphs?|clusters?|"
                    + "decomposition|adapter[_\\s-]*outputs?|rankings?|results?)");
    private static final Pattern DERIVATION_COUNT = Pattern.compile(
            "(?i)(?:edges?|relationships?|service[_\\s-]*pairs?|terminals?|candidates?|"
                    + "graphs?|clusters?|decomposition|adapter[_\\s-]*outputs?|rankings?)"
                    + "[_\\s-]*(?:count|total)\\s*[:=]\\s*\\d+");
    private static final Pattern FUTURE_RESULT = Pattern.compile(
            "(?i)\\b(?:will|shall|is\\s+expected\\s+to)\\s+"
                    + "(?:produce|yield|emit|contain|return)\\s+\\d+\\s+"
                    + "(?:edges?|relationships?|service\\s+pairs?|terminals?|candidates?|"
                    + "graphs?|clusters?|decompositions?|adapter\\s+outputs?|rankings?)\\b");

    private AuthorityResultContaminationGuard() { }

    public static void validate(JsonNode authority) {
        if (authority == null || !authority.isObject()) {
            throw invalid("Authority must be an object before contamination scanning");
        }
        scan(authority, "");
    }

    private static void scan(JsonNode node, String pointer) {
        if (node.isObject()) {
            node.fields().forEachRemaining(field -> {
                String childPointer = pointer + "/" + field.getKey();
                boolean negativeExecutionAttestation = pointer.equals("/execution_state")
                        && field.getValue().isTextual()
                        && "NOT_RUN".equals(field.getValue().textValue());
                if (!negativeExecutionAttestation) {
                    validateFieldName(field.getKey(), childPointer);
                }
                scan(field.getValue(), childPointer);
            });
        } else if (node.isArray()) {
            for (int index = 0; index < node.size(); index++) {
                scan(node.get(index), pointer + "/" + index);
            }
        } else if (node.isTextual()) {
            validateText(node.textValue(), pointer);
        }
    }

    private static void validateFieldName(String field, String pointer) {
        String normalized = normalize(field);
        if (DIRECT_RESULT_FIELDS.contains(normalized)) {
            throw contaminated(pointer, "direct derivation-result field");
        }
        Set<String> tokens = new HashSet<>(java.util.List.of(normalized.split("_+")));
        boolean derivationNoun = tokens.stream().anyMatch(DERIVATION_NOUNS::contains)
                || normalized.contains("service_pair")
                || normalized.contains("service_dependency")
                || normalized.contains("service_to_service")
                || normalized.contains("module_dependency");
        if (tokens.contains("expected") && derivationNoun) {
            throw contaminated(pointer, "encoded expected derivation value");
        }
        if ((tokens.contains("count") || tokens.contains("total")) && derivationNoun) {
            throw contaminated(pointer, "future derivation count");
        }
        if (tokens.contains("result") && derivationNoun) {
            throw contaminated(pointer, "future derivation result");
        }
    }

    private static void validateText(String value, String pointer) {
        if (ENCODED_FIELD.matcher(value).find()
                || DERIVATION_COUNT.matcher(value).find()
                || FUTURE_RESULT.matcher(value).find()) {
            throw contaminated(pointer, "textually encoded downstream result");
        }
        String lower = value.toLowerCase(Locale.ROOT);
        if (lower.startsWith("base64:")) {
            try {
                byte[] decoded = Base64.getDecoder().decode(value.substring("base64:".length()));
                String text = new String(decoded, StandardCharsets.UTF_8);
                if (text.chars().allMatch(character -> character == '\n' || character == '\r'
                        || character == '\t' || character >= 0x20)) {
                    validateText(text, pointer + "(base64)");
                }
            } catch (IllegalArgumentException exception) {
                throw contaminated(pointer, "invalid encoded authority value");
            }
        }
    }

    private static String normalize(String field) {
        return field.replaceAll("([a-z0-9])([A-Z])", "$1_$2")
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "_")
                .replaceAll("^_+|_+$", "");
    }

    private static IllegalArgumentException contaminated(String pointer, String reason) {
        return invalid("Authority result contamination at " + pointer + ": " + reason);
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }
}
