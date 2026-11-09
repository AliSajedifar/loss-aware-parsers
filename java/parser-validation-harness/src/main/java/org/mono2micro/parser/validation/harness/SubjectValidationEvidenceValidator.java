package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Validates technical subject-preparation evidence without creating approval state. */
public final class SubjectValidationEvidenceValidator {
    public static final String EVIDENCE_VERSION =
            "stage-8-microservice-subject-validation-evidence-v1";
    public static final String EVIDENCE_VERSION_V2 =
            "stage-8-microservice-subject-validation-evidence-v2";
    public static final String TECHNICAL_STATUS = "PASS";
    public static final String PENDING_REVIEW = "PENDING_INDEPENDENT_REVIEW";

    private static final ObjectMapper JSON = new ObjectMapper(
            com.fasterxml.jackson.core.JsonFactory.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());
    private static final Set<String> APPROVAL_MATERIAL = Set.of(
            "approval", "detachedapproval", "approvalseal", "approvaldecision",
            "reviewer", "revieweridentity", "signature", "signaturebase64",
            "approvedby", "approvedat");

    public static void main(String[] arguments) {
        if (arguments.length != 1) {
            throw invalid("Usage: SubjectValidationEvidenceValidator EVIDENCE_JSON");
        }
        Result result = new SubjectValidationEvidenceValidator().validate(Path.of(arguments[0]));
        System.out.printf("TECHNICAL_VALIDATION_EVIDENCE_PASS subject=%s checks=%d failures=%d%n",
                result.canonicalIdentity(), result.checkCount(), result.failureCount());
    }

    public Result validate(Path evidenceFile) {
        try {
            Path path = evidenceFile.toAbsolutePath().normalize();
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(path)) {
                throw invalid("Technical validation evidence is missing, a symlink, or not a regular file: "
                        + path);
            }
            return validate(JSON.readTree(Files.readAllBytes(path)));
        } catch (IllegalArgumentException exception) {
            throw exception;
        } catch (Exception exception) {
            throw invalid("Technical validation evidence could not be read: "
                    + exception.getMessage(), exception);
        }
    }

    Result validate(JsonNode evidence) {
        JsonNode root = requireObject(evidence, "Technical validation evidence");
        String version = requiredText(root, "/validation_version");
        if (!EVIDENCE_VERSION.equals(version) && !EVIDENCE_VERSION_V2.equals(version)) {
            throw invalid("Unsupported technical validation evidence version: " + version);
        }
        rejectApprovalMaterial(root, "");

        JsonNode subject = requireObject(root.at("/subject_identity"), "subject_identity");
        String subjectName = requiredText(subject, "/name");
        String canonicalIdentity = requiredText(subject, "/canonical_identity");
        String revision = requireGitObject(root, "/revision");
        String tree = requireGitObject(root, "/tree");
        requireExact(root, "/license_result", TECHNICAL_STATUS);
        requireExact(root, "/status", TECHNICAL_STATUS);
        requireExact(root, "/review_status", PENDING_REVIEW);
        requireExact(root, "/approval_closure", PENDING_REVIEW);
        requireBoolean(root, "/execution_authorized", false);

        long checkCount = requiredLong(root, "/check_count");
        if (checkCount == 0) {
            throw invalid("Technical validation evidence check_count must be positive");
        }
        long failureCount = requiredLong(root, "/failure_count");
        if (failureCount != 0) {
            throw invalid("Technical validation evidence failure_count must be zero");
        }
        JsonNode checks = requireObject(root.at("/checks"), "checks");
        if (checks.size() != checkCount) {
            throw invalid("Technical validation evidence check_count does not match checks size");
        }
        Iterator<Map.Entry<String, JsonNode>> fields = checks.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            JsonNode check = requireObject(field.getValue(), "check " + field.getKey());
            requireExact(check, "/status", TECHNICAL_STATUS);
        }
        return new Result(subjectName, canonicalIdentity, revision, tree,
                checkCount, failureCount);
    }

    Result validateForDetachedApproval(JsonNode evidence) {
        JsonNode version = evidence == null ? null : evidence.get("validation_version");
        if (version != null && version.isTextual()
                && (EVIDENCE_VERSION.equals(version.textValue())
                || EVIDENCE_VERSION_V2.equals(version.textValue()))) {
            return validate(evidence);
        }

        JsonNode root = requireObject(evidence, "Legacy technical validation evidence");
        requireExact(root, "/status", TECHNICAL_STATUS);
        requireExact(root, "/approval_closure", PENDING_REVIEW);
        requireBoolean(root, "/execution_authorized", false);
        long checkCount = requiredLong(root, "/check_count");
        long failureCount = requiredLong(root, "/failure_count");
        if (checkCount == 0 || failureCount != 0) {
            throw invalid("Legacy technical validation evidence must have positive checks and zero failures");
        }
        return new Result("LEGACY", "LEGACY", "LEGACY", "LEGACY",
                checkCount, failureCount);
    }

    private static void rejectApprovalMaterial(JsonNode node, String pointer) {
        if (node.isObject()) {
            node.fields().forEachRemaining(field -> {
                String normalized = field.getKey().toLowerCase(Locale.ROOT)
                        .replaceAll("[^a-z0-9]", "");
                if (APPROVAL_MATERIAL.contains(normalized)) {
                    throw invalid("Technical validation evidence contains approval material at "
                            + pointer + "/" + field.getKey());
                }
                rejectApprovalMaterial(field.getValue(), pointer + "/" + field.getKey());
            });
        } else if (node.isArray()) {
            for (int index = 0; index < node.size(); index++) {
                rejectApprovalMaterial(node.get(index), pointer + "/" + index);
            }
        }
    }

    private static String requireGitObject(JsonNode node, String pointer) {
        String value = requiredText(node, pointer);
        if (!value.matches("[0-9a-f]{40,64}")) {
            throw invalid("Invalid immutable Git identity at " + pointer);
        }
        return value;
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
        String actual = requiredText(node, pointer);
        if (!expected.equals(actual)) {
            throw invalid("Unexpected value at " + pointer + ": expected " + expected
                    + " but was " + actual);
        }
    }

    private static void requireBoolean(JsonNode node, String pointer, boolean expected) {
        JsonNode value = node.at(pointer);
        if (!value.isBoolean() || value.booleanValue() != expected) {
            throw invalid("Unexpected value at " + pointer + ": expected " + expected);
        }
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }

    private static IllegalArgumentException invalid(String message, Throwable cause) {
        return new IllegalArgumentException(message, cause);
    }

    public record Result(String subjectName, String canonicalIdentity, String revision,
                         String tree, long checkCount, long failureCount) { }
}
