package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.validation.JavaStaticSemanticsSchemaContract;
import org.mono2micro.parser.validation.harness.FinalCampaignApprovalValidator.ApprovalExpectationV2;

/** Exact, result-neutral bridge from a ten-subject/20-JVM semantic campaign to derivation. */
public record FinalSemanticPredecessorIndex(
        Path source, String sha256, String campaignId,
        String semanticIntegrityIndexPath, String semanticIntegrityIndexSha256,
        String semanticAuthorityPath, String semanticAuthoritySha256,
        String semanticApprovalPath, String semanticApprovalSha256,
        String implementationCommit, String implementationTree,
        List<SubjectPredecessor> subjects) {

    public static final String VERSION = "final-semantic-predecessor-index-v1";
    public static final String SCHEMA_R2_VERSION =
            "final-semantic-predecessor-index-schema-r2-v1";
    public static final String REFERENTIAL_INTEGRITY_VERSION =
            "final-semantic-predecessor-index-referential-integrity-v1";
    public static final String REFERENTIAL_INTEGRITY_COMPLETE_CLASSIFICATION =
            "COMPLETE_FOR_JAVA_TEN_SUBJECT_VALIDATED_PROFILE_V1";
    public static final String SEMANTIC_INTEGRITY_INDEX_VERSION =
            "java-parser-adapter-safe-v2-semantic-integrity-index-referential-integrity-v1";
    private static final String SEMANTIC_INTEGRITY_GATE =
            "JAVA_TEN_SUBJECT_VALIDATED_PARSER_V2_COMPLETE";
    private static final ObjectMapper JSON = new ObjectMapper(
            com.fasterxml.jackson.core.JsonFactory.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());
    private static final Set<String> ROOT_FIELDS = Set.of(
            "index_version", "campaign_id", "profile_id", "created_at",
            "semantic_authority_path", "semantic_authority_sha256",
            "semantic_approval_path", "semantic_approval_sha256", "subjects");
    private static final Set<String> ROOT_FIELDS_REFERENTIAL_INTEGRITY = Set.of(
            "index_version", "campaign_id", "profile_id", "created_at",
            "semantic_integrity_index_path", "semantic_integrity_index_sha256",
            "semantic_authority_path", "semantic_authority_sha256",
            "semantic_approval_path", "semantic_approval_sha256", "subjects");
    private static final Set<String> SUBJECT_FIELDS = Set.of(
            "subject_id", "repository_revision", "repository_tree",
            "semantic_repetition_package_ids", "semantic_repetition_packages",
            "base_canonical_sha256", "java_extension_sha256", "evidence_sidecar_sha256",
            "package_integrity_sha256", "scope_ledger_sha256",
            "native_coverage_record_sha256", "package_manifest_sha256",
            "semantic_classification");
    private static final Set<String> PACKAGE_FIELDS = Set.of(
            "package_id", "path", "package_manifest_sha256", "package_integrity_sha256");
    private static final Set<String> SUBJECT_FIELDS_REFERENTIAL_INTEGRITY = Set.of(
            "subject_id", "repository_revision", "repository_tree",
            "semantic_repetition_package_ids", "semantic_repetition_packages",
            "base_canonical_sha256", "java_extension_sha256", "evidence_sidecar_sha256",
            "referential_integrity_sha256", "package_integrity_sha256",
            "scope_ledger_sha256", "native_coverage_record_sha256",
            "package_manifest_sha256", "semantic_classification");
    private static final Set<String> PACKAGE_FIELDS_REFERENTIAL_INTEGRITY = Set.of(
            "package_id", "package_root", "canonical_bundle_sha256",
            "java_extension_sha256", "evidence_sidecar_sha256",
            "referential_integrity_sha256", "package_integrity_sha256",
            "scope_ledger_sha256", "native_coverage_record_sha256",
            "package_manifest_sha256");
    private static final Set<String> ROOT_FIELDS_SCHEMA_R2 = Set.of(
            "index_version", "campaign_id", "profile_id", "created_at",
            "semantic_authority_path", "semantic_authority_sha256",
            "semantic_approval_path", "semantic_approval_sha256",
            "corrected_schema_path", "corrected_schema_sha256",
            "schema_revalidation_artifact_index_path",
            "schema_revalidation_artifact_index_sha256",
            "schema_revalidation_integrity_closure_path",
            "schema_revalidation_integrity_closure_sha256", "subjects");
    private static final Set<String> SUBJECT_FIELDS_SCHEMA_R2 = Set.of(
            "subject_id", "repository_revision", "repository_tree",
            "semantic_repetition_package_ids", "semantic_repetition_packages",
            "base_canonical_sha256", "java_extension_sha256",
            "corrected_schema_sha256", "semantic_classification");
    private static final Set<String> PACKAGE_FIELDS_SCHEMA_R2 = Set.of(
            "package_id", "package_root", "canonical_bundle_sha256",
            "java_extension_sha256", "evidence_sidecar_sha256",
            "package_integrity_sha256", "scope_ledger_sha256",
            "native_coverage_record_sha256", "package_manifest_sha256",
            "schema_validation_envelope_path", "schema_validation_envelope_sha256",
            "original_execution_classification");
    private static final Set<String> HISTORICAL_MANIFEST_FIELDS = Set.of(
            "manifest_version", "digest_policy", "members");
    private static final Set<String> HISTORICAL_MEMBER_FIELDS = Set.of(
            "path", "role", "bytes", "sha256");
    private static final Set<String> HISTORICAL_INTEGRITY_FIELDS = Set.of(
            "integrity_version", "content_seal", "custody_seal", "manifest_digest",
            "manifest_digest_policy", "authority_sha256", "approval_sha256",
            "registry_sha256", "source_classpath_runtime_pre_digest",
            "source_classpath_runtime_post_digest", "package_set_digest",
            "package_set_digest_policy", "validator_results");
    private static final Map<String, RepositoryPin> REQUIRED_SUBJECTS = Map.ofEntries(
            Map.entry("eventuate-customers-orders", new RepositoryPin(
                    "e7ec5b7153bdf7d3d941792d9b92ebf13b53452a",
                    "faccaa5167c4f72acd1f3e05ef754d54edf97936")),
            Map.entry("spring-petclinic-microservices", new RepositoryPin(
                    "3858f9c630cf989bb6809a86edf47c2be78dc9f1",
                    "59132f770ff97b83fec8e783ba4d63cc1bcddb8a")),
            Map.entry("ecommerce-microservices", new RepositoryPin(
                    "138c63e3b04d007dc6aaf2e42cf4c7fac84bff7e",
                    "599c5c8870cd073a8ec0f175238a1d646aa7bca1")),
            Map.entry("teastore", new RepositoryPin(
                    "34b37f7e7be433ce72d5f9455e66922a13116749",
                    "ec3a2e26dcaaa863b327a9f18b45be3978df864b")),
            Map.entry("pivotal-bank-demo", new RepositoryPin(
                    "bff73e0a5463c91c3903d7e3b61eea788deebe41",
                    "31ece7340547cf7620a78ded6ccf8f9677930420")));

    public FinalSemanticPredecessorIndex { subjects = List.copyOf(subjects); }

    public String contractVersion() {
        return contractVersion(source);
    }

    private static String contractVersion(Path input) {
        try {
            Path source = regular(input, "semantic predecessor index");
            return text(JSON.readTree(Files.readAllBytes(source)), "index_version");
        } catch (Exception failure) {
            throw invalid("Semantic predecessor contract version is unreadable", failure);
        }
    }

    public static FinalSemanticPredecessorIndex load(Path input) {
        try {
            Path source = regular(input, "semantic predecessor index");
            Path repositoryRoot = repositoryRoot(source);
            byte[] bytes = Files.readAllBytes(source);
            JsonNode root = JSON.readTree(bytes);
            String indexVersion = text(root, "index_version");
            if (SCHEMA_R2_VERSION.equals(indexVersion)) {
                return loadSchemaR2(source, bytes, root, repositoryRoot);
            }
            boolean requiresReferentialIntegrity =
                    REFERENTIAL_INTEGRITY_VERSION.equals(indexVersion);
            requireFields(root, requiresReferentialIntegrity
                            ? ROOT_FIELDS_REFERENTIAL_INTEGRITY : ROOT_FIELDS,
                    "semantic predecessor index");
            if (!requiresReferentialIntegrity && !VERSION.equals(indexVersion))
                throw invalid("Unsupported semantic predecessor index version: " + indexVersion);
            requireEqual(FinalCampaignAuthorityPlan.PROFILE_ID, text(root, "profile_id"),
                    "predecessor profile");
            Instant.parse(text(root, "created_at"));
            String campaign = text(root, "campaign_id");
            String semanticIntegrityIndexPath = requiresReferentialIntegrity
                    ? safeRelative(text(root, "semantic_integrity_index_path")) : null;
            String semanticIntegrityIndexSha = requiresReferentialIntegrity
                    ? sha(root, "semantic_integrity_index_sha256") : null;
            String semanticAuthorityPath = safeRelative(text(root, "semantic_authority_path"));
            String semanticAuthoritySha = sha(root, "semantic_authority_sha256");
            String semanticApprovalPath = safeRelative(text(root, "semantic_approval_path"));
            String semanticApprovalSha = sha(root, "semantic_approval_sha256");
            Path semanticAuthority = resolve(repositoryRoot, semanticAuthorityPath,
                    "semantic authority");
            Path semanticApproval = resolve(repositoryRoot, semanticApprovalPath,
                    "semantic approval");
            Path semanticIntegrityIndex = requiresReferentialIntegrity
                    ? resolve(repositoryRoot, semanticIntegrityIndexPath,
                            "semantic integrity index") : null;
            if (requiresReferentialIntegrity) {
                requireEqual(semanticIntegrityIndexSha, Hashing.sha256HexOfFile(
                        regular(semanticIntegrityIndex, "semantic integrity index")),
                        "live semantic integrity index hash");
            }
            requireEqual(semanticAuthoritySha, Hashing.sha256HexOfFile(
                    regular(semanticAuthority, "semantic authority")),
                    "live semantic authority hash");
            requireEqual(semanticApprovalSha, Hashing.sha256HexOfFile(
                    regular(semanticApproval, "semantic approval")),
                    "live semantic approval hash");

            List<FinalCampaignAuthorityPlan> plans = FinalCampaignAuthorityPlan.loadAll(
                    semanticAuthority, TrustedReviewerRegistry.SEMANTIC_APPROVAL_SCOPE);
            Map<String, FinalCampaignAuthorityPlan> plansBySubject = new java.util.TreeMap<>();
            Set<String> authorityExecutionIds = new HashSet<>();
            ImplementationIdentity implementation = null;
            for (FinalCampaignAuthorityPlan plan : plans) {
                if (plan.kind() != FinalCampaignAuthorityPlan.Kind.SEMANTIC
                        || !campaign.equals(plan.campaignId())
                        || !FinalCampaignAuthorityPlan.SEMANTIC_FAMILY.equals(
                                plan.authorityFamily()))
                    throw invalid("Semantic predecessor authority family/campaign differs");
                if (plansBySubject.putIfAbsent(plan.subject().subjectId(), plan) != null)
                    throw invalid("Semantic predecessor authority subject is duplicated: "
                            + plan.subject().subjectId());
                if (requiresReferentialIntegrity) {
                    if (plan.subject().executionIds().size() != 2)
                        throw invalid("RI semantic authority subject does not bind two JVMs: "
                                + plan.subject().subjectId());
                    for (String executionId : plan.subject().executionIds()) {
                        if (!authorityExecutionIds.add(executionId))
                            throw invalid("RI semantic authority execution ID is reused: "
                                    + executionId);
                    }
                    ImplementationIdentity candidate = new ImplementationIdentity(
                            plan.implementationCommit(), plan.implementationTree());
                    if (implementation == null) implementation = candidate;
                    else if (!implementation.equals(candidate))
                        throw invalid("RI semantic authority plans do not share one "
                                + "implementation commit/tree");
                }
            }
            if (!plansBySubject.keySet().containsAll(REQUIRED_SUBJECTS.keySet()))
                throw invalid("Semantic authority omits a required pinned microservice subject");
            if (requiresReferentialIntegrity && (plansBySubject.size() != 10
                    || authorityExecutionIds.size() != 20))
                throw invalid("RI semantic authority must bind exactly ten subjects and 20 JVMs");
            FinalCampaignAuthorityPlan representative = plansBySubject.values().iterator().next();
            if (implementation == null) implementation = new ImplementationIdentity(
                    representative.implementationCommit(), representative.implementationTree());
            verifyApproval(repositoryRoot, semanticApproval, representative);
            SemanticCampaignEvidence semanticCampaign = requiresReferentialIntegrity
                    ? semanticCampaignEvidence(semanticIntegrityIndex, campaign,
                            semanticAuthorityPath, semanticAuthoritySha,
                            semanticApprovalPath, semanticApprovalSha,
                            implementation, plansBySubject, authorityExecutionIds)
                    : null;

            JsonNode subjectArray = root.get("subjects");
            if (subjectArray == null || !subjectArray.isArray() || subjectArray.size() != 5)
                throw invalid("Semantic predecessor index must contain exactly five subjects");
            List<SubjectPredecessor> subjects = new ArrayList<>();
            Set<String> ids = new HashSet<>();
            Set<String> packages = new HashSet<>();
            for (JsonNode subject : subjectArray) {
                requireFields(subject, requiresReferentialIntegrity
                                ? SUBJECT_FIELDS_REFERENTIAL_INTEGRITY : SUBJECT_FIELDS,
                        "semantic predecessor subject");
                String subjectId = text(subject, "subject_id");
                if (!ids.add(subjectId)) throw invalid("Duplicate predecessor subject: " + subjectId);
                RepositoryPin pin = REQUIRED_SUBJECTS.get(subjectId);
                if (pin == null) throw invalid("Unpinned semantic predecessor subject: " + subjectId);
                String revision = git(subject, "repository_revision");
                String tree = git(subject, "repository_tree");
                requireEqual(pin.revision(), revision, "pinned repository revision for " + subjectId);
                requireEqual(pin.tree(), tree, "pinned repository tree for " + subjectId);
                FinalCampaignAuthorityPlan plan = plansBySubject.get(subjectId);
                if (plan == null || !revision.equals(plan.subject().revision())
                        || !tree.equals(plan.subject().tree()))
                    throw invalid("Semantic authority repository pin differs for " + subjectId);

                List<String> packageIds = strings(subject.get("semantic_repetition_package_ids"),
                        "semantic repetition package IDs");
                if (packageIds.size() != 2 || packageIds.stream().distinct().count() != 2)
                    throw invalid("Each predecessor requires exactly two semantic packages");
                for (String packageId : packageIds) {
                    if (!packages.add(packageId))
                        throw invalid("Semantic repetition package ID is reused: " + packageId);
                }
                if (!packageIds.equals(plan.subject().executionIds()))
                    throw invalid("Semantic package IDs differ from approved execution IDs for "
                            + subjectId);

                String baseSha = sha(subject, "base_canonical_sha256");
                String extensionSha = sha(subject, "java_extension_sha256");
                String evidenceSha = sha(subject, "evidence_sidecar_sha256");
                String referentialIntegrityAggregate = requiresReferentialIntegrity
                        ? sha(subject, "referential_integrity_sha256") : null;
                String integrityAggregate = sha(subject, "package_integrity_sha256");
                String scopeSha = sha(subject, "scope_ledger_sha256");
                String nativeSha = sha(subject, "native_coverage_record_sha256");
                String manifestAggregate = sha(subject, "package_manifest_sha256");
                String classification = text(subject, "semantic_classification");
                if (!Set.of(REFERENTIAL_INTEGRITY_COMPLETE_CLASSIFICATION,
                        "DEGRADED_WITH_EXPLICIT_LIMITATIONS").contains(classification))
                    throw invalid("Unsupported semantic predecessor classification");

                List<PackageBinding> packageBindings = packageBindings(subject,
                        repositoryRoot, campaign, subjectId, packageIds, plan,
                        semanticApprovalPath, semanticApprovalSha, classification,
                        baseSha, extensionSha, evidenceSha, scopeSha, nativeSha,
                        requiresReferentialIntegrity);
                if (requiresReferentialIntegrity) {
                    requireSemanticIndexPackages(semanticCampaign.subjects().get(subjectId),
                            packageBindings, subjectId);
                }
                String replayedReferentialIntegrityAggregate = aggregate(packageBindings.stream()
                        .map(PackageBinding::referentialIntegritySha256).toList());
                String replayedEvidenceAggregate = requiresReferentialIntegrity
                        ? aggregate(packageBindings.stream()
                                .map(PackageBinding::evidenceSidecarSha256).toList())
                        : evidenceSha;
                String replayedScopeAggregate = requiresReferentialIntegrity
                        ? aggregate(packageBindings.stream()
                                .map(PackageBinding::scopeLedgerSha256).toList())
                        : scopeSha;
                String replayedNativeAggregate = requiresReferentialIntegrity
                        ? aggregate(packageBindings.stream()
                                .map(PackageBinding::nativeCoverageRecordSha256).toList())
                        : nativeSha;
                if (requiresReferentialIntegrity) {
                    requireEqual(referentialIntegrityAggregate,
                            replayedReferentialIntegrityAggregate,
                            "aggregate referential-integrity hash for " + subjectId);
                    requireEqual(evidenceSha, replayedEvidenceAggregate,
                            "aggregate evidence-sidecar hash for " + subjectId);
                    requireEqual(scopeSha, replayedScopeAggregate,
                            "aggregate scope-ledger hash for " + subjectId);
                    requireEqual(nativeSha, replayedNativeAggregate,
                            "aggregate native-coverage hash for " + subjectId);
                }
                requireEqual(manifestAggregate, aggregate(packageBindings.stream()
                        .map(PackageBinding::packageManifestSha256).toList()),
                        "aggregate package-manifest hash for " + subjectId);
                requireEqual(integrityAggregate, aggregate(packageBindings.stream()
                        .map(PackageBinding::packageIntegritySha256).toList()),
                        "aggregate package-integrity hash for " + subjectId);
                subjects.add(new SubjectPredecessor(subjectId, revision, tree, packageIds,
                        packageBindings, baseSha, extensionSha, replayedEvidenceAggregate,
                        replayedReferentialIntegrityAggregate,
                        integrityAggregate, replayedScopeAggregate, replayedNativeAggregate,
                        manifestAggregate,
                        classification));
            }
            if (!ids.equals(REQUIRED_SUBJECTS.keySet()))
                throw invalid("Semantic predecessor subjects differ from the exact pinned set");
            return new FinalSemanticPredecessorIndex(source, Hashing.sha256Hex(bytes), campaign,
                    semanticIntegrityIndexPath, semanticIntegrityIndexSha,
                    semanticAuthorityPath, semanticAuthoritySha, semanticApprovalPath,
                    semanticApprovalSha, implementation.commit(), implementation.tree(), subjects);
        } catch (IllegalArgumentException failure) {
            throw failure;
        } catch (Exception failure) {
            throw invalid("Semantic predecessor index validation failed: "
                    + failure.getMessage(), failure);
        }
    }

    /**
     * Loads the predecessor under the only contract admissible to a new derivation authority.
     * Historical contract versions remain available through {@link #load(Path)} for inspection,
     * but cannot authorize derivation.
     */
    public static FinalSemanticPredecessorIndex loadForDerivation(Path input) {
        requireEqual(REFERENTIAL_INTEGRITY_VERSION, contractVersion(input),
                "derivation predecessor contract version");
        requireCompleteDerivationClassifications(input);
        FinalSemanticPredecessorIndex predecessor = load(input);
        for (SubjectPredecessor subject : predecessor.subjects()) {
            requireEqual(REFERENTIAL_INTEGRITY_COMPLETE_CLASSIFICATION,
                    subject.semanticClassification(),
                    "derivation predecessor semantic classification for "
                            + subject.subjectId());
            if (subject.referentialIntegritySha256() == null
                    || !subject.referentialIntegritySha256().matches("[0-9a-f]{64}"))
                throw invalid("Derivation predecessor subject lacks an RI aggregate: "
                        + subject.subjectId());
            if (subject.semanticRepetitionPackages().size() != 2
                    || subject.semanticRepetitionPackages().stream().anyMatch(binding ->
                            binding.referentialIntegritySha256() == null
                                    || !binding.referentialIntegritySha256()
                                            .matches("[0-9a-f]{64}")))
                throw invalid("Derivation predecessor package lacks an RI hash: "
                        + subject.subjectId());
        }
        return predecessor;
    }

    private static void requireCompleteDerivationClassifications(Path input) {
        try {
            JsonNode subjects = JSON.readTree(Files.readAllBytes(regular(input,
                    "semantic predecessor index"))).get("subjects");
            if (subjects == null || !subjects.isArray())
                throw invalid("Derivation predecessor subjects are absent");
            for (JsonNode subject : subjects) {
                requireEqual(REFERENTIAL_INTEGRITY_COMPLETE_CLASSIFICATION,
                        text(subject, "semantic_classification"),
                        "derivation predecessor semantic classification");
            }
        } catch (IllegalArgumentException failure) {
            throw failure;
        } catch (Exception failure) {
            throw invalid("Derivation predecessor classification is unreadable", failure);
        }
    }

    private static FinalSemanticPredecessorIndex loadSchemaR2(
            Path source, byte[] bytes, JsonNode root, Path repositoryRoot) throws Exception {
        requireFields(root, ROOT_FIELDS_SCHEMA_R2, "schema-r2 semantic predecessor index");
        requireEqual(FinalCampaignAuthorityPlan.PROFILE_ID, text(root, "profile_id"),
                "schema-r2 predecessor profile");
        Instant.parse(text(root, "created_at"));
        String campaign = text(root, "campaign_id");

        String schemaPath = safeRelative(text(root, "corrected_schema_path"));
        requireEqual(JavaStaticSemanticsSchemaContract.FINAL_RELATIVE_PATH, schemaPath,
                "corrected schema path");
        String schemaSha = sha(root, "corrected_schema_sha256");
        JavaStaticSemanticsSchemaContract.loadFinal(repositoryRoot, schemaSha);

        String artifactPath = safeRelative(text(root,
                "schema_revalidation_artifact_index_path"));
        String artifactSha = sha(root, "schema_revalidation_artifact_index_sha256");
        Path artifactFile = regular(resolve(repositoryRoot, artifactPath,
                "schema-r2 revalidation artifact index"), "schema-r2 revalidation artifact index");
        requireEqual(artifactSha, Hashing.sha256HexOfFile(artifactFile),
                "schema-r2 revalidation artifact-index hash");
        JsonNode artifact = JSON.readTree(artifactFile.toFile());
        requireEqual("PASS", text(artifact, "status"), "schema-r2 revalidation status");
        requireEqual("JAVA_TEN_SUBJECT_SCHEMA_R2_REVALIDATION_COMPLETE",
                text(artifact, "gate"), "schema-r2 revalidation gate");
        requireEqual(schemaSha, sha(artifact, "corrected_schema_sha256"),
                "schema-r2 artifact corrected-schema hash");
        if (artifact.path("package_count").asInt(-1) != 20
                || artifact.path("subject_count").asInt(-1) != 10
                || artifact.path("semantic_jvm_rerun_count").asInt(-1) != 0
                || artifact.path("scientific_payload_change_count").asInt(-1) != 0) {
            throw invalid("Schema-r2 revalidation aggregate differs");
        }

        String closurePath = safeRelative(text(root,
                "schema_revalidation_integrity_closure_path"));
        String closureSha = sha(root, "schema_revalidation_integrity_closure_sha256");
        Path closureFile = regular(resolve(repositoryRoot, closurePath,
                "schema-r2 revalidation integrity closure"),
                "schema-r2 revalidation integrity closure");
        requireEqual(closureSha, Hashing.sha256HexOfFile(closureFile),
                "schema-r2 revalidation integrity-closure hash");
        JsonNode closure = JSON.readTree(closureFile.toFile());
        requireEqual(artifactSha, sha(closure, "artifact_index_sha256"),
                "schema-r2 closure artifact-index hash");
        requireEqual(schemaSha, sha(closure, "corrected_schema_sha256"),
                "schema-r2 closure corrected-schema hash");
        requireEqual("PASS", text(closure, "status"), "schema-r2 closure status");

        Map<String, JsonNode> artifactPackages = new java.util.TreeMap<>();
        for (JsonNode subject : artifact.path("subjects")) {
            for (JsonNode value : subject.path("packages")) {
                String executionId = text(value, "execution_id");
                if (artifactPackages.putIfAbsent(executionId, value) != null)
                    throw invalid("Duplicate schema-r2 artifact package: " + executionId);
            }
        }
        requireEqual("20", Integer.toString(artifactPackages.size()),
                "schema-r2 artifact package count");

        String authorityPath = safeRelative(text(root, "semantic_authority_path"));
        String authoritySha = sha(root, "semantic_authority_sha256");
        String approvalPath = safeRelative(text(root, "semantic_approval_path"));
        String approvalSha = sha(root, "semantic_approval_sha256");
        Path authorityFile = regular(resolve(repositoryRoot, authorityPath,
                "semantic authority"), "semantic authority");
        Path approvalFile = regular(resolve(repositoryRoot, approvalPath,
                "semantic approval"), "semantic approval");
        requireEqual(authoritySha, Hashing.sha256HexOfFile(authorityFile),
                "live semantic authority hash");
        requireEqual(approvalSha, Hashing.sha256HexOfFile(approvalFile),
                "live semantic approval hash");
        JsonNode subjectArray = root.get("subjects");
        if (subjectArray == null || !subjectArray.isArray() || subjectArray.size() != 5)
            throw invalid("Schema-r2 predecessor must contain exactly five subjects");
        List<SubjectPredecessor> subjects = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        Set<String> packageIdsSeen = new HashSet<>();
        for (JsonNode subject : subjectArray) {
            requireFields(subject, SUBJECT_FIELDS_SCHEMA_R2,
                    "schema-r2 semantic predecessor subject");
            String subjectId = text(subject, "subject_id");
            if (!ids.add(subjectId)) throw invalid("Duplicate predecessor subject: " + subjectId);
            RepositoryPin pin = REQUIRED_SUBJECTS.get(subjectId);
            if (pin == null) throw invalid("Unpinned predecessor subject: " + subjectId);
            String revision = git(subject, "repository_revision");
            String tree = git(subject, "repository_tree");
            requireEqual(pin.revision(), revision, "pinned revision for " + subjectId);
            requireEqual(pin.tree(), tree, "pinned tree for " + subjectId);
            requireEqual(schemaSha, sha(subject, "corrected_schema_sha256"),
                    "corrected schema for " + subjectId);
            requireEqual("SCHEMA_CONTRACT_REVALIDATED", text(subject,
                    "semantic_classification"), "semantic classification for " + subjectId);
            List<String> packageIds = strings(subject.get("semantic_repetition_package_ids"),
                    "schema-r2 semantic repetition package IDs");
            if (packageIds.size() != 2 || packageIds.stream().distinct().count() != 2)
                throw invalid("Schema-r2 predecessor execution IDs differ for " + subjectId);
            for (String packageId : packageIds) {
                if (!packageIdsSeen.add(packageId))
                    throw invalid("Schema-r2 predecessor execution ID is reused: " + packageId);
            }
            String baseSha = sha(subject, "base_canonical_sha256");
            String extensionSha = sha(subject, "java_extension_sha256");
            JsonNode packagesNode = subject.get("semantic_repetition_packages");
            if (packagesNode == null || !packagesNode.isArray() || packagesNode.size() != 2)
                throw invalid("Schema-r2 package bindings differ for " + subjectId);
            List<PackageBinding> bindings = new ArrayList<>();
            List<String> evidence = new ArrayList<>();
            List<String> integrities = new ArrayList<>();
            List<String> scopes = new ArrayList<>();
            List<String> nativeCoverage = new ArrayList<>();
            List<String> manifests = new ArrayList<>();
            Set<String> boundIds = new HashSet<>();
            for (JsonNode value : packagesNode) {
                requireFields(value, PACKAGE_FIELDS_SCHEMA_R2,
                        "schema-r2 semantic package binding");
                String packageId = text(value, "package_id");
                if (!boundIds.add(packageId) || !packageIds.contains(packageId))
                    throw invalid("Unexpected schema-r2 package ID: " + packageId);
                Path packageRoot = externalDirectory(text(value, "package_root"),
                        "schema-r2 semantic package root");
                JsonNode artifactPackage = artifactPackages.get(packageId);
                if (artifactPackage == null)
                    throw invalid("Schema-r2 artifact omits package: " + packageId);
                requireEqual(packageRoot.toString(), text(artifactPackage, "package_root"),
                        "schema-r2 package custody root");
                requireEqual(baseSha, sha(value, "canonical_bundle_sha256"),
                        "schema-r2 canonical subject binding");
                requireEqual(extensionSha, sha(value, "java_extension_sha256"),
                        "schema-r2 extension subject binding");
                requireEqual(baseSha, fileSha(packageRoot, "canonical-bundle.json"),
                        "schema-r2 canonical package hash");
                requireEqual(extensionSha, fileSha(packageRoot,
                        FinalScientificPackageV2.JAVA_EXTENSION),
                        "schema-r2 extension package hash");
                String evidenceSha = sha(value, "evidence_sidecar_sha256");
                String scopeSha = sha(value, "scope_ledger_sha256");
                String nativeSha = sha(value, "native_coverage_record_sha256");
                String manifestSha = sha(value, "package_manifest_sha256");
                String integritySha = sha(value, "package_integrity_sha256");
                requireEqual(evidenceSha, fileSha(packageRoot, "evidence-sidecar.json"),
                        "schema-r2 sidecar hash");
                requireEqual(scopeSha, fileSha(packageRoot, "java-path-scope-ledger.json"),
                        "schema-r2 scope hash");
                requireEqual(nativeSha, fileSha(packageRoot,
                        FinalScientificPackageV2.NATIVE_COVERAGE),
                        "schema-r2 native coverage hash");
                HistoricalPackageValidation replay = validateHistoricalPackageV2(packageRoot);
                requireEqual(manifestSha, replay.manifestSha256(),
                        "schema-r2 package manifest hash");
                requireEqual(integritySha, replay.integritySha256(),
                        "schema-r2 package integrity hash");

                String envelopePath = safeRelative(text(value,
                        "schema_validation_envelope_path"));
                String envelopeSha = sha(value, "schema_validation_envelope_sha256");
                requireEqual(envelopePath, text(artifactPackage,
                        "validation_envelope_path"), "schema-r2 envelope artifact path");
                requireEqual(envelopeSha, sha(artifactPackage,
                        "validation_envelope_sha256"), "schema-r2 envelope artifact hash");
                Path envelopeFile = regular(resolve(repositoryRoot, envelopePath,
                        "schema-r2 validation envelope"), "schema-r2 validation envelope");
                requireEqual(envelopeSha, Hashing.sha256HexOfFile(envelopeFile),
                        "schema-r2 validation envelope hash");
                JsonNode envelope = JSON.readTree(envelopeFile.toFile());
                requireEqual("SCHEMA_CONTRACT_REVALIDATED", text(envelope,
                        "classification"), "schema-r2 envelope classification");
                requireEqual("PASS", text(envelope, "status"),
                        "schema-r2 envelope status");
                requireEqual(packageId, text(envelope, "original_execution_id"),
                        "schema-r2 envelope execution ID");
                requireEqual(packageRoot.toString(), text(envelope, "original_package_root"),
                        "schema-r2 envelope package root");
                requireEqual(schemaSha, sha(envelope.path("contracts"),
                        "corrected_schema_sha256"), "schema-r2 envelope schema hash");
                if (envelope.path("semantic_jvm_rerun").asBoolean(true)
                        || envelope.path("scientific_execution_claimed").asBoolean(true)
                        || envelope.path("scientific_payload_changed").asBoolean(true))
                    throw invalid("Schema-r2 envelope claims a rerun or payload change");
                for (String check : List.of(
                        "schema_2_1_validation", "corrected_java_extension_schema_validation",
                        "typed_extension_reconstruction", "base_extension_referential_closure",
                        "source_and_span_reversibility", "stable_id_recomputation",
                        "native_evidence_leakage", "scope_conservation",
                        "native_family_conservation", "silent_loss_recomputation",
                        "package_v2_integrity", "package_member_hashing",
                        "original_scientific_payload_byte_preservation")) {
                    requireEqual("PASS", text(envelope.path("validation_checks"), check),
                            "schema-r2 envelope check " + check);
                }

                JsonNode execution = JSON.readTree(regular(packageRoot.resolve(
                        FinalScientificPackageV2.EXECUTION_RECORD),
                        "schema-r2 semantic execution record").toFile());
                String originalClassification = text(value,
                        "original_execution_classification");
                requireEqual("EXTERNAL_FINAL_JAVA_CAMPAIGN_APPROVAL", originalClassification,
                        "schema-r2 original execution classification");
                requireEqual(originalClassification, text(execution, "classification"),
                        "schema-r2 package execution classification");
                requireEqual(campaign, text(execution, "campaign_id"),
                        "schema-r2 package campaign");
                requireEqual(subjectId, text(execution, "subject_id"),
                        "schema-r2 package subject");
                requireEqual(packageId, text(execution, "execution_id"),
                        "schema-r2 package execution ID");
                requireEqual(authorityPath, text(execution, "authority_path"),
                        "schema-r2 package semantic authority path");
                requireEqual(authoritySha, text(execution, "authority_sha256"),
                        "schema-r2 package semantic authority hash");
                requireEqual(approvalPath, text(execution, "approval_path"),
                        "schema-r2 package semantic approval path");
                requireEqual(approvalSha, text(execution, "approval_sha256"),
                        "schema-r2 package semantic approval hash");
                bindings.add(new PackageBinding(packageId, packageRoot.toString(),
                        packageRoot, manifestSha, integritySha, envelopePath, envelopeFile,
                        envelopeSha, null, baseSha, extensionSha, evidenceSha,
                        scopeSha, nativeSha));
                evidence.add(evidenceSha);
                integrities.add(integritySha);
                scopes.add(scopeSha);
                nativeCoverage.add(nativeSha);
                manifests.add(manifestSha);
            }
            if (!boundIds.equals(Set.copyOf(packageIds)))
                throw invalid("Schema-r2 bound package IDs differ for " + subjectId);
            subjects.add(new SubjectPredecessor(subjectId, revision, tree, packageIds,
                    bindings, baseSha, extensionSha, aggregate(evidence),
                    null,
                    aggregate(integrities), aggregate(scopes), aggregate(nativeCoverage),
                    aggregate(manifests), "SCHEMA_CONTRACT_REVALIDATED"));
        }
        if (!ids.equals(REQUIRED_SUBJECTS.keySet()))
            throw invalid("Schema-r2 predecessor subjects differ from the pinned set");
        return new FinalSemanticPredecessorIndex(source, Hashing.sha256Hex(bytes), campaign,
                null, null, authorityPath, authoritySha, approvalPath, approvalSha,
                null, null, subjects);
    }

    /** Replays the original package-v2 envelope without imposing successor RI members. */
    private static HistoricalPackageValidation validateHistoricalPackageV2(Path packageRoot)
            throws Exception {
        Path root = packageRoot.toAbsolutePath().normalize();
        for (String required : List.of("canonical-bundle.json", "evidence-sidecar.json",
                "java-path-scope-ledger.json", FinalScientificPackageV2.JAVA_EXTENSION,
                FinalScientificPackageV2.NATIVE_COVERAGE,
                FinalScientificPackageV2.EXECUTION_RECORD, FinalScientificPackageV2.TELEMETRY)) {
            regular(root.resolve(required), "historical package member " + required);
        }
        if (Files.exists(root.resolve(FinalScientificPackageV2.REFERENTIAL_INTEGRITY),
                LinkOption.NOFOLLOW_LINKS)) {
            throw invalid("Historical schema-r2 package unexpectedly uses the successor RI "
                    + "member contract: " + root);
        }

        Path manifestFile = regular(root.resolve(FinalScientificPackageV2.MANIFEST),
                "historical package manifest");
        Path integrityFile = regular(root.resolve(FinalScientificPackageV2.INTEGRITY),
                "historical package integrity");
        byte[] rawManifest = Files.readAllBytes(manifestFile);
        JsonNode manifest = JSON.readTree(rawManifest);
        requireFields(manifest, HISTORICAL_MANIFEST_FIELDS,
                "historical package manifest");
        requireEqual(FinalScientificPackageV2.VERSION, text(manifest, "manifest_version"),
                "historical package manifest version");
        requireEqual(FinalScientificPackageSealFramingV1.MANIFEST_POLICY,
                text(manifest, "digest_policy"), "historical package manifest policy");
        JsonNode members = manifest.get("members");
        if (members == null || !members.isArray())
            throw invalid("Historical package manifest members are absent");
        List<HistoricalMember> declared = new ArrayList<>();
        Set<String> declaredPaths = new HashSet<>();
        for (JsonNode member : members) {
            requireFields(member, HISTORICAL_MEMBER_FIELDS,
                    "historical package manifest member");
            String path = safeRelative(text(member, "path"));
            if (!declaredPaths.add(path))
                throw invalid("Historical package member is duplicated: " + path);
            String role = text(member, "role");
            requireEqual(FinalScientificPackageSealFramingV1.roleFor(path), role,
                    "historical package member role for " + path);
            JsonNode bytesNode = member.get("bytes");
            if (bytesNode == null || !bytesNode.isIntegralNumber()
                    || !bytesNode.canConvertToLong() || bytesNode.longValue() < 0)
                throw invalid("Historical package member byte count is invalid: " + path);
            declared.add(new HistoricalMember(path, role, bytesNode.longValue(),
                    sha(member, "sha256")));
        }

        List<HistoricalMember> actualPayload = historicalInventory(root,
                Set.of(FinalScientificPackageV2.MANIFEST, FinalScientificPackageV2.INTEGRITY));
        if (!declared.stream().map(HistoricalMember::path).sorted().toList().equals(
                actualPayload.stream().map(HistoricalMember::path).sorted().toList()))
            throw invalid("Historical package manifest membership differs");
        for (HistoricalMember member : declared) {
            Path file = regular(root.resolve(member.path().replace('/',
                    java.io.File.separatorChar)), "historical package member");
            if (Files.size(file) != member.bytes()
                    || !Hashing.sha256HexOfFile(file).equals(member.sha256()))
                throw invalid("Historical package member bytes differ: " + member.path());
        }

        JsonNode integrity = JSON.readTree(Files.readAllBytes(integrityFile));
        requireFields(integrity, HISTORICAL_INTEGRITY_FIELDS,
                "historical package integrity");
        requireEqual(FinalScientificPackageV2.VERSION, text(integrity, "integrity_version"),
                "historical package integrity version");
        requireEqual(FinalScientificPackageSealFramingV1.MANIFEST_DIGEST_POLICY,
                text(integrity, "manifest_digest_policy"),
                "historical package manifest-digest policy");
        requireEqual(FinalScientificPackageSealFramingV1.PACKAGE_SET_DIGEST_POLICY,
                text(integrity, "package_set_digest_policy"),
                "historical package-set digest policy");
        requireEqual(Hashing.sha256Hex(rawManifest), text(integrity, "manifest_digest"),
                "historical raw manifest digest");
        requireEqual(historicalDigest(declared), text(integrity, "content_seal"),
                "historical content seal");
        requireEqual(historicalDigest(historicalInventory(root,
                        Set.of(FinalScientificPackageV2.INTEGRITY))),
                text(integrity, "package_set_digest"),
                "historical self-excluding package-set digest");

        JsonNode execution = JSON.readTree(regular(root.resolve(
                FinalScientificPackageV2.EXECUTION_RECORD),
                "historical execution record").toFile());
        JsonNode input = execution.get("input_seal_identities");
        requireEqual(text(execution, "authority_sha256"),
                text(integrity, "authority_sha256"),
                "historical custody authority hash");
        requireEqual(text(execution, "approval_sha256"),
                text(integrity, "approval_sha256"),
                "historical custody approval hash");
        requireEqual(text(execution, "registry_sha256"),
                text(integrity, "registry_sha256"),
                "historical custody registry hash");
        String inputContent = sha(input, "content_sha256");
        requireEqual(inputContent, text(integrity,
                "source_classpath_runtime_pre_digest"),
                "historical input pre-digest");
        requireEqual(inputContent, text(integrity,
                "source_classpath_runtime_post_digest"),
                "historical input post-digest");
        String custody = FinalScientificPackageSealFramingV1.custodySeal(
                new FinalScientificPackageSealFramingV1.CustodyFrame(
                        text(execution, "campaign_id"), text(execution, "subject_id"),
                        text(execution, "execution_id"),
                        text(execution, "authority_sha256"),
                        text(execution, "approval_sha256"),
                        text(execution, "registry_sha256"), inputContent,
                        sha(input, "custody_sha256"),
                        text(execution, "campaign_ledger_entry_id"),
                        text(execution, "campaign_ledger_entry_sha256"),
                        text(execution, "create_once_root"),
                        text(integrity, "content_seal"),
                        text(integrity, "manifest_digest"),
                        text(integrity, "package_set_digest")));
        requireEqual(custody, text(integrity, "custody_seal"),
                "historical package custody seal");
        JsonNode validators = integrity.get("validator_results");
        if (validators == null || !validators.isObject() || validators.isEmpty())
            throw invalid("Historical package validator results are absent");
        validators.fields().forEachRemaining(entry -> {
            if (!entry.getValue().isTextual()
                    || !"PASS".equals(entry.getValue().textValue()))
                throw invalid("Historical package validator did not pass: " + entry.getKey());
        });
        return new HistoricalPackageValidation(Hashing.sha256HexOfFile(manifestFile),
                Hashing.sha256HexOfFile(integrityFile));
    }

    private static List<HistoricalMember> historicalInventory(
            Path root, Set<String> excluded) throws Exception {
        List<HistoricalMember> members = new ArrayList<>();
        try (var walk = Files.walk(root)) {
            for (Path path : walk.toList()) {
                if (Files.isSymbolicLink(path))
                    throw invalid("Historical package contains a symbolic link: " + path);
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) continue;
                String relative = root.relativize(path.toAbsolutePath().normalize())
                        .toString().replace('\\', '/');
                if (excluded.contains(relative)) continue;
                members.add(new HistoricalMember(relative,
                        FinalScientificPackageSealFramingV1.roleFor(relative),
                        Files.size(path), Hashing.sha256HexOfFile(path)));
            }
        }
        return List.copyOf(members);
    }

    private static String historicalDigest(List<HistoricalMember> members) {
        return FinalScientificPackageSealFramingV1.memberRowsDigest(members.stream()
                .map(member -> new FinalScientificPackageSealFramingV1.MemberFrame(
                        member.path(), member.role(), member.bytes(), member.sha256()))
                .toList());
    }

    private static SemanticCampaignEvidence semanticCampaignEvidence(
            Path source, String campaign, String authorityPath, String authoritySha,
            String approvalPath, String approvalSha, ImplementationIdentity implementation,
            Map<String, FinalCampaignAuthorityPlan> plansBySubject,
            Set<String> authorityExecutionIds) throws Exception {
        JsonNode index = JSON.readTree(regular(source,
                "semantic integrity index").toFile());
        requireEqual(SEMANTIC_INTEGRITY_INDEX_VERSION, text(index, "record_version"),
                "semantic integrity index version");
        requireEqual("PASS", text(index, "status"),
                "semantic integrity index status");
        requireEqual(SEMANTIC_INTEGRITY_GATE, text(index, "gate"),
                "semantic integrity index gate");
        Instant.parse(text(index, "recorded_at"));
        JsonNode indexImplementation = index.path("implementation");
        requireEqual(implementation.commit(), git(indexImplementation, "commit"),
                "semantic integrity implementation commit");
        requireEqual(implementation.tree(), git(indexImplementation, "tree"),
                "semantic integrity implementation tree");
        JsonNode controls = index.path("immutable_controls");
        requireEqual(authorityPath, text(controls, "semantic_authority_path"),
                "semantic integrity authority path");
        requireEqual(authoritySha, sha(controls, "semantic_authority_sha256"),
                "semantic integrity authority hash");
        requireEqual(approvalPath, text(controls, "semantic_approval_path"),
                "semantic integrity approval path");
        requireEqual(approvalSha, sha(controls, "semantic_approval_sha256"),
                "semantic integrity approval hash");
        JsonNode totals = index.path("totals");
        requireExactInteger(totals, "subjects", 10,
                "semantic integrity subject count");
        requireExactInteger(totals, "semantic_jvms", 20,
                "semantic integrity JVM count");
        requireExactInteger(totals, "repeatable_subjects", 10,
                "semantic integrity repeatable-subject count");
        requireExactInteger(totals, "silent_loss", 0,
                "semantic integrity silent-loss count");

        JsonNode subjectRows = index.get("subjects");
        if (subjectRows == null || !subjectRows.isArray() || subjectRows.size() != 10)
            throw invalid("Semantic integrity index must contain exactly ten subjects");
        Map<String, SemanticSubjectEvidence> evidenceBySubject = new java.util.TreeMap<>();
        Set<String> executionIds = new HashSet<>();
        for (JsonNode row : subjectRows) {
            String subjectId = text(row, "subject_id");
            FinalCampaignAuthorityPlan plan = plansBySubject.get(subjectId);
            if (plan == null)
                throw invalid("Semantic integrity index contains an unauthorized subject: "
                        + subjectId);
            requireEqual(plan.subject().revision(), git(row, "revision"),
                    "semantic integrity subject revision for " + subjectId);
            requireEqual(plan.subject().tree(), git(row, "tree"),
                    "semantic integrity subject tree for " + subjectId);
            requireEqual("FRESH_PATH_B_ADAPTER_SAFE_V2_SEMANTIC_EXECUTION",
                    text(row, "classification"),
                    "semantic integrity classification for " + subjectId);
            requireEqual("PASS", text(row, "final_integrity_status"),
                    "semantic integrity final status for " + subjectId);
            requireEqual(plan.subject().executionRoute().name(), text(row, "route"),
                    "semantic integrity execution route for " + subjectId);
            requireEqual("PASS", text(row, "canonical_byte_equality"),
                    "semantic integrity canonical equality for " + subjectId);
            requireEqual("PASS", text(row, "source_and_evidence_reversibility"),
                    "semantic integrity reversibility for " + subjectId);
            requireExactInteger(row, "silent_loss", 0,
                    "semantic integrity silent loss for " + subjectId);
            requireExactInteger(row, "execution_count", 2,
                    "semantic integrity execution count for " + subjectId);
            JsonNode packages = row.get("packages");
            if (packages == null || !packages.isArray() || packages.size() != 2)
                throw invalid("Semantic integrity subject must contain two package rows: "
                        + subjectId);
            List<SemanticPackageEvidence> packageEvidence = new ArrayList<>();
            List<String> packageIds = new ArrayList<>();
            for (JsonNode value : packages) {
                String executionId = text(value, "execution_id");
                if (!executionIds.add(executionId))
                    throw invalid("Semantic integrity execution ID is reused: " + executionId);
                String packageRoot = text(value, "package_root");
                Path normalizedPackageRoot = externalDirectory(packageRoot,
                        "semantic integrity package root");
                String canonicalSha = sha(value, "canonical_bundle_sha256");
                String extensionSha = sha(value, "java_extension_sha256");
                String referentialIntegritySha = sha(value,
                        "referential_integrity_sha256");
                String manifestSha = sha(value, "package_manifest_sha256");
                String integritySha = sha(value, "package_integrity_sha256");
                FinalScientificPackageV2.Validation replay = new FinalScientificPackageV2()
                        .validate(normalizedPackageRoot,
                                FinalCampaignAuthorityPlan.Kind.SEMANTIC, null);
                requireEqual(canonicalSha, fileSha(normalizedPackageRoot,
                        "canonical-bundle.json"),
                        "semantic integrity live canonical hash for " + executionId);
                requireEqual(extensionSha, fileSha(normalizedPackageRoot,
                        FinalScientificPackageV2.JAVA_EXTENSION),
                        "semantic integrity live extension hash for " + executionId);
                requireEqual(referentialIntegritySha, replay.referentialIntegritySha256(),
                        "semantic integrity live RI hash for " + executionId);
                requireEqual(manifestSha, replay.manifestSha256(),
                        "semantic integrity live manifest hash for " + executionId);
                requireEqual(integritySha, replay.integritySha256(),
                        "semantic integrity live package-integrity hash for " + executionId);
                JsonNode execution = JSON.readTree(regular(normalizedPackageRoot.resolve(
                        FinalScientificPackageV2.EXECUTION_RECORD),
                        "semantic integrity execution record").toFile());
                requireEqual(campaign, text(execution, "campaign_id"),
                        "semantic integrity package campaign for " + executionId);
                requireEqual(subjectId, text(execution, "subject_id"),
                        "semantic integrity package subject for " + executionId);
                requireEqual(executionId, text(execution, "execution_id"),
                        "semantic integrity package execution ID");
                requireEqual(REFERENTIAL_INTEGRITY_COMPLETE_CLASSIFICATION,
                        text(execution, "classification"),
                        "semantic integrity package classification for " + executionId);
                requireEqual(plan.authorityId(), text(execution, "authority_id"),
                        "semantic integrity package authority ID for " + executionId);
                requireEqual(plan.authorityLogicalPath(), text(execution, "authority_path"),
                        "semantic integrity package authority path for " + executionId);
                requireEqual(plan.authorityFileSha256(), text(execution, "authority_sha256"),
                        "semantic integrity package authority hash for " + executionId);
                requireEqual(approvalPath, text(execution, "approval_path"),
                        "semantic integrity package approval path for " + executionId);
                requireEqual(approvalSha, text(execution, "approval_sha256"),
                        "semantic integrity package approval hash for " + executionId);
                requireEqual(plan.registryBinding().logicalPath(),
                        text(execution, "registry_path"),
                        "semantic integrity package registry path for " + executionId);
                requireEqual(plan.registryBinding().sha256(),
                        text(execution, "registry_sha256"),
                        "semantic integrity package registry hash for " + executionId);
                packageIds.add(executionId);
                packageEvidence.add(new SemanticPackageEvidence(executionId, packageRoot,
                        canonicalSha, extensionSha, referentialIntegritySha,
                        manifestSha, integritySha));
            }
            if (!packageIds.equals(plan.subject().executionIds()))
                throw invalid("Semantic integrity execution order differs from authority for "
                        + subjectId);
            String canonicalSha = sha(row, "canonical_bundle_sha256");
            if (packageEvidence.stream().anyMatch(value ->
                    !canonicalSha.equals(value.canonicalSha256())))
                throw invalid("Semantic integrity canonical repetition differs for " + subjectId);
            if (packageEvidence.stream().map(SemanticPackageEvidence::extensionSha256)
                    .distinct().count() != 1)
                throw invalid("Semantic integrity extension repetition differs for " + subjectId);
            if (evidenceBySubject.putIfAbsent(subjectId, new SemanticSubjectEvidence(
                    List.copyOf(packageEvidence))) != null)
                throw invalid("Semantic integrity subject is duplicated: " + subjectId);
        }
        if (!evidenceBySubject.keySet().equals(plansBySubject.keySet())
                || !executionIds.equals(authorityExecutionIds))
            throw invalid("Semantic integrity index differs from the exact ten-subject/20-JVM "
                    + "authority campaign " + campaign);
        return new SemanticCampaignEvidence(Map.copyOf(evidenceBySubject));
    }

    private static void requireSemanticIndexPackages(
            SemanticSubjectEvidence evidence, List<PackageBinding> bindings,
            String subjectId) {
        if (evidence == null || evidence.packages().size() != bindings.size())
            throw invalid("Semantic integrity package set is absent for " + subjectId);
        for (int index = 0; index < bindings.size(); index++) {
            SemanticPackageEvidence expected = evidence.packages().get(index);
            PackageBinding actual = bindings.get(index);
            requireEqual(expected.executionId(), actual.packageId(),
                    "semantic integrity package ID for " + subjectId);
            requireEqual(expected.packageRoot(), actual.resolvedPath().toString(),
                    "semantic integrity package root for " + subjectId);
            requireEqual(expected.canonicalSha256(), actual.canonicalBundleSha256(),
                    "semantic integrity canonical hash for " + subjectId);
            requireEqual(expected.extensionSha256(), actual.javaExtensionSha256(),
                    "semantic integrity extension hash for " + subjectId);
            requireEqual(expected.referentialIntegritySha256(),
                    actual.referentialIntegritySha256(),
                    "semantic integrity RI hash for " + subjectId);
            requireEqual(expected.manifestSha256(), actual.packageManifestSha256(),
                    "semantic integrity manifest hash for " + subjectId);
            requireEqual(expected.integritySha256(), actual.packageIntegritySha256(),
                    "semantic integrity package-integrity hash for " + subjectId);
        }
    }

    private static void requireExactInteger(
            JsonNode value, String field, int expected, String label) {
        JsonNode child = value.get(field);
        if (child == null || !child.isIntegralNumber() || !child.canConvertToInt()
                || child.intValue() != expected)
            throw invalid(label + " differs");
    }

    private static List<PackageBinding> packageBindings(
            JsonNode subject, Path repositoryRoot, String campaign, String subjectId,
            List<String> packageIds, FinalCampaignAuthorityPlan semanticPlan,
            String approvalPath, String approvalSha, String classification,
            String baseSha, String extensionSha, String evidenceSha, String scopeSha,
            String nativeSha, boolean requiresReferentialIntegrity) throws Exception {
        JsonNode array = subject.get("semantic_repetition_packages");
        if (array == null || !array.isArray() || array.size() != 2)
            throw invalid("semantic_repetition_packages must contain exactly two bindings");
        List<PackageBinding> result = new ArrayList<>();
        Set<String> boundIds = new HashSet<>();
        for (int packageIndex = 0; packageIndex < array.size(); packageIndex++) {
            JsonNode value = array.get(packageIndex);
            requireFields(value, requiresReferentialIntegrity
                            ? PACKAGE_FIELDS_REFERENTIAL_INTEGRITY : PACKAGE_FIELDS,
                    "semantic package binding");
            String packageId = text(value, "package_id");
            if (!boundIds.add(packageId) || !packageIds.contains(packageId))
                throw invalid("Semantic package binding has an unexpected or duplicate ID");
            if (requiresReferentialIntegrity && !packageId.equals(packageIds.get(packageIndex)))
                throw invalid("Semantic package binding order differs from execution-ID order");
            String logicalPath;
            Path packageRoot;
            if (requiresReferentialIntegrity) {
                packageRoot = externalDirectory(text(value, "package_root"),
                        "referential-integrity semantic package root");
                logicalPath = packageRoot.toString();
            } else {
                logicalPath = safeRelative(text(value, "path"));
                packageRoot = resolveDirectory(repositoryRoot, logicalPath,
                        "semantic package root");
            }
            String manifestSha = sha(value, "package_manifest_sha256");
            String integritySha = sha(value, "package_integrity_sha256");
            String declaredReferentialSha = requiresReferentialIntegrity
                    ? sha(value, "referential_integrity_sha256") : null;
            String packageBaseSha = requiresReferentialIntegrity
                    ? sha(value, "canonical_bundle_sha256") : baseSha;
            String packageExtensionSha = requiresReferentialIntegrity
                    ? sha(value, "java_extension_sha256") : extensionSha;
            String packageEvidenceSha = requiresReferentialIntegrity
                    ? sha(value, "evidence_sidecar_sha256") : evidenceSha;
            String packageScopeSha = requiresReferentialIntegrity
                    ? sha(value, "scope_ledger_sha256") : scopeSha;
            String packageNativeSha = requiresReferentialIntegrity
                    ? sha(value, "native_coverage_record_sha256") : nativeSha;
            FinalScientificPackageV2.Validation replay = new FinalScientificPackageV2().validate(
                    packageRoot, FinalCampaignAuthorityPlan.Kind.SEMANTIC, null);
            String referentialSha = fileSha(packageRoot,
                    FinalScientificPackageV2.REFERENTIAL_INTEGRITY);
            requireEqual(referentialSha, replay.referentialIntegritySha256(),
                    "referential-integrity replay hash");
            if (requiresReferentialIntegrity)
                requireEqual(declaredReferentialSha, referentialSha,
                        "referential-integrity package hash");
            requireEqual(manifestSha, replay.manifestSha256(), "live package manifest hash");
            requireEqual(integritySha, replay.integritySha256(), "live package integrity hash");
            requireEqual(baseSha, packageBaseSha, "canonical subject binding");
            requireEqual(extensionSha, packageExtensionSha, "extension subject binding");
            requireEqual(packageBaseSha, fileSha(packageRoot, "canonical-bundle.json"),
                    "base canonical hash");
            requireEqual(packageExtensionSha, fileSha(packageRoot,
                    FinalScientificPackageV2.JAVA_EXTENSION), "Java extension hash");
            requireEqual(packageEvidenceSha, fileSha(packageRoot, "evidence-sidecar.json"),
                    "evidence sidecar hash");
            requireEqual(packageScopeSha, fileSha(packageRoot, "java-path-scope-ledger.json"),
                    "scope ledger hash");
            requireEqual(packageNativeSha, fileSha(packageRoot,
                    FinalScientificPackageV2.NATIVE_COVERAGE), "native coverage hash");
            JsonNode execution = JSON.readTree(regular(packageRoot.resolve(
                    FinalScientificPackageV2.EXECUTION_RECORD), "semantic execution record")
                    .toFile());
            requireEqual(campaign, text(execution, "campaign_id"), "package campaign");
            requireEqual(subjectId, text(execution, "subject_id"), "package subject");
            requireEqual(packageId, text(execution, "execution_id"), "package execution ID");
            requireEqual("PUBLISHED", text(execution, "lifecycle_state_at_publication"),
                    "package publication state");
            requireEqual(semanticPlan.authorityId(), text(execution, "authority_id"),
                    "package authority ID");
            requireEqual(semanticPlan.authorityLogicalPath(), text(execution, "authority_path"),
                    "package authority path");
            requireEqual(semanticPlan.authorityFileSha256(), text(execution,
                    "authority_sha256"), "package authority hash");
            requireEqual(approvalPath, text(execution, "approval_path"),
                    "package approval path");
            requireEqual(approvalSha, text(execution, "approval_sha256"),
                    "package approval hash");
            requireEqual(semanticPlan.registryBinding().logicalPath(), text(execution,
                    "registry_path"), "package registry path");
            requireEqual(semanticPlan.registryBinding().sha256(), text(execution,
                    "registry_sha256"), "package registry hash");
            requireEqual(classification, text(execution, "classification"),
                    "package semantic classification");
            result.add(new PackageBinding(packageId, logicalPath, packageRoot, manifestSha,
                    integritySha, null, null, null, referentialSha, packageBaseSha,
                    packageExtensionSha, packageEvidenceSha, packageScopeSha,
                    packageNativeSha));
        }
        if (!boundIds.equals(Set.copyOf(packageIds)))
            throw invalid("Semantic package bindings differ from declared package IDs");
        return List.copyOf(result);
    }

    private static void verifyApproval(Path repositoryRoot, Path approval,
                                       FinalCampaignAuthorityPlan plan) {
        FinalCampaignApprovalValidator validator = new FinalCampaignApprovalValidator();
        var integrity = validator.verifySignatureV2(repositoryRoot, approval);
        TrustedReviewerRegistry registry = TrustedReviewerRegistry.loadV2(resolve(repositoryRoot,
                plan.registryBinding().logicalPath(), "trusted reviewer registry"));
        validator.authorizeV2(integrity, registry, approvalExpectation(plan));
    }

    private static ApprovalExpectationV2 approvalExpectation(FinalCampaignAuthorityPlan plan) {
        FinalCampaignAuthorityPlan.BoundInput schema = uniqueInput(plan,
                "/schema/2.1/bundle.schema.json", "Schema 2.1");
        FinalCampaignAuthorityPlan.BoundInput extension = uniqueInput(plan,
                "/" + Path.of(JavaStaticSemanticsSchemaContract.FINAL_RELATIVE_PATH)
                        .getFileName().toString(), "Java extension");
        return new ApprovalExpectationV2(plan.campaignId(), plan.profileId(),
                plan.authorityFamily(), plan.authorityId(), plan.authorityVersion(),
                plan.authorityLogicalPath(), plan.authorityFileSha256(),
                plan.authorityCanonicalPayloadSha256(), plan.registryBinding().logicalPath(),
                plan.registryBinding().sha256(), plan.externalReviewBinding().logicalPath(),
                plan.externalReviewBinding().sha256(), plan.implementationCommit(),
                plan.implementationTree(), schema.sha256(), extension.sha256(),
                FinalCampaignApprovalValidator.SUBJECT_INDEX, plan.authorityLogicalPath(),
                plan.authorityFileSha256(), plan.campaignPlanSha256(),
                plan.approvalBinding().logicalPath(), plan.approvalScope(),
                FinalCampaignApprovalValidator.CLASSIFICATION_V2);
    }

    private static FinalCampaignAuthorityPlan.BoundInput uniqueInput(
            FinalCampaignAuthorityPlan plan, String suffix, String label) {
        List<FinalCampaignAuthorityPlan.BoundInput> matches = plan.boundInputs().stream()
                .filter(value -> ("/" + value.logicalPath().replace('\\', '/')).endsWith(suffix))
                .toList();
        if (matches.size() != 1) throw invalid(label + " binding must occur exactly once");
        return matches.getFirst();
    }

    private static String aggregate(List<String> hashes) {
        if (hashes.size() != 2) throw invalid("Package aggregate requires exactly two hashes");
        return Hashing.sha256Hex(String.join("\n", hashes));
    }

    private static String fileSha(Path root, String name) throws Exception {
        return Hashing.sha256HexOfFile(regular(root.resolve(name), name));
    }

    private static void requireFields(JsonNode value, Set<String> expected, String label) {
        if (value == null || !value.isObject()) throw invalid(label + " must be an object");
        Set<String> actual = new HashSet<>();
        value.fieldNames().forEachRemaining(actual::add);
        if (!actual.equals(expected))
            throw invalid(label + " fields differ: expected " + expected + " but was " + actual);
    }

    private static List<String> strings(JsonNode value, String label) {
        if (value == null || !value.isArray()) throw invalid(label + " are absent");
        List<String> result = new ArrayList<>();
        value.forEach(child -> {
            if (!child.isTextual() || child.textValue().isBlank())
                throw invalid(label + " contain blank values");
            result.add(child.textValue());
        });
        return List.copyOf(result);
    }

    private static String text(JsonNode value, String field) {
        JsonNode child = value.get(field);
        if (child == null || !child.isTextual() || child.textValue().isBlank())
            throw invalid("Missing predecessor field: " + field);
        return child.textValue();
    }

    private static String sha(JsonNode value, String field) {
        String result = text(value, field);
        if (!result.matches("[0-9a-f]{64}")) throw invalid(field + " must be lowercase SHA-256");
        return result;
    }

    private static String git(JsonNode value, String field) {
        String result = text(value, field);
        if (!result.matches("[0-9a-f]{40}")) throw invalid(field + " must be a Git object ID");
        return result;
    }

    private static String safeRelative(String value) {
        if (value.indexOf('\\') >= 0 || value.startsWith("/")
                || value.matches("^[A-Za-z]:.*") || value.contains("//"))
            throw invalid("Predecessor control path is unsafe: " + value);
        Path path = Path.of(value.replace('/', java.io.File.separatorChar)).normalize();
        if (path.isAbsolute() || path.startsWith("..")
                || !value.equals(path.toString().replace('\\', '/')))
            throw invalid("Predecessor control path is unsafe: " + value);
        return value;
    }

    private static Path resolve(Path root, String path, String label) {
        Path resolved = root.resolve(path.replace('/', java.io.File.separatorChar)).normalize();
        if (!resolved.startsWith(root)) throw invalid(label + " escapes the repository");
        return resolved;
    }

    private static Path resolveDirectory(Path root, String path, String label) {
        Path resolved = resolve(root, path, label);
        if (!Files.isDirectory(resolved, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(resolved))
            throw invalid(label + " is absent or linked: " + resolved);
        return resolved;
    }

    private static Path externalDirectory(String value, String label) {
        Path path = Path.of(value).toAbsolutePath().normalize();
        if (!path.isAbsolute() || !path.toString().equals(value)
                || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(path))
            throw invalid(label + " is absent, linked, or non-canonical: " + value);
        return path;
    }

    private static Path regular(Path value, String label) {
        Path path = value.toAbsolutePath().normalize();
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path))
            throw invalid(label + " is absent or linked: " + path);
        return path;
    }

    private static Path repositoryRoot(Path file) {
        Path cursor = file.toAbsolutePath().normalize().getParent();
        while (cursor != null) {
            if (Files.exists(cursor.resolve(".git"), LinkOption.NOFOLLOW_LINKS)
                    && Files.isRegularFile(cursor.resolve("pom.xml"),
                            LinkOption.NOFOLLOW_LINKS)) return cursor;
            cursor = cursor.getParent();
        }
        throw invalid("Semantic predecessor index is not inside a repository root");
    }

    private static void requireEqual(String expected, String actual, String label) {
        if (!expected.equals(actual))
            throw invalid(label + " differs: expected " + expected + " but was " + actual);
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }

    private static IllegalArgumentException invalid(String message, Throwable cause) {
        return new IllegalArgumentException(message, cause);
    }

    private record ImplementationIdentity(String commit, String tree) { }

    private record SemanticCampaignEvidence(
            Map<String, SemanticSubjectEvidence> subjects) { }

    private record SemanticSubjectEvidence(List<SemanticPackageEvidence> packages) { }

    private record SemanticPackageEvidence(
            String executionId, String packageRoot, String canonicalSha256,
            String extensionSha256, String referentialIntegritySha256,
            String manifestSha256, String integritySha256) { }

    private record HistoricalMember(String path, String role, long bytes, String sha256) { }

    private record HistoricalPackageValidation(
            String manifestSha256, String integritySha256) { }

    private record RepositoryPin(String revision, String tree) { }

    /** Returns the exact pinned predecessor for one final derivation subject. */
    public SubjectPredecessor requireSubject(String subjectId) {
        return subjects.stream().filter(value -> value.subjectId().equals(subjectId))
                .findFirst().orElseThrow(() -> invalid(
                        "Semantic predecessor index omits subject: " + subjectId));
    }

    public record PackageBinding(String packageId, String logicalPath, Path resolvedPath,
                                 String packageManifestSha256,
                                 String packageIntegritySha256,
                                 String schemaValidationEnvelopePath,
                                 Path schemaValidationEnvelope,
                                 String schemaValidationEnvelopeSha256,
                                 String referentialIntegritySha256,
                                 String canonicalBundleSha256,
                                 String javaExtensionSha256,
                                 String evidenceSidecarSha256,
                                 String scopeLedgerSha256,
                                 String nativeCoverageRecordSha256) { }

    public record SubjectPredecessor(
            String subjectId, String repositoryRevision, String repositoryTree,
            List<String> semanticRepetitionPackageIds,
            List<PackageBinding> semanticRepetitionPackages,
            String baseCanonicalSha256, String javaExtensionSha256,
            String evidenceSidecarSha256, String referentialIntegritySha256,
            String packageIntegritySha256,
            String scopeLedgerSha256, String nativeCoverageRecordSha256,
            String packageManifestSha256, String semanticClassification) {
        public SubjectPredecessor {
            semanticRepetitionPackageIds = List.copyOf(semanticRepetitionPackageIds);
            semanticRepetitionPackages = List.copyOf(semanticRepetitionPackages);
        }
    }
}
