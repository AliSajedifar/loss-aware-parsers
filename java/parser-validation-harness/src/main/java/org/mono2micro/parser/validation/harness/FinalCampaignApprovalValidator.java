package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.mono2micro.parser.contract.Hashing;

/** Cryptographic integrity and registry authorization for the final-campaign trust domain. */
public final class FinalCampaignApprovalValidator {
    /** Historical contract; retained byte-for-byte at its public v1 API boundary. */
    public static final String VERSION = "final-java-campaign-approval-v1";
    public static final String VERSION_V2 = "final-campaign-approval-v2";
    public static final String DECISION =
            "APPROVE_FINAL_CAMPAIGN_AUTHORITY_FOR_TWO_SERIAL_EXECUTIONS";
    public static final String DECISION_V2 =
            "APPROVE_FINALIZED_CAMPAIGN_AUTHORITY_FOR_DECLARED_EXECUTION_PLAN";
    public static final String CLASSIFICATION_V2 =
            "EXTERNAL_FINAL_JAVA_CAMPAIGN_APPROVAL";
    public static final String CANONICALIZATION =
            "UTF-8 JSON with recursively sorted object keys; approval_seal removed";
    public static final String SUBJECT_INDEX = "SUBJECT_INDEX";
    public static final String SEMANTIC_PREDECESSOR_INDEX = "SEMANTIC_PREDECESSOR_INDEX";

    private static final ObjectMapper JSON = new ObjectMapper(
            com.fasterxml.jackson.core.JsonFactory.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());
    private static final ObjectMapper YAML = new ObjectMapper(YAMLFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());
    private static final Set<String> ROOT_FIELDS_V1 = Set.of(
            "approval_version", "campaign_id", "authority_sha256", "registry_sha256",
            "reviewer_id", "reviewer_key_sha256", "scope", "decision", "approved_at",
            "approval_seal");
    private static final Set<String> ROOT_FIELDS_V2 = Set.of(
            "approval_version", "campaign_id", "profile_id", "authority_family",
            "authority_id", "authority_version", "authority_path", "authority_file_sha256",
            "authority_canonical_payload_sha256", "registry_path", "registry_sha256",
            "external_engineering_review_path", "external_engineering_review_sha256",
            "implementation_commit", "implementation_tree", "schema_2_1_sha256",
            "java_extension_sha256", "index_kind", "index_path", "index_sha256",
            "execution_plan_sha256", "approval_path", "reviewer_id", "reviewer_key_sha256",
            "scope", "classification", "decision", "approved_at", "approval_seal");
    private static final Set<String> SEAL_FIELDS = Set.of(
            "algorithm", "public_key_encoding", "public_key_base64", "public_key_sha256",
            "canonicalization", "signed_payload_bytes", "signed_payload_sha256",
            "signature_base64");

    /** Verifies only historical v1 document shape, payload binding and signature integrity. */
    public SignatureIntegrity verifySignature(Path approvalFile) {
        try {
            Path file = regular(approvalFile, "final campaign approval");
            byte[] approvalBytes = Files.readAllBytes(file);
            ObjectNode approval = object(JSON.readTree(approvalBytes), "final campaign approval");
            requireFields(approval, ROOT_FIELDS_V1, "final campaign approval");
            requireText(approval, "approval_version", VERSION);
            requireText(approval, "decision", DECISION);
            String approvedAt = requiredInstant(approval, "approved_at").toString();
            requireSha256(approval, "authority_sha256");
            requireSha256(approval, "registry_sha256");
            String reviewerFingerprint = requireSha256(approval, "reviewer_key_sha256");
            PublicKey signingKey = validateSeal(approval, reviewerFingerprint);
            return new SignatureIntegrity(file, Hashing.sha256Hex(approvalBytes),
                    requiredText(approval, "campaign_id"), requiredText(approval,
                    "authority_sha256"), requiredText(approval, "registry_sha256"),
                    requiredText(approval, "reviewer_id"), reviewerFingerprint,
                    requiredText(approval, "scope"), approvedAt, signingKey);
        } catch (IllegalArgumentException failure) {
            throw failure;
        } catch (Exception failure) {
            throw invalid("Final campaign signature validation failed: " + failure.getMessage(),
                    failure);
        }
    }

    /**
     * Validates the exact v2 document, invoked/self path equality, live bound-file hashes,
     * authority canonical-payload hash, and Ed25519 signature.
     */
    public SignatureIntegrityV2 verifySignatureV2(Path repositoryRoot, Path approvalFile) {
        try {
            Path root = repositoryRoot.toAbsolutePath().normalize();
            if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(root))
                throw invalid("Approval repository root is absent or linked: " + root);
            Path file = regular(approvalFile, "final campaign approval v2");
            if (!file.startsWith(root))
                throw invalid("Invoked approval path is outside the repository root");
            byte[] approvalBytes = Files.readAllBytes(file);
            ObjectNode approval = object(JSON.readTree(approvalBytes),
                    "final campaign approval v2");
            requireFields(approval, ROOT_FIELDS_V2, "final campaign approval v2");
            requireText(approval, "approval_version", VERSION_V2);
            requireText(approval, "profile_id", TrustedReviewerRegistry.REQUIRED_PROFILE);
            String family = requiredText(approval, "authority_family");
            if (!Set.of(TrustedReviewerRegistry.SEMANTIC_AUTHORITY_FAMILY,
                    TrustedReviewerRegistry.DERIVATION_AUTHORITY_FAMILY).contains(family))
                throw invalid("Unsupported approval authority family: " + family);
            requireText(approval, "classification", CLASSIFICATION_V2);
            requireText(approval, "decision", DECISION_V2);
            String scope = requiredText(approval, "scope");
            String expectedScope = TrustedReviewerRegistry.SEMANTIC_AUTHORITY_FAMILY.equals(family)
                    ? TrustedReviewerRegistry.SEMANTIC_APPROVAL_SCOPE
                    : TrustedReviewerRegistry.DERIVATION_APPROVAL_SCOPE;
            if (!expectedScope.equals(scope))
                throw invalid("Approval scope does not match its authority family");

            Instant approvedAt = requiredInstant(approval, "approved_at");
            requireGit(approval, "implementation_commit");
            requireGit(approval, "implementation_tree");
            requireSha256(approval, "schema_2_1_sha256");
            requireSha256(approval, "java_extension_sha256");
            requireSha256(approval, "execution_plan_sha256");
            String reviewerFingerprint = requireSha256(approval, "reviewer_key_sha256");

            String authorityPath = requiredRepositoryPath(approval, "authority_path");
            String registryPath = requiredRepositoryPath(approval, "registry_path");
            String reviewPath = requiredRepositoryPath(approval,
                    "external_engineering_review_path");
            String indexPath = requiredRepositoryPath(approval, "index_path");
            String approvalPath = requiredRepositoryPath(approval, "approval_path");
            String invokedPath = logicalPath(root, file);
            if (!invokedPath.equals(approvalPath))
                throw invalid("Invoked approval path differs from approval self-declared path");

            String indexKind = requiredText(approval, "index_kind");
            String expectedIndexKind = TrustedReviewerRegistry.SEMANTIC_AUTHORITY_FAMILY
                    .equals(family) ? SUBJECT_INDEX : SEMANTIC_PREDECESSOR_INDEX;
            if (!expectedIndexKind.equals(indexKind))
                throw invalid("Approval index kind does not match its authority family");

            String authorityFileSha = verifyBoundFile(root, authorityPath,
                    approval, "authority_file_sha256", "campaign authority");
            String registrySha = verifyBoundFile(root, registryPath,
                    approval, "registry_sha256", "trusted reviewer registry");
            String reviewSha = verifyBoundFile(root, reviewPath, approval,
                    "external_engineering_review_sha256", "external engineering review");
            String indexSha = verifyBoundFile(root, indexPath, approval,
                    "index_sha256", "campaign index");
            String canonicalAuthoritySha = canonicalDocumentSha256(resolve(root, authorityPath));
            requireText(approval, "authority_canonical_payload_sha256",
                    canonicalAuthoritySha);
            PublicKey signingKey = validateSeal(approval, reviewerFingerprint);

            return new SignatureIntegrityV2(file, Hashing.sha256Hex(approvalBytes), root,
                    requiredText(approval, "campaign_id"), TrustedReviewerRegistry.REQUIRED_PROFILE,
                    family, requiredText(approval, "authority_id"),
                    requiredText(approval, "authority_version"), authorityPath,
                    authorityFileSha, canonicalAuthoritySha, registryPath, registrySha,
                    reviewPath, reviewSha, requiredText(approval, "implementation_commit"),
                    requiredText(approval, "implementation_tree"),
                    requiredText(approval, "schema_2_1_sha256"),
                    requiredText(approval, "java_extension_sha256"), indexKind, indexPath,
                    indexSha, requiredText(approval, "execution_plan_sha256"), approvalPath,
                    requiredText(approval, "reviewer_id"), reviewerFingerprint, scope,
                    CLASSIFICATION_V2, approvedAt, signingKey);
        } catch (IllegalArgumentException failure) {
            throw failure;
        } catch (Exception failure) {
            throw invalid("Final campaign approval v2 validation failed: "
                    + failure.getMessage(), failure);
        }
    }

    /** Applies historical v1 reviewer authorization after signature integrity passes. */
    public AuthorizedCampaignApproval authorize(SignatureIntegrity integrity,
                                                 TrustedReviewerRegistry registry,
                                                 String expectedAuthoritySha256) {
        if (integrity == null || registry == null)
            throw invalid("Signature integrity and trusted reviewer registry are required");
        if (!registry.campaignId().equals(integrity.campaignId()))
            throw invalid("Approval campaign differs from the trusted reviewer registry");
        if (!registry.registrySha256().equals(integrity.registrySha256()))
            throw invalid("Approval does not bind the exact trusted reviewer registry bytes");
        if (!expectedAuthoritySha256.equals(integrity.authoritySha256()))
            throw invalid("Approval authority hash differs from the frozen campaign authority");
        TrustedReviewerRegistry.ReviewerKey key = registry.requireAuthorized(
                integrity.reviewerId(), integrity.reviewerKeySha256(), integrity.scope());
        if (!key.publicKey().equals(integrity.signingKey()))
            throw invalid("Signature key differs from the registry-authorized public key");
        return new AuthorizedCampaignApproval(integrity.approvalFile(), integrity.approvalSha256(),
                integrity.campaignId(), integrity.authoritySha256(), integrity.registrySha256(),
                integrity.reviewerId(), integrity.reviewerKeySha256(), integrity.scope(),
                integrity.approvedAt());
    }

    /** Authorizes every v2 binding against the finalized authority expectation and registry. */
    public AuthorizedCampaignApprovalV2 authorizeV2(SignatureIntegrityV2 integrity,
                                                     TrustedReviewerRegistry registry,
                                                     ApprovalExpectationV2 expected) {
        if (integrity == null || registry == null || expected == null)
            throw invalid("V2 signature, registry, and authority expectation are required");
        if (!registry.isV2()) throw invalid("V2 approval requires a v2 trusted reviewer registry");
        if (!expected.equals(integrity.expectation()))
            throw invalid("Approval v2 bindings differ from the finalized campaign authority");
        if (!registry.campaignId().equals(integrity.campaignId()))
            throw invalid("Approval campaign differs from the trusted reviewer registry");
        if (!registry.registrySha256().equals(integrity.registrySha256()))
            throw invalid("Approval does not bind the exact trusted reviewer registry bytes");
        Path boundRegistry = resolve(integrity.repositoryRoot(), integrity.registryPath());
        if (!registry.registryFile().equals(boundRegistry))
            throw invalid("Loaded registry path differs from the approval-bound registry path");
        TrustedReviewerRegistry.ReviewerKey key = registry.requireAuthorizedV2(
                integrity.reviewerId(), integrity.reviewerKeySha256(), integrity.scope(),
                integrity.authorityFamily(), integrity.profileId(),
                integrity.implementationCommit(), integrity.approvedAt());
        if (!key.publicKey().equals(integrity.signingKey()))
            throw invalid("Signature key differs from the registry-authorized public key");
        return new AuthorizedCampaignApprovalV2(integrity.approvalFile(),
                integrity.approvalSha256(), integrity.expectation(), integrity.reviewerId(),
                integrity.reviewerKeySha256(), integrity.approvedAt());
    }

    public static byte[] canonicalPayload(ObjectNode approval) throws Exception {
        ObjectNode payload = approval.deepCopy();
        payload.remove("approval_seal");
        return JSON.writeValueAsBytes(sorted(payload));
    }

    /** Canonical hash used by v2 approvals for JSON or YAML authority payloads. */
    public static String canonicalDocumentSha256(Path document) throws Exception {
        byte[] bytes = Files.readAllBytes(regular(document, "canonical document"));
        JsonNode parsed;
        try { parsed = JSON.readTree(bytes); }
        catch (Exception jsonFailure) { parsed = YAML.readTree(bytes); }
        if (parsed == null || !parsed.isObject())
            throw invalid("Canonical document must be an object");
        return FinalCampaignAuthorityPlan.canonicalPayloadSha256(parsed);
    }

    private static PublicKey validateSeal(ObjectNode approval, String reviewerFingerprint)
            throws Exception {
        JsonNode seal = approval.get("approval_seal");
        if (seal == null || !seal.isObject()) throw invalid("approval_seal must be an object");
        requireFields(seal, SEAL_FIELDS, "approval_seal");
        requireText(seal, "algorithm", "Ed25519");
        requireText(seal, "public_key_encoding", "X.509");
        requireText(seal, "canonicalization", CANONICALIZATION);
        byte[] publicKeyBytes = decode(requiredText(seal, "public_key_base64"), "public key");
        String publicKeyHash = Hashing.sha256Hex(publicKeyBytes);
        requireText(seal, "public_key_sha256", publicKeyHash);
        if (!reviewerFingerprint.equals(publicKeyHash))
            throw invalid("Approval reviewer key fingerprint differs from its signing key");
        byte[] payload = canonicalPayload(approval);
        JsonNode bytesNode = seal.get("signed_payload_bytes");
        if (bytesNode == null || !bytesNode.canConvertToLong()
                || bytesNode.longValue() != payload.length)
            throw invalid("Approval signed payload byte count differs");
        requireText(seal, "signed_payload_sha256", Hashing.sha256Hex(payload));
        PublicKey publicKey = KeyFactory.getInstance("Ed25519")
                .generatePublic(new X509EncodedKeySpec(publicKeyBytes));
        Signature verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(publicKey);
        verifier.update(payload);
        if (!verifier.verify(decode(requiredText(seal, "signature_base64"), "signature")))
            throw invalid("Final campaign approval signature is invalid");
        return publicKey;
    }

    private static String verifyBoundFile(Path root, String logicalPath, JsonNode approval,
                                          String hashField, String label) throws Exception {
        String expected = requireSha256(approval, hashField);
        String actual = Hashing.sha256HexOfFile(regular(resolve(root, logicalPath), label));
        if (!expected.equals(actual)) throw invalid(label + " SHA-256 differs: " + logicalPath);
        return actual;
    }

    private static JsonNode sorted(JsonNode value) {
        if (value.isObject()) {
            ObjectNode result = JSON.createObjectNode();
            List<String> names = new ArrayList<>();
            value.fieldNames().forEachRemaining(names::add);
            names.sort(Comparator.naturalOrder());
            names.forEach(name -> result.set(name, sorted(value.get(name))));
            return result;
        }
        if (value.isArray()) {
            ArrayNode result = JSON.createArrayNode();
            value.forEach(child -> result.add(sorted(child)));
            return result;
        }
        return value.deepCopy();
    }

    private static ObjectNode object(JsonNode value, String label) {
        if (!(value instanceof ObjectNode object)) throw invalid(label + " must be an object");
        return object;
    }

    private static void requireFields(JsonNode value, Set<String> expected, String label) {
        Set<String> actual = new HashSet<>();
        value.fieldNames().forEachRemaining(actual::add);
        if (!actual.equals(expected))
            throw invalid(label + " fields differ: expected " + expected + " but was " + actual);
    }

    private static String requiredText(JsonNode value, String field) {
        JsonNode child = value.get(field);
        if (child == null || !child.isTextual() || child.textValue().isBlank())
            throw invalid("Missing non-blank approval field: " + field);
        return child.textValue();
    }

    private static String requiredRepositoryPath(JsonNode value, String field) {
        String path = requiredText(value, field);
        if (path.indexOf('\\') >= 0 || path.startsWith("/")
                || path.matches("^[A-Za-z]:.*") || path.contains("//"))
            throw invalid(field + " must be a repository-relative POSIX path");
        Path normalized = Path.of(path.replace('/', java.io.File.separatorChar)).normalize();
        if (normalized.isAbsolute() || normalized.startsWith("..")
                || !path.equals(normalized.toString().replace('\\', '/')))
            throw invalid(field + " must be a normalized repository-relative POSIX path");
        return path;
    }

    private static String requireSha256(JsonNode value, String field) {
        String text = requiredText(value, field);
        if (!text.matches("[0-9a-f]{64}")) throw invalid(field + " must be lowercase SHA-256");
        return text;
    }

    private static String requireGit(JsonNode value, String field) {
        String text = requiredText(value, field);
        if (!text.matches("[0-9a-f]{40}")) throw invalid(field + " must be lowercase 40-hex");
        return text;
    }

    private static Instant requiredInstant(JsonNode value, String field) {
        try { return Instant.parse(requiredText(value, field)); }
        catch (DateTimeParseException invalidTime) {
            throw invalid(field + " must be an ISO-8601 instant", invalidTime);
        }
    }

    private static void requireText(JsonNode value, String field, String expected) {
        String actual = requiredText(value, field);
        if (!expected.equals(actual))
            throw invalid(field + " differs: expected " + expected + " but was " + actual);
    }

    private static String logicalPath(Path root, Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    private static Path resolve(Path root, String logicalPath) {
        Path result = root.resolve(logicalPath.replace('/', java.io.File.separatorChar)).normalize();
        if (!result.startsWith(root)) throw invalid("Approval-bound path escapes repository");
        return result;
    }

    private static Path regular(Path value, String label) {
        Path path = value.toAbsolutePath().normalize();
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path))
            throw invalid(label + " is absent or linked: " + path);
        return path;
    }

    private static byte[] decode(String encoded, String label) {
        try { return Base64.getDecoder().decode(encoded); }
        catch (IllegalArgumentException failure) { throw invalid("Invalid Base64 " + label, failure); }
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }

    private static IllegalArgumentException invalid(String message, Throwable cause) {
        return new IllegalArgumentException(message, cause);
    }

    public record SignatureIntegrity(Path approvalFile, String approvalSha256, String campaignId,
                                     String authoritySha256, String registrySha256,
                                     String reviewerId, String reviewerKeySha256, String scope,
                                     String approvedAt, PublicKey signingKey) { }

    public record AuthorizedCampaignApproval(Path approvalFile, String approvalSha256,
                                             String campaignId, String authoritySha256,
                                             String registrySha256, String reviewerId,
                                             String reviewerKeySha256, String scope,
                                             String approvedAt) { }

    public record ApprovalExpectationV2(
            String campaignId, String profileId, String authorityFamily, String authorityId,
            String authorityVersion, String authorityPath, String authorityFileSha256,
            String authorityCanonicalPayloadSha256, String registryPath, String registrySha256,
            String externalEngineeringReviewPath, String externalEngineeringReviewSha256,
            String implementationCommit, String implementationTree, String schema21Sha256,
            String javaExtensionSha256, String indexKind, String indexPath, String indexSha256,
            String executionPlanSha256, String approvalPath, String scope, String classification) { }

    public record SignatureIntegrityV2(
            Path approvalFile, String approvalSha256, Path repositoryRoot, String campaignId,
            String profileId, String authorityFamily, String authorityId, String authorityVersion,
            String authorityPath, String authorityFileSha256,
            String authorityCanonicalPayloadSha256, String registryPath, String registrySha256,
            String externalEngineeringReviewPath, String externalEngineeringReviewSha256,
            String implementationCommit, String implementationTree, String schema21Sha256,
            String javaExtensionSha256, String indexKind, String indexPath, String indexSha256,
            String executionPlanSha256, String approvalPath, String reviewerId,
            String reviewerKeySha256, String scope, String classification, Instant approvedAt,
            PublicKey signingKey) {
        public ApprovalExpectationV2 expectation() {
            return new ApprovalExpectationV2(campaignId, profileId, authorityFamily, authorityId,
                    authorityVersion, authorityPath, authorityFileSha256,
                    authorityCanonicalPayloadSha256, registryPath, registrySha256,
                    externalEngineeringReviewPath, externalEngineeringReviewSha256,
                    implementationCommit, implementationTree, schema21Sha256, javaExtensionSha256,
                    indexKind, indexPath, indexSha256, executionPlanSha256, approvalPath, scope,
                    classification);
        }
    }

    public record AuthorizedCampaignApprovalV2(
            Path approvalFile, String approvalSha256, ApprovalExpectationV2 expectation,
            String reviewerId, String reviewerKeySha256, Instant approvedAt) { }
}
