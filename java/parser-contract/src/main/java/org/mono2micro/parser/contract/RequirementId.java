package org.mono2micro.parser.contract;

import java.util.Objects;
import java.util.regex.Pattern;

public record RequirementId(String value) implements Comparable<RequirementId> {
    private static final Pattern PATTERN = Pattern.compile("JPR-[A-Z]+-[0-9]{3}");

    public RequirementId {
        Objects.requireNonNull(value, "value");
        if (!PATTERN.matcher(value).matches()) {
            throw new IllegalArgumentException("Invalid JPR requirement ID: " + value);
        }
    }

    public static RequirementId of(String value) {
        return new RequirementId(value);
    }

    @Override
    public int compareTo(RequirementId other) {
        return value.compareTo(other.value);
    }

    @Override
    public String toString() {
        return value;
    }
}

