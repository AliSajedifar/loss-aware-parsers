package org.mono2micro.parser.contract.resolution;

import java.util.regex.Pattern;

/** Shared authority predicate for evidence that may be classified as external. */
public final class ExternalOrigin {
    private static final Pattern CONTENT_ADDRESSED =
            Pattern.compile(".+@sha256:[0-9a-f]{64}");
    private static final Pattern TRANSIENT_SOURCE_BINDING =
            Pattern.compile("jdt-source-binding@sha256:[0-9a-f]{64}");

    private ExternalOrigin() { }

    /**
     * Accepts content-addressed artifact/platform authorities and the frozen Schema 2.1
     * {@code java.base} platform token. Free-form placeholders are not attribution evidence.
     */
    public static boolean isAttributed(String origin) {
        return "java.base".equals(origin)
                || origin != null && CONTENT_ADDRESSED.matcher(origin).matches();
    }

    /**
     * Returns whether an attributed origin is admissible in final canonical output. A JDT
     * source-binding token is an opaque, run-local registry key: it is valid only while the
     * run-level localizer still owns the corresponding side registry and must never be published
     * as evidence that a declaration is external.
     */
    public static boolean isPublishable(String origin) {
        return isAttributed(origin) && !isTransientSourceBinding(origin);
    }

    public static boolean isTransientSourceBinding(String origin) {
        return origin != null && TRANSIENT_SOURCE_BINDING.matcher(origin).matches();
    }
}
