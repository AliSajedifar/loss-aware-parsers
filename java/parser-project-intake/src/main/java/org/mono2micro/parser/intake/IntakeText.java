package org.mono2micro.parser.intake;

import java.util.Objects;

final class IntakeText {
    private IntakeText() { }

    static String requireText(String value, String label) {
        Objects.requireNonNull(value, label);
        if (value.isBlank()) throw new IllegalArgumentException(label + " is required");
        return value;
    }

    static String requireSha256(String value, String label) {
        value = requireText(value, label).toLowerCase(java.util.Locale.ROOT);
        if (!value.matches("[0-9a-f]{64}")) throw new IllegalArgumentException(label + " must be SHA-256");
        return value;
    }

    static String requireSha1(String value, String label) {
        value = requireText(value, label).toLowerCase(java.util.Locale.ROOT);
        if (!value.matches("[0-9a-f]{40}")) throw new IllegalArgumentException(label + " must be SHA-1");
        return value;
    }
}
