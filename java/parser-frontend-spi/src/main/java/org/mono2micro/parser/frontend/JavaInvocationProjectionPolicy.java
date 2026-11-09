package org.mono2micro.parser.frontend;

import java.util.Set;

/** One exact-kind policy shared by base calls, validation, and service derivation. */
public final class JavaInvocationProjectionPolicy {
    private static final Set<String> EXECUTED_CALLS = Set.of(
            "METHOD_INVOCATION", "CONSTRUCTOR_INVOCATION",
            "EXPLICIT_CONSTRUCTOR_INVOCATION", "ENUM_CONSTANT_CONSTRUCTION");
    private static final Set<String> EXECUTABLE_REFERENCES = Set.of(
            "METHOD_REFERENCE", "CONSTRUCTOR_REFERENCE");

    private JavaInvocationProjectionPolicy() { }

    public static boolean emitsDeclaredCall(String exactKind) {
        return exactKind != null && EXECUTED_CALLS.contains(exactKind);
    }

    public static boolean isExecutableReference(String exactKind) {
        return exactKind != null && EXECUTABLE_REFERENCES.contains(exactKind);
    }

    public static boolean isSupported(String exactKind) {
        return emitsDeclaredCall(exactKind) || isExecutableReference(exactKind);
    }

    /** Exact Java kind to frozen Schema 2.1 invocation-site vocabulary. */
    public static InvocationKind baseKind(String exactKind) {
        if (exactKind == null)
            throw new IllegalArgumentException("Java invocation exact kind is required");
        return switch (exactKind) {
            case "METHOD_INVOCATION" -> InvocationKind.METHOD_CALL;
            case "CONSTRUCTOR_INVOCATION", "EXPLICIT_CONSTRUCTOR_INVOCATION",
                    "ENUM_CONSTANT_CONSTRUCTION" -> InvocationKind.CONSTRUCTOR_CALL;
            case "METHOD_REFERENCE", "CONSTRUCTOR_REFERENCE" -> InvocationKind.METHOD_REFERENCE;
            default -> throw new IllegalArgumentException("Unsupported Java invocation exact kind: " + exactKind);
        };
    }

    public static boolean serviceDependencyCallEligible(
            String exactKind, String baseKind, boolean hasDeclaredCall) {
        return emitsDeclaredCall(exactKind) && !"METHOD_REFERENCE".equals(baseKind)
                && hasDeclaredCall;
    }
}
