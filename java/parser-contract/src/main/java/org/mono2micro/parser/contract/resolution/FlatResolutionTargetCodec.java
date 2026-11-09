package org.mono2micro.parser.contract.resolution;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Canonical wire encoding for the single-target branches of the legacy flat Java-extension
 * {@code resolved_target} field.
 *
 * <p>The extension-v1 JSON shape is intentionally unchanged. Existing external evidence already
 * carries an identity, descriptor, and attributed origin. New project-excluded evidence adds the
 * otherwise-lost excluded-root foreign key. A historical bare project-excluded stable ID is not a
 * valid value here because absence from the admitted entity set cannot prove excluded scope.
 */
public final class FlatResolutionTargetCodec {
    private static final String ORIGIN_MARKER = "|origin=";
    private static final String SCOPE_ROOT_MARKER = "|scope_root=";
    private static final Pattern STABLE_ID =
            Pattern.compile("[a-z][a-z0-9_-]*:[0-9a-f]{64}");
    private static final Pattern EXTERNAL_ID =
            Pattern.compile("external:[0-9a-f]{64}");
    private static final Pattern ROOT_ID =
            Pattern.compile("root:[0-9a-f]{64}");

    private FlatResolutionTargetCodec() { }

    public static String encodeExternal(SymbolReference.External reference) {
        require(EXTERNAL_ID.matcher(reference.externalId()).matches(),
                "Canonical external identity is required");
        requireComponent(reference.descriptor(),
                "External descriptor is required and must be unambiguous");
        require(ExternalOrigin.isAttributed(reference.origin()),
                "Attributed external origin is required");
        requireComponent(reference.origin(),
                "External origin must be unambiguous");
        String encoded = reference.externalId() + "|" + reference.descriptor()
                + ORIGIN_MARKER + reference.origin();
        require(decodeExternal(encoded).isPresent(),
                "External target cannot be represented canonically");
        return encoded;
    }

    public static String encodeProjectExcluded(SymbolReference.ProjectExcluded reference) {
        require(STABLE_ID.matcher(reference.stableId()).matches(),
                "Canonical project-excluded identity is required");
        require(ROOT_ID.matcher(reference.scopeRootId()).matches(),
                "Canonical excluded source-root identity is required");
        requireComponent(reference.descriptor(),
                "Project-excluded descriptor is required and must be unambiguous");
        String encoded = reference.stableId() + "|" + reference.descriptor()
                + SCOPE_ROOT_MARKER + reference.scopeRootId();
        require(decodeProjectExcluded(encoded).isPresent(),
                "Project-excluded target cannot be represented canonically");
        return encoded;
    }

    public static Optional<ExternalTarget> decodeExternal(String encoded) {
        if (encoded == null) return Optional.empty();
        int descriptorSeparator = encoded.indexOf('|');
        int originSeparator = encoded.lastIndexOf(ORIGIN_MARKER);
        if (descriptorSeparator <= 0 || originSeparator <= descriptorSeparator + 1)
            return Optional.empty();
        String externalId = encoded.substring(0, descriptorSeparator);
        String descriptor = encoded.substring(descriptorSeparator + 1, originSeparator);
        String origin = encoded.substring(originSeparator + ORIGIN_MARKER.length());
        if (!EXTERNAL_ID.matcher(externalId).matches()
                || !validComponent(descriptor)
                || !validComponent(origin)
                || !ExternalOrigin.isAttributed(origin)) return Optional.empty();
        ExternalTarget target = new ExternalTarget(externalId, descriptor, origin);
        return target.encoded().equals(encoded) ? Optional.of(target) : Optional.empty();
    }

    public static Optional<ProjectExcludedTarget> decodeProjectExcluded(String encoded) {
        if (encoded == null) return Optional.empty();
        int descriptorSeparator = encoded.indexOf('|');
        int rootSeparator = encoded.lastIndexOf(SCOPE_ROOT_MARKER);
        if (descriptorSeparator <= 0 || rootSeparator <= descriptorSeparator + 1)
            return Optional.empty();
        String stableId = encoded.substring(0, descriptorSeparator);
        String descriptor = encoded.substring(descriptorSeparator + 1, rootSeparator);
        String scopeRootId = encoded.substring(rootSeparator + SCOPE_ROOT_MARKER.length());
        if (!STABLE_ID.matcher(stableId).matches()
                || !validComponent(descriptor)
                || !ROOT_ID.matcher(scopeRootId).matches()) return Optional.empty();
        ProjectExcludedTarget target =
                new ProjectExcludedTarget(stableId, descriptor, scopeRootId);
        return target.encoded().equals(encoded) ? Optional.of(target) : Optional.empty();
    }

    public record ExternalTarget(String externalId, String descriptor, String origin) {
        public ExternalTarget {
            require(externalId != null && EXTERNAL_ID.matcher(externalId).matches(),
                    "Canonical external identity is required");
            require(validComponent(descriptor),
                    "External descriptor is required and must be unambiguous");
            require(validComponent(origin)
                            && ExternalOrigin.isAttributed(origin),
                    "Attributed external origin is required and must be unambiguous");
        }

        public String encoded() {
            return externalId + "|" + descriptor + ORIGIN_MARKER + origin;
        }
    }

    public record ProjectExcludedTarget(
            String stableId, String descriptor, String scopeRootId) {
        public ProjectExcludedTarget {
            require(stableId != null && STABLE_ID.matcher(stableId).matches(),
                    "Canonical project-excluded identity is required");
            require(validComponent(descriptor),
                    "Project-excluded descriptor is required and must be unambiguous");
            require(scopeRootId != null && ROOT_ID.matcher(scopeRootId).matches(),
                    "Canonical excluded source-root identity is required");
        }

        public String encoded() {
            return stableId + "|" + descriptor + SCOPE_ROOT_MARKER + scopeRootId;
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }

    private static void requireComponent(String value, String message) {
        require(validComponent(value), message);
    }

    private static boolean validComponent(String value) {
        return value != null && !value.isBlank()
                && !value.contains("\r") && !value.contains("\n")
                && !value.contains(ORIGIN_MARKER)
                && !value.contains(SCOPE_ROOT_MARKER);
    }
}
