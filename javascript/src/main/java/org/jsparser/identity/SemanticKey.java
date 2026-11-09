package org.jsparser.identity;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

public record SemanticKey(String schemeVersion, IdentityKind kind, Map<String, String> ingredients) {
    public static final String CURRENT_SCHEME = "javascript-id-v1-rc1";

    public SemanticKey {
        schemeVersion = requireText(schemeVersion, "schemeVersion");
        if (!CURRENT_SCHEME.equals(schemeVersion)) throw new IllegalArgumentException("Explicit RC1 identity scheme required");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(ingredients, "ingredients");
        TreeMap<String, String> copy = new TreeMap<>();
        ingredients.forEach((name, value) -> copy.put(requireText(name, "ingredient name"),
                scalar(Objects.requireNonNull(value, "ingredient value"))));
        ingredients = Map.copyOf(copy);
    }

    public static SemanticKey of(IdentityKind kind, Map<String, String> ingredients) {
        return new SemanticKey(CURRENT_SCHEME, kind, ingredients);
    }

    public String canonicalString() {
        StringBuilder result = new StringBuilder();
        result.append(schemeVersion).append('|').append(segment("kind", kind.prefix()));
        ingredients.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .forEach(entry -> result.append('|').append(segment(entry.getKey(), entry.getValue())));
        return result.toString();
    }

    private static String scalar(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i == value.length() || !Character.isLowSurrogate(value.charAt(i))) throw new IllegalArgumentException("Unpaired surrogate");
            } else if (Character.isLowSurrogate(c)) throw new IllegalArgumentException("Unpaired surrogate");
        }
        return value;
    }

    private static String segment(String name, String value) {
        return name + '=' + value.getBytes(StandardCharsets.UTF_8).length + ':' + value;
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }
}

