package org.mono2micro.parser.identity;

public final class SourceTypeNormalizer {
    private SourceTypeNormalizer() {}

    public static String normalize(String sourceType) {
        if (sourceType == null || sourceType.isBlank()) {
            throw new IllegalArgumentException("sourceType must not be blank");
        }
        String withoutComments = sourceType
                .replaceAll("(?s)/\\*.*?\\*/", "")
                .replaceAll("//[^\\r\\n]*", "");
        StringBuilder result = new StringBuilder();
        int genericDepth = 0;
        for (int index = 0; index < withoutComments.length(); index++) {
            char current = withoutComments.charAt(index);
            if (current == '<') { genericDepth++; continue; }
            if (current == '>' && genericDepth > 0) { genericDepth--; continue; }
            if (genericDepth > 0 || Character.isWhitespace(current)) continue;
            result.append(current);
        }
        String normalized = result.toString();
        if (normalized.endsWith("...")) normalized = normalized.substring(0, normalized.length() - 3) + "[]";
        if (normalized.isBlank()) throw new IllegalArgumentException("sourceType has no identity-bearing syntax");
        return normalized;
    }
}

