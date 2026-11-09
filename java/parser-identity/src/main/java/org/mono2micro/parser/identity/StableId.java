package org.mono2micro.parser.identity;

import java.util.Objects;
import java.util.regex.Pattern;

public record StableId(IdentityKind kind, String value) implements Comparable<StableId> {
    private static final Pattern VALUE = Pattern.compile("[a-z-]+:[0-9a-f]{64}");

    public StableId {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(value, "value");
        if (!VALUE.matcher(value).matches() || !value.startsWith(kind.prefix() + ':')) {
            throw new IllegalArgumentException("Invalid stable ID for " + kind + ": " + value);
        }
    }

    @Override
    public int compareTo(StableId other) { return value.compareTo(other.value); }

    @Override
    public String toString() { return value; }
}

