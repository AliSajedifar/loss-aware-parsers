package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.validation.harness.FinalCampaignExecutionLedger.ExecutionSpec;

/** Strict result-neutral execution plan parsed from an exact signed campaign authority. */
public record FinalCampaignAuthorityPlan(
        Kind kind,
        String authorityVersion,
        String campaignId,
        String profileId,
        String approvalScope,
        String implementationCommit,
        String implementationTree,
        String outputRootTemplate,
        SubjectPlan subject,
        List<BoundInput> boundInputs,
        AuthorityState authorityState,
        String authorityFamily,
        String authorityId,
        String authorityLogicalPath,
        String authorityFileSha256,
        String authorityCanonicalPayloadSha256,
        RegistryBinding registryBinding,
        DocumentBinding externalReviewBinding,
        ApprovalBinding approvalBinding,
        PredecessorBinding predecessorBinding,
        String campaignPlanSha256,
        String planSha256) {

    public static final String PROFILE_ID = "JAVA_TEN_SUBJECT_VALIDATED_PROFILE_V1";
    public static final String VERSION_V2 = "final-campaign-authority-v2";
    public static final String REGISTRY_VERSION_V2 = "final-trusted-reviewer-registry-v2";
    public static final String APPROVAL_VERSION_V2 = "final-campaign-approval-v2";
    public static final String PREDECESSOR_VERSION_V1 = "final-semantic-predecessor-index-v1";
    public static final String PREDECESSOR_VERSION_SCHEMA_R2 =
            "final-semantic-predecessor-index-schema-r2-v1";
    public static final String PREDECESSOR_VERSION_REFERENTIAL_INTEGRITY =
            FinalSemanticPredecessorIndex.REFERENTIAL_INTEGRITY_VERSION;
    public static final String EXTERNAL_REVIEWER_ROLE =
            "EXTERNAL_FINAL_JAVA_CAMPAIGN_REVIEWER";
    public static final String SEMANTIC_FAMILY = "FINAL_JAVA_SEMANTIC_CAMPAIGN_AUTHORITY";
    public static final String DERIVATION_FAMILY = "FINAL_JAVA_DERIVATION_CAMPAIGN_AUTHORITY";
    private static final ObjectMapper YAML = new ObjectMapper(YAMLFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());
    private static final ObjectMapper CANONICAL_JSON = new ObjectMapper(
            com.fasterxml.jackson.core.JsonFactory.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());

    public FinalCampaignAuthorityPlan {
        if (kind == null || !text(authorityVersion) || !text(campaignId)
                || !PROFILE_ID.equals(profileId) || !text(approvalScope)
                || !git(implementationCommit) || !git(implementationTree)
                || !text(outputRootTemplate) || subject == null || authorityState == null)
            throw invalid("Final campaign authority plan is incomplete");
        boundInputs = boundInputs.stream().distinct().sorted().toList();
        if (boundInputs.isEmpty()) throw invalid("Final campaign authority binds no scientific inputs");
        String expected = calculate(kind, authorityVersion, campaignId, profileId, approvalScope,
                implementationCommit, implementationTree, outputRootTemplate, subject, boundInputs,
                authorityState, authorityFamily, authorityId, authorityLogicalPath,
                authorityCanonicalPayloadSha256, registryBinding, externalReviewBinding,
                approvalBinding, predecessorBinding, campaignPlanSha256);
        if (!expected.equals(planSha256)) throw invalid("Final campaign authority plan hash differs");
        if (authorityState == AuthorityState.FINALIZED_PENDING_APPROVAL) {
            if (!text(authorityFamily) || !text(authorityId) || !text(authorityLogicalPath)
                    || !sha(authorityFileSha256) || !sha(authorityCanonicalPayloadSha256)
                    || registryBinding == null || externalReviewBinding == null
                    || approvalBinding == null || predecessorBinding == null
                    || !sha(campaignPlanSha256))
                throw invalid("Finalized campaign authority bindings are incomplete");
        }
    }

    public static FinalCampaignAuthorityPlan load(Path authorityFile, String subjectId,
                                                  String requestedScope) throws IOException {
        Path authority = regular(authorityFile, "campaign authority");
        byte[] authorityBytes = Files.readAllBytes(authority);
        JsonNode root = YAML.readTree(authorityBytes);
        String version = requiredText(root, "authority_version");
        Kind kind;
        JsonNode outputTemplate;
        AuthorityState authorityState;
        String authorityFamily = null;
        String authorityId = null;
        String authorityLogicalPath = null;
        String authorityCanonicalPayloadSha256 = null;
        RegistryBinding registryBinding = null;
        DocumentBinding externalReviewBinding = null;
        ApprovalBinding approvalBinding = null;
        PredecessorBinding predecessorBinding = null;
        if ("java-parser-final-ten-subject-campaign-authority-v1".equals(version)) {
            kind = Kind.SEMANTIC;
            authorityState = AuthorityState.LEGACY_V1;
            outputTemplate = root.at("/scientific_contract/output_root_template");
            requireEmpty(root.at("/scientific_contract/expected_result_counts"),
                    "semantic expected result counts");
            requireEmpty(root.at("/scientific_contract/expected_result_hashes"),
                    "semantic expected result hashes");
        } else if ("java-parser-final-five-microservice-derivation-authority-v1".equals(version)) {
            kind = Kind.DERIVATION;
            authorityState = AuthorityState.LEGACY_V1;
            outputTemplate = root.at("/execution_contract/output_root_template");
            requireEmpty(root.at("/contracts/expected_edges"), "derivation expected edges");
            requireEmpty(root.at("/contracts/expected_pairs"), "derivation expected pairs");
            requireEmpty(root.at("/contracts/expected_result_counts"),
                    "derivation expected result counts");
            requireEmpty(root.at("/contracts/expected_result_hashes"),
                    "derivation expected result hashes");
        } else if (VERSION_V2.equals(version)) {
            FinalCampaignAuthorityFinalizer.verifyFinalizedAuthority(authority);
            authorityState = parseState(requiredText(root.at("/finalization"), "state"));
            if (authorityState != AuthorityState.FINALIZED_PENDING_APPROVAL)
                throw invalid("Prepared v2 authority is not approvable or executable");
            authorityFamily = requiredText(root, "authority_family");
            kind = switch (authorityFamily) {
                case SEMANTIC_FAMILY -> Kind.SEMANTIC;
                case DERIVATION_FAMILY -> Kind.DERIVATION;
                default -> throw invalid("Unsupported v2 authority family: " + authorityFamily);
            };
            authorityId = requiredText(root, "authority_id");
            Path repositoryRoot = repositoryRoot(authority);
            authorityLogicalPath = logical(repositoryRoot, authority, "authority path");
            requireEqual(authorityLogicalPath, requiredText(root, "authority_path"),
                    "authority path");
            authorityCanonicalPayloadSha256 = canonicalPayloadSha256(root);
            requireEqual(authorityCanonicalPayloadSha256,
                    requiredSha(root.at("/finalization"), "canonical_payload_sha256"),
                    "authority canonical payload hash");
            registryBinding = registryBinding(root.at("/bindings/trusted_reviewer_registry"),
                    repositoryRoot);
            externalReviewBinding = documentBinding(root.at("/bindings/external_engineering_review"),
                    repositoryRoot, "external engineering review");
            approvalBinding = approvalBinding(root.at("/bindings/detached_approval"),
                    repositoryRoot);
            predecessorBinding = predecessorBinding(root.at("/bindings/semantic_predecessor"),
                    repositoryRoot, kind);
            if (kind == Kind.SEMANTIC) {
                outputTemplate = root.at("/scientific_contract/output_root_template");
                requireEmpty(root.at("/scientific_contract/expected_result_counts"),
                        "semantic expected result counts");
                requireEmpty(root.at("/scientific_contract/expected_result_hashes"),
                        "semantic expected result hashes");
            } else {
                outputTemplate = root.at("/execution_contract/output_root_template");
                requireEmpty(root.at("/contracts/expected_edges"), "derivation expected edges");
                requireEmpty(root.at("/contracts/expected_pairs"), "derivation expected pairs");
                requireEmpty(root.at("/contracts/expected_result_counts"),
                        "derivation expected result counts");
                requireEmpty(root.at("/contracts/expected_result_hashes"),
                        "derivation expected result hashes");
            }
        } else throw invalid("Unsupported final campaign authority version: " + version);

        String scope = requiredText(root, "approval_scope");
        if (!scope.equals(requestedScope)) throw invalid("Caller scope differs from signed authority");
        String campaign = requiredText(root, "campaign_id");
        String profile = requiredText(root, "profile_id");
        String commit = requiredText(root.at("/implementation"), "commit");
        String tree = requiredText(root.at("/implementation"), "tree");
        if (!outputTemplate.isTextual() || outputTemplate.textValue().isBlank())
            throw invalid("Campaign output root template is absent");
        JsonNode selected = null;
        JsonNode subjects = root.path("subjects");
        if (!subjects.isArray()) throw invalid("Campaign subjects are absent");
        for (JsonNode candidate : subjects) {
            if (subjectId.equals(requiredText(candidate, "subject_id"))) {
                if (selected != null) throw invalid("Campaign subject is duplicated: " + subjectId);
                selected = candidate;
            }
        }
        if (selected == null) throw invalid("Subject is absent from signed authority: " + subjectId);
        List<String> ids = strings(selected.path("execution_ids"), "execution IDs");
        String namespace = kind == Kind.SEMANTIC ? "execution:" : "derive:";
        if (ids.size() != 2 || ids.stream().distinct().count() != 2
                || ids.stream().anyMatch(value -> !value.startsWith(namespace)))
            throw invalid("Authority must declare exactly two " + namespace + " execution IDs");
        Path rootDirectory = repositoryRoot(authority);
        List<BoundInput> bindings = new ArrayList<>();
        collectBindings(root, rootDirectory, bindings);
        if (authorityState == AuthorityState.FINALIZED_PENDING_APPROVAL) {
            bindings.add(registryBinding.boundInput());
            bindings.add(externalReviewBinding.boundInput());
            predecessorBinding.boundInput().ifPresent(bindings::add);
        }
        bindings.forEach(BoundInput::verify);
        ExecutionRoute route = kind == Kind.DERIVATION
                ? ExecutionRoute.STAGE8_DERIVATION
                : ExecutionRoute.valueOf(requiredText(selected, "execution_route"));
        if (kind == Kind.SEMANTIC && route == ExecutionRoute.STAGE8_DERIVATION)
            throw invalid("Semantic authority declares a derivation execution route");
        JsonNode executionInputNode = selected.path("execution_input");
        BoundInput executionInput = binding(executionInputNode, rootDirectory,
                "subject execution input");
        if (!bindings.contains(executionInput))
            throw invalid("Subject execution input is absent from authority bindings");
        SubjectPlan subject = new SubjectPlan(subjectId, requiredText(selected, "revision"),
                requiredText(selected, "tree"), ids, route, executionInput);
        String template = outputTemplate.textValue();
        validateTemplate(template);
        String campaignPlanSha256 = authorityState == AuthorityState.LEGACY_V1
                ? null : campaignPlanSha256(root);
        String hash = calculate(kind, version, campaign, profile, scope, commit, tree,
                template, subject, bindings.stream().distinct().sorted().toList(), authorityState,
                authorityFamily, authorityId, authorityLogicalPath,
                authorityCanonicalPayloadSha256, registryBinding, externalReviewBinding,
                approvalBinding, predecessorBinding, campaignPlanSha256);
        return new FinalCampaignAuthorityPlan(kind, version, campaign, profile, scope,
                commit, tree, template, subject, bindings, authorityState, authorityFamily,
                authorityId, authorityLogicalPath, Hashing.sha256Hex(authorityBytes),
                authorityCanonicalPayloadSha256, registryBinding, externalReviewBinding,
                approvalBinding, predecessorBinding, campaignPlanSha256, hash);
    }

    public List<ExecutionSpec> executionSpecs(Path outputBase) {
        Path base = outputBase.toAbsolutePath().normalize();
        List<ExecutionSpec> result = new ArrayList<>();
        for (int index = 0; index < subject.executionIds().size(); index++) {
            String id = subject.executionIds().get(index);
            String relative = outputRootTemplate
                    .replace("{subject_id}", subject.subjectId())
                    .replace("{revision}", subject.revision())
                    .replace("{execution_id_safe}", safe(id));
            Path output = base.resolve(relative.replace('/', java.io.File.separatorChar)).normalize();
            if (!output.startsWith(base)) throw invalid("Authority output root escapes its base");
            result.add(new ExecutionSpec(index + 1, id, output));
        }
        return List.copyOf(result);
    }

    public void verifyExecutionSpecs(List<ExecutionSpec> executions) {
        if (executions == null || executions.size() != subject.executionIds().size())
            throw invalid("Ledger executions differ from signed authority");
        Path commonBase = null;
        for (int index = 0; index < executions.size(); index++) {
            ExecutionSpec actual = executions.get(index);
            String id = subject.executionIds().get(index);
            if (actual.ordinal() != index + 1 || !actual.executionId().equals(id))
                throw invalid("Ledger execution IDs differ from signed authority");
            Path relative = renderedTemplate(id);
            Path output = actual.outputRoot().toAbsolutePath().normalize();
            if (!output.endsWith(relative))
                throw invalid("Ledger output root differs from signed authority template");
            Path candidateBase = output;
            for (int part = 0; part < relative.getNameCount(); part++) candidateBase = candidateBase.getParent();
            if (candidateBase == null || (commonBase != null && !commonBase.equals(candidateBase)))
                throw invalid("Ledger output roots do not share one authority base");
            commonBase = candidateBase;
        }
    }

    /**
     * Requires a production entry-point input to be one of the exact path/hash bindings carried by
     * the signed authority. This prevents a caller from pairing an approved plan with a different
     * subject package or derivation rule package.
     */
    public BoundInput requireBoundInput(Path input, String observedSha256, String label) {
        if (input == null || observedSha256 == null || !observedSha256.matches("[0-9a-f]{64}"))
            throw invalid(label + " path/hash binding is incomplete");
        Path normalized = input.toAbsolutePath().normalize();
        BoundInput binding = boundInputs.stream()
                .filter(value -> value.resolvedPath().equals(normalized))
                .findFirst().orElseThrow(() -> invalid(
                        label + " is not bound by the signed campaign authority: " + normalized));
        if (!binding.sha256().equals(observedSha256))
            throw invalid(label + " hash differs from the signed campaign authority");
        binding.verify();
        return binding;
    }

    /** Loads every subject route without executing a subject or interpreting expected results. */
    public static List<FinalCampaignAuthorityPlan> loadAll(Path authorityFile,
                                                            String requestedScope)
            throws IOException {
        Path authority = regular(authorityFile, "campaign authority");
        JsonNode root = YAML.readTree(Files.readAllBytes(authority));
        JsonNode subjects = root.path("subjects");
        if (!subjects.isArray() || subjects.isEmpty()) throw invalid("Campaign subjects are absent");
        List<String> ids = new ArrayList<>();
        subjects.forEach(value -> ids.add(requiredText(value, "subject_id")));
        if (ids.stream().distinct().count() != ids.size())
            throw invalid("Campaign subject IDs are duplicated");
        List<FinalCampaignAuthorityPlan> result = new ArrayList<>();
        for (String id : ids) result.add(load(authority, id, requestedScope));
        return List.copyOf(result);
    }

    private Path renderedTemplate(String executionId) {
        String relative = outputRootTemplate
                .replace("{subject_id}", subject.subjectId())
                .replace("{revision}", subject.revision())
                .replace("{execution_id_safe}", safe(executionId));
        return Path.of(relative.replace('/', java.io.File.separatorChar)).normalize();
    }

    private static void validateTemplate(String template) {
        if (Path.of(template.replace('/', java.io.File.separatorChar)).isAbsolute()
                || !template.contains("{subject_id}") || !template.contains("{revision}")
                || !template.contains("{execution_id_safe}") || template.contains(".."))
            throw invalid("Campaign output root template is not a safe subject/revision/execution template");
    }

    private static void collectBindings(JsonNode value, Path repositoryRoot,
                                        List<BoundInput> result) {
        if (value.isObject()) {
            JsonNode path = value.get("path");
            JsonNode sha = value.get("sha256");
            if (path != null) {
                if (path.isNull() && sha != null && sha.isNull()) {
                    value.fields().forEachRemaining(entry -> collectBindings(
                            entry.getValue(), repositoryRoot, result));
                    return;
                }
                JsonNode contract = value.get("contract_version");
                if (sha == null && contract != null && contract.isTextual()
                        && APPROVAL_VERSION_V2.equals(contract.textValue())) return;
                if (sha == null || !path.isTextual() || !sha.isTextual())
                    throw invalid("Authority path/hash binding is incomplete");
                Path resolved = repositoryRoot.resolve(
                        path.textValue().replace('/', java.io.File.separatorChar)).normalize();
                if (!resolved.startsWith(repositoryRoot))
                    throw invalid("Authority input path escapes the repository: " + path.textValue());
                result.add(new BoundInput(path.textValue(), sha.textValue(), resolved));
            }
            value.fields().forEachRemaining(entry -> collectBindings(entry.getValue(), repositoryRoot, result));
        } else if (value.isArray()) value.forEach(child -> collectBindings(child, repositoryRoot, result));
    }

    private static BoundInput binding(JsonNode value, Path repositoryRoot, String label) {
        if (!value.isObject()) throw invalid(label + " is absent");
        JsonNode path = value.get("path");
        JsonNode sha = value.get("sha256");
        if (path == null || sha == null || !path.isTextual() || !sha.isTextual())
            throw invalid(label + " path/hash binding is incomplete");
        Path resolved = repositoryRoot.resolve(
                path.textValue().replace('/', java.io.File.separatorChar)).normalize();
        if (!resolved.startsWith(repositoryRoot)) throw invalid(label + " escapes the repository");
        return new BoundInput(path.textValue(), sha.textValue(), resolved);
    }

    private static Path repositoryRoot(Path authority) {
        Path cursor = authority.getParent();
        while (cursor != null) {
            if (Files.exists(cursor.resolve(".git"), LinkOption.NOFOLLOW_LINKS)) return cursor;
            cursor = cursor.getParent();
        }
        return authority.getParent();
    }

    private static String calculate(Kind kind, String version, String campaign, String profile,
                                    String scope, String commit, String tree, String template,
                                    SubjectPlan subject, List<BoundInput> bindings,
                                    AuthorityState authorityState, String authorityFamily,
                                    String authorityId, String authorityLogicalPath,
                                    String authorityCanonicalPayloadSha256,
                                    RegistryBinding registryBinding,
                                    DocumentBinding externalReviewBinding,
                                    ApprovalBinding approvalBinding,
                                    PredecessorBinding predecessorBinding,
                                    String campaignPlanSha256) {
        List<String> rows = new ArrayList<>();
        rows.add(kind + "|" + version + "|" + campaign + "|" + profile + "|" + scope);
        rows.add(commit + "|" + tree + "|" + template);
        rows.add(subject.subjectId() + "|" + subject.revision() + "|" + subject.tree()
                + "|" + String.join(",", subject.executionIds()) + "|" + subject.executionRoute()
                + "|" + subject.executionInput().logicalPath() + "|"
                + subject.executionInput().sha256());
        bindings.stream().sorted().forEach(value -> rows.add(value.logicalPath() + "|" + value.sha256()));
        if (authorityState == AuthorityState.FINALIZED_PENDING_APPROVAL) {
            rows.add(authorityState + "|" + authorityFamily + "|" + authorityId + "|"
                    + authorityLogicalPath + "|" + authorityCanonicalPayloadSha256 + "|"
                    + campaignPlanSha256);
            rows.add(registryBinding.canonicalRow());
            rows.add(externalReviewBinding.canonicalRow());
            rows.add(approvalBinding.canonicalRow());
            rows.add(predecessorBinding.canonicalRow());
        }
        return Hashing.sha256Hex(String.join("\n", rows));
    }

    /** Canonical v2 authority payload used by both finalization and detached approval. */
    public static byte[] canonicalPayload(JsonNode authority) throws IOException {
        if (authority == null || !authority.isObject())
            throw invalid("Campaign authority payload must be an object");
        ObjectNode payload = authority.deepCopy();
        JsonNode finalization = payload.get("finalization");
        if (finalization instanceof ObjectNode object)
            object.remove("canonical_payload_sha256");
        return CANONICAL_JSON.writeValueAsBytes(sorted(payload));
    }

    public static String canonicalPayloadSha256(JsonNode authority) throws IOException {
        return Hashing.sha256Hex(canonicalPayload(authority));
    }

    /** Stable whole-campaign execution-plan hash, distinct from each subject plan hash. */
    public static String campaignPlanSha256(JsonNode authority) throws IOException {
        if (!(authority instanceof ObjectNode root))
            throw invalid("Campaign authority execution plan must be an object");
        ObjectNode plan = root.deepCopy();
        plan.remove(List.of("prepared_at", "status", "execution_authorized",
                "approval_state", "authority_path", "finalization"));
        return Hashing.sha256Hex(CANONICAL_JSON.writeValueAsBytes(sorted(plan)));
    }

    private static JsonNode sorted(JsonNode value) {
        if (value.isObject()) {
            ObjectNode result = CANONICAL_JSON.createObjectNode();
            List<String> names = new ArrayList<>();
            value.fieldNames().forEachRemaining(names::add);
            names.sort(Comparator.naturalOrder());
            names.forEach(name -> result.set(name, sorted(value.get(name))));
            return result;
        }
        if (value.isArray()) {
            ArrayNode result = CANONICAL_JSON.createArrayNode();
            value.forEach(child -> result.add(sorted(child)));
            return result;
        }
        return value.deepCopy();
    }

    private static RegistryBinding registryBinding(JsonNode value, Path root) {
        requireObjectAndFields(value, Set.of("contract_version", "path", "sha256",
                "campaign_id", "required_profile", "required_reviewer_role",
                "finalization_state"), "v2 authority registry binding");
        requireEqual(REGISTRY_VERSION_V2, requiredText(value, "contract_version"),
                "registry contract version");
        requireEqual(PROFILE_ID, requiredText(value, "required_profile"),
                "registry required profile");
        requireEqual(EXTERNAL_REVIEWER_ROLE, requiredText(value, "required_reviewer_role"),
                "registry required reviewer role");
        requireEqual(AuthorityState.FINALIZED_PENDING_APPROVAL.name(),
                requiredText(value, "finalization_state"), "registry finalization state");
        BoundInput input = binding(value, root, "trusted reviewer registry");
        return new RegistryBinding(requiredText(value, "contract_version"), input,
                requiredText(value, "campaign_id"), requiredText(value, "required_profile"),
                requiredText(value, "required_reviewer_role"),
                requiredText(value, "finalization_state"));
    }

    private static DocumentBinding documentBinding(JsonNode value, Path root, String label) {
        requireObjectAndFields(value, Set.of("contract_version", "path", "sha256"), label);
        return new DocumentBinding(requiredText(value, "contract_version"),
                binding(value, root, label));
    }

    private static ApprovalBinding approvalBinding(JsonNode value, Path root) {
        requireObjectAndFields(value, Set.of("contract_version", "path"),
                "v2 detached approval binding");
        requireEqual(APPROVAL_VERSION_V2, requiredText(value, "contract_version"),
                "approval contract version");
        String logicalPath = requiredText(value, "path");
        Path resolved = resolve(root, logicalPath, "detached approval path");
        return new ApprovalBinding(requiredText(value, "contract_version"), logicalPath, resolved);
    }

    private static PredecessorBinding predecessorBinding(JsonNode value, Path root, Kind kind) {
        requireObjectAndFields(value, Set.of("state", "contract_version", "path", "sha256"),
                "v2 semantic predecessor binding");
        String state = requiredText(value, "state");
        if (kind == Kind.SEMANTIC) {
            requireEqual("NOT_APPLICABLE", state, "semantic predecessor state");
            requireNull(value, "contract_version", "semantic predecessor contract");
            requireNull(value, "path", "semantic predecessor path");
            requireNull(value, "sha256", "semantic predecessor hash");
            return new PredecessorBinding(state, null, null, null, null);
        }
        requireEqual("FINALIZED", state, "derivation predecessor state");
        String predecessorVersion = requiredText(value, "contract_version");
        requireEqual(PREDECESSOR_VERSION_REFERENTIAL_INTEGRITY, predecessorVersion,
                "derivation predecessor contract version");
        BoundInput input = binding(value, root, "semantic predecessor index");
        return new PredecessorBinding(state, requiredText(value, "contract_version"),
                input.logicalPath(), input.sha256(), input.resolvedPath());
    }

    private static AuthorityState parseState(String value) {
        try { return AuthorityState.valueOf(value); }
        catch (RuntimeException failure) { throw invalid("Unsupported authority state: " + value); }
    }

    private static Path resolve(Path root, String logicalPath, String label) {
        Path resolved = root.resolve(logicalPath.replace('/', java.io.File.separatorChar)).normalize();
        if (!resolved.startsWith(root)) throw invalid(label + " escapes the repository");
        return resolved;
    }

    private static String logical(Path root, Path path, String label) {
        Path normalized = path.toAbsolutePath().normalize();
        if (!normalized.startsWith(root)) throw invalid(label + " is outside the repository");
        return root.relativize(normalized).toString().replace('\\', '/');
    }

    private static void requireObjectAndFields(JsonNode value, Set<String> expected,
                                               String label) {
        if (value == null || !value.isObject()) throw invalid(label + " must be an object");
        Set<String> actual = new HashSet<>();
        value.fieldNames().forEachRemaining(actual::add);
        if (!actual.equals(expected))
            throw invalid(label + " fields differ: expected " + expected + " but was " + actual);
    }

    private static void requireNull(JsonNode value, String field, String label) {
        JsonNode child = value.get(field);
        if (child == null || !child.isNull()) throw invalid(label + " must be null");
    }

    private static String requiredSha(JsonNode value, String field) {
        String result = requiredText(value, field);
        if (!sha(result)) throw invalid(field + " must be lowercase SHA-256");
        return result;
    }

    private static void requireEqual(String expected, String actual, String label) {
        if (!expected.equals(actual)) throw invalid(label + " differs");
    }

    private static List<String> strings(JsonNode value, String label) {
        if (!value.isArray()) throw invalid(label + " are absent");
        List<String> result = new ArrayList<>();
        value.forEach(child -> {
            if (!child.isTextual() || child.textValue().isBlank()) throw invalid(label + " contain blank data");
            result.add(child.textValue());
        });
        return List.copyOf(result);
    }

    private static void requireEmpty(JsonNode value, String label) {
        if (!value.isArray() || !value.isEmpty()) throw invalid(label + " must be an empty array");
    }

    private static Path regular(Path value, String label) {
        Path path = value.toAbsolutePath().normalize();
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path))
            throw invalid(label + " is absent or linked: " + path);
        return path;
    }

    private static String requiredText(JsonNode value, String field) {
        JsonNode child = value.get(field);
        if (child == null || !child.isTextual() || child.textValue().isBlank())
            throw invalid("Missing authority field: " + field);
        return child.textValue();
    }

    private static boolean text(String value) { return value != null && !value.isBlank(); }
    private static boolean git(String value) { return value != null && value.matches("[0-9a-f]{40}"); }
    private static boolean sha(String value) { return value != null && value.matches("[0-9a-f]{64}"); }
    private static String safe(String value) { return value.replaceAll("[^A-Za-z0-9._-]", "_"); }
    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }

    public enum Kind { SEMANTIC, DERIVATION }
    public enum AuthorityState {
        LEGACY_V1,
        PREPARED_EXTERNAL_REVIEW_REQUIRED,
        FINALIZED_PENDING_APPROVAL
    }
    public enum ExecutionRoute {
        STAGE7_MONOLITH,
        STAGE8_LEGACY,
        STAGE8_COMPOSITE,
        STAGE8_DERIVATION
    }

    public record SubjectPlan(String subjectId, String revision, String tree,
                              List<String> executionIds, ExecutionRoute executionRoute,
                              BoundInput executionInput) {
        public SubjectPlan {
            if (!text(subjectId) || !git(revision) || !git(tree)
                    || executionRoute == null || executionInput == null)
                throw invalid("Campaign subject identity is incomplete");
            executionIds = List.copyOf(executionIds);
        }
    }

    public record BoundInput(String logicalPath, String sha256, Path resolvedPath)
            implements Comparable<BoundInput> {
        public BoundInput {
            if (!text(logicalPath) || sha256 == null || !sha256.matches("[0-9a-f]{64}")
                    || resolvedPath == null) throw invalid("Authority input binding is invalid");
            resolvedPath = resolvedPath.toAbsolutePath().normalize();
        }
        void verify() {
            try {
                Path path = regular(resolvedPath, "authority-bound input");
                if (!sha256.equals(Hashing.sha256HexOfFile(path)))
                    throw invalid("Authority-bound input hash differs: " + logicalPath);
            } catch (IOException failure) {
                throw invalid("Cannot verify authority-bound input: " + logicalPath);
            }
        }
        @Override public int compareTo(BoundInput other) { return logicalPath.compareTo(other.logicalPath); }
    }

    public record RegistryBinding(String contractVersion, BoundInput boundInput,
                                  String campaignId, String requiredProfile,
                                  String requiredReviewerRole, String finalizationState) {
        public RegistryBinding {
            if (!REGISTRY_VERSION_V2.equals(contractVersion) || boundInput == null
                    || !text(campaignId) || !PROFILE_ID.equals(requiredProfile)
                    || !EXTERNAL_REVIEWER_ROLE.equals(requiredReviewerRole)
                    || !AuthorityState.FINALIZED_PENDING_APPROVAL.name().equals(finalizationState))
                throw invalid("Typed reviewer registry binding is incomplete");
        }
        public String logicalPath() { return boundInput.logicalPath(); }
        public String sha256() { return boundInput.sha256(); }
        public Path resolvedPath() { return boundInput.resolvedPath(); }
        String canonicalRow() {
            return "registry|" + contractVersion + "|" + logicalPath() + "|" + sha256()
                    + "|" + campaignId + "|" + requiredProfile + "|" + requiredReviewerRole
                    + "|" + finalizationState;
        }
    }

    public record DocumentBinding(String contractVersion, BoundInput boundInput) {
        public DocumentBinding {
            if (!text(contractVersion) || boundInput == null)
                throw invalid("Authority document binding is incomplete");
        }
        public String logicalPath() { return boundInput.logicalPath(); }
        public String sha256() { return boundInput.sha256(); }
        public Path resolvedPath() { return boundInput.resolvedPath(); }
        String canonicalRow() {
            return "document|" + contractVersion + "|" + logicalPath() + "|" + sha256();
        }
    }

    public record ApprovalBinding(String contractVersion, String logicalPath, Path resolvedPath) {
        public ApprovalBinding {
            if (!APPROVAL_VERSION_V2.equals(contractVersion) || !text(logicalPath)
                    || resolvedPath == null) throw invalid("Detached approval binding is incomplete");
            resolvedPath = resolvedPath.toAbsolutePath().normalize();
        }
        String canonicalRow() { return "approval|" + contractVersion + "|" + logicalPath; }
    }

    public record PredecessorBinding(String state, String contractVersion, String logicalPath,
                                     String sha256, Path resolvedPath) {
        public PredecessorBinding {
            if ("NOT_APPLICABLE".equals(state)) {
                if (contractVersion != null || logicalPath != null || sha256 != null
                        || resolvedPath != null)
                    throw invalid("Non-applicable predecessor binding carries data");
            } else if ("FINALIZED".equals(state)) {
                if (!PREDECESSOR_VERSION_REFERENTIAL_INTEGRITY.equals(contractVersion)
                        || !text(logicalPath)
                        || !sha(sha256) || resolvedPath == null)
                    throw invalid("Final semantic predecessor binding is incomplete");
                resolvedPath = resolvedPath.toAbsolutePath().normalize();
            } else throw invalid("Unsupported semantic predecessor binding state: " + state);
        }
        public java.util.Optional<BoundInput> boundInput() {
            return "FINALIZED".equals(state)
                    ? java.util.Optional.of(new BoundInput(logicalPath, sha256, resolvedPath))
                    : java.util.Optional.empty();
        }
        String canonicalRow() {
            return "predecessor|" + state + "|" + String.valueOf(contractVersion) + "|"
                    + String.valueOf(logicalPath) + "|" + String.valueOf(sha256);
        }
    }
}
