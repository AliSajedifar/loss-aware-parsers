package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.mono2micro.parser.contract.Hashing;

/** Frozen campaign-level reviewer-key registry, deliberately external to approval objects. */
public final class TrustedReviewerRegistry {
    /** Historical contract. Kept unchanged for read-only v1 campaign validation. */
    public static final String VERSION = "final-java-trusted-reviewer-registry-v1";
    public static final String VERSION_V2 = "final-trusted-reviewer-registry-v2";
    public static final String REQUIRED_REVIEWER_ROLE =
            "EXTERNAL_FINAL_JAVA_CAMPAIGN_REVIEWER";
    public static final String REQUIRED_PROFILE =
            "JAVA_TEN_SUBJECT_VALIDATED_PROFILE_V1";
    public static final String SEMANTIC_AUTHORITY_FAMILY =
            FinalCampaignAuthorityPlan.SEMANTIC_FAMILY;
    public static final String DERIVATION_AUTHORITY_FAMILY =
            FinalCampaignAuthorityPlan.DERIVATION_FAMILY;
    public static final String SEMANTIC_APPROVAL_SCOPE = "FINAL_JAVA_SEMANTIC_CAMPAIGN";
    public static final String DERIVATION_APPROVAL_SCOPE = "FINAL_JAVA_DERIVATION_CAMPAIGN";
    public static final String INDEPENDENCE_STATEMENT =
            "REVIEWER_DID_NOT_AUTHOR_IMPLEMENTATION_OR_CAMPAIGN_PREPARATION";
    private static final Duration GIT_EVIDENCE_TIMEOUT = Duration.ofSeconds(15);

    private static final ObjectMapper JSON = new ObjectMapper(
            com.fasterxml.jackson.core.JsonFactory.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());
    private static final Set<String> ROOT_FIELDS_V1 = Set.of(
            "registry_version", "campaign_id", "keys");
    private static final Set<String> KEY_FIELDS_V1 = Set.of(
            "reviewer_id", "role", "public_key_encoding", "public_key_base64",
            "public_key_sha256", "authorized_scopes");
    private static final Set<String> ROOT_FIELDS_V2 = Set.of(
            "registry_version", "campaign_id", "created_at", "creation_evidence",
            "allowed_profiles", "allowed_authority_families", "keys");
    private static final Set<String> CREATION_EVIDENCE_FIELDS = Set.of("path", "sha256");
    private static final Set<String> KEY_FIELDS_V2 = Set.of(
            "reviewer_id", "reviewer_role", "public_key_encoding", "public_key_base64",
            "public_key_sha256", "allowed_approval_scopes", "allowed_authority_families",
            "allowed_profiles", "prohibited_implementation_commits",
            "prohibited_authorship_domains", "independence_attestation", "valid_from",
            "valid_until", "campaign_id");
    private static final Set<String> ATTESTATION_FIELDS = Set.of(
            "statement", "reviewer_git_identities", "implementation_commits_authored",
            "campaign_preparation_commits_authored");
    private static final Set<String> AUTHORITY_FAMILIES = Set.of(
            SEMANTIC_AUTHORITY_FAMILY, DERIVATION_AUTHORITY_FAMILY);
    private static final Set<String> PROHIBITED_AUTHORSHIP_DOMAINS = Set.of(
            "IMPLEMENTATION", "CAMPAIGN_PREPARATION");

    private final String registryVersion;
    private final Path registryFile;
    private final String campaignId;
    private final String registrySha256;
    private final Instant createdAt;
    private final EvidenceBinding creationEvidence;
    private final Set<String> allowedProfiles;
    private final Set<String> allowedAuthorityFamilies;
    private final Map<String, ReviewerKey> keys;

    private TrustedReviewerRegistry(String registryVersion, Path registryFile,
                                    String campaignId, String registrySha256,
                                    Instant createdAt, EvidenceBinding creationEvidence,
                                    Set<String> allowedProfiles,
                                    Set<String> allowedAuthorityFamilies,
                                    Map<String, ReviewerKey> keys) {
        this.registryVersion = registryVersion;
        this.registryFile = registryFile;
        this.campaignId = campaignId;
        this.registrySha256 = registrySha256;
        this.createdAt = createdAt;
        this.creationEvidence = creationEvidence;
        this.allowedProfiles = allowedProfiles;
        this.allowedAuthorityFamilies = allowedAuthorityFamilies;
        this.keys = keys;
    }

    /** Loads v1 or v2 according to the document's exact version; no cross-version reinterpretation. */
    public static TrustedReviewerRegistry load(Path registryFile) {
        try {
            Path file = regular(registryFile, "trusted reviewer registry");
            byte[] bytes = Files.readAllBytes(file);
            JsonNode root = JSON.readTree(bytes);
            requireObject(root, "trusted reviewer registry");
            String version = requiredText(root, "registry_version");
            if (VERSION.equals(version)) return loadV1(file, bytes, root);
            if (VERSION_V2.equals(version)) return loadV2(file, bytes, root);
            throw invalid("Unsupported trusted reviewer registry version: " + version);
        } catch (IllegalArgumentException failure) {
            throw failure;
        } catch (Exception failure) {
            throw invalid("Trusted reviewer registry validation failed: " + failure.getMessage(),
                    failure);
        }
    }

    /** Requires the explicit v2 contract and rejects historical v1 documents. */
    public static TrustedReviewerRegistry loadV2(Path registryFile) {
        TrustedReviewerRegistry registry = load(registryFile);
        if (!registry.isV2()) throw invalid("Trusted reviewer registry is not " + VERSION_V2);
        return registry;
    }

    private static TrustedReviewerRegistry loadV1(Path file, byte[] bytes, JsonNode root)
            throws Exception {
        requireFields(root, ROOT_FIELDS_V1, "trusted reviewer registry");
        String campaign = requiredText(root, "campaign_id");
        Map<String, ReviewerKey> keys = new TreeMap<>();
        Set<String> fingerprints = new HashSet<>();
        for (JsonNode value : requiredNonEmptyArray(root, "keys")) {
            requireObject(value, "trusted reviewer key");
            requireFields(value, KEY_FIELDS_V1, "trusted reviewer key");
            String reviewerId = requiredText(value, "reviewer_id");
            String role = requiredText(value, "role");
            PublicKeyMaterial material = publicKey(value);
            Set<String> scopes = uniqueTexts(value, "authorized_scopes", false);
            ReviewerKey key = new ReviewerKey(reviewerId, role, material.fingerprint(),
                    material.publicKey(), scopes, Set.of(), Set.of(), Set.of(), Set.of(), null,
                    null, campaign, Set.of(), Set.of());
            addKey(keys, fingerprints, key);
        }
        return new TrustedReviewerRegistry(VERSION, file, campaign, Hashing.sha256Hex(bytes),
                null, null, Set.of(), Set.of(), Map.copyOf(keys));
    }

    private static TrustedReviewerRegistry loadV2(Path file, byte[] bytes, JsonNode root)
            throws Exception {
        requireFields(root, ROOT_FIELDS_V2, "trusted reviewer registry v2");
        String campaign = requiredText(root, "campaign_id");
        Instant createdAt = requiredInstant(root, "created_at");
        Set<String> profiles = uniqueTexts(root, "allowed_profiles", true);
        if (!profiles.equals(Set.of(REQUIRED_PROFILE)))
            throw invalid("Registry v2 must allow exactly " + REQUIRED_PROFILE);
        Set<String> families = uniqueTexts(root, "allowed_authority_families", true);
        if (!families.equals(AUTHORITY_FAMILIES))
            throw invalid("Registry v2 must explicitly authorize semantic and derivation families");

        JsonNode evidence = root.get("creation_evidence");
        requireObject(evidence, "registry creation evidence");
        requireFields(evidence, CREATION_EVIDENCE_FIELDS, "registry creation evidence");
        String evidencePath = requiredRepositoryPath(evidence, "path");
        String evidenceSha256 = requireSha256(evidence, "sha256");
        Path evidenceFile = resolveRepositoryPath(file, evidencePath);
        if (!evidenceSha256.equals(Hashing.sha256HexOfFile(
                regular(evidenceFile, "registry creation evidence"))))
            throw invalid("Registry creation evidence SHA-256 differs: " + evidencePath);
        EvidenceBinding creationEvidence = new EvidenceBinding(evidencePath, evidenceSha256,
                evidenceFile);

        Map<String, ReviewerKey> keys = new TreeMap<>();
        Set<String> fingerprints = new HashSet<>();
        for (JsonNode value : requiredNonEmptyArray(root, "keys")) {
            requireObject(value, "trusted reviewer key v2");
            requireFields(value, KEY_FIELDS_V2, "trusted reviewer key v2");
            String reviewerId = requiredText(value, "reviewer_id");
            requireText(value, "reviewer_role", REQUIRED_REVIEWER_ROLE);
            requireText(value, "campaign_id", campaign);
            PublicKeyMaterial material = publicKey(value);
            Set<String> scopes = uniqueTexts(value, "allowed_approval_scopes", false);
            Set<String> keyFamilies = uniqueTexts(value, "allowed_authority_families", true);
            if (!keyFamilies.equals(AUTHORITY_FAMILIES))
                throw invalid("Reviewer key must authorize semantic and derivation families: "
                        + reviewerId);
            Set<String> keyProfiles = uniqueTexts(value, "allowed_profiles", true);
            if (!keyProfiles.equals(Set.of(REQUIRED_PROFILE)))
                throw invalid("Reviewer key must allow exactly " + REQUIRED_PROFILE + ": "
                        + reviewerId);
            Set<String> prohibitedCommits = gitHashes(value,
                    "prohibited_implementation_commits");
            if (prohibitedCommits.isEmpty())
                throw invalid("Reviewer key must identify prohibited implementation commits: "
                        + reviewerId);
            Set<String> domains = uniqueTexts(value, "prohibited_authorship_domains", true);
            if (!domains.equals(PROHIBITED_AUTHORSHIP_DOMAINS))
                throw invalid("Reviewer key must prohibit implementation and campaign-preparation "
                        + "authorship domains: " + reviewerId);
            Independence independence = validateIndependenceAttestation(file,
                    value.get("independence_attestation"), reviewerId, prohibitedCommits);
            Instant validFrom = requiredInstant(value, "valid_from");
            Instant validUntil = requiredInstant(value, "valid_until");
            if (!validFrom.isBefore(validUntil))
                throw invalid("Reviewer validity window is empty: " + reviewerId);
            if (createdAt.isBefore(validFrom) || createdAt.isAfter(validUntil))
                throw invalid("Registry creation time is outside reviewer validity: " + reviewerId);
            ReviewerKey key = new ReviewerKey(reviewerId, REQUIRED_REVIEWER_ROLE,
                    material.fingerprint(), material.publicKey(), scopes, keyFamilies, keyProfiles,
                    prohibitedCommits, domains, validFrom, validUntil, campaign,
                    independence.reviewerGitIdentities(),
                    independence.campaignPreparationCommits());
            addKey(keys, fingerprints, key);
        }
        return new TrustedReviewerRegistry(VERSION_V2, file, campaign,
                Hashing.sha256Hex(bytes), createdAt, creationEvidence, profiles, families,
                Map.copyOf(keys));
    }

    private static Independence validateIndependenceAttestation(
            Path registryFile, JsonNode value, String reviewerId,
            Set<String> implementationCommits) {
        requireObject(value, "reviewer independence attestation");
        requireFields(value, ATTESTATION_FIELDS, "reviewer independence attestation");
        requireText(value, "statement", INDEPENDENCE_STATEMENT);
        Set<String> reviewerGitIdentities = uniqueTexts(value, "reviewer_git_identities", true);
        if (reviewerGitIdentities.stream().anyMatch(identity ->
                !identity.equals(identity.toLowerCase(java.util.Locale.ROOT))
                        || !identity.matches("[^@\\s]+@[^@\\s]+")))
            throw invalid("reviewer_git_identities must contain sorted lowercase email identities: "
                    + reviewerId);
        requireEmptyArray(value, "implementation_commits_authored");
        requireEmptyArray(value, "campaign_preparation_commits_authored");
        if (reviewerId.isBlank()) throw invalid("Reviewer independence attestation has no reviewer");

        Path root = repositoryRoot(registryFile);
        String head = gitOne(root, "rev-parse", "HEAD");
        if (!head.matches("[0-9a-f]{40}"))
            throw invalid("Repository HEAD is not an exact Git commit");
        Set<String> preparationCommits = new HashSet<>();
        for (String implementation : implementationCommits) {
            requireNoReviewerAuthorship(root, implementation, reviewerGitIdentities,
                    "implementation", reviewerId);
            gitLines(root, "merge-base", "--is-ancestor", implementation, head);
            for (String preparation : gitLines(root, "rev-list", implementation + ".." + head)) {
                if (!preparation.matches("[0-9a-f]{40}"))
                    throw invalid("Campaign-preparation history contains a non-commit id");
                preparationCommits.add(preparation);
            }
        }
        if (!implementationCommits.contains(head) && preparationCommits.isEmpty())
            throw invalid("Campaign-preparation commit range is not verifiable from implementation "
                    + "commit to repository HEAD");
        for (String preparation : preparationCommits)
            requireNoReviewerAuthorship(root, preparation, reviewerGitIdentities,
                    "campaign-preparation", reviewerId);
        return new Independence(reviewerGitIdentities, Set.copyOf(preparationCommits));
    }

    private static void requireNoReviewerAuthorship(Path root, String commit,
                                                    Set<String> reviewerGitIdentities,
                                                    String domain, String reviewerId) {
        List<String> identities = gitLines(root, "show", "-s", "--format=%ae%n%ce", commit);
        if (identities.isEmpty()) throw invalid("Git identities are absent for " + domain
                + " commit " + commit);
        for (String identity : identities) {
            String normalized = identity.trim().toLowerCase(java.util.Locale.ROOT);
            if (reviewerGitIdentities.contains(normalized))
                throw invalid("Reviewer " + reviewerId + " authored or committed prohibited "
                        + domain + " commit " + commit);
        }
    }

    private static String gitOne(Path root, String... arguments) {
        List<String> lines = gitLines(root, arguments);
        if (lines.size() != 1 || lines.get(0).isBlank())
            throw invalid("Git command did not produce exactly one value");
        return lines.get(0).trim();
    }

    private static List<String> gitLines(Path root, String... arguments) {
        try {
            List<String> command = new ArrayList<>();
            command.add("git");
            command.add("-C");
            command.add(root.toString());
            command.addAll(List.of(arguments));
            BoundedProcessRunner.Result result = BoundedProcessRunner.run(
                    command, GIT_EVIDENCE_TIMEOUT,
                    BoundedProcessRunner.DEFAULT_OUTPUT_LIMIT_BYTES);
            List<String> lines = result.outputUtf8().lines()
                    .filter(line -> !line.isBlank()).toList();
            if (!result.successful())
                throw invalid("Git evidence command failed (" + String.join(" ", arguments)
                        + "): " + String.join(" | ", lines));
            return lines;
        } catch (Exception failure) {
            if (failure instanceof IllegalArgumentException invalid) throw invalid;
            if (failure instanceof BoundedProcessRunner.ProcessFailure processFailure
                    && processFailure.reason()
                    == BoundedProcessRunner.FailureReason.INTERRUPTED)
                throw invalid("Git evidence verification was interrupted", processFailure);
            throw invalid("Git evidence verification failed: " + failure.getMessage(), failure);
        }
    }

    private static PublicKeyMaterial publicKey(JsonNode value) throws Exception {
        requireText(value, "public_key_encoding", "X.509");
        byte[] keyBytes = decode(requiredText(value, "public_key_base64"), "public key");
        String fingerprint = Hashing.sha256Hex(keyBytes);
        requireText(value, "public_key_sha256", fingerprint);
        PublicKey publicKey = KeyFactory.getInstance("Ed25519")
                .generatePublic(new X509EncodedKeySpec(keyBytes));
        return new PublicKeyMaterial(fingerprint, publicKey);
    }

    private static void addKey(Map<String, ReviewerKey> keys, Set<String> fingerprints,
                               ReviewerKey key) {
        if (keys.putIfAbsent(key.reviewerId(), key) != null)
            throw invalid("Duplicate trusted reviewer id: " + key.reviewerId());
        if (!fingerprints.add(key.fingerprintSha256()))
            throw invalid("Duplicate trusted reviewer public key: " + key.fingerprintSha256());
    }

    /** Historical scope-only authorization used by the frozen v1 gate. */
    public ReviewerKey requireAuthorized(String reviewerId, String fingerprint, String scope) {
        ReviewerKey key = requireKey(reviewerId);
        if (!key.fingerprintSha256().equals(fingerprint))
            throw invalid("Reviewer key is not the registry-authorized key: " + reviewerId);
        if (!key.authorizedScopes().contains(scope))
            throw invalid("Reviewer key is not authorized for scope: " + scope);
        return key;
    }

    /** Complete v2 authorization, including role, profile, family, campaign, time and authorship. */
    public ReviewerKey requireAuthorizedV2(String reviewerId, String fingerprint, String scope,
                                           String authorityFamily, String profile,
                                           String implementationCommit, Instant approvalTime) {
        if (!isV2()) throw invalid("V2 reviewer authorization requires " + VERSION_V2);
        ReviewerKey key = requireAuthorized(reviewerId, fingerprint, scope);
        if (!REQUIRED_REVIEWER_ROLE.equals(key.role()))
            throw invalid("Reviewer role is not the required external campaign reviewer role");
        if (!allowedAuthorityFamilies.contains(authorityFamily)
                || !key.allowedAuthorityFamilies().contains(authorityFamily))
            throw invalid("Reviewer is not authorized for authority family: " + authorityFamily);
        if (!allowedProfiles.contains(profile) || !key.allowedProfiles().contains(profile))
            throw invalid("Reviewer is not authorized for profile: " + profile);
        if (!campaignId.equals(key.campaignId()))
            throw invalid("Reviewer key campaign binding differs");
        if (approvalTime == null || approvalTime.isBefore(key.validFrom())
                || approvalTime.isAfter(key.validUntil()))
            throw invalid("Approval time is outside reviewer validity window");
        if (implementationCommit == null || !implementationCommit.matches("[0-9a-f]{40}")
                || !key.prohibitedImplementationCommits().contains(implementationCommit))
            throw invalid("Implementation commit is absent from the reviewer's prohibited-"
                    + "authorship commit set");
        return key;
    }

    public ReviewerKey requireKey(String reviewerId) {
        ReviewerKey key = keys.get(reviewerId);
        if (key == null) throw invalid("Reviewer is not present in the trusted registry: " + reviewerId);
        return key;
    }

    public boolean isV2() { return VERSION_V2.equals(registryVersion); }
    public String registryVersion() { return registryVersion; }
    public Path registryFile() { return registryFile; }
    public String campaignId() { return campaignId; }
    public String registrySha256() { return registrySha256; }
    public Instant createdAt() { return createdAt; }
    public EvidenceBinding creationEvidence() { return creationEvidence; }
    public Set<String> allowedProfiles() { return allowedProfiles; }
    public Set<String> allowedAuthorityFamilies() { return allowedAuthorityFamilies; }
    public Map<String, ReviewerKey> keys() { return keys; }

    private static JsonNode requiredNonEmptyArray(JsonNode value, String field) {
        JsonNode child = value.get(field);
        if (child == null || !child.isArray() || child.isEmpty())
            throw invalid("Missing non-empty array field: " + field);
        return child;
    }

    private static Set<String> uniqueTexts(JsonNode value, String field, boolean sorted) {
        JsonNode child = requiredNonEmptyArray(value, field);
        List<String> texts = new ArrayList<>();
        child.forEach(item -> {
            if (!item.isTextual() || item.textValue().isBlank())
                throw invalid(field + " must contain non-blank text");
            texts.add(item.textValue());
        });
        if (texts.stream().distinct().count() != texts.size())
            throw invalid(field + " contains duplicates");
        if (sorted && !texts.stream().sorted().toList().equals(texts))
            throw invalid(field + " must be sorted");
        return Set.copyOf(texts);
    }

    private static Set<String> gitHashes(JsonNode value, String field) {
        Set<String> hashes = uniqueTexts(value, field, true);
        if (hashes.stream().anyMatch(hash -> !hash.matches("[0-9a-f]{40}")))
            throw invalid(field + " must contain lowercase 40-hex commit ids");
        return hashes;
    }

    private static void requireEmptyArray(JsonNode value, String field) {
        JsonNode child = value.get(field);
        if (child == null || !child.isArray() || !child.isEmpty())
            throw invalid(field + " must be an empty array");
    }

    private static void requireObject(JsonNode value, String label) {
        if (value == null || !value.isObject()) throw invalid(label + " must be an object");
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
            throw invalid("Missing non-blank text field: " + field);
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

    private static Instant requiredInstant(JsonNode value, String field) {
        try { return Instant.parse(requiredText(value, field)); }
        catch (DateTimeParseException failure) {
            throw invalid(field + " must be an ISO-8601 instant", failure);
        }
    }

    private static void requireText(JsonNode value, String field, String expected) {
        String actual = requiredText(value, field);
        if (!expected.equals(actual))
            throw invalid(field + " differs: expected " + expected + " but was " + actual);
    }

    private static byte[] decode(String encoded, String label) {
        try { return Base64.getDecoder().decode(encoded); }
        catch (IllegalArgumentException failure) {
            throw invalid("Invalid Base64 " + label, failure);
        }
    }

    private static Path resolveRepositoryPath(Path registryFile, String logicalPath) {
        Path root = repositoryRoot(registryFile);
        Path resolved = root.resolve(logicalPath.replace('/', java.io.File.separatorChar))
                .normalize();
        if (!resolved.startsWith(root)) throw invalid("Registry evidence path escapes repository");
        return resolved;
    }

    private static Path repositoryRoot(Path file) {
        Path directory = file.toAbsolutePath().normalize().getParent();
        for (Path candidate = directory; candidate != null; candidate = candidate.getParent()) {
            if (Files.isRegularFile(candidate.resolve("pom.xml"))) return candidate;
        }
        return directory;
    }

    private static Path regular(Path value, String label) {
        Path path = value.toAbsolutePath().normalize();
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path))
            throw invalid(label + " is absent or linked: " + path);
        return path;
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }

    private static IllegalArgumentException invalid(String message, Throwable cause) {
        return new IllegalArgumentException(message, cause);
    }

    private record PublicKeyMaterial(String fingerprint, PublicKey publicKey) { }

    private record Independence(Set<String> reviewerGitIdentities,
                                Set<String> campaignPreparationCommits) { }

    public record EvidenceBinding(String path, String sha256, Path resolvedPath) { }

    public record ReviewerKey(String reviewerId, String role, String fingerprintSha256,
                              PublicKey publicKey, Set<String> authorizedScopes,
                              Set<String> allowedAuthorityFamilies, Set<String> allowedProfiles,
                              Set<String> prohibitedImplementationCommits,
                              Set<String> prohibitedAuthorshipDomains, Instant validFrom,
                              Instant validUntil, String campaignId,
                              Set<String> reviewerGitIdentities,
                              Set<String> campaignPreparationCommits) { }
}
