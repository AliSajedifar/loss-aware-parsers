package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Fail-closed validator for detached subject approvals over exact immutable bytes. */
public final class SubjectAuthorityApprovalV2Validator {
    private static final ObjectMapper JSON = new ObjectMapper(
            com.fasterxml.jackson.core.JsonFactory.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());
    private static final ObjectMapper YAML = new ObjectMapper(YAMLFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());

    public Validation validate(Path repositoryRoot, Path approvalFile, Expectation expected) {
        try {
            Path root = repositoryRoot.toAbsolutePath().normalize();
            Path approvalPath = approvalFile.toAbsolutePath().normalize();
            if (!Files.isRegularFile(approvalPath)) {
                throw invalid("Detached subject approval is missing: " + approvalPath);
            }
            ObjectNode approval = (ObjectNode) object(JSON.readTree(Files.readAllBytes(approvalPath)),
                    "detached approval");
            exact(approval, "/approval_contract_version",
                    SubjectAuthorityApprovalV2Writer.CONTRACT_VERSION);
            exact(approval, "/approval_classification",
                    SubjectAuthorityApprovalV2Writer.CLASSIFICATION);
            equal(expected.subjectId(), text(approval, "/subject_id"), "approval subject");
            validateSeal(approval);
            validateBoundFile(root, approval.at("/package_index"), expected.packageIndex(),
                    "package index");
            validateBoundFile(root, approval.at("/authority"), expected.authority(), "authority");
            validateBoundFile(root, approval.at("/validation"), expected.validation(), "validation");
            if (expected.independentReview() != null) {
                validateBoundFile(root, approval.at("/independent_review"),
                        expected.independentReview(), "independent review");
            }

            equal(expected.authorityId(), text(approval, "/authority/authority_id"),
                    "authority ID");
            equal(expected.authorityVersion(), text(approval, "/authority/authority_version"),
                    "authority version");
            JsonNode authority = parseAuthority(resolve(root, expected.authority().path()));
            equal(expected.authorityId(), text(authority, "/authority_id"),
                    "bound authority ID");
            equal(expected.authorityVersion(), text(authority, "/authority_version"),
                    "bound authority version");
            equal(expected.authorityPayloadSha256(),
                    SubjectAuthorityApprovalV2Codec.sha256Hex(
                            SubjectAuthorityApprovalV2Codec.canonicalBytes(authority)),
                    "authority canonical payload");
            equal(expected.authorityPayloadSha256(),
                    text(approval, "/authority/canonical_payload_sha256"),
                    "approval authority payload");
            equal(expected.repositoryRevision(), text(approval, "/repository/revision"),
                    "repository revision");
            equal(expected.repositoryTree(), text(approval, "/repository/tree"),
                    "repository tree");
            validateInventories(approval, expected.inventoryHashes());
            equal(expected.communicationTypes(), strings(approval, "/communication_scope/types"),
                    "communication types");
            equal(expected.subjectRuleIds(),
                    strings(approval, "/communication_scope/subject_rule_ids"),
                    "subject rule IDs");
            if (number(approval, "/execution_scope/fresh_serial_semantic_executions") != 2) {
                throw invalid("Approval must authorize exactly two future serial semantic executions");
            }
            exact(approval, "/execution_scope/process_model", "FRESH_SERIAL_JVM_PER_EXECUTION");
            exact(approval, "/approval_scope/scope", SubjectAuthorityApprovalV2Writer.SCOPE);
            exact(approval, "/approval_scope/decision", SubjectAuthorityApprovalV2Writer.DECISION);
            exact(approval, "/reviewer_identity/identity_type", "ED25519_PUBLIC_KEY_SHA256");
            requiredInstant(approval, "/approved_at");
            String fingerprint = text(approval, "/approval_seal/public_key_sha256");
            equal(fingerprint, text(approval, "/reviewer_identity/key_fingerprint_sha256"),
                    "reviewer fingerprint");
            exact(approval, "/reviewer_identity/independence", "SEPARATE_APPROVAL_PROCESS");
            return new Validation("MICROSERVICE_SUBJECT_AUTHORITY_APPROVAL_V2_CLOSED",
                    expected.subjectId(), expected.authorityId(),
                    SubjectAuthorityApprovalV2Codec.sha256Hex(Files.readAllBytes(approvalPath)),
                    fingerprint);
        } catch (IllegalArgumentException failure) {
            throw failure;
        } catch (Exception failure) {
            throw invalid("Detached subject approval v2 validation failed: "
                    + failure.getMessage(), failure);
        }
    }

    private static void validateSeal(ObjectNode approval) throws Exception {
        JsonNode seal = object(approval.at("/approval_seal"), "approval seal");
        exact(seal, "/algorithm", "Ed25519");
        exact(seal, "/public_key_encoding", "X.509");
        exact(seal, "/canonicalization", SubjectAuthorityApprovalV2Codec.CANONICALIZATION);
        byte[] publicBytes = decode(text(seal, "/public_key_base64"), "public key");
        equal(SubjectAuthorityApprovalV2Codec.sha256Hex(publicBytes),
                text(seal, "/public_key_sha256"), "public-key fingerprint");
        byte[] payload = SubjectAuthorityApprovalV2Codec.signedPayload(approval);
        if (number(seal, "/signed_payload_bytes") != payload.length) {
            throw invalid("Signed payload byte length differs");
        }
        equal(SubjectAuthorityApprovalV2Codec.sha256Hex(payload),
                text(seal, "/signed_payload_sha256"), "signed payload SHA-256");
        PublicKey key = KeyFactory.getInstance("Ed25519")
                .generatePublic(new X509EncodedKeySpec(publicBytes));
        Signature verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(key);
        verifier.update(payload);
        if (!verifier.verify(decode(text(seal, "/signature_base64"), "signature"))) {
            throw invalid("Detached approval signature is invalid");
        }
    }

    private static void validateBoundFile(Path root, JsonNode actual,
                                          SubjectAuthorityApprovalV2Writer.FileBinding expected,
                                          String label) throws Exception {
        object(actual, label + " binding");
        equal(expected.path(), text(actual, "/path"), label + " path");
        if (number(actual, "/bytes") != expected.bytes()) {
            throw invalid(label + " declared bytes differ");
        }
        equal(expected.sha256(), text(actual, "/sha256"), label + " declared SHA-256");
        Path file = resolve(root, expected.path());
        if (!Files.isRegularFile(file) || Files.size(file) != expected.bytes()
                || !SubjectAuthorityApprovalV2Codec.sha256Hex(Files.readAllBytes(file))
                .equals(expected.sha256())) {
            throw invalid(label + " live bytes differ");
        }
    }

    private static void validateInventories(JsonNode approval, Map<String, String> expected) {
        JsonNode actual = object(approval.at("/inventory_hashes"), "inventory hashes");
        Map<String, String> values = new TreeMap<>();
        actual.fields().forEachRemaining(entry -> {
            if (!entry.getValue().isTextual()) throw invalid("Inventory hash must be text");
            values.put(entry.getKey(), entry.getValue().textValue());
        });
        equal(new TreeMap<>(expected), values, "inventory hashes");
    }

    private static JsonNode parseAuthority(Path file) throws Exception {
        byte[] bytes = Files.readAllBytes(file);
        try {
            return object(JSON.readTree(bytes), "authority");
        } catch (Exception jsonFailure) {
            return object(YAML.readTree(bytes), "authority");
        }
    }

    private static List<String> strings(JsonNode root, String pointer) {
        JsonNode values = root.at(pointer);
        if (!values.isArray()) throw invalid("Missing array: " + pointer);
        List<String> result = new ArrayList<>();
        values.forEach(value -> {
            if (!value.isTextual() || value.textValue().isBlank()) {
                throw invalid("Invalid array text at " + pointer);
            }
            result.add(value.textValue());
        });
        List<String> canonical = result.stream().distinct().sorted().toList();
        if (!canonical.equals(result)) throw invalid("Array is not unique and sorted: " + pointer);
        return canonical;
    }

    private static Instant requiredInstant(JsonNode root, String pointer) {
        try {
            return Instant.parse(text(root, pointer));
        } catch (Exception failure) {
            throw invalid("Invalid instant: " + pointer, failure);
        }
    }

    private static Path resolve(Path root, String relative) {
        Path path = root.resolve(relative.replace('/', java.io.File.separatorChar)).normalize();
        if (!path.startsWith(root)) throw invalid("Approval-bound path escapes repository");
        return path;
    }

    private static byte[] decode(String value, String label) {
        try { return Base64.getDecoder().decode(value); }
        catch (IllegalArgumentException failure) { throw invalid("Invalid Base64 " + label, failure); }
    }

    private static JsonNode object(JsonNode value, String label) {
        if (value == null || !value.isObject()) throw invalid(label + " must be an object");
        return value;
    }

    private static String text(JsonNode root, String pointer) {
        JsonNode value = root.at(pointer);
        if (!value.isTextual() || value.textValue().isBlank()) {
            throw invalid("Missing text: " + pointer);
        }
        return value.textValue();
    }

    private static long number(JsonNode root, String pointer) {
        JsonNode value = root.at(pointer);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 0) {
            throw invalid("Missing non-negative integer: " + pointer);
        }
        return value.longValue();
    }

    private static void exact(JsonNode root, String pointer, String expected) {
        equal(expected, text(root, pointer), "unexpected value at " + pointer);
    }

    private static void equal(Object expected, Object actual, String label) {
        if (!expected.equals(actual)) {
            throw invalid(label + " differs: expected " + expected + " but was " + actual);
        }
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }

    private static IllegalArgumentException invalid(String message, Throwable cause) {
        return new IllegalArgumentException(message, cause);
    }

    public record Expectation(
            String subjectId, String authorityId, String authorityVersion,
            SubjectAuthorityApprovalV2Writer.FileBinding authority,
            String authorityPayloadSha256,
            SubjectAuthorityApprovalV2Writer.FileBinding packageIndex,
            SubjectAuthorityApprovalV2Writer.FileBinding validation,
            SubjectAuthorityApprovalV2Writer.FileBinding independentReview,
            String repositoryRevision, String repositoryTree,
            Map<String, String> inventoryHashes,
            List<String> communicationTypes, List<String> subjectRuleIds) {
        public Expectation {
            if (subjectId == null || subjectId.isBlank() || authorityId == null
                    || authorityId.isBlank() || authorityVersion == null
                    || authorityVersion.isBlank() || authority == null || packageIndex == null
                    || validation == null || authorityPayloadSha256 == null
                    || !authorityPayloadSha256.matches("[0-9a-f]{64}")
                    || repositoryRevision == null || !repositoryRevision.matches("[0-9a-f]{40}")
                    || repositoryTree == null || !repositoryTree.matches("[0-9a-f]{40}")
                    || inventoryHashes == null || inventoryHashes.isEmpty()
                    || communicationTypes == null || communicationTypes.isEmpty()
                    || subjectRuleIds == null || subjectRuleIds.isEmpty()) {
                throw new IllegalArgumentException("Approval expectation is incomplete");
            }
            inventoryHashes = Map.copyOf(inventoryHashes);
            communicationTypes = communicationTypes.stream().distinct().sorted().toList();
            subjectRuleIds = subjectRuleIds.stream().distinct().sorted().toList();
        }
    }

    public record Validation(String gate, String subjectId, String authorityId,
                             String approvalSha256, String reviewerFingerprint) { }
}
