package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

/**
 * Verifies a Stage 8 subject authority and its independently created detached approval record.
 * The approval never participates in the authority bytes or authority payload that it approves.
 */
public final class DetachedAuthorityApprovalValidator {
    static final String APPROVAL_VERSION = "stage-8-microservice-authority-approval-v1";
    static final String APPROVAL_CLASSIFICATION = "SCIENTIFIC";
    static final String APPROVAL_SCOPE = "FULL_STAGE_8_MICROSERVICE_SUBJECT_AUTHORITY";
    static final String APPROVAL_DECISION =
            "APPROVE_AUTHORITY_FOR_LATER_SEPARATELY_REQUESTED_EXECUTION";
    static final String REVIEWER_ROLE =
            "STAGE_8_MICROSERVICE_AUTHORITY_APPROVAL_CLOSURE_AGENT";
    static final String CANONICALIZATION =
            "UTF-8 JSON with recursively sorted object keys and compact separators";
    static final String APPROVAL_CANONICALIZATION =
            CANONICALIZATION + " with approval_seal removed";

    private static final ObjectMapper YAML = new ObjectMapper(YAMLFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());
    private static final ObjectMapper JSON = new ObjectMapper(com.fasterxml.jackson.core.JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());

    public ValidationResult validate(Path repositoryRoot, Path authorityFile, Path approvalFile) {
        try {
            Path root = repositoryRoot.toAbsolutePath().normalize();
            Path authorityPath = authorityFile.toAbsolutePath().normalize();
            Path approvalPath = approvalFile.toAbsolutePath().normalize();
            requireRegularFile(authorityPath, "Authority");
            requireRegularFile(approvalPath, "Detached approval");
            if (authorityPath.equals(approvalPath)) {
                throw invalid("Detached approval must be a file distinct from the authority");
            }

            byte[] authorityBytes = Files.readAllBytes(authorityPath);
            byte[] approvalBytes = Files.readAllBytes(approvalPath);
            JsonNode authority = requireObject(YAML.readTree(authorityBytes), "Authority");
            ObjectNode approval = (ObjectNode) requireObject(JSON.readTree(approvalBytes),
                    "Detached approval");

            validateApprovalSeal(approval);
            if (authority.has("foundation_hardening_version")) {
                new PreparedMicroserviceAuthorityValidator().validate(root, authorityPath);
            }
            validateAuthorityState(authority);
            validateAuthorityBinding(root, authorityPath, authorityBytes, authority, approval);
            validateApprovalDecision(authority, approval);
            validateReviewerIdentity(authority, approval);
            validateVerificationEvidence(root, approval);

            return new ValidationResult(
                    "MICROSERVICE_AUTHORITY_APPROVAL_CLOSED",
                    requiredText(authority, "/authority_id"),
                    sha256Hex(authorityBytes),
                    sha256Hex(canonicalBytes(authority)),
                    sha256Hex(approvalBytes));
        } catch (IllegalArgumentException exception) {
            throw exception;
        } catch (Exception exception) {
            throw invalid("Detached approval validation failed: " + exception.getMessage(), exception);
        }
    }

    private static void validateApprovalSeal(ObjectNode approval) throws Exception {
        requireExact(approval, "/approval_version", APPROVAL_VERSION);
        JsonNode seal = requireObject(approval.at("/approval_seal"), "approval_seal");
        requireExact(seal, "/algorithm", "Ed25519");
        requireExact(seal, "/public_key_encoding", "X.509");
        requireExact(seal, "/canonicalization", APPROVAL_CANONICALIZATION);

        byte[] publicKeyBytes = decodeBase64(requiredText(seal, "/public_key_base64"),
                "approval public key");
        String publicKeyHash = sha256Hex(publicKeyBytes);
        requireEqual(publicKeyHash, requiredText(seal, "/public_key_sha256"),
                "Approval public-key SHA-256 mismatch");

        byte[] payload = canonicalApprovalPayload(approval);
        requireEqual(Integer.toString(payload.length),
                Long.toString(requiredLong(seal, "/signed_payload_bytes")),
                "Approval signed-payload byte count mismatch");
        requireEqual(sha256Hex(payload), requiredText(seal, "/signed_payload_sha256"),
                "Approval signed-payload SHA-256 mismatch");

        PublicKey publicKey = KeyFactory.getInstance("Ed25519")
                .generatePublic(new X509EncodedKeySpec(publicKeyBytes));
        Signature verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(publicKey);
        verifier.update(payload);
        byte[] signature = decodeBase64(requiredText(seal, "/signature_base64"),
                "approval signature");
        if (!verifier.verify(signature)) {
            throw invalid("Approval signature is invalid");
        }
    }

    private static void validateAuthorityState(JsonNode authority) {
        requireExact(authority, "/authority_version", "stage-8-microservice-subject-authority-v1");
        requireExact(authority, "/authority_classification", APPROVAL_CLASSIFICATION);
        requireExact(authority, "/status", "PREPARED_NOT_APPROVED");
        requireExact(authority, "/execution_gate", "AUTHORITY_APPROVAL_REQUIRED");
        requireExact(authority, "/authority_validation/approval_closure",
                "PENDING_INDEPENDENT_REVIEW");
        requireBoolean(authority, "/authority_validation/execution_authorized", false);

        if (authority.path("approval").isObject()) {
            JsonNode legacyApproval = authority.path("approval");
            requireExact(legacyApproval, "/status", "PENDING");
            List<String> emptyApprovalFields = List.of("approved_by", "approved_at",
                    "authority_file_sha256", "authority_payload_sha256", "approval_evidence_file",
                    "approval_evidence_sha256");
            for (String field : emptyApprovalFields) {
                if (!legacyApproval.path(field).isNull()) {
                    throw invalid("Authority approval stub must remain empty: " + field);
                }
            }
            return;
        }
        JsonNode policy = requireObject(authority.at("/detached_approval_policy"),
                "detached_approval_policy");
        requireExact(policy, "/approval_version", APPROVAL_VERSION);
        requireBoolean(policy, "/approval_record_is_outside_authority_payload", true);
        requireExact(policy, "/authority_payload_canonicalization", CANONICALIZATION);
        requireExact(policy, "/required_scope", APPROVAL_SCOPE);
        requireExact(policy, "/required_classification", APPROVAL_CLASSIFICATION);
        requireExact(policy, "/reviewer_identity", "ED25519_PUBLIC_KEY_SHA256");
        requireExact(policy, "/approval_seal", "ED25519");
        requireExact(policy, "/modification_policy", "FAIL_CLOSED");
    }

    private static void validateAuthorityBinding(Path root, Path authorityPath, byte[] authorityBytes,
                                                 JsonNode authority, JsonNode approval) throws Exception {
        JsonNode binding = requireObject(approval.at("/authority"), "approval authority binding");
        String canonicalFile = requiredText(binding, "/canonical_file");
        Path declaredAuthority = resolveInside(root, canonicalFile, "authority canonical file");
        if (!declaredAuthority.equals(authorityPath)) {
            throw invalid("Approval authority canonical file does not identify the validated authority");
        }
        requireEqual(Long.toString(authorityBytes.length),
                Long.toString(requiredLong(binding, "/canonical_file_bytes")),
                "Authority canonical file byte count mismatch");
        requireEqual(sha256Hex(authorityBytes), requiredText(binding, "/canonical_file_sha256"),
                "Authority canonical file SHA-256 mismatch");

        requireExact(binding, "/payload_canonicalization", CANONICALIZATION);
        byte[] canonicalPayload = canonicalBytes(authority);
        requireEqual(Long.toString(canonicalPayload.length),
                Long.toString(requiredLong(binding, "/payload_bytes")),
                "Authority payload byte count mismatch");
        requireEqual(sha256Hex(canonicalPayload), requiredText(binding, "/payload_sha256"),
                "Authority payload SHA-256 mismatch");
        requireEqual(requiredText(authority, "/authority_id"),
                requiredText(binding, "/authority_id"), "Authority ID mismatch");
        requireEqual(requiredText(authority, "/authority_version"),
                requiredText(binding, "/authority_version"), "Authority version mismatch");
        requireEqual(requiredText(authority, "/repository_identity/revision"),
                requiredText(binding, "/repository_revision"), "Authority revision mismatch");
    }

    private static void validateApprovalDecision(JsonNode authority, JsonNode approval) {
        requireExact(approval, "/approval_classification", APPROVAL_CLASSIFICATION);
        requireEqual(requiredText(authority, "/authority_classification"),
                requiredText(approval, "/approval_classification"),
                "Approval classification does not match authority classification");
        JsonNode scope = requireObject(approval.at("/approval_scope"), "approval_scope");
        requireExact(scope, "/scope", APPROVAL_SCOPE);
        requireExact(scope, "/decision", APPROVAL_DECISION);
        requireExact(scope, "/gate_closed", "AUTHORITY_APPROVAL_REQUIRED");
        requireExact(scope, "/resulting_gate", "MICROSERVICE_AUTHORITY_APPROVAL_CLOSED");
        requireEqual(requiredText(authority, "/authority_id"), requiredText(scope, "/authority_id"),
                "Approval scope authority ID mismatch");
        requireEqual(requiredText(authority, "/repository_identity/revision"),
                requiredText(scope, "/repository_revision"),
                "Approval scope repository revision mismatch");
    }

    private static void validateReviewerIdentity(JsonNode authority, JsonNode approval) {
        JsonNode reviewer = requireObject(approval.at("/reviewer_identity"), "reviewer_identity");
        requireExact(reviewer, "/identity_type", "ED25519_PUBLIC_KEY_SHA256");
        requireExact(reviewer, "/role", REVIEWER_ROLE);
        String identity = requiredText(reviewer, "/key_fingerprint_sha256");
        String publicKeyHash = requiredText(approval, "/approval_seal/public_key_sha256");
        requireEqual(publicKeyHash, identity, "Reviewer key fingerprint mismatch");
        requireExact(reviewer, "/independence", "SEPARATE_APPROVAL_PROCESS");

        String approvedAt = requiredText(approval, "/approved_at");
        try {
            Instant approvalTime = Instant.parse(approvedAt);
            Instant preparationTime = Instant.parse(requiredText(authority, "/prepared_at"));
            if (approvalTime.isBefore(preparationTime)) {
                throw invalid("approved_at predates authority preparation");
            }
        } catch (DateTimeParseException exception) {
            throw invalid("approved_at and prepared_at must be ISO-8601 instants", exception);
        }
        JsonNode tool = requireObject(approval.at("/tool"), "approval tool");
        requiredText(tool, "/name");
        requiredText(tool, "/version");
    }

    private static void validateVerificationEvidence(Path root, JsonNode approval) throws Exception {
        JsonNode verification = requireObject(approval.at("/verification"), "verification");
        requireExact(verification, "/result", "PASS");
        requireExact(verification, "/technical_authority_validation", "PASS");
        requireExact(verification, "/scientific_analysis", "NOT_RUN");
        requireExact(verification, "/jdt", "NOT_RUN");
        requireExact(verification, "/service_dependency", "NOT_GENERATED");
        requireExact(verification, "/adapters", "NOT_BUILT");
        long approvalCheckCount = requiredLong(verification, "/technical_check_count");
        long approvalFailureCount = requiredLong(verification, "/technical_failure_count");

        Path evidence = resolveInside(root, requiredText(verification, "/evidence_file"),
                "technical validation evidence");
        requireRegularFile(evidence, "Technical validation evidence");
        byte[] evidenceBytes = Files.readAllBytes(evidence);
        requireEqual(sha256Hex(evidenceBytes), requiredText(verification, "/evidence_file_sha256"),
                "Technical validation evidence SHA-256 mismatch");
        JsonNode evidenceJson = requireObject(JSON.readTree(evidenceBytes),
                "Technical validation evidence");
        SubjectValidationEvidenceValidator.Result evidenceResult =
                new SubjectValidationEvidenceValidator()
                        .validateForDetachedApproval(evidenceJson);
        requireEqual(Long.toString(approvalCheckCount),
                Long.toString(evidenceResult.checkCount()),
                "Technical validation evidence check count mismatch");
        requireEqual(Long.toString(approvalFailureCount),
                Long.toString(evidenceResult.failureCount()),
                "Technical validation evidence failure count mismatch");
    }

    static byte[] canonicalApprovalPayload(ObjectNode approval) throws Exception {
        ObjectNode payload = approval.deepCopy();
        payload.remove("approval_seal");
        return canonicalBytes(payload);
    }

    static byte[] canonicalBytes(JsonNode value) throws Exception {
        return JSON.writeValueAsBytes(sorted(value));
    }

    private static JsonNode sorted(JsonNode value) {
        if (value.isObject()) {
            ObjectNode sorted = JSON.createObjectNode();
            List<String> names = new ArrayList<>();
            value.fieldNames().forEachRemaining(names::add);
            names.sort(Comparator.naturalOrder());
            for (String name : names) {
                sorted.set(name, sorted(value.get(name)));
            }
            return sorted;
        }
        if (value.isArray()) {
            ArrayNode sorted = JSON.createArrayNode();
            value.forEach(item -> sorted.add(sorted(item)));
            return sorted;
        }
        return value.deepCopy();
    }

    static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception exception) {
            throw invalid("SHA-256 is unavailable", exception);
        }
    }

    private static Path resolveInside(Path root, String relative, String label) {
        Path path = root.resolve(relative.replace('/', java.io.File.separatorChar)).normalize();
        if (!path.startsWith(root)) {
            throw invalid(label + " escapes the repository root");
        }
        return path;
    }

    private static byte[] decodeBase64(String value, String label) {
        try {
            return Base64.getDecoder().decode(value);
        } catch (IllegalArgumentException exception) {
            throw invalid("Invalid Base64 for " + label, exception);
        }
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
        if (!Files.isRegularFile(path)) {
            throw invalid(label + " file is missing: " + path);
        }
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }

    private static IllegalArgumentException invalid(String message, Throwable cause) {
        return new IllegalArgumentException(message, cause);
    }

    public record ValidationResult(
            String gate,
            String authorityId,
            String authorityFileSha256,
            String authorityPayloadSha256,
            String approvalFileSha256) { }
}
