package org.mono2micro.parser.contract;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Exact implementation of the cross-module {@code m2m-canon-v1} framing contract. */
public final class M2mCanonical {
    public static final String VERSION = "m2m-canon-v1";

    private static final Comparator<String> UTF8_ORDER = (left, right) -> {
        byte[] a = left.getBytes(StandardCharsets.UTF_8);
        byte[] b = right.getBytes(StandardCharsets.UTF_8);
        int length = Math.min(a.length, b.length);
        for (int index = 0; index < length; index++) {
            int comparison = Integer.compare(Byte.toUnsignedInt(a[index]), Byte.toUnsignedInt(b[index]));
            if (comparison != 0) return comparison;
        }
        return Integer.compare(a.length, b.length);
    };

    private M2mCanonical() {}

    public static String segment(String name, String value) {
        require(name, "name");
        Objects.requireNonNull(value, "value");
        return name + '=' + value.getBytes(StandardCharsets.UTF_8).length + ':' + value;
    }

    public static String list(List<?> values) {
        Objects.requireNonNull(values, "values");
        StringBuilder canonical = new StringBuilder("n=").append(values.size());
        for (int index = 0; index < values.size(); index++) {
            Object value = Objects.requireNonNull(values.get(index), "list value");
            canonical.append('|').append(segment(Integer.toString(index), value.toString()));
        }
        return canonical.toString();
    }

    public static String map(Map<String, String> values) {
        Objects.requireNonNull(values, "values");
        List<String> keys = new ArrayList<>(values.keySet());
        keys.forEach(key -> require(key, "map key"));
        keys.sort(UTF8_ORDER);
        StringBuilder canonical = new StringBuilder("n=").append(values.size());
        for (String key : keys) {
            canonical.append('|').append(segment(key, Objects.requireNonNull(values.get(key), "map value")));
        }
        return canonical.toString();
    }

    public static String hash(String domain, String body) {
        require(domain, "domain");
        Objects.requireNonNull(body, "body");
        return Hashing.sha256Hex(domain + '\n' + body);
    }

    public static Comparator<String> utf8Order() {
        return UTF8_ORDER;
    }

    private static void require(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isEmpty()) throw new IllegalArgumentException(name + " must not be empty");
    }
}
