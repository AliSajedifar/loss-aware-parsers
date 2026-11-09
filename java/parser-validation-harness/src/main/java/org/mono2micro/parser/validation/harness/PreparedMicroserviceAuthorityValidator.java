package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;

/** Fail-closed validator for authorities prepared under the hardened Stage 8 foundation. */
public final class PreparedMicroserviceAuthorityValidator {
    public static final String FOUNDATION_VERSION =
            "stage-8-microservice-authority-foundation-v2";

    private static final ObjectMapper YAML = new ObjectMapper(YAMLFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());
    private static final Map<String, String> REQUIRED_MANIFEST_DECLARATIONS = Map.ofEntries(
            Map.entry("path_normalization", CanonicalFileManifest.PATH_NORMALIZATION),
            Map.entry("path_separator", CanonicalFileManifest.PATH_SEPARATOR),
            Map.entry("unicode_normalization", CanonicalFileManifest.UNICODE_NORMALIZATION),
            Map.entry("case_behavior", CanonicalFileManifest.CASE_BEHAVIOR),
            Map.entry("sorting_algorithm", CanonicalFileManifest.SORTING_ALGORITHM),
            Map.entry("byte_encoding", CanonicalFileManifest.BYTE_ENCODING),
            Map.entry("newline_policy", CanonicalFileManifest.NEWLINE_POLICY),
            Map.entry("record_format", CanonicalFileManifest.RECORD_FORMAT),
            Map.entry("file_type_handling", CanonicalFileManifest.FILE_TYPE_HANDLING),
            Map.entry("symlink_policy", CanonicalFileManifest.SYMLINK_POLICY),
            Map.entry("missing_path_policy", CanonicalFileManifest.MISSING_PATH_POLICY),
            Map.entry("duplicate_path_policy", CanonicalFileManifest.DUPLICATE_PATH_POLICY));

    public static void main(String[] arguments) {
        if (arguments.length != 2) {
            throw invalid("Usage: PreparedMicroserviceAuthorityValidator REPOSITORY_ROOT AUTHORITY_YAML");
        }
        Result result = new PreparedMicroserviceAuthorityValidator().validate(
                Path.of(arguments[0]), Path.of(arguments[1]));
        System.out.printf("PREPARED_MICROSERVICE_AUTHORITY_PASS authority=%s manifests=%d "
                        + "checks=%d failures=%d%n", result.authorityId(),
                result.manifestBindingCount(), result.technicalCheckCount(),
                result.technicalFailureCount());
    }

    public Result validate(Path repositoryRoot, Path authorityFile) {
        try {
            Path root = repositoryRoot.toAbsolutePath().normalize();
            Path authorityPath = authorityFile.toAbsolutePath().normalize();
            requireRegularFile(authorityPath, "Authority");
            JsonNode authority = requireObject(YAML.readTree(Files.readAllBytes(authorityPath)),
                    "Authority");

            requireExact(authority, "/foundation_hardening_version", FOUNDATION_VERSION);
            requireExact(authority, "/authority_version",
                    "stage-8-microservice-subject-authority-v1");
            requireExact(authority, "/status", "PREPARED_NOT_APPROVED");
            requireExact(authority, "/execution_gate", "AUTHORITY_APPROVAL_REQUIRED");
            AuthorityResultContaminationGuard.validate(authority);

            int manifestBindings = validateManifestContract(root, authority);
            SubjectValidationEvidenceValidator.Result evidence =
                    validateTechnicalEvidence(root, authority);
            requireEqual(requiredText(authority, "/repository_identity/canonical_identity"),
                    evidence.canonicalIdentity(), "Technical evidence subject identity mismatch");
            requireEqual(requiredText(authority, "/repository_identity/revision"),
                    evidence.revision(), "Technical evidence revision mismatch");
            requireEqual(requiredText(authority, "/repository_identity/git_tree"),
                    evidence.tree(), "Technical evidence tree mismatch");

            return new Result(requiredText(authority, "/authority_id"), manifestBindings,
                    evidence.checkCount(), evidence.failureCount());
        } catch (IllegalArgumentException exception) {
            throw exception;
        } catch (Exception exception) {
            throw invalid("Prepared authority validation failed: " + exception.getMessage(), exception);
        }
    }

    private static int validateManifestContract(Path root, JsonNode authority) throws Exception {
        JsonNode contract = requireObject(authority.at("/canonical_file_manifest"),
                "canonical_file_manifest");
        requireExact(contract, "/algorithm_id", CanonicalFileManifest.ALGORITHM_ID);
        REQUIRED_MANIFEST_DECLARATIONS.forEach((declaration, expected) ->
                requireExact(contract, "/" + declaration, expected));

        validateBoundFile(root, contract.at("/implementation"), "manifest implementation");
        validateBoundFile(root, contract.at("/conformance_tests"), "manifest conformance tests");

        JsonNode bindings = contract.path("bindings");
        if (!bindings.isArray() || bindings.isEmpty()) {
            throw invalid("canonical_file_manifest.bindings must be a non-empty array");
        }
        EnumSet<ManifestRole> observedRoles = EnumSet.noneOf(ManifestRole.class);
        for (JsonNode binding : bindings) {
            requireObject(binding, "canonical manifest binding");
            requireExact(binding, "/algorithm_id", CanonicalFileManifest.ALGORITHM_ID);
            ManifestRole role;
            try {
                role = ManifestRole.valueOf(requiredText(binding, "/role"));
            } catch (IllegalArgumentException exception) {
                throw invalid("Unsupported canonical manifest role", exception);
            }
            observedRoles.add(role);
            requiredText(binding, "/membership_rule");
            Path manifestFile = resolveInside(root, requiredText(binding, "/file"),
                    "canonical manifest file");
            requireRegularFile(manifestFile, "Canonical manifest");
            CanonicalFileManifest.Manifest stored = CanonicalFileManifest.read(manifestFile);
            requireEqual(Long.toString(requiredLong(binding, "/entry_count")),
                    Integer.toString(stored.entryCount()), "Canonical manifest entry count mismatch");
            requireEqual(Long.toString(requiredLong(binding, "/total_bytes")),
                    Long.toString(stored.totalBytes()), "Canonical manifest byte total mismatch");
            requireEqual(requiredText(binding, "/sha256"), stored.sha256(),
                    "Canonical manifest digest mismatch");

            Path manifestRoot = resolveRoot(root, requiredText(binding, "/root_path"));
            CanonicalFileManifest.Manifest replay = CanonicalFileManifest.create(manifestRoot,
                    stored.entries().stream().map(CanonicalFileManifest.Entry::path).toList());
            requireEqual(stored.sha256(), replay.sha256(),
                    "Canonical manifest live replay mismatch");
            if (!java.util.Arrays.equals(stored.canonicalBytes(), replay.canonicalBytes())) {
                throw invalid("Canonical manifest live replay bytes mismatch: " + manifestFile);
            }
        }
        EnumSet<ManifestRole> requiredRoles = EnumSet.of(ManifestRole.REPOSITORY,
                ManifestRole.SOURCE, ManifestRole.RESOURCE, ManifestRole.DEPENDENCY_CACHE,
                ManifestRole.TRANSITIVE_DEPENDENCY);
        if (!observedRoles.containsAll(requiredRoles)) {
            throw invalid("Canonical manifest roles are incomplete: expected " + requiredRoles
                    + " but observed " + observedRoles);
        }
        return bindings.size();
    }

    private static SubjectValidationEvidenceValidator.Result validateTechnicalEvidence(
            Path root, JsonNode authority) throws Exception {
        JsonNode validation = requireObject(authority.at("/authority_validation"),
                "authority_validation");
        requireExact(validation, "/technical_status", "PASS");
        requireExact(validation, "/review_status", "PENDING_INDEPENDENT_REVIEW");
        requireExact(validation, "/approval_closure", "PENDING_INDEPENDENT_REVIEW");
        requireBoolean(validation, "/execution_authorized", false);
        Path evidence = resolveInside(root, requiredText(validation, "/evidence_file"),
                "technical validation evidence");
        requireRegularFile(evidence, "Technical validation evidence");
        requireEqual(requiredText(validation, "/evidence_file_sha256"),
                sha256Hex(Files.readAllBytes(evidence)),
                "Technical validation evidence SHA-256 mismatch");
        SubjectValidationEvidenceValidator.Result result =
                new SubjectValidationEvidenceValidator().validate(evidence);
        requireEqual(Long.toString(requiredLong(validation, "/check_count")),
                Long.toString(result.checkCount()), "Technical evidence check count mismatch");
        requireEqual(Long.toString(requiredLong(validation, "/failure_count")),
                Long.toString(result.failureCount()), "Technical evidence failure count mismatch");
        return result;
    }

    private static void validateBoundFile(Path root, JsonNode binding, String label)
            throws Exception {
        JsonNode object = requireObject(binding, label);
        Path path = resolveInside(root, requiredText(object, "/path"), label);
        requireRegularFile(path, label);
        requireEqual(requiredText(object, "/sha256"), sha256Hex(Files.readAllBytes(path)),
                label + " SHA-256 mismatch");
    }

    private static Path resolveRoot(Path repositoryRoot, String declared) {
        Path path = Path.of(declared.replace('/', java.io.File.separatorChar));
        if (!path.isAbsolute()) {
            path = repositoryRoot.resolve(path);
        }
        path = path.toAbsolutePath().normalize();
        if (Files.isSymbolicLink(path)
                || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            throw invalid("Canonical manifest root is missing, a symlink, or not a directory: "
                    + path);
        }
        return path;
    }

    private static Path resolveInside(Path root, String relative, String label) {
        Path path = root.resolve(relative.replace('/', java.io.File.separatorChar)).normalize();
        if (!path.startsWith(root)) {
            throw invalid(label + " escapes the repository root");
        }
        return path;
    }

    private static String sha256Hex(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static JsonNode requireObject(JsonNode node, String label) {
        if (node == null || !node.isObject()) {
            throw invalid(label + " must be an object");
        }
        return node;
    }

    private static String requiredText(JsonNode node, String pointer) {
        JsonNode value = node.at(pointer);
        if (!value.isTextual() || value.textValue().isBlank()) {
            throw invalid("Missing non-empty text field: " + pointer);
        }
        return value.textValue();
    }

    private static long requiredLong(JsonNode node, String pointer) {
        JsonNode value = node.at(pointer);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 0) {
            throw invalid("Missing non-negative integer field: " + pointer);
        }
        return value.longValue();
    }

    private static void requireExact(JsonNode node, String pointer, String expected) {
        requireEqual(expected, requiredText(node, pointer), "Unexpected value at " + pointer);
    }

    private static void requireBoolean(JsonNode node, String pointer, boolean expected) {
        JsonNode value = node.at(pointer);
        if (!value.isBoolean() || value.booleanValue() != expected) {
            throw invalid("Unexpected value at " + pointer + ": expected " + expected);
        }
    }

    private static void requireEqual(String expected, String actual, String message) {
        if (!expected.equals(actual)) {
            throw invalid(message + ": expected " + expected + " but was " + actual);
        }
    }

    private static void requireRegularFile(Path path, String label) {
        if (Files.isSymbolicLink(path)
                || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw invalid(label + " file is missing, a symlink, or not a regular file: " + path);
        }
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }

    private static IllegalArgumentException invalid(String message, Throwable cause) {
        return new IllegalArgumentException(message, cause);
    }

    private enum ManifestRole {
        REPOSITORY,
        SOURCE,
        RESOURCE,
        DEPENDENCY_CACHE,
        TRANSITIVE_DEPENDENCY,
        DESCRIPTOR,
        DEPLOYMENT
    }

    public record Result(String authorityId, int manifestBindingCount,
                         long technicalCheckCount, long technicalFailureCount) { }
}
