package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/** Generic create-once writer for a version-neutral detached subject approval. */
public final class SubjectAuthorityApprovalV2Writer {
    public static final String CONTRACT_VERSION =
            "stage-8-microservice-subject-authority-approval-v2";
    public static final String CLASSIFICATION = "SCIENTIFIC_SUBJECT_AUTHORITY";
    public static final String SCOPE = "EXACT_PREPARED_SUBJECT_PACKAGE";
    public static final String DECISION =
            "APPROVE_EXACT_SUBJECT_PACKAGE_FOR_TWO_FUTURE_SERIAL_SEMANTIC_EXECUTIONS";
    private static final ObjectMapper JSON = new ObjectMapper();

    public ObjectNode writeNew(Path output, ApprovalRequest request,
                               PrivateKey privateKey, PublicKey publicKey) throws Exception {
        if (request == null || privateKey == null || publicKey == null) {
            throw new IllegalArgumentException("Approval request and Ed25519 key pair are required");
        }
        Path file = output.toAbsolutePath().normalize();
        if (Files.exists(file)) throw new IllegalArgumentException("Approval output already exists: " + file);
        if (file.getParent() == null || !Files.isDirectory(file.getParent())) {
            throw new IllegalArgumentException("Approval output parent is absent: " + file);
        }

        ObjectNode approval = JSON.createObjectNode();
        approval.put("approval_contract_version", CONTRACT_VERSION);
        approval.put("subject_id", request.subjectId());
        approval.put("approval_classification", CLASSIFICATION);
        approval.put("approved_at", request.approvedAt().toString());
        bindFile(approval.putObject("authority"), request.authority());
        approval.withObject("authority").put("authority_id", request.authorityId())
                .put("authority_version", request.authorityVersion())
                .put("canonical_payload_sha256", request.authorityPayloadSha256());
        bindFile(approval.putObject("package_index"), request.packageIndex());
        bindFile(approval.putObject("validation"), request.validation());
        if (request.independentReview() != null) {
            bindFile(approval.putObject("independent_review"), request.independentReview());
        }
        approval.putObject("repository").put("revision", request.repositoryRevision())
                .put("tree", request.repositoryTree());
        ObjectNode inventories = approval.putObject("inventory_hashes");
        request.inventoryHashes().entrySet().stream().sorted(Map.Entry.comparingByKey())
                .forEach(entry -> inventories.put(entry.getKey(), entry.getValue()));
        ObjectNode communication = approval.putObject("communication_scope");
        addSorted(communication.putArray("types"), request.communicationTypes());
        addSorted(communication.putArray("subject_rule_ids"), request.subjectRuleIds());
        approval.putObject("execution_scope")
                .put("fresh_serial_semantic_executions", request.semanticExecutionCount())
                .put("process_model", "FRESH_SERIAL_JVM_PER_EXECUTION")
                .put("scope", "SEMANTIC_ANALYSIS_ONLY; SERVICE_DEPENDENCY_REQUIRES_SEPARATE_GATE");
        approval.putObject("approval_scope").put("scope", SCOPE).put("decision", DECISION);
        ObjectNode reviewer = approval.putObject("reviewer_identity");
        reviewer.put("identity_type", "ED25519_PUBLIC_KEY_SHA256")
                .put("key_fingerprint_sha256",
                        SubjectAuthorityApprovalV2Codec.publicKeyFingerprint(publicKey))
                .put("reviewer_id", request.reviewerId())
                .put("independence", "SEPARATE_APPROVAL_PROCESS");

        byte[] payload = SubjectAuthorityApprovalV2Codec.signedPayload(approval);
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(privateKey);
        signer.update(payload);
        ObjectNode seal = approval.putObject("approval_seal");
        seal.put("algorithm", "Ed25519").put("public_key_encoding", "X.509")
                .put("canonicalization", SubjectAuthorityApprovalV2Codec.CANONICALIZATION)
                .put("public_key_base64", Base64.getEncoder().encodeToString(publicKey.getEncoded()))
                .put("public_key_sha256",
                        SubjectAuthorityApprovalV2Codec.publicKeyFingerprint(publicKey))
                .put("signed_payload_bytes", payload.length)
                .put("signed_payload_sha256", SubjectAuthorityApprovalV2Codec.sha256Hex(payload))
                .put("signature_base64", Base64.getEncoder().encodeToString(signer.sign()));
        Files.write(file, JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(approval),
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        return approval;
    }

    private static void bindFile(ObjectNode node, FileBinding binding) {
        node.put("path", binding.path()).put("bytes", binding.bytes())
                .put("sha256", binding.sha256());
    }

    private static void addSorted(ArrayNode target, List<String> values) {
        values.stream().distinct().sorted().forEach(target::add);
    }

    public record FileBinding(String path, long bytes, String sha256) {
        public FileBinding {
            if (path == null || path.isBlank() || bytes < 0
                    || sha256 == null || !sha256.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Approval file binding is invalid");
            }
        }
    }

    public record ApprovalRequest(
            String subjectId, String authorityId, String authorityVersion,
            FileBinding authority, String authorityPayloadSha256,
            FileBinding packageIndex, FileBinding validation, FileBinding independentReview,
            String repositoryRevision, String repositoryTree,
            Map<String, String> inventoryHashes,
            List<String> communicationTypes, List<String> subjectRuleIds,
            int semanticExecutionCount, String reviewerId, Instant approvedAt) {
        public ApprovalRequest {
            if (subjectId == null || subjectId.isBlank() || authorityId == null
                    || authorityId.isBlank() || authorityVersion == null
                    || authorityVersion.isBlank() || authority == null || packageIndex == null
                    || validation == null || authorityPayloadSha256 == null
                    || !authorityPayloadSha256.matches("[0-9a-f]{64}")
                    || repositoryRevision == null || !repositoryRevision.matches("[0-9a-f]{40}")
                    || repositoryTree == null || !repositoryTree.matches("[0-9a-f]{40}")
                    || inventoryHashes == null || inventoryHashes.isEmpty()
                    || communicationTypes == null || communicationTypes.isEmpty()
                    || subjectRuleIds == null || subjectRuleIds.isEmpty()
                    || semanticExecutionCount != 2 || reviewerId == null || reviewerId.isBlank()
                    || approvedAt == null) {
                throw new IllegalArgumentException("Approval request is incomplete");
            }
            inventoryHashes = Map.copyOf(inventoryHashes);
            communicationTypes = communicationTypes.stream().distinct().sorted().toList();
            subjectRuleIds = subjectRuleIds.stream().distinct().sorted().toList();
        }
    }
}
