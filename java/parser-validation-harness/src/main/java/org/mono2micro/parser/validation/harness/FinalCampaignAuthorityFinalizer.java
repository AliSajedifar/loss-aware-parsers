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
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.mono2micro.parser.contract.Hashing;

/** Deterministically binds a prepared v2 authority without changing scientific scope. */
public final class FinalCampaignAuthorityFinalizer {
    public static final String VERSION = "final-campaign-authority-finalizer-v1";
    public static final String DIFF_VERSION = "final-campaign-authority-field-diff-v1";
    private static final ObjectMapper YAML = new ObjectMapper(YAMLFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());
    private static final ObjectMapper JSON = new ObjectMapper(
            com.fasterxml.jackson.core.JsonFactory.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());
    private static final Set<String> FINALIZATION_FIELDS = Set.of(
            "state", "finalizer_version", "template_sha256", "finalized_at",
            "canonical_payload_sha256");
    private static final Set<String> FINALIZED_FINALIZATION_FIELDS = Set.of(
            "state", "finalizer_version", "template_path", "template_sha256",
            "diff_path", "field_diff_sha256", "finalized_at",
            "canonical_payload_sha256");
    private static final Set<String> DIFF_FIELDS = Set.of(
            "diff_version", "template_path", "template_sha256", "registry_path",
            "registry_sha256", "external_review_path", "external_review_sha256",
            "semantic_predecessor_path", "semantic_predecessor_sha256",
            "output_authority_path", "output_authority_file_sha256",
            "output_authority_canonical_payload_sha256", "scientific_scope_before_sha256",
            "scientific_scope_after_sha256", "scientific_scope_equivalent", "changes");

    public Finalization finalizeAuthority(Path preparedTemplate, Path registryFile,
                                          Path externalReviewFile,
                                          Path semanticPredecessorIndex,
                                          Path outputAuthority, Path outputDiff) {
        try {
            Path template = regular(preparedTemplate, "prepared authority template");
            Path registryPath = regular(registryFile, "trusted reviewer registry");
            Path reviewPath = regular(externalReviewFile, "external engineering review");
            Path authorityOutput = createOnceTarget(outputAuthority, "finalized authority");
            Path diffOutput = createOnceTarget(outputDiff, "authority field diff");
            byte[] templateBytes = Files.readAllBytes(template);
            JsonNode parsed = YAML.readTree(templateBytes);
            if (!(parsed instanceof ObjectNode before))
                throw invalid("Prepared campaign authority must be an object");
            requireEqual(FinalCampaignAuthorityPlan.VERSION_V2,
                    text(before, "authority_version"), "authority version");
            requireEqual(FinalCampaignAuthorityPlan.PROFILE_ID,
                    text(before, "profile_id"), "authority profile");
            ObjectNode finalization = object(before, "finalization");
            requireFields(finalization, FINALIZATION_FIELDS, "authority finalization");
            requireEqual(FinalCampaignAuthorityPlan.AuthorityState
                            .PREPARED_EXTERNAL_REVIEW_REQUIRED.name(),
                    text(finalization, "state"), "prepared authority state");
            requireNull(finalization, "finalizer_version");
            requireNull(finalization, "template_sha256");
            requireNull(finalization, "finalized_at");
            requireNull(finalization, "canonical_payload_sha256");
            requireEqual("PREPARED_EXTERNAL_REVIEW_REQUIRED", text(before, "status"),
                    "prepared status");
            if (before.path("execution_authorized").asBoolean(true))
                throw invalid("Prepared authority cannot authorize execution");
            requireNull(before, "authority_path");

            String campaign = text(before, "campaign_id");
            String family = text(before, "authority_family");
            FinalCampaignAuthorityPlan.Kind kind = switch (family) {
                case FinalCampaignAuthorityPlan.SEMANTIC_FAMILY ->
                        FinalCampaignAuthorityPlan.Kind.SEMANTIC;
                case FinalCampaignAuthorityPlan.DERIVATION_FAMILY ->
                        FinalCampaignAuthorityPlan.Kind.DERIVATION;
                default -> throw invalid("Unsupported authority family: " + family);
            };
            Path repositoryRoot = repositoryRoot(template);
            String outputLogical = logical(repositoryRoot, authorityOutput,
                    "finalized authority output");
            requireEqual(outputLogical, text(before, "final_authority_path"),
                    "declared final authority path");

            ObjectNode bindings = object(before, "bindings");
            ObjectNode registryBinding = object(bindings, "trusted_reviewer_registry");
            requirePreparedRegistry(registryBinding, campaign, repositoryRoot, registryPath);
            TrustedReviewerRegistry registry = TrustedReviewerRegistry.loadV2(registryPath);
            requireEqual(campaign, registry.campaignId(), "registry campaign");

            ObjectNode reviewBinding = object(bindings, "external_engineering_review");
            requireFields(reviewBinding, Set.of("contract_version", "path", "sha256"),
                    "external review binding");
            requireNull(reviewBinding, "sha256");
            requireEqual(logical(repositoryRoot, reviewPath, "external review"),
                    text(reviewBinding, "path"), "external review path");

            ObjectNode approvalBinding = object(bindings, "detached_approval");
            requireFields(approvalBinding, Set.of("contract_version", "path"),
                    "detached approval binding");
            requireEqual(FinalCampaignAuthorityPlan.APPROVAL_VERSION_V2,
                    text(approvalBinding, "contract_version"), "approval version");
            safeRelative(text(approvalBinding, "path"), "detached approval path");

            FinalSemanticPredecessorIndex predecessor = null;
            ObjectNode predecessorBinding = object(bindings, "semantic_predecessor");
            requireFields(predecessorBinding,
                    Set.of("state", "contract_version", "path", "sha256"),
                    "semantic predecessor binding");
            if (kind == FinalCampaignAuthorityPlan.Kind.SEMANTIC) {
                if (semanticPredecessorIndex != null)
                    throw invalid("Semantic authority cannot consume a predecessor index");
                requireEqual("NOT_APPLICABLE", text(predecessorBinding, "state"),
                        "semantic predecessor state");
            } else {
                if (semanticPredecessorIndex == null)
                    throw invalid("Derivation authority requires the final semantic predecessor index");
                Path predecessorPath = regular(semanticPredecessorIndex,
                        "semantic predecessor index");
                predecessor = FinalSemanticPredecessorIndex.loadForDerivation(predecessorPath);
                requireEqual(campaign, predecessor.campaignId(), "predecessor campaign");
                requireEqual(predecessor.implementationCommit(),
                        text(object(before, "implementation"), "commit"),
                        "derivation implementation commit/predecessor");
                requireEqual(predecessor.implementationTree(),
                        text(object(before, "implementation"), "tree"),
                        "derivation implementation tree/predecessor");
                requireEqual("REQUIRED_NOT_YET_CREATED", text(predecessorBinding, "state"),
                        "prepared predecessor state");
                requireNull(predecessorBinding, "contract_version");
                requireNull(predecessorBinding, "path");
                requireNull(predecessorBinding, "sha256");
            }

            ObjectNode after = before.deepCopy();
            after.put("status", "FINALIZED_PENDING_APPROVAL");
            after.put("approval_state", "PENDING_DETACHED_APPROVAL");
            after.put("authority_path", outputLogical);
            ObjectNode afterBindings = object(after, "bindings");
            ObjectNode afterRegistry = object(afterBindings, "trusted_reviewer_registry");
            afterRegistry.put("sha256", registry.registrySha256());
            afterRegistry.put("finalization_state", "FINALIZED_PENDING_APPROVAL");
            object(afterBindings, "external_engineering_review").put(
                    "sha256", Hashing.sha256HexOfFile(reviewPath));
            if (predecessor != null) {
                ObjectNode afterPredecessor = object(afterBindings, "semantic_predecessor");
                afterPredecessor.put("state", "FINALIZED");
                afterPredecessor.put("contract_version", predecessor.contractVersion());
                afterPredecessor.put("path", logical(repositoryRoot, predecessor.source(),
                        "semantic predecessor index"));
                afterPredecessor.put("sha256", predecessor.sha256());
            }
            ObjectNode afterFinalization = object(after, "finalization");
            afterFinalization.put("state", "FINALIZED_PENDING_APPROVAL");
            afterFinalization.put("finalizer_version", VERSION);
            afterFinalization.put("template_path", logical(repositoryRoot, template,
                    "prepared authority template"));
            afterFinalization.put("template_sha256", Hashing.sha256Hex(templateBytes));
            afterFinalization.put("diff_path", logical(repositoryRoot, diffOutput,
                    "authority field diff"));
            afterFinalization.putNull("field_diff_sha256");
            afterFinalization.put("finalized_at", deterministicFinalizedAt(registryPath));
            afterFinalization.putNull("canonical_payload_sha256");
            ArrayNode provenanceChanges = provenanceFieldDiff(before, after);
            afterFinalization.put("field_diff_sha256", Hashing.sha256Hex(
                    JSON.writeValueAsBytes(sorted(provenanceChanges))));
            afterFinalization.put("canonical_payload_sha256",
                    FinalCampaignAuthorityPlan.canonicalPayloadSha256(after));

            String beforeScience = scientificScopeSha256(before);
            String afterScience = scientificScopeSha256(after);
            if (!beforeScience.equals(afterScience))
                throw invalid("Authority finalization changes scientific scope");
            ArrayNode changes = fieldDiff(before, after);
            if (changes.isEmpty()) throw invalid("Authority finalization made no binding changes");

            byte[] authorityBytes = JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(after);
            Files.write(authorityOutput, authorityBytes, StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE);
            String authoritySha = Hashing.sha256Hex(authorityBytes);

            ObjectNode diff = JSON.createObjectNode();
            diff.put("diff_version", DIFF_VERSION);
            diff.put("template_path", logical(repositoryRoot, template, "authority template"));
            diff.put("template_sha256", Hashing.sha256Hex(templateBytes));
            diff.put("registry_path", logical(repositoryRoot, registryPath, "reviewer registry"));
            diff.put("registry_sha256", registry.registrySha256());
            diff.put("external_review_path", logical(repositoryRoot, reviewPath, "external review"));
            diff.put("external_review_sha256", Hashing.sha256HexOfFile(reviewPath));
            if (predecessor == null) {
                diff.putNull("semantic_predecessor_path");
                diff.putNull("semantic_predecessor_sha256");
            } else {
                diff.put("semantic_predecessor_path", logical(repositoryRoot,
                        predecessor.source(), "semantic predecessor index"));
                diff.put("semantic_predecessor_sha256", predecessor.sha256());
            }
            diff.put("output_authority_path", outputLogical);
            diff.put("output_authority_file_sha256", authoritySha);
            diff.put("output_authority_canonical_payload_sha256",
                    text(afterFinalization, "canonical_payload_sha256"));
            diff.put("scientific_scope_before_sha256", beforeScience);
            diff.put("scientific_scope_after_sha256", afterScience);
            diff.put("scientific_scope_equivalent", true);
            diff.set("changes", changes);
            byte[] diffBytes = JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(diff);
            Files.write(diffOutput, diffBytes, StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE);
            return new Finalization(authorityOutput, authoritySha,
                    text(afterFinalization, "canonical_payload_sha256"), diffOutput,
                    Hashing.sha256Hex(diffBytes), changes.size(), beforeScience);
        } catch (IllegalArgumentException failure) {
            throw failure;
        } catch (Exception failure) {
            throw invalid("Campaign authority finalization failed: " + failure.getMessage(), failure);
        }
    }

    /**
     * Reconstructs the only valid finalized document from its exact prepared template and all
     * live finalizer inputs. Plausible hashes or a hand-authored finalized state are insufficient.
     */
    public static Provenance verifyFinalizedAuthority(Path finalizedAuthority) {
        try {
            Path authority = regular(finalizedAuthority, "finalized campaign authority");
            Path repositoryRoot = repositoryRoot(authority);
            ObjectNode observed = authorityObject(authority, "finalized campaign authority");
            requireEqual(FinalCampaignAuthorityPlan.VERSION_V2,
                    text(observed, "authority_version"), "authority version");
            requireEqual("FINALIZED_PENDING_APPROVAL", text(observed, "status"),
                    "finalized status");
            requireEqual("PENDING_DETACHED_APPROVAL", text(observed, "approval_state"),
                    "finalized approval state");
            requireFalse(observed, "execution_authorized");
            requireEqual(logical(repositoryRoot, authority, "finalized authority"),
                    text(observed, "authority_path"), "finalized authority path");

            ObjectNode observedFinalization = object(observed, "finalization");
            requireFields(observedFinalization, FINALIZED_FINALIZATION_FIELDS,
                    "finalized authority finalization");
            requireEqual("FINALIZED_PENDING_APPROVAL",
                    text(observedFinalization, "state"), "finalized authority state");
            requireEqual(VERSION, text(observedFinalization, "finalizer_version"),
                    "authority finalizer version");
            String templateLogical = safeRelative(text(observedFinalization, "template_path"),
                    "prepared authority template path");
            Path template = regular(resolve(repositoryRoot, templateLogical),
                    "prepared authority template provenance");
            byte[] templateBytes = Files.readAllBytes(template);
            requireEqual(Hashing.sha256Hex(templateBytes),
                    sha(observedFinalization, "template_sha256"),
                    "prepared authority template hash");
            ObjectNode prepared = authorityObject(template, "prepared campaign authority");
            requirePreparedForReplay(prepared, repositoryRoot, authority);

            ObjectNode expected = prepared.deepCopy();
            expected.put("status", "FINALIZED_PENDING_APPROVAL");
            expected.put("approval_state", "PENDING_DETACHED_APPROVAL");
            expected.put("execution_authorized", false);
            expected.put("authority_path", logical(repositoryRoot, authority,
                    "finalized authority"));
            String campaign = text(expected, "campaign_id");
            String family = text(expected, "authority_family");
            FinalCampaignAuthorityPlan.Kind kind = switch (family) {
                case FinalCampaignAuthorityPlan.SEMANTIC_FAMILY ->
                        FinalCampaignAuthorityPlan.Kind.SEMANTIC;
                case FinalCampaignAuthorityPlan.DERIVATION_FAMILY ->
                        FinalCampaignAuthorityPlan.Kind.DERIVATION;
                default -> throw invalid("Unsupported authority family: " + family);
            };

            ObjectNode expectedBindings = object(expected, "bindings");
            ObjectNode expectedRegistry = object(expectedBindings,
                    "trusted_reviewer_registry");
            Path registryPath = regular(resolve(repositoryRoot,
                    safeRelative(text(expectedRegistry, "path"), "reviewer registry path")),
                    "trusted reviewer registry provenance");
            TrustedReviewerRegistry registry = TrustedReviewerRegistry.loadV2(registryPath);
            requireEqual(campaign, registry.campaignId(), "registry campaign");
            expectedRegistry.put("sha256", registry.registrySha256());
            expectedRegistry.put("finalization_state", "FINALIZED_PENDING_APPROVAL");

            ObjectNode expectedReview = object(expectedBindings,
                    "external_engineering_review");
            Path reviewPath = regular(resolve(repositoryRoot,
                    safeRelative(text(expectedReview, "path"), "external review path")),
                    "external engineering review provenance");
            expectedReview.put("sha256", Hashing.sha256HexOfFile(reviewPath));

            ObjectNode expectedPredecessor = object(expectedBindings,
                    "semantic_predecessor");
            if (kind == FinalCampaignAuthorityPlan.Kind.SEMANTIC) {
                requireEqual("NOT_APPLICABLE", text(expectedPredecessor, "state"),
                        "prepared semantic predecessor state");
            } else {
                requireEqual("REQUIRED_NOT_YET_CREATED", text(expectedPredecessor, "state"),
                        "prepared derivation predecessor state");
                ObjectNode observedPredecessor = object(object(observed, "bindings"),
                        "semantic_predecessor");
                requireEqual("FINALIZED", text(observedPredecessor, "state"),
                        "final semantic predecessor state");
                String predecessorLogical = safeRelative(text(observedPredecessor, "path"),
                        "semantic predecessor path");
                Path predecessorPath = regular(resolve(repositoryRoot, predecessorLogical),
                        "semantic predecessor provenance");
                FinalSemanticPredecessorIndex predecessor =
                        FinalSemanticPredecessorIndex.loadForDerivation(predecessorPath);
                requireEqual(campaign, predecessor.campaignId(), "predecessor campaign");
                requireEqual(predecessor.implementationCommit(),
                        text(object(expected, "implementation"), "commit"),
                        "derivation implementation commit/predecessor");
                requireEqual(predecessor.implementationTree(),
                        text(object(expected, "implementation"), "tree"),
                        "derivation implementation tree/predecessor");
                expectedPredecessor.put("state", "FINALIZED");
                expectedPredecessor.put("contract_version", predecessor.contractVersion());
                expectedPredecessor.put("path", predecessorLogical);
                expectedPredecessor.put("sha256", predecessor.sha256());
            }

            ObjectNode expectedFinalization = object(expected, "finalization");
            expectedFinalization.put("state", "FINALIZED_PENDING_APPROVAL");
            expectedFinalization.put("finalizer_version", VERSION);
            expectedFinalization.put("template_path", templateLogical);
            expectedFinalization.put("template_sha256", Hashing.sha256Hex(templateBytes));
            String diffLogical = safeRelative(text(observedFinalization, "diff_path"),
                    "authority field diff path");
            Path diffPath = regular(resolve(repositoryRoot, diffLogical),
                    "authority field diff provenance");
            expectedFinalization.put("diff_path", diffLogical);
            expectedFinalization.putNull("field_diff_sha256");
            expectedFinalization.put("finalized_at", registry.createdAt().toString());
            expectedFinalization.putNull("canonical_payload_sha256");
            ArrayNode provenanceChanges = provenanceFieldDiff(prepared, expected);
            expectedFinalization.put("field_diff_sha256", Hashing.sha256Hex(
                    JSON.writeValueAsBytes(sorted(provenanceChanges))));
            expectedFinalization.put("canonical_payload_sha256",
                    FinalCampaignAuthorityPlan.canonicalPayloadSha256(expected));
            Instant.parse(text(observedFinalization, "finalized_at"));
            requireEqual(registry.createdAt().toString(),
                    text(observedFinalization, "finalized_at"),
                    "deterministic finalization timestamp");
            requireEqual(FinalCampaignAuthorityPlan.canonicalPayloadSha256(observed),
                    sha(observedFinalization, "canonical_payload_sha256"),
                    "authority canonical payload hash");
            if (!expected.equals(observed))
                throw invalid("Finalized authority is not the deterministic finalizer output");
            FinalSemanticPredecessorIndex replayedPredecessor = null;
            if (kind == FinalCampaignAuthorityPlan.Kind.DERIVATION) {
                ObjectNode binding = object(object(observed, "bindings"),
                        "semantic_predecessor");
                replayedPredecessor = FinalSemanticPredecessorIndex.loadForDerivation(resolve(
                        repositoryRoot, text(binding, "path")));
            }
            verifyLiveDiff(diffPath, repositoryRoot, prepared, observed, template,
                    templateBytes, registry, registryPath, reviewPath,
                    replayedPredecessor);
            return new Provenance(authority, template, Hashing.sha256Hex(templateBytes),
                    registryPath, reviewPath, kind);
        } catch (IllegalArgumentException failure) {
            throw failure;
        } catch (Exception failure) {
            throw invalid("Finalized authority provenance validation failed: "
                    + failure.getMessage(), failure);
        }
    }

    private static void requirePreparedForReplay(ObjectNode prepared, Path repositoryRoot,
                                                 Path authority) {
        requireEqual(FinalCampaignAuthorityPlan.VERSION_V2,
                text(prepared, "authority_version"), "prepared authority version");
        requireEqual("PREPARED_EXTERNAL_REVIEW_REQUIRED", text(prepared, "status"),
                "prepared authority status");
        requireEqual("EXTERNAL_REVIEW_REQUIRED", text(prepared, "approval_state"),
                "prepared authority approval state");
        requireFalse(prepared, "execution_authorized");
        requireNull(prepared, "authority_path");
        requireEqual(logical(repositoryRoot, authority, "finalized authority"),
                text(prepared, "final_authority_path"), "declared final authority path");
        ObjectNode finalization = object(prepared, "finalization");
        requireFields(finalization, FINALIZATION_FIELDS, "prepared authority finalization");
        requireEqual("PREPARED_EXTERNAL_REVIEW_REQUIRED", text(finalization, "state"),
                "prepared finalization state");
        requireNull(finalization, "finalizer_version");
        requireNull(finalization, "template_sha256");
        requireNull(finalization, "finalized_at");
        requireNull(finalization, "canonical_payload_sha256");
    }

    private static ArrayNode provenanceFieldDiff(ObjectNode before, ObjectNode after)
            throws Exception {
        ObjectNode normalized = after.deepCopy();
        ObjectNode finalization = object(normalized, "finalization");
        finalization.remove("field_diff_sha256");
        finalization.remove("canonical_payload_sha256");
        return fieldDiff(before, normalized);
    }

    private static void verifyLiveDiff(
            Path diffPath, Path repositoryRoot, ObjectNode prepared, ObjectNode observed,
            Path template, byte[] templateBytes, TrustedReviewerRegistry registry,
            Path registryPath, Path reviewPath, FinalSemanticPredecessorIndex predecessor)
            throws Exception {
        JsonNode parsed = JSON.readTree(Files.readAllBytes(diffPath));
        if (!(parsed instanceof ObjectNode live)) {
            throw invalid("authority field diff must be an object");
        }
        requireFields(live, DIFF_FIELDS, "authority field diff");
        String beforeScience = scientificScopeSha256(prepared);
        String afterScience = scientificScopeSha256(observed);
        ObjectNode expected = JSON.createObjectNode();
        expected.put("diff_version", DIFF_VERSION);
        expected.put("template_path", logical(repositoryRoot, template, "authority template"));
        expected.put("template_sha256", Hashing.sha256Hex(templateBytes));
        expected.put("registry_path", logical(repositoryRoot, registryPath, "reviewer registry"));
        expected.put("registry_sha256", registry.registrySha256());
        expected.put("external_review_path", logical(repositoryRoot, reviewPath,
                "external review"));
        expected.put("external_review_sha256", Hashing.sha256HexOfFile(reviewPath));
        if (predecessor == null) {
            expected.putNull("semantic_predecessor_path");
            expected.putNull("semantic_predecessor_sha256");
        } else {
            expected.put("semantic_predecessor_path", logical(repositoryRoot,
                    predecessor.source(), "semantic predecessor index"));
            expected.put("semantic_predecessor_sha256", predecessor.sha256());
        }
        expected.put("output_authority_path", text(observed, "authority_path"));
        Path authority = resolve(repositoryRoot, text(observed, "authority_path"));
        expected.put("output_authority_file_sha256", Hashing.sha256HexOfFile(authority));
        expected.put("output_authority_canonical_payload_sha256",
                text(object(observed, "finalization"), "canonical_payload_sha256"));
        expected.put("scientific_scope_before_sha256", beforeScience);
        expected.put("scientific_scope_after_sha256", afterScience);
        expected.put("scientific_scope_equivalent", true);
        expected.set("changes", fieldDiff(prepared, observed));
        if (!expected.equals(live))
            throw invalid("Live authority field diff is not the deterministic finalizer output");
    }

    private static ObjectNode authorityObject(Path file, String label) throws Exception {
        JsonNode value = YAML.readTree(Files.readAllBytes(file));
        if (!(value instanceof ObjectNode object)) throw invalid(label + " must be an object");
        return object;
    }

    private static void requirePreparedRegistry(ObjectNode value, String campaign,
                                                Path repositoryRoot, Path registryPath) {
        requireFields(value, Set.of("contract_version", "path", "sha256", "campaign_id",
                "required_profile", "required_reviewer_role", "finalization_state"),
                "trusted reviewer registry binding");
        requireEqual(FinalCampaignAuthorityPlan.REGISTRY_VERSION_V2,
                text(value, "contract_version"), "registry contract version");
        requireEqual(campaign, text(value, "campaign_id"), "registry binding campaign");
        requireEqual(FinalCampaignAuthorityPlan.PROFILE_ID,
                text(value, "required_profile"), "registry binding profile");
        requireEqual(FinalCampaignAuthorityPlan.EXTERNAL_REVIEWER_ROLE,
                text(value, "required_reviewer_role"), "registry binding role");
        requireEqual("PREPARED_EXTERNAL_REVIEW_REQUIRED",
                text(value, "finalization_state"), "registry binding state");
        requireNull(value, "sha256");
        requireEqual(logical(repositoryRoot, registryPath, "reviewer registry"),
                text(value, "path"), "registry binding path");
    }

    private static String deterministicFinalizedAt(Path registryPath) throws Exception {
        JsonNode registry = JSON.readTree(Files.readAllBytes(registryPath));
        String createdAt = text(registry, "created_at");
        return Instant.parse(createdAt).toString();
    }

    private static String scientificScopeSha256(ObjectNode authority) throws Exception {
        ObjectNode view = authority.deepCopy();
        view.remove(List.of("status", "approval_state", "authority_path", "finalization"));
        ObjectNode bindings = object(view, "bindings");
        object(bindings, "trusted_reviewer_registry").remove(
                List.of("sha256", "finalization_state"));
        object(bindings, "external_engineering_review").remove("sha256");
        object(bindings, "semantic_predecessor").remove(
                List.of("state", "contract_version", "path", "sha256"));
        return Hashing.sha256Hex(canonical(view));
    }

    private static ArrayNode fieldDiff(ObjectNode before, ObjectNode after) throws Exception {
        ArrayNode result = JSON.createArrayNode();
        collectDiff("", before, after, result);
        return result;
    }

    private static void collectDiff(String pointer, JsonNode before, JsonNode after,
                                    ArrayNode result) throws Exception {
        if (before == null || after == null || before.getNodeType() != after.getNodeType()) {
            addChange(pointer, before, after, result); return;
        }
        if (before.isObject()) {
            Set<String> names = new java.util.TreeSet<>();
            before.fieldNames().forEachRemaining(names::add);
            after.fieldNames().forEachRemaining(names::add);
            for (String name : names) collectDiff(pointer + "/" + escape(name),
                    before.get(name), after.get(name), result);
        } else if (before.isArray()) {
            if (!before.equals(after)) addChange(pointer, before, after, result);
        } else if (!before.equals(after)) addChange(pointer, before, after, result);
    }

    private static void addChange(String pointer, JsonNode before, JsonNode after,
                                  ArrayNode result) {
        ObjectNode change = result.addObject();
        change.put("json_pointer", pointer);
        if (before == null) change.putNull("before"); else change.set("before", before.deepCopy());
        if (after == null) change.putNull("after"); else change.set("after", after.deepCopy());
    }

    private static byte[] canonical(JsonNode value) throws Exception {
        return JSON.writeValueAsBytes(sorted(value));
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
        return value == null ? JSON.nullNode() : value.deepCopy();
    }

    private static ObjectNode object(JsonNode parent, String field) {
        JsonNode value = parent.get(field);
        if (!(value instanceof ObjectNode object))
            throw invalid("Missing authority object: " + field);
        return object;
    }

    private static void requireFields(JsonNode value, Set<String> expected, String label) {
        if (value == null || !value.isObject()) throw invalid(label + " must be an object");
        Set<String> actual = new HashSet<>();
        value.fieldNames().forEachRemaining(actual::add);
        if (!actual.equals(expected))
            throw invalid(label + " fields differ: expected " + expected + " but was " + actual);
    }

    private static void requireNull(JsonNode value, String field) {
        JsonNode child = value.get(field);
        if (child == null || !child.isNull()) throw invalid(field + " must be null in prepared authority");
    }

    private static void requireFalse(JsonNode value, String field) {
        JsonNode child = value.get(field);
        if (child == null || !child.isBoolean() || child.booleanValue())
            throw invalid(field + " must be the boolean false");
    }

    private static String sha(JsonNode value, String field) {
        String result = text(value, field);
        if (!result.matches("[0-9a-f]{64}"))
            throw invalid(field + " must be lowercase SHA-256");
        return result;
    }

    private static String text(JsonNode value, String field) {
        JsonNode child = value.get(field);
        if (child == null || !child.isTextual() || child.textValue().isBlank())
            throw invalid("Missing authority field: " + field);
        return child.textValue();
    }

    private static void requireEqual(String expected, String actual, String label) {
        if (!expected.equals(actual)) throw invalid(label + " differs");
    }

    private static Path repositoryRoot(Path path) {
        Path cursor = path.toAbsolutePath().normalize().getParent();
        while (cursor != null) {
            if (Files.exists(cursor.resolve(".git"), LinkOption.NOFOLLOW_LINKS)) return cursor;
            cursor = cursor.getParent();
        }
        return path.toAbsolutePath().normalize().getParent();
    }

    private static String logical(Path root, Path path, String label) {
        Path normalized = path.toAbsolutePath().normalize();
        if (!normalized.startsWith(root)) throw invalid(label + " is outside the repository");
        return root.relativize(normalized).toString().replace('\\', '/');
    }

    private static Path resolve(Path root, String logicalPath) {
        Path resolved = root.resolve(logicalPath.replace('/', java.io.File.separatorChar))
                .normalize();
        if (!resolved.startsWith(root)) throw invalid("Authority path escapes the repository");
        return resolved;
    }

    private static String safeRelative(String value, String label) {
        Path path = Path.of(value.replace('/', java.io.File.separatorChar)).normalize();
        if (path.isAbsolute() || path.startsWith("..")) throw invalid(label + " is unsafe");
        return value;
    }

    private static Path regular(Path path, String label) {
        Path normalized = path.toAbsolutePath().normalize();
        if (!Files.isRegularFile(normalized, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(normalized)) throw invalid(label + " is absent or linked");
        return normalized;
    }

    private static Path createOnceTarget(Path path, String label) {
        Path normalized = path.toAbsolutePath().normalize();
        if (Files.exists(normalized, LinkOption.NOFOLLOW_LINKS))
            throw invalid(label + " already exists: " + normalized);
        Path parent = normalized.getParent();
        if (parent == null || !Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(parent)) throw invalid(label + " parent is absent or linked");
        return normalized;
    }

    private static String escape(String value) {
        return value.replace("~", "~0").replace("/", "~1");
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }

    private static IllegalArgumentException invalid(String message, Throwable cause) {
        return new IllegalArgumentException(message, cause);
    }

    public record Finalization(Path authorityFile, String authorityFileSha256,
                               String authorityCanonicalPayloadSha256, Path fieldDiffFile,
                               String fieldDiffSha256, int changedFieldCount,
                               String scientificScopeSha256) { }

    public record Provenance(Path authorityFile, Path templateFile, String templateSha256,
                             Path registryFile, Path externalReviewFile,
                             FinalCampaignAuthorityPlan.Kind kind) { }
}
