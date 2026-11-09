package org.mono2micro.parser.serialization;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.SerializableString;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.core.util.JsonParserDelegate;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.DigestInputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.mono2micro.parser.contract.resolution.ExternalOrigin;
import org.mono2micro.parser.contract.resolution.FlatResolutionTargetCodec;
import org.mono2micro.parser.validation.AuthoritativeModuleVisibility;

/**
 * Bounded-memory, two-pass semantic foreign-key audit over the serialized package. The first pass
 * builds only identity/join metadata and hashes the canonical bytes. The second pass performs the
 * joins and resolution census one record at a time. Source bodies and complete extension payloads
 * are never materialized as trees.
 */
public final class SemanticReferentialIntegrityAuditor {
    private static final String STATIC_NAMESPACE = "org.mono2micro.java.staticsemantics";
    private static final String ANNOTATION_NAMESPACE =
            "org.mono2micro.java.annotationoccurrences";
    private static final String PROJECTION_VERSION = "java-static-semantics-extension-v1";
    private static final Set<String> ROOT_FIELDS = Set.of(
            "analysis", "repository_snapshots", "build_units", "source_roots",
            "scope_decisions", "source_files", "entities", "java_types", "executables",
            "fields", "annotation_facts", "lexical_facts", "comment_facts",
            "invocation_sites", "relations", "diagnostics", "coverage", "extensions");
    private static final List<String> STATUSES = List.of(
            "RESOLVED_LOCAL", "RESOLVED_PROJECT_EXCLUDED", "RESOLVED_EXTERNAL",
            "RECOVERED_PARTIAL", "AMBIGUOUS", "UNRESOLVED", "NOT_ATTEMPTED",
            "NOT_APPLICABLE", "EXCLUDED", "FAILED");
    private static final Set<String> STATUS_SET = Set.copyOf(STATUSES);
    private static final Set<String> ENTITY_KINDS = Set.of("TYPE", "EXECUTABLE", "FIELD");
    private static final Set<String> TYPE_KIND = Set.of("TYPE");
    private static final Set<String> EXECUTABLE_KIND = Set.of("EXECUTABLE");
    private static final Set<String> FIELD_KIND = Set.of("FIELD");
    private static final Set<String> DECLARATION_RELATION_KINDS = Set.of(
            "DECLARES_TYPE", "DECLARES_EXECUTABLE", "DECLARES_FIELD");
    private static final List<String> FAMILIES = List.of(
            "base.annotation.annotation_type", "base.annotation.member_value",
            "base.field.declared_type", "base.invocation.declared_target",
            "extension.annotation.application.member_value",
            "extension.annotation.application.type_resolution",
            "extension.annotation.default_value", "extension.static.annotation_target",
            "extension.static.structural_relation");
    private static final List<String> FAILURES = List.of(
            "canonical_extension_linkage", "diagnostic_reference", "duplicate_identity",
            "external_origin_visibility", "missing_target", "module_visibility_evidence",
            "nonunique_target", "projection_mismatch",
            "reference_tag_status_mismatch", "requirement_reference", "scope_root_closure",
            "source_site_linkage",
            "span_file_linkage", "status_target_cardinality", "unknown_resolution_status",
            "wrong_owner", "wrong_scope", "wrong_target_kind");
    private static final Pattern STABLE_ID = Pattern.compile("[a-z][a-z0-9_-]*:[0-9a-f]{64}");

    private final ObjectMapper mapper = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());
    private final SemanticReferentialIntegrityReportCodec codec =
            new SemanticReferentialIntegrityReportCodec();

    /**
     * Performs the canonical-side portion of the two-pass audit without requiring a separately
     * published extension projection. This is the bounded-memory JSON semantic gate used while a
     * canonical file is still a private publication candidate. It deliberately retains only join
     * metadata and one ordinary/extension record at a time; source bodies are never materialized.
     *
     * @return the SHA-256 of the exact candidate bytes that were audited
     */
    public String validateCanonicalCandidate(Path canonicalBundle) {
        Index index = new Index();
        String canonicalSha = scanCanonical(canonicalBundle, index, null, null);
        State state = new State();
        index.identityCounts.values().stream().filter(count -> count > 1)
                .forEach(count -> state.add("duplicate_identity", count - 1));
        index.extensionFactCounts.values().stream().filter(count -> count > 1)
                .forEach(count -> state.add("duplicate_identity", count - 1));
        index.extensionFactCounts.forEach((id, count) -> {
            long baseCount = index.identityCounts.getOrDefault(id, 0L);
            if (baseCount > 0) state.add("duplicate_identity", baseCount + count - 1);
        });
        scanCanonical(canonicalBundle, index, state, null);
        List<String> failures = state.failures.entrySet().stream()
                .filter(entry -> entry.getValue() > 0)
                .map(entry -> entry.getKey() + "=" + entry.getValue())
                .toList();
        if (!failures.isEmpty()) {
            throw new IllegalArgumentException(
                    "Canonical candidate failed bounded semantic validation: "
                            + String.join(",", failures));
        }
        return canonicalSha;
    }

    public SemanticReferentialIntegrityReport audit(
            Path canonicalBundle, Path javaExtensionProjection, String executionId) {
        requireText(executionId, "executionId");
        Index index = new Index();
        String canonicalSha = scanCanonical(canonicalBundle, index, null, null);
        State state = new State();
        index.identityCounts.values().stream().filter(count -> count > 1)
                .forEach(count -> state.add("duplicate_identity", count - 1));
        index.extensionFactCounts.values().stream().filter(count -> count > 1)
                .forEach(count -> state.add("duplicate_identity", count - 1));
        index.extensionFactCounts.forEach((id, count) -> {
            long baseCount = index.identityCounts.getOrDefault(id, 0L);
            if (baseCount > 0) state.add("duplicate_identity", baseCount + count - 1);
        });

        MessageDigest canonicalExtensions = sha256();
        scanCanonical(canonicalBundle, index, state, canonicalExtensions);
        ProjectionEvidence projection = scanProjection(javaExtensionProjection);
        if (!canonicalSha.equals(projection.baseCanonicalSha256)
                || !HexFormat.of().formatHex(canonicalExtensions.digest())
                        .equals(projection.extensionsTokenSha256)) {
            state.fail("projection_mismatch");
        }

        long rawLocal = state.rawCounts.get("RESOLVED_LOCAL");
        long invalidLocal = rawLocal - state.validLocal;
        boolean passed = state.failures.values().stream().allMatch(value -> value == 0L);
        Map<String, String> validators = new TreeMap<>();
        validators.put("canonical_referential_integrity",
                state.failures.entrySet().stream()
                        .filter(entry -> !"projection_mismatch".equals(entry.getKey()))
                        .allMatch(entry -> entry.getValue() == 0L) ? "PASS" : "FAIL");
        validators.put("extension_projection_equivalence",
                state.failures.get("projection_mismatch") == 0L ? "PASS" : "FAIL");
        return new SemanticReferentialIntegrityReport(
                SemanticReferentialIntegrityReport.VERSION, index.analysisId, executionId,
                canonicalSha, projection.sha256, SemanticReferentialIntegrityReport.SCOPE,
                state.rawCounts, state.familyCounts, rawLocal, state.validLocal,
                passed ? state.validLocal : 0L, invalidLocal,
                state.invalidLocalTargets.size(), state.governedReferences,
                state.validGovernedReferences, state.failures, validators, passed,
                passed ? "PASS" : "FAIL");
    }

    /** Recomputes all evidence and rejects any report substitution, stale report, or failed gate. */
    public SemanticReferentialIntegrityReport replay(
            Path canonicalBundle, Path javaExtensionProjection, Path reportFile) {
        SemanticReferentialIntegrityReport persisted = codec.readValidated(reportFile);
        SemanticReferentialIntegrityReport recomputed = audit(
                canonicalBundle, javaExtensionProjection, persisted.executionId());
        if (!persisted.equals(recomputed))
            throw new IllegalArgumentException(
                    "Referential-integrity report does not equal independent replay");
        if (!recomputed.passed())
            throw new IllegalArgumentException("Referential-integrity publication gate failed");
        return recomputed;
    }

    private String scanCanonical(Path source, Index index, State state,
                                 MessageDigest extensionsDigest) {
        MessageDigest fileDigest = state == null ? sha256() : null;
        Set<String> fields = new HashSet<>();
        try (InputStream file = Files.newInputStream(source);
             InputStream digesting = fileDigest == null ? file : new DigestInputStream(file, fileDigest);
             InputStream buffered = new BufferedInputStream(digesting, 1 << 16);
             DigestingParser parser = new DigestingParser(
                     mapper.getFactory().createParser(new NonClosingInputStream(buffered)),
                     extensionsDigest)) {
            if (parser.nextToken() != JsonToken.START_OBJECT)
                throw malformed("Canonical bundle root must be an object");
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                require(parser.currentToken() == JsonToken.FIELD_NAME,
                        "Canonical root field name is required");
                String section = parser.currentName();
                if (!fields.add(section)) throw malformed("Duplicate canonical root field");
                JsonToken value = parser.nextToken();
                switch (section) {
                    case "analysis" -> processAnalysis(mapper.readTree(parser), index, state);
                    case "source_files" -> processSourceFiles(parser, index, state);
                    case "extensions" -> {
                        if (extensionsDigest != null) parser.enableDigestForCurrentToken();
                        processExtensions(parser, index, state);
                        if (extensionsDigest != null) parser.disableDigest();
                    }
                    case "coverage" -> processCoverage(parser, index, state);
                    default -> {
                        require(value == JsonToken.START_ARRAY,
                                "Canonical collection must be an array: " + section);
                        processSection(parser, section, index, state);
                    }
                }
            }
            if (parser.nextToken() != null)
                throw malformed("Canonical bundle has trailing JSON content");
            buffered.transferTo(OutputStream.nullOutputStream());
        } catch (IOException failure) {
            throw new IllegalArgumentException("Invalid canonical package: " + source, failure);
        }
        if (!fields.equals(ROOT_FIELDS)) throw malformed("Schema 2.1 root differs");
        if (index.analysisId == null) throw malformed("Canonical analysis identity is absent");
        if (state == null) index.initializeVisibility();
        if (state != null) validateScopeDecisionClosure(index, state);
        return fileDigest == null ? "" : HexFormat.of().formatHex(fileDigest.digest());
    }

    private void validateScopeDecisionClosure(Index index, State state) {
        index.files.keySet().forEach(id -> {
            if (!index.scopeDecisionKinds.getOrDefault(id, List.of())
                    .equals(List.of("SOURCE_FILE"))) state.fail("wrong_scope");
        });
        // Exactly one governed SOURCE_ROOT decision per root: a missing root decision, a
        // duplicated root decision, and a root decision retagged to another governed kind are all
        // distinguishable failures rather than a generic scope refusal.
        index.roots.keySet().forEach(id -> {
            if (!index.scopeDecisionKinds.getOrDefault(id, List.of())
                    .equals(List.of("SOURCE_ROOT"))) state.fail("scope_root_closure");
        });
        index.scopeDecisionKinds.forEach((subject, kinds) -> kinds.forEach(kind -> {
            boolean exact = "SOURCE_FILE".equals(kind) && index.files.containsKey(subject)
                    || "SOURCE_ROOT".equals(kind) && index.roots.containsKey(subject);
            if (!exact) state.fail("wrong_target_kind");
        }));
    }

    /** Coverage events can dominate accepted-scale bundles, so they are validated one at a time. */
    private void processCoverage(JsonParser parser, Index index, State state) throws IOException {
        require(parser.currentToken() == JsonToken.START_OBJECT, "coverage must be an object");
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            require(parser.currentToken() == JsonToken.FIELD_NAME,
                    "Coverage field name is required");
            String field = parser.currentName();
            JsonToken value = parser.nextToken();
            if ("events".equals(field)) {
                require(value == JsonToken.START_ARRAY, "coverage events must be an array");
                while (parser.nextToken() != JsonToken.END_ARRAY) {
                    require(parser.currentToken() == JsonToken.START_OBJECT,
                            "coverage events must contain objects");
                    JsonNode event = mapper.readTree(parser);
                    if (state != null) validateCommon(event, index, state);
                }
            } else if (value.isStructStart()) {
                JsonNode metadata = mapper.readTree(parser);
                if (state != null) validateCommon(metadata, index, state);
            }
        }
    }

    private void processAnalysis(JsonNode analysis, Index index, State state) {
        require(analysis.isObject(), "analysis must be an object");
        if (state == null) {
            index.analysisId = text(analysis, "analysis_id");
            for (JsonNode requirement : analysis.path("active_requirements"))
                index.requirements.add(requirement.asText());
        } else {
            if (!index.analysisId.equals(text(analysis, "analysis_id")))
                state.fail("canonical_extension_linkage");
            validateCommon(analysis, index, state);
        }
    }

    private void processSection(JsonParser parser, String section, Index index, State state)
            throws IOException {
        while (parser.nextToken() != JsonToken.END_ARRAY) {
            require(parser.currentToken() == JsonToken.START_OBJECT,
                    section + " records must be objects");
            JsonNode record = mapper.readTree(parser);
            if (state == null) collectRecord(section, record, index);
            else validateRecord(section, record, index, state);
        }
    }

    private void collectRecord(String section, JsonNode record, Index index) {
        switch (section) {
            case "repository_snapshots" -> index.repositoryIds.add(identity(record, "id", index));
            case "build_units" -> {
                String id = identity(record, "id", index);
                index.buildUnitIds.add(id);
                JsonNode classpath = record.get("ordered_classpath");
                index.buildUnits.put(id, new BuildUnitMeta(text(record, "module_path"),
                        requiredStringList(record, "dependency_edges"),
                        classpath == null || !classpath.isArray() ? null
                                : requiredStringList(record, "ordered_classpath")));
            }
            case "source_roots" -> {
                String id = identity(record, "id", index);
                index.roots.put(id, new RootMeta(text(record, "build_unit_id"),
                        text(record, "path"), text(record, "source_set_role"),
                        text(record, "origin"), text(record, "inclusion_state")));
            }
            case "scope_decisions" -> {
                identity(record, "id", index);
                String subject = text(record, "subject_id");
                String inclusion = text(record, "inclusion_state");
                index.scopeDecisions.computeIfAbsent(subject, ignored -> new ArrayList<>())
                        .add(inclusion);
                index.scopeDecisionKinds.computeIfAbsent(subject, ignored -> new ArrayList<>())
                        .add(text(record, "subject_kind"));
            }
            case "entities" -> {
                String id = identity(record, "id", index);
                index.entities.putIfAbsent(id, new EntityMeta(text(record, "kind"),
                        text(record, "name"), text(record, "file_id"),
                        optionalText(record, "owner_id"), text(record, "inclusion_state"),
                        record.path("span").path("start_utf8_byte").asLong(-1),
                        record.path("span").path("end_utf8_byte").asLong(-1)));
            }
            case "java_types" -> index.javaTypeIds.add(text(record, "entity_id"));
            case "executables" -> index.executableIds.add(text(record, "entity_id"));
            case "fields" -> index.fieldIds.add(text(record, "entity_id"));
            case "annotation_facts", "lexical_facts", "comment_facts", "relations" ->
                    identity(record, "id", index);
            case "invocation_sites" -> {
                String id = identity(record, "id", index);
                index.sites.putIfAbsent(id, new SiteMeta(text(record, "caller_id"),
                        text(record, "file_id"), record.path("declared_target")));
            }
            case "diagnostics" -> {
                String id = identity(record, "diagnostic_id", index);
                index.diagnosticIds.add(id);
            }
            default -> throw malformed("Unknown canonical section: " + section);
        }
    }

    private void validateRecord(String section, JsonNode record, Index index, State state) {
        validateCommon(record, index, state);
        switch (section) {
            case "repository_snapshots" -> { }
            case "build_units" -> checkSet(text(record, "repository_snapshot_id"),
                    index.repositoryIds, null, state);
            case "source_roots" -> checkSet(text(record, "build_unit_id"),
                    index.buildUnitIds, null, state);
            case "scope_decisions" -> {
                String subject = text(record, "subject_id");
                String kind = text(record, "subject_kind");
                boolean exact = false;
                if ("SOURCE_FILE".equals(kind)) {
                    FileMeta file = index.files.get(subject);
                    exact = file != null
                            && java.util.Objects.equals(text(record, "path"), file.path)
                            && java.util.Objects.equals(text(record, "inclusion_state"), file.inclusion)
                            && java.util.Objects.equals(text(record, "source_set_role"), file.sourceSetRole)
                            && java.util.Objects.equals(text(record, "origin"), file.origin)
                            && java.util.Objects.equals(text(record, "component_role"), file.componentRole);
                } else if ("SOURCE_ROOT".equals(kind)) {
                    RootMeta root = index.roots.get(subject);
                    exact = root != null
                            && java.util.Objects.equals(text(record, "path"), root.path)
                            && java.util.Objects.equals(text(record, "inclusion_state"), root.inclusion)
                            && java.util.Objects.equals(text(record, "source_set_role"), root.sourceSetRole)
                            && java.util.Objects.equals(text(record, "origin"), root.origin);
                }
                state.reference(exact, exact ? null : "wrong_target_kind");
            }
            case "entities" -> {
                checkFile(text(record, "file_id"), index, state);
                validateRecordFile(record, text(record, "file_id"), index, state);
                optionalIdentity(record, "owner_id", index, state);
                for (JsonNode value : record.path("extension_refs"))
                    checkSet(value.asText(), index.extensionIds,
                            "canonical_extension_linkage", state);
            }
            case "java_types" -> {
                checkEntity(text(record, "entity_id"), "TYPE", true, index, state);
                optionalEntity(record, "enclosing_type_id", "TYPE", index, state);
                optionalEntity(record, "enclosing_executable_id", "EXECUTABLE", index, state);
            }
            case "executables" -> {
                checkEntity(text(record, "entity_id"), "EXECUTABLE", true, index, state);
                checkEntity(text(record, "owner_type_id"), "TYPE", true, index, state);
                EntityMeta entity = index.entities.get(text(record, "entity_id"));
                validateRecordFile(record, entity == null ? null : entity.fileId, index, state);
                if (entity != null && !text(record, "owner_type_id").equals(entity.ownerId))
                    state.fail("wrong_owner");
            }
            case "fields" -> {
                checkEntity(text(record, "entity_id"), "FIELD", true, index, state);
                checkEntity(text(record, "owner_type_id"), "TYPE", true, index, state);
                EntityMeta entity = index.entities.get(text(record, "entity_id"));
                validateRecordFile(record, entity == null ? null : entity.fileId, index, state);
                if (entity != null && !text(record, "owner_type_id").equals(entity.ownerId))
                    state.fail("wrong_owner");
                validateResolution(record.path("declared_type"), "TYPE",
                        "base.field.declared_type", true,
                        entity == null ? null : entity.fileId, index, state);
            }
            case "annotation_facts" -> {
                String file = text(record, "file_id");
                checkFile(file, index, state);
                validateEntityTargetInFile(text(record, "target_id"),
                        ENTITY_KINDS, file, index, state);
                validateRecordFile(record, file, index, state);
                validateResolution(record.path("annotation_type"), "TYPE",
                        "base.annotation.annotation_type", true, file, index, state);
                validateAnnotationValues(record.path("member_values"),
                        "base.annotation.member_value", file, index, state);
            }
            case "lexical_facts" -> {
                String file = text(record, "file_id");
                checkFile(file, index, state);
                Set<String> targetKinds = switch (text(record, "identifier_role")) {
                    case "TYPE" -> TYPE_KIND;
                    case "METHOD", "PARAMETER", "LOCAL" -> EXECUTABLE_KIND;
                    case "FIELD" -> FIELD_KIND;
                    default -> Set.of();
                };
                validateEntityTargetInFile(text(record, "target_id"), targetKinds,
                        file, index, state);
                validateRecordFile(record, file, index, state);
            }
            case "comment_facts" -> {
                String file = text(record, "file_id");
                checkFile(file, index, state);
                validateRecordFile(record, file, index, state);
                validateCommentAssociation(record, file, index, state);
            }
            case "invocation_sites" -> {
                String file = text(record, "file_id");
                checkFile(file, index, state);
                validateEntityTargetInFile(text(record, "caller_id"),
                        EXECUTABLE_KIND, file, index, state);
                validateRecordFile(record, file, index, state);
                JsonNode receiver = record.get("receiver_static_type_reference");
                if (receiver != null && !receiver.isNull())
                    validateSymbolReference(receiver, "TYPE", file, index, state);
                validateResolution(record.path("declared_target"), "EXECUTABLE",
                        "base.invocation.declared_target", true, file, index, state);
                validateExecutableOwner(record.path("declared_target"), index, state);
            }
            case "relations" -> validateRelation(record, index, state);
            case "diagnostics" -> {
                for (JsonNode value : record.path("related_fact_ids"))
                    checkIdentity(value.asText(), index, state);
            }
            default -> throw malformed("Unknown canonical section: " + section);
        }
    }

    private void processSourceFiles(JsonParser parser, Index index, State state) throws IOException {
        require(parser.currentToken() == JsonToken.START_ARRAY, "source_files must be an array");
        while (parser.nextToken() != JsonToken.END_ARRAY) {
            require(parser.currentToken() == JsonToken.START_OBJECT,
                    "source_files records must be objects");
            String id = null;
            String root = null;
            String path = null;
            String sourceSetRole = null;
            String origin = null;
            String componentRole = null;
            String inclusion = null;
            long canonicalLength = -1;
            long originalLength = -1;
            List<String> diagnostics = new ArrayList<>();
            List<String> requirements = new ArrayList<>();
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String field = parser.currentName();
                JsonToken value = parser.nextToken();
                if (value == JsonToken.VALUE_STRING) {
                    if ("id".equals(field)) id = parser.getText();
                    else if ("source_root_id".equals(field)) root = parser.getText();
                    else if ("path".equals(field)) path = parser.getText();
                    else if ("source_set_role".equals(field)) sourceSetRole = parser.getText();
                    else if ("origin".equals(field)) origin = parser.getText();
                    else if ("component_role".equals(field)) componentRole = parser.getText();
                    else if ("inclusion_state".equals(field)) inclusion = parser.getText();
                    // Deliberately do not call getText for source body fields.
                } else if (value == JsonToken.VALUE_NUMBER_INT) {
                    if ("canonical_utf8_length".equals(field)) canonicalLength = parser.getLongValue();
                    else if ("original_byte_length".equals(field)) originalLength = parser.getLongValue();
                } else if (value == JsonToken.START_ARRAY
                        && ("diagnostic_ids".equals(field) || "requirement_refs".equals(field))) {
                    List<String> target = "diagnostic_ids".equals(field)
                            ? diagnostics : requirements;
                    while (parser.nextToken() != JsonToken.END_ARRAY) target.add(parser.getText());
                } else if (value.isStructStart()) parser.skipChildren();
            }
            require(id != null && root != null && path != null && sourceSetRole != null
                            && origin != null && componentRole != null && inclusion != null
                            && canonicalLength >= 0 && originalLength >= 0,
                    "Source-file streaming metadata is incomplete");
            if (state == null) {
                identity(id, index);
                index.files.putIfAbsent(id, new FileMeta(root, path, sourceSetRole,
                        origin, componentRole, inclusion,
                        canonicalLength, originalLength));
            } else {
                checkSet(root, index.roots.keySet(), null, state);
                for (String diagnostic : diagnostics)
                    checkSet(diagnostic, index.diagnosticIds, "diagnostic_reference", state);
                for (String requirement : requirements)
                    checkSet(requirement, index.requirements, "requirement_reference", state);
            }
        }
    }

    private void processExtensions(JsonParser parser, Index index, State state) throws IOException {
        require(parser.currentToken() == JsonToken.START_ARRAY, "extensions must be an array");
        while (parser.nextToken() != JsonToken.END_ARRAY) {
            require(parser.currentToken() == JsonToken.START_OBJECT,
                    "Extension wrappers must be objects");
            String id = null;
            String namespace = null;
            PayloadHeader header = new PayloadHeader();
            List<String> subjects = new ArrayList<>();
            List<String> requirements = new ArrayList<>();
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String field = parser.currentName();
                JsonToken value = parser.nextToken();
                switch (field) {
                    case "id" -> id = scalarText(parser, value, "extension id");
                    case "namespace" -> namespace = scalarText(parser, value, "extension namespace");
                    case "payload" -> {
                        require(id != null && namespace != null,
                                "Canonical extension id/namespace must precede payload");
                        header = processExtensionPayload(parser, id, namespace, index, state);
                    }
                    case "subjects" -> readStrings(parser, subjects);
                    case "requirement_refs" -> readStrings(parser, requirements);
                    default -> { if (value.isStructStart()) parser.skipChildren(); }
                }
            }
            require(id != null && namespace != null, "Extension identity is incomplete");
            if (state == null) {
                identity(id, index);
                index.extensionIds.add(id);
                index.extensions.put(id, new ExtensionMeta(namespace, header.baseAnalysisId,
                        header.sourceFileId, Set.copyOf(subjects)));
            } else {
                ExtensionMeta expected = index.extensions.get(id);
                boolean linked = expected != null && expected.namespace.equals(namespace)
                        && index.analysisId.equals(header.baseAnalysisId)
                        && expected.baseAnalysisId.equals(header.baseAnalysisId)
                        && expected.sourceFileId.equals(header.sourceFileId)
                        && subjects.size() == 1 && subjects.getFirst().equals(header.sourceFileId);
                state.reference(linked, "canonical_extension_linkage");
                checkFile(header.sourceFileId, index, state);
                for (String subject : subjects) checkIdentity(subject, index, state);
                for (String requirement : requirements)
                    checkSet(requirement, index.requirements, "requirement_reference", state);
            }
        }
    }

    private PayloadHeader processExtensionPayload(JsonParser parser, String wrapperId,
                                                  String namespace, Index index, State state)
            throws IOException {
        require(parser.currentToken() == JsonToken.START_OBJECT,
                "Extension payload must be an object");
        PayloadHeader header = new PayloadHeader();
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            String field = parser.currentName();
            JsonToken value = parser.nextToken();
            if ("base_analysis_id".equals(field)) {
                header.baseAnalysisId = scalarText(parser, value, field);
            } else if ("source_file_id".equals(field)) {
                header.sourceFileId = scalarText(parser, value, field);
            } else if (value == JsonToken.START_ARRAY) {
                while (parser.nextToken() != JsonToken.END_ARRAY) {
                    if (parser.currentToken() == JsonToken.START_OBJECT) {
                        JsonNode record = mapper.readTree(parser);
                        if (state == null) collectExtensionRecord(
                                wrapperId, namespace, field, record, index);
                        else validateExtensionRecord(wrapperId, namespace, field, record,
                                index, state);
                    } else if (state != null && "requirement_refs".equals(field)) {
                        checkSet(parser.getText(), index.requirements,
                                "requirement_reference", state);
                    } else if (parser.currentToken().isStructStart()) parser.skipChildren();
                }
            } else if (value.isStructStart()) {
                JsonNode record = mapper.readTree(parser);
                if (state != null) validateCommon(record, index, state);
            }
        }
        require(header.baseAnalysisId != null && header.sourceFileId != null,
                "Extension payload linkage is incomplete");
        return header;
    }

    private void collectExtensionRecord(
            String wrapperId, String namespace, String family, JsonNode record, Index index) {
        String id = optionalText(record, "id");
        if (id != null) index.extensionFactCounts.merge(id, 1L, Long::sum);
        if (STATIC_NAMESPACE.equals(namespace)) {
            switch (family) {
                case "declarations" -> index.declarations.putIfAbsent(id,
                        new DeclarationMeta(text(record, "kind"),
                                optionalText(record, "base_entity_id"),
                                optionalText(record, "owner_id"), wrapperId, text(record, "name")));
                case "annotation_targets" -> index.staticAnnotationIds.putIfAbsent(id, wrapperId);
                default -> { }
            }
        }
    }

    private void validateExtensionRecord(
            String wrapperId, String namespace, String family, JsonNode record,
            Index index, State state) {
        validateCommon(record, index, state);
        ExtensionMeta extension = index.extensions.get(wrapperId);
        String sourceFile = extension == null ? null : extension.sourceFileId;
        if (STATIC_NAMESPACE.equals(namespace)) {
            switch (family) {
                case "declarations" -> {
                    String declarationKind = text(record, "kind");
                    String expectedBaseKind = declarationBaseKind(declarationKind);
                    String base = optionalText(record, "base_entity_id");
                    String owner = optionalText(record, "owner_id");
                    if (expectedBaseKind != null) {
                        checkEntity(base, expectedBaseKind, true, index, state);
                    } else if (base != null) {
                        checkEntity(base, (String) null, true, index, state);
                        state.fail("wrong_target_kind");
                    }
                    optionalIdentity(record, "owner_id", index, state);
                    EntityMeta baseEntity = base == null ? null : index.entities.get(base);
                    if (baseEntity != null) {
                        if (!java.util.Objects.equals(sourceFile, baseEntity.fileId))
                            state.fail("wrong_owner");
                        if (!java.util.Objects.equals(baseEntity.ownerId, owner))
                            state.fail("wrong_owner");
                    }
                    if (owner != null && index.entities.containsKey(owner)
                            && !java.util.Objects.equals(sourceFile,
                                    index.entities.get(owner).fileId)) state.fail("wrong_owner");
                    if (!legalDeclarationOwner(declarationKind, owner,
                            declarationOwnerKind(owner, index))) state.fail("wrong_owner");
                    validateRecordFile(record, sourceFile, index, state);
                }
                case "structural_relations" -> {
                    String source = text(record, "source_declaration_id");
                    boolean sourcePresent = index.entities.containsKey(source)
                            || index.declarations.containsKey(source);
                    state.reference(sourcePresent,
                            sourcePresent ? null : "missing_target");
                    DeclarationMeta sourceMeta = index.declarations.get(source);
                    if (sourceMeta != null && !wrapperId.equals(sourceMeta.wrapperId))
                        state.fail("canonical_extension_linkage");
                    EntityMeta sourceEntity = index.entities.get(source);
                    if (sourceEntity != null && sourceFile != null
                            && !sourceFile.equals(sourceEntity.fileId))
                        state.fail("wrong_owner");
                    String expected = "REFERENCES_EXECUTABLE".equals(text(record, "kind"))
                            ? "EXECUTABLE" : "TYPE";
                    validateFlatResolution(record, expected,
                            "extension.static.structural_relation", sourceFile, index, state);
                    validateRecordFile(record, sourceFile, index, state);
                }
                case "annotation_targets" -> {
                    checkIdentity(text(record, "target_id"), index, state);
                    EntityMeta target = index.entities.get(text(record, "target_id"));
                    if (target != null && !java.util.Objects.equals(sourceFile, target.fileId))
                        state.fail("wrong_owner");
                    validateFlatResolution(record, "TYPE",
                            "extension.static.annotation_target", sourceFile, index, state);
                    validateRecordFile(record, sourceFile, index, state);
                }
                case "invocation_details" -> {
                    String site = text(record, "base_invocation_site_id");
                    checkSet(site, index.sites.keySet(), "source_site_linkage", state);
                    SiteMeta siteMeta = index.sites.get(site);
                    if (siteMeta != null && sourceFile != null && !sourceFile.equals(siteMeta.fileId))
                        state.fail("source_site_linkage");
                    validateRecordFile(record, sourceFile, index, state);
                }
                default -> { }
            }
        } else if (ANNOTATION_NAMESPACE.equals(namespace)) {
            switch (family) {
                case "application_values" -> {
                    checkSet(text(record, "annotation_target_fact_id"),
                            index.staticAnnotationIds.keySet(), "canonical_extension_linkage", state);
                    String staticWrapper = index.staticAnnotationIds.get(
                            text(record, "annotation_target_fact_id"));
                    ExtensionMeta staticExtension = index.extensions.get(staticWrapper);
                    if (staticExtension != null && !java.util.Objects.equals(
                            sourceFile, staticExtension.sourceFileId))
                        state.fail("canonical_extension_linkage");
                    checkIdentity(text(record, "target_id"), index, state);
                    EntityMeta target = index.entities.get(text(record, "target_id"));
                    if (target != null && !java.util.Objects.equals(sourceFile, target.fileId))
                        state.fail("wrong_owner");
                    validateResolution(record.path("type_resolution"), "TYPE",
                            "extension.annotation.application.type_resolution", true,
                            sourceFile, index, state);
                    validateAnnotationValues(record.path("member_values"),
                            "extension.annotation.application.member_value",
                            sourceFile, index, state);
                    validateRecordFile(record, sourceFile, index, state);
                }
                case "default_values" -> {
                    String declarationId = text(record, "declaration_id");
                    EntityMeta baseDeclaration = index.entities.get(declarationId);
                    DeclarationMeta extensionDeclaration = index.declarations.get(declarationId);
                    boolean present = baseDeclaration != null || extensionDeclaration != null;
                    state.reference(present, present ? null : "canonical_extension_linkage");
                    ExtensionMeta declarationExtension = extensionDeclaration == null ? null
                            : index.extensions.get(extensionDeclaration.wrapperId);
                    if (baseDeclaration != null && !java.util.Objects.equals(
                            sourceFile, baseDeclaration.fileId)
                            || declarationExtension != null && !java.util.Objects.equals(
                            sourceFile, declarationExtension.sourceFileId))
                        state.fail("canonical_extension_linkage");
                    validateAnnotationValue(record.path("value"),
                            "extension.annotation.default_value", sourceFile, index, state);
                    validateRecordFile(record, sourceFile, index, state);
                }
                case "occurrence_terminals" -> {
                    checkIdentity(text(record, "target_id"), index, state);
                    validateRecordFile(record, sourceFile, index, state);
                }
                case "representation_coverage" -> {
                    validateRecordFile(record, sourceFile, index, state);
                    if (record.path("representations").isEmpty()) state.fail("canonical_extension_linkage");
                    for (JsonNode representation : record.path("representations")) {
                        checkIdentity(text(representation, "target_id"), index, state);
                        checkIdentity(text(representation, "representation_id"), index, state);
                        if (!representation.path("value_digest").asText().matches("[0-9a-f]{64}"))
                            state.fail("canonical_extension_linkage");
                    }
                }
                default -> { }
            }
        }
    }

    private void validateRelation(JsonNode record, Index index, State state) {
        String source = text(record, "source_id");
        checkIdentity(source, index, state);
        String kind = text(record, "kind");
        String expected = switch (kind) {
            case "DECLARES_TYPE" -> "TYPE";
            case "DECLARES_EXECUTABLE", "INVOKES_DECLARED" -> "EXECUTABLE";
            case "DECLARES_FIELD" -> "FIELD";
            default -> null;
        };
        JsonNode targetReference = record.path("target_reference");
        String sourceFile = relationSourceFile(source, index);
        validateSymbolReference(targetReference, expected, sourceFile, index, state);
        if (!"INVOKES_DECLARED".equals(kind))
            validateDeclarationRelation(source, kind, targetReference, index, state);
        if ("INVOKES_DECLARED".equals(kind)) {
            String site = text(record, "site_id");
            checkSet(site, index.sites.keySet(), "source_site_linkage", state);
            validateResolution(record.path("declared_target"), "EXECUTABLE",
                    "base.invocation.declared_target", false, sourceFile, index, state);
            SiteMeta siteMeta = index.sites.get(site);
            if (siteMeta != null && (!record.path("declared_target").equals(siteMeta.declaredTarget)
                    || !text(record, "source_id").equals(siteMeta.callerId)))
                state.fail("source_site_linkage");
            if (!targetConsistent(record.path("target_reference"),
                    record.path("declared_target")))
                state.fail("reference_tag_status_mismatch");
        }
    }

    private void validateDeclarationRelation(String source, String kind, JsonNode reference,
                                             Index index, State state) {
        if (!DECLARATION_RELATION_KINDS.contains(kind)) {
            state.fail("wrong_target_kind");
            return;
        }
        if (!"LOCAL".equals(optionalText(reference, "reference_kind"))) {
            state.fail("wrong_target_kind");
            return;
        }
        EntityMeta target = index.entities.get(optionalText(reference, "stable_id"));
        if (target == null) return;

        if (target.ownerId == null) {
            boolean topLevelType = "DECLARES_TYPE".equals(kind)
                    && index.files.containsKey(source)
                    && java.util.Objects.equals(source, target.fileId);
            if (!topLevelType) state.fail("wrong_owner");
            return;
        }

        EntityMeta owner = index.entities.get(source);
        boolean compatible = source.equals(target.ownerId)
                && owner != null
                && index.identityCounts.getOrDefault(source, 0L) == 1L
                && admitted(owner, index)
                && java.util.Objects.equals(owner.fileId, target.fileId);
        if (!compatible) state.fail("wrong_owner");
    }

    private ResolutionOutcome validateResolution(JsonNode resolution, String expectedKind,
                                                 String family, boolean countRaw,
                                                 String sourceFile, Index index, State state) {
        if (!resolution.isObject()) {
            if (countRaw) state.recordStatus(family, "", false, null);
            state.fail("status_target_cardinality");
            return new ResolutionOutcome("", false, null);
        }
        String status = optionalText(resolution, "status");
        if (status == null || !STATUS_SET.contains(status)) {
            status = status == null ? "" : status;
            state.fail("unknown_resolution_status");
        }
        JsonNode target = resolution.get("target");
        JsonNode candidates = resolution.path("candidates");
        JsonNode requestedNode = resolution.get("requested");
        JsonNode attemptedNode = resolution.get("attempted");
        JsonNode diagnosticsNode = resolution.get("diagnostic_ids");
        boolean shape = requestedNode != null && requestedNode.isBoolean()
                && attemptedNode != null && attemptedNode.isBoolean()
                && candidates.isArray()
                && diagnosticsNode != null && diagnosticsNode.isArray();
        if (!shape) state.fail("status_target_cardinality");
        boolean requested = requestedNode != null && requestedNode.isBoolean()
                && requestedNode.booleanValue();
        boolean attempted = attemptedNode != null && attemptedNode.isBoolean()
                && attemptedNode.booleanValue();
        boolean targetPresent = target != null && !target.isNull();
        int candidateCount = candidates.isArray() ? candidates.size() : -1;
        boolean cardinality = shape && switch (status) {
            case "RESOLVED_LOCAL", "RESOLVED_PROJECT_EXCLUDED", "RESOLVED_EXTERNAL" ->
                    requested && attempted && targetPresent && candidateCount == 0;
            case "RECOVERED_PARTIAL" -> requested && attempted && candidateCount <= 1
                    && hasText(resolution, "cause_code");
            case "AMBIGUOUS" -> requested && attempted && !targetPresent
                    && (candidateCount >= 2
                    || "UNENUMERATED_AMBIGUITY".equals(optionalText(resolution, "cause_code")));
            case "UNRESOLVED" -> requested && attempted && !targetPresent
                    && candidateCount == 0 && hasText(resolution, "cause_code");
            case "NOT_ATTEMPTED" -> !attempted && !targetPresent && candidateCount == 0
                    && hasText(resolution, "cause_code");
            case "NOT_APPLICABLE", "EXCLUDED" -> !targetPresent && candidateCount == 0
                    && hasText(resolution, "cause_code");
            case "FAILED" -> !targetPresent && candidateCount == 0
                    && hasText(resolution, "cause_code")
                    && !resolution.path("diagnostic_ids").isEmpty();
            default -> false;
        };
        if (!cardinality) state.fail("status_target_cardinality");
        boolean targetValid = true;
        if (targetPresent) targetValid = validateSymbolReference(
                target, expectedKind, sourceFile, index, state);
        for (JsonNode candidate : candidates)
            validateSymbolReference(candidate, expectedKind, sourceFile, index, state);
        JsonNode declaring = resolution.get("declaring_type_reference");
        if (declaring != null && !declaring.isNull())
            validateSymbolReference(declaring, "TYPE", sourceFile, index, state);
        JsonNode receiver = resolution.get("receiver_type_reference");
        if (receiver != null && !receiver.isNull())
            validateSymbolReference(receiver, "TYPE", sourceFile, index, state);

        String expectedTag = switch (status) {
            case "RESOLVED_LOCAL" -> "LOCAL";
            case "RESOLVED_PROJECT_EXCLUDED" -> "PROJECT_EXCLUDED";
            case "RESOLVED_EXTERNAL" -> "EXTERNAL";
            default -> null;
        };
        boolean tagValid = expectedTag == null || (targetPresent
                && expectedTag.equals(optionalText(target, "reference_kind")));
        if (!tagValid) state.fail("reference_tag_status_mismatch");
        boolean localValid = "RESOLVED_LOCAL".equals(status)
                && cardinality && tagValid && targetValid;
        if (countRaw) state.recordStatus(family, status, localValid,
                targetPresent ? localTarget(target) : null);
        return new ResolutionOutcome(status, localValid,
                targetPresent ? localTarget(target) : null);
    }

    private boolean validateSymbolReference(
            JsonNode reference, String expectedKind, String sourceFile,
            Index index, State state) {
        if (reference == null || !reference.isObject())
            return state.reference(false, "missing_target");
        String kind = optionalText(reference, "reference_kind");
        if ("LOCAL".equals(kind))
            return checkLocalReference(optionalText(reference, "stable_id"), expectedKind,
                    sourceFile, index, state);
        if ("PROJECT_EXCLUDED".equals(kind)) {
            String id = optionalText(reference, "stable_id");
            String root = optionalText(reference, "scope_root_id");
            RootMeta rootMeta = root == null ? null : index.roots.get(root);
            boolean targetKind = id != null && stableIdMatchesKind(id, expectedKind);
            boolean valid = targetKind && STABLE_ID.matcher(id).matches()
                    && index.identityCounts.getOrDefault(id, 0L) == 0L
                    && rootMeta != null && "EXCLUDED".equals(rootMeta.inclusion)
                    && index.scopeDecisions.getOrDefault(root, List.of())
                            .equals(List.of("EXCLUDED"));
            return state.reference(valid, valid ? null
                    : targetKind ? "wrong_scope" : "wrong_target_kind");
        }
        if ("EXTERNAL".equals(kind)) {
            String id = optionalText(reference, "external_id");
            String origin = optionalText(reference, "origin");
            boolean attributed = id != null && id.startsWith("external:")
                    && STABLE_ID.matcher(id).matches()
                    && ExternalOrigin.isPublishable(origin)
                    && !index.identityCounts.containsKey(id);
            if (!attributed) return state.reference(false, "wrong_scope");
            // The artifact must be reachable from the caller module's own persisted classpath.
            // A binary available only to a sibling module is not evidence for this caller.
            boolean visibleOrigin = index.visibility != null
                    && index.visibility.externalOriginVisible(sourceFile, origin);
            return state.reference(visibleOrigin,
                    visibleOrigin ? null : "external_origin_visibility");
        }
        if ("UNRESOLVED".equals(kind))
            return state.reference(hasText(reference, "descriptor"),
                    "reference_tag_status_mismatch");
        if ("CANDIDATES".equals(kind)) {
            boolean valid = reference.path("values").isArray()
                    && reference.path("values").size() >= 2;
            for (JsonNode value : reference.path("values"))
                valid &= validateSymbolReference(value, expectedKind, sourceFile, index, state);
            return state.reference(valid, valid ? null : "status_target_cardinality");
        }
        return state.reference(false, "reference_tag_status_mismatch");
    }

    private void validateFlatResolution(JsonNode record, String expectedKind, String family,
                                        String sourceFile, Index index, State state) {
        String status = text(record, "resolution_status");
        JsonNode targetNode = record.get("resolved_target");
        boolean targetPresent = targetNode != null && !targetNode.isNull();
        String target = optionalText(record, "resolved_target");
        String terminal = optionalText(record, "terminal");
        String expectedTerminal = switch (status) {
            case "RESOLVED_LOCAL", "NOT_APPLICABLE" -> "EMITTED";
            case "RESOLVED_PROJECT_EXCLUDED", "RESOLVED_EXTERNAL" -> "EXTERNAL_TERMINAL";
            case "RECOVERED_PARTIAL", "UNRESOLVED" -> "UNRESOLVED_TERMINAL";
            case "AMBIGUOUS" -> "AMBIGUOUS_TERMINAL";
            case "EXCLUDED" -> "SKIPPED_BY_POLICY";
            case "NOT_ATTEMPTED", "FAILED" -> "UNSUPPORTED_TERMINAL";
            default -> null;
        };
        boolean terminalValid = expectedTerminal != null && expectedTerminal.equals(terminal);
        if (!terminalValid) state.fail(expectedTerminal == null
                ? "unknown_resolution_status" : "status_target_cardinality");
        if (targetPresent && target == null) state.fail("reference_tag_status_mismatch");
        boolean valid = terminalValid;
        if ("RESOLVED_LOCAL".equals(status)) {
            if (target == null) state.fail("status_target_cardinality");
            DeclarationMeta parameter = index.declarations.get(target);
            if (parameter != null && "TYPE_PARAMETER".equals(parameter.kind)) {
                ExtensionMeta extension = index.extensions.get(parameter.wrapperId);
                EntityMeta owner = index.entities.get(parameter.ownerId);
                boolean owned = "extension.static.structural_relation".equals(family)
                        && "TYPE".equals(expectedKind) && extension != null && owner != null
                        && sourceFile.equals(extension.sourceFileId) && sourceFile.equals(owner.fileId)
                        && index.extensionFactCounts.getOrDefault(target, 0L) == 1L && admitted(owner, index)
                        && parameter.name.equals(optionalText(record, "requested_target"))
                        && owner.start >= 0 && owner.start <= record.path("span").path("start_utf8_byte").asLong(-1)
                        && owner.end >= record.path("span").path("end_utf8_byte").asLong(Long.MAX_VALUE);
                if (owned) for (var entry : index.declarations.entrySet()) {
                    DeclarationMeta other = entry.getValue();
                    EntityMeta nested = index.entities.get(other.ownerId);
                    if (!entry.getKey().equals(target) && "TYPE_PARAMETER".equals(other.kind)
                            && parameter.name.equals(other.name) && nested != null && sourceFile.equals(nested.fileId)
                            && owner.start <= nested.start && owner.end >= nested.end
                            && nested.start <= record.path("span").path("start_utf8_byte").asLong(-1)
                            && nested.end >= record.path("span").path("end_utf8_byte").asLong(Long.MAX_VALUE))
                        owned = false;
                }
                valid &= state.reference(owned, owned ? null : "wrong_owner");
            } else valid &= checkLocalReference(target, expectedKind, sourceFile, index, state);
        } else if ("RESOLVED_PROJECT_EXCLUDED".equals(status)) {
            if (target == null) state.fail("status_target_cardinality");
            var decoded = FlatResolutionTargetCodec.decodeProjectExcluded(target);
            boolean targetKind = decoded.isEmpty()
                    || stableIdMatchesKind(decoded.get().stableId(), expectedKind);
            boolean excluded = decoded.isPresent() && targetKind
                    && index.identityCounts.getOrDefault(decoded.get().stableId(), 0L) == 0L;
            if (decoded.isPresent()) {
                RootMeta root = index.roots.get(decoded.get().scopeRootId());
                excluded &= root != null && "EXCLUDED".equals(root.inclusion)
                        && index.scopeDecisions.getOrDefault(
                                decoded.get().scopeRootId(), List.of())
                                .equals(List.of("EXCLUDED"));
            }
            valid &= state.reference(excluded, excluded ? null
                    : targetKind ? "wrong_scope" : "wrong_target_kind");
        } else if ("RESOLVED_EXTERNAL".equals(status)) {
            if (target == null) state.fail("status_target_cardinality");
            var decoded = FlatResolutionTargetCodec.decodeExternal(target);
            boolean external = decoded.isPresent()
                    && ExternalOrigin.isPublishable(decoded.get().origin())
                    && !index.identityCounts.containsKey(decoded.get().externalId());
            valid &= state.reference(external, external ? null : "wrong_scope");
        } else if ("RECOVERED_PARTIAL".equals(status)) {
            if (targetPresent && target != null)
                valid &= validateRecoveredPartialFlatTarget(
                        target, expectedKind, sourceFile, index, state);
        } else if ("AMBIGUOUS".equals(status)) {
            if (targetPresent) {
                valid = false;
                state.fail("status_target_cardinality");
            }
        } else {
            if (targetPresent) {
                valid = false;
                state.fail("status_target_cardinality");
            }
        }
        state.recordStatus(family, status, "RESOLVED_LOCAL".equals(status) && valid, target);
    }

    private boolean validateRecoveredPartialFlatTarget(
            String target, String expectedKind, String sourceFile,
            Index index, State state) {
        var external = FlatResolutionTargetCodec.decodeExternal(target);
        if (external.isPresent()) {
            boolean valid = ExternalOrigin.isPublishable(external.get().origin())
                    && !index.identityCounts.containsKey(external.get().externalId());
            return state.reference(valid, valid ? null : "wrong_scope");
        }
        var excluded = FlatResolutionTargetCodec.decodeProjectExcluded(target);
        if (excluded.isPresent()) {
            boolean targetKind = stableIdMatchesKind(excluded.get().stableId(), expectedKind);
            RootMeta root = index.roots.get(excluded.get().scopeRootId());
            boolean valid = targetKind
                    && index.identityCounts.getOrDefault(excluded.get().stableId(), 0L) == 0L
                    && root != null && "EXCLUDED".equals(root.inclusion)
                    && index.scopeDecisions.getOrDefault(
                            excluded.get().scopeRootId(), List.of()).equals(List.of("EXCLUDED"));
            return state.reference(valid, valid ? null
                    : targetKind ? "wrong_scope" : "wrong_target_kind");
        }
        if (STABLE_ID.matcher(target).matches()) {
            if (!stableIdMatchesKind(target, expectedKind))
                return state.reference(false, "wrong_target_kind");
            return checkLocalReference(target, expectedKind, sourceFile, index, state);
        }
        return state.reference(false, "reference_tag_status_mismatch");
    }

    private String declarationBaseKind(String declarationKind) {
        return switch (declarationKind) {
            case "TYPE_DETAIL" -> "TYPE";
            case "EXECUTABLE_DETAIL" -> "EXECUTABLE";
            case "FIELD_DETAIL" -> "FIELD";
            default -> null;
        };
    }

    private String declarationOwnerKind(String ownerId, Index index) {
        if (ownerId == null) return null;
        EntityMeta entity = index.entities.get(ownerId);
        if (entity != null) return entity.kind;
        DeclarationMeta declaration = index.declarations.get(ownerId);
        return declaration == null ? null : declaration.kind;
    }

    private boolean legalDeclarationOwner(String declarationKind, String ownerId,
                                          String ownerKind) {
        return switch (declarationKind) {
            case "PACKAGE" -> ownerId == null;
            case "TYPE_DETAIL" -> ownerId == null
                    || Set.of("TYPE", "EXECUTABLE").contains(ownerKind);
            case "EXECUTABLE_DETAIL", "FIELD_DETAIL", "RECORD_COMPONENT" ->
                    ownerId != null && "TYPE".equals(ownerKind);
            case "PARAMETER", "INITIALIZER", "LOCAL" ->
                    ownerId != null && "EXECUTABLE".equals(ownerKind);
            case "TYPE_PARAMETER" -> ownerId != null && ("TYPE".equals(ownerKind) || "EXECUTABLE".equals(ownerKind));
            case "TYPE_USE" -> ownerId != null && ownerKind != null
                    && !"PACKAGE".equals(ownerKind);
            default -> false;
        };
    }

    private boolean stableIdMatchesKind(String stableId, String expectedKind) {
        if (expectedKind == null) return true;
        return switch (expectedKind) {
            case "TYPE" -> stableId.startsWith("type:");
            case "EXECUTABLE" -> stableId.startsWith("exec:");
            case "FIELD" -> stableId.startsWith("field:");
            default -> false;
        };
    }

    private void validateAnnotationValues(
            JsonNode values, String family, String sourceFile, Index index, State state) {
        if (!values.isArray()) return;
        for (JsonNode value : values)
            validateAnnotationValue(value, family, sourceFile, index, state);
    }

    private void validateAnnotationValue(
            JsonNode value, String family, String sourceFile, Index index, State state) {
        JsonNode normalized = value.path("normalized_value");
        String normalizedKind = optionalText(normalized, "kind") == null
                ? "" : text(normalized, "kind");
        String expected = switch (normalizedKind) {
            case "CONSTANT" -> "FIELD";
            case "CLASS_LITERAL", "NESTED_ANNOTATION" -> "TYPE";
            default -> null;
        };
        boolean enumValue = "ENUM_CONSTANT".equals(normalizedKind);
        ResolutionOutcome outcome = validateResolution(
                value.path("resolution"), expected, family, !enumValue,
                sourceFile, index, state);
        if (enumValue) {
            JsonNode target = value.path("resolution").path("target");
            boolean consistent = target.isObject()
                    && enumResolutionConsistent(target, normalized, index);
            if (!consistent) state.fail("wrong_owner");
            state.recordStatus(family, outcome.status(), outcome.localValid() && consistent,
                    outcome.localTarget());
        }
        validateNormalizedValue(normalized, family, sourceFile, index, state);
    }

    private boolean enumResolutionConsistent(JsonNode target, JsonNode normalized, Index index) {
        JsonNode enumType = normalized.path("enum_type");
        boolean targetLocal = "LOCAL".equals(optionalText(target, "reference_kind"));
        boolean enumTypeLocal = "LOCAL".equals(optionalText(enumType, "reference_kind"));
        if (targetLocal || enumTypeLocal) {
            if (!targetLocal || !enumTypeLocal) return false;
            String enumTypeId = optionalText(enumType, "stable_id");
            String targetId = optionalText(target, "stable_id");
            EntityMeta canonicalEnumType = index.entities.get(enumTypeId);
            if (canonicalEnumType == null || !"TYPE".equals(canonicalEnumType.kind()))
                return false;
            if (java.util.Objects.equals(targetId, enumTypeId)) return true;
            EntityMeta constant = index.entities.get(targetId);
            return constant != null && "FIELD".equals(constant.kind())
                    && java.util.Objects.equals(constant.ownerId(), enumTypeId)
                    && java.util.Objects.equals(
                    constant.name(), optionalText(normalized, "constant_name"));
        }
        if (target.equals(enumType)) return true;
        String targetKind = optionalText(target, "reference_kind");
        String enumTypeKind = optionalText(enumType, "reference_kind");
        boolean compatible = "EXTERNAL".equals(targetKind) && "EXTERNAL".equals(enumTypeKind)
                && java.util.Objects.equals(optionalText(target, "origin"),
                optionalText(enumType, "origin"))
                || "PROJECT_EXCLUDED".equals(targetKind)
                && "PROJECT_EXCLUDED".equals(enumTypeKind)
                && java.util.Objects.equals(optionalText(target, "scope_root_id"),
                optionalText(enumType, "scope_root_id"));
        if (!compatible) return false;
        String targetDescriptor = optionalText(target, "descriptor");
        String enumTypeDescriptor = optionalText(enumType, "descriptor");
        return targetDescriptor != null && enumTypeDescriptor != null
                && targetDescriptor.equals(enumTypeDescriptor + "."
                + optionalText(normalized, "constant_name"));
    }

    private void validateNormalizedValue(
            JsonNode normalized, String family, String sourceFile,
            Index index, State state) {
        switch (optionalText(normalized, "kind") == null ? "" : text(normalized, "kind")) {
            case "ENUM_CONSTANT" -> validateSymbolReference(normalized.path("enum_type"),
                    "TYPE", sourceFile, index, state);
            case "CLASS_LITERAL" -> validateSymbolReference(
                    normalized.path("type_reference"), "TYPE", sourceFile, index, state);
            case "ARRAY" -> normalized.path("elements").forEach(
                    value -> validateNormalizedValue(value, family, sourceFile, index, state));
            case "NESTED_ANNOTATION" -> {
                validateSymbolReference(normalized.path("annotation_type"), "TYPE",
                        sourceFile, index, state);
                validateAnnotationValues(normalized.path("member_values"), family,
                        sourceFile, index, state);
            }
            case "CONSTANT" -> {
                validateSymbolReference(normalized.path("constant_reference"),
                        "FIELD", sourceFile, index, state);
                validateNormalizedValue(normalized.path("value"), family,
                        sourceFile, index, state);
            }
            default -> { }
        }
    }

    private void validateExecutableOwner(JsonNode resolution, Index index, State state) {
        JsonNode target = resolution.path("target");
        JsonNode declaring = resolution.path("declaring_type_reference");
        if (!"LOCAL".equals(optionalText(target, "reference_kind"))
                || !"LOCAL".equals(optionalText(declaring, "reference_kind"))) return;
        EntityMeta executable = index.entities.get(optionalText(target, "stable_id"));
        if (executable != null
                && !java.util.Objects.equals(optionalText(declaring, "stable_id"),
                        executable.ownerId))
            state.fail("wrong_owner");
    }

    private void validateCommon(JsonNode node, Index index, State state) {
        if (node == null) return;
        if (node.isArray()) {
            node.forEach(value -> validateCommon(value, index, state));
            return;
        }
        if (!node.isObject()) return;
        if (node.has("start_utf8_byte") && node.has("end_utf8_byte") && node.has("file_id"))
            validateSpan(node, index, state);
        node.fields().forEachRemaining(entry -> {
            if ("diagnostic_ids".equals(entry.getKey()) && entry.getValue().isArray()) {
                for (JsonNode value : entry.getValue())
                    checkSet(value.asText(), index.diagnosticIds,
                            "diagnostic_reference", state);
            } else if ("requirement_refs".equals(entry.getKey()) && entry.getValue().isArray()) {
                for (JsonNode value : entry.getValue())
                    checkSet(value.asText(), index.requirements,
                            "requirement_reference", state);
            }
            validateCommon(entry.getValue(), index, state);
        });
    }

    private void validateSpan(JsonNode span, Index index, State state) {
        FileMeta file = index.files.get(optionalText(span, "file_id"));
        long start = span.path("start_utf8_byte").asLong(-1);
        long end = span.path("end_utf8_byte").asLong(-1);
        long originalStart = span.path("start_original_byte").asLong(0);
        long originalEnd = span.path("end_original_byte").asLong(0);
        boolean valid = file != null && start >= 0 && start <= end
                && end <= file.canonicalLength && originalStart >= 0
                && originalStart <= originalEnd && originalEnd <= file.originalLength;
        state.reference(valid, valid ? null : "span_file_linkage");
    }

    private void validateRecordFile(
            JsonNode record, String expectedFile, Index index, State state) {
        record.fields().forEachRemaining(entry -> {
            JsonNode value = entry.getValue();
            if (value.isObject() && value.has("file_id")
                    && value.has("start_utf8_byte") && value.has("end_utf8_byte")
                    && (expectedFile == null
                    || !expectedFile.equals(optionalText(value, "file_id"))))
                state.fail("span_file_linkage");
        });
    }

    private boolean checkEntity(String id, String expectedKind, boolean included,
                                Index index, State state) {
        return checkEntity(id, expectedKind, null, included, index, state);
    }

    private boolean checkEntity(String id, Set<String> expectedKinds, boolean included,
                                Index index, State state) {
        return checkEntity(id, null, expectedKinds, included, index, state);
    }

    private boolean checkEntity(String id, String expectedKind, Set<String> expectedKinds,
                                boolean included, Index index, State state) {
        long count = id == null ? 0 : index.identityCounts.getOrDefault(id, 0L);
        EntityMeta entity = id == null ? null : index.entities.get(id);
        String failure = count == 0 || entity == null ? "missing_target"
                : count != 1 ? "nonunique_target"
                : expectedKind != null && !expectedKind.equals(entity.kind)
                        ? "wrong_target_kind"
                : expectedKinds != null && !expectedKinds.contains(entity.kind)
                        ? "wrong_target_kind"
                : included && !admitted(entity, index) ? "wrong_scope" : null;
        return state.reference(failure == null, failure);
    }

    private boolean checkLocalReference(String id, String expectedKind, String sourceFile,
                                        Index index, State state) {
        long count = id == null ? 0 : index.identityCounts.getOrDefault(id, 0L);
        EntityMeta entity = id == null ? null : index.entities.get(id);
        String failure = count == 0 || entity == null ? "missing_target"
                : count != 1 ? "nonunique_target"
                : expectedKind != null && !expectedKind.equals(entity.kind)
                        ? "wrong_target_kind"
                : !admitted(entity, index) ? "wrong_scope"
                : index.visibility == null
                        || index.visibility.moduleOf(sourceFile) == null
                        || index.visibility.moduleOf(entity.fileId) == null
                        ? "module_visibility_evidence"
                : !index.visibility.visible(sourceFile, entity.fileId)
                        ? "wrong_scope" : null;
        return state.reference(failure == null, failure);
    }

    private String relationSourceFile(String source, Index index) {
        if (index.files.containsKey(source)) return source;
        EntityMeta entity = index.entities.get(source);
        return entity == null ? null : entity.fileId;
    }

    private boolean admitted(EntityMeta entity, Index index) {
        if (!"INCLUDED".equals(entity.inclusion)) return false;
        FileMeta file = index.files.get(entity.fileId);
        if (file == null || index.identityCounts.getOrDefault(entity.fileId, 0L) != 1L
                || !"INCLUDED".equals(file.inclusion)) return false;
        RootMeta root = index.roots.get(file.rootId);
        if (root == null || index.identityCounts.getOrDefault(file.rootId, 0L) != 1L
                || !"INCLUDED".equals(root.inclusion)) return false;
        List<String> fileDecisions = index.scopeDecisions.getOrDefault(entity.fileId, List.of());
        if (fileDecisions.size() != 1 || !"INCLUDED".equals(fileDecisions.getFirst())) return false;
        List<String> rootDecisions = index.scopeDecisions.getOrDefault(
                file.rootId, List.of());
        List<String> rootKinds = index.scopeDecisionKinds.getOrDefault(
                file.rootId, List.of());
        return rootDecisions.equals(List.of("INCLUDED"))
                && rootKinds.equals(List.of("SOURCE_ROOT"));
    }

    private void validateEntityTargetInFile(String id, Set<String> expectedKinds,
                                            String fileId, Index index, State state) {
        boolean valid = checkEntity(id, expectedKinds, true, index, state);
        EntityMeta entity = index.entities.get(id);
        if (valid && !java.util.Objects.equals(fileId, entity.fileId))
            state.fail("wrong_owner");
    }

    private void validateCommentAssociation(JsonNode record, String fileId,
                                            Index index, State state) {
        String containment = optionalText(record, "containment_owner_id");
        String doc = optionalText(record, "doc_target_id");
        JsonNode adjacency = record.get("adjacency_target_ids");
        if (adjacency == null || !adjacency.isArray()) {
            state.fail("wrong_owner");
            return;
        }
        List<String> adjacent = new ArrayList<>();
        adjacency.forEach(value -> adjacent.add(value.isTextual() ? value.textValue() : null));
        List<String> targets = new ArrayList<>();
        if (containment != null) targets.add(containment);
        if (doc != null) targets.add(doc);
        targets.addAll(adjacent);
        for (String id : targets) validateEntityTargetInFile(id, ENTITY_KINDS,
                fileId, index, state);
        String status = optionalText(record, "association_status");
        boolean shape = switch (status == null ? "" : status) {
            case "FILE_OWNED" -> containment == null && doc == null && adjacent.isEmpty();
            case "OWNED" -> containment == null && doc != null
                    && adjacent.equals(List.of(doc))
                    || containment != null && doc == null && adjacent.isEmpty();
            case "AMBIGUOUS" -> containment != null && doc == null && !adjacent.isEmpty();
            default -> false;
        };
        if (!shape) state.fail("wrong_owner");
        if ("AMBIGUOUS".equals(status) && containment != null) {
            for (String id : adjacent) {
                EntityMeta target = index.entities.get(id);
                if (target != null && !containment.equals(target.ownerId))
                    state.fail("wrong_owner");
            }
        }
    }

    private void checkFile(String id, Index index, State state) {
        checkSet(id, index.files.keySet(), "span_file_linkage", state);
    }

    private void checkIdentity(String id, Index index, State state) {
        long count = id == null ? 0 : index.identityCounts.getOrDefault(id, 0L)
                + index.extensionFactCounts.getOrDefault(id, 0L);
        state.reference(count == 1, count == 0 ? "missing_target" : "nonunique_target");
    }

    private void optionalIdentity(JsonNode record, String field, Index index, State state) {
        String id = optionalText(record, field);
        if (id != null) checkIdentity(id, index, state);
    }

    private void optionalEntity(JsonNode record, String field, String kind,
                                Index index, State state) {
        String id = optionalText(record, field);
        if (id != null) checkEntity(id, kind, true, index, state);
    }

    private void checkSet(String id, Set<String> universe, String failure, State state) {
        String key = failure == null ? "missing_target" : failure;
        state.reference(id != null && universe.contains(id), key);
    }

    private boolean targetConsistent(JsonNode reference, JsonNode resolution) {
        if (resolution.has("target")) return reference.equals(resolution.path("target"));
        if (!resolution.path("candidates").isEmpty())
            return "CANDIDATES".equals(optionalText(reference, "reference_kind"))
                    && reference.path("values").equals(resolution.path("candidates"));
        String descriptor = resolution.has("descriptor")
                ? optionalText(resolution, "descriptor") : optionalText(resolution, "status");
        return "UNRESOLVED".equals(optionalText(reference, "reference_kind"))
                && java.util.Objects.equals(descriptor, optionalText(reference, "descriptor"));
    }

    private ProjectionEvidence scanProjection(Path source) {
        MessageDigest fileDigest = sha256();
        MessageDigest extensionsDigest = sha256();
        String version = null;
        String base = null;
        boolean foundExtensions = false;
        Set<String> fields = new HashSet<>();
        try (InputStream file = Files.newInputStream(source);
             InputStream digesting = new DigestInputStream(file, fileDigest);
             InputStream buffered = new BufferedInputStream(digesting, 1 << 16);
             DigestingParser parser = new DigestingParser(
                     mapper.getFactory().createParser(new NonClosingInputStream(buffered)),
                     extensionsDigest)) {
            require(parser.nextToken() == JsonToken.START_OBJECT,
                    "Extension projection root must be an object");
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String field = parser.currentName();
                if (!fields.add(field)) throw malformed("Duplicate extension projection field");
                JsonToken value = parser.nextToken();
                if ("extension_version".equals(field)) version = scalarText(parser, value, field);
                else if ("base_canonical_sha256".equals(field)) base = scalarText(parser, value, field);
                else if ("extensions".equals(field)) {
                    require(value == JsonToken.START_ARRAY,
                            "Projection extensions must be an array");
                    parser.enableDigestForCurrentToken();
                    parser.skipChildren();
                    parser.disableDigest();
                    foundExtensions = true;
                } else if (value.isStructStart()) parser.skipChildren();
            }
            if (parser.nextToken() != null)
                throw malformed("Extension projection has trailing JSON content");
            buffered.transferTo(OutputStream.nullOutputStream());
        } catch (IOException failure) {
            throw new IllegalArgumentException("Invalid Java extension projection: " + source,
                    failure);
        }
        if (!fields.equals(Set.of("extension_version", "base_canonical_sha256", "extensions"))
                || !PROJECTION_VERSION.equals(version) || base == null || !foundExtensions)
            throw malformed("Extension projection contract differs");
        return new ProjectionEvidence(HexFormat.of().formatHex(fileDigest.digest()), base,
                HexFormat.of().formatHex(extensionsDigest.digest()));
    }

    private String identity(JsonNode record, String field, Index index) {
        return identity(text(record, field), index);
    }

    private String identity(String id, Index index) {
        requireText(id, "canonical identity");
        index.identityCounts.merge(id, 1L, Long::sum);
        return id;
    }

    private static String scalarText(JsonParser parser, JsonToken token, String label)
            throws IOException {
        require(token == JsonToken.VALUE_STRING && !parser.getText().isBlank(),
                label + " must be text");
        return parser.getText();
    }

    private static void readStrings(JsonParser parser, List<String> target) throws IOException {
        require(parser.currentToken() == JsonToken.START_ARRAY, "String array is required");
        while (parser.nextToken() != JsonToken.END_ARRAY) {
            require(parser.currentToken() == JsonToken.VALUE_STRING,
                    "String array contains a non-string");
            target.add(parser.getText());
        }
    }

    private static List<String> requiredStringList(JsonNode record, String field) {
        JsonNode values = record.get(field);
        require(values != null && values.isArray(), field + " must be an explicit array");
        List<String> result = new ArrayList<>();
        for (JsonNode value : values) {
            require(value.isTextual() && !value.textValue().isBlank(),
                    field + " must contain non-blank strings");
            result.add(value.textValue());
        }
        return List.copyOf(result);
    }

    private static String text(JsonNode node, String field) {
        String value = optionalText(node, field);
        if (value == null) throw malformed(field + " is required");
        return value;
    }

    private static String optionalText(JsonNode node, String field) {
        if (node == null) return null;
        JsonNode value = node.get(field);
        return value == null || value.isNull() || !value.isTextual() || value.textValue().isBlank()
                ? null : value.textValue();
    }

    private static boolean hasText(JsonNode node, String field) {
        return optionalText(node, field) != null;
    }

    private static String localTarget(JsonNode target) {
        return target == null ? null : optionalText(target, "stable_id");
    }

    private static void require(boolean value, String message) {
        if (!value) throw malformed(message);
    }

    private static void requireText(String value, String label) {
        if (value == null || value.isBlank()) throw malformed(label + " is required");
    }

    private static IllegalArgumentException malformed(String message) {
        return new IllegalArgumentException(message);
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static final class Index {
        private final Map<String, Long> identityCounts = new HashMap<>();
        private final Map<String, Long> extensionFactCounts = new HashMap<>();
        private final Set<String> repositoryIds = new HashSet<>();
        private final Set<String> buildUnitIds = new HashSet<>();
        private final Map<String, BuildUnitMeta> buildUnits = new HashMap<>();
        private final Map<String, RootMeta> roots = new HashMap<>();
        private final Map<String, List<String>> scopeDecisions = new HashMap<>();
        private final Map<String, List<String>> scopeDecisionKinds = new HashMap<>();
        private final Map<String, FileMeta> files = new HashMap<>();
        private final Map<String, EntityMeta> entities = new HashMap<>();
        private final Set<String> javaTypeIds = new HashSet<>();
        private final Set<String> executableIds = new HashSet<>();
        private final Set<String> fieldIds = new HashSet<>();
        private final Map<String, SiteMeta> sites = new HashMap<>();
        private final Set<String> diagnosticIds = new HashSet<>();
        private final Set<String> requirements = new HashSet<>();
        private final Set<String> extensionIds = new HashSet<>();
        private final Map<String, ExtensionMeta> extensions = new HashMap<>();
        private final Map<String, DeclarationMeta> declarations = new HashMap<>();
        private final Map<String, String> staticAnnotationIds = new HashMap<>();
        private AuthoritativeModuleVisibility.Graph visibility;
        private String analysisId;

        private void initializeVisibility() {
            Map<String, String> modulePaths = new HashMap<>();
            Map<String, List<String>> dependencyEdges = new HashMap<>();
            Map<String, List<String>> classpathOrigins = new HashMap<>();
            buildUnits.forEach((id, metadata) -> {
                modulePaths.put(id, metadata.modulePath);
                dependencyEdges.put(id, metadata.dependencyEdges);
                if (metadata.sealedClasspathOrigins != null)
                    classpathOrigins.put(id, metadata.sealedClasspathOrigins);
            });
            Map<String, String> rootModules = new HashMap<>();
            roots.forEach((id, metadata) -> rootModules.put(id, metadata.buildUnitId));
            Map<String, String> fileRoots = new HashMap<>();
            files.forEach((id, metadata) -> fileRoots.put(id, metadata.rootId));
            visibility = AuthoritativeModuleVisibility.fromCanonical(
                    modulePaths, dependencyEdges, classpathOrigins, rootModules, fileRoots);
        }
    }

    private static final class State {
        private final Map<String, Long> rawCounts = initializedCounts();
        private final Map<String, Map<String, Long>> familyCounts = initializedFamilies();
        private final Map<String, Long> failures = initializedFailures();
        private final Set<String> invalidLocalTargets = new HashSet<>();
        private long validLocal;
        private long governedReferences;
        private long validGovernedReferences;

        private static Map<String, Long> initializedCounts() {
            Map<String, Long> result = new TreeMap<>();
            STATUSES.forEach(status -> result.put(status, 0L));
            return result;
        }

        private static Map<String, Map<String, Long>> initializedFamilies() {
            Map<String, Map<String, Long>> result = new TreeMap<>();
            FAMILIES.forEach(family -> result.put(family, initializedCounts()));
            return result;
        }

        private static Map<String, Long> initializedFailures() {
            Map<String, Long> result = new TreeMap<>();
            FAILURES.forEach(failure -> result.put(failure, 0L));
            return result;
        }

        private void recordStatus(String family, String status, boolean localValid,
                                  String target) {
            if (!STATUS_SET.contains(status)) {
                fail("unknown_resolution_status");
                return;
            }
            rawCounts.merge(status, 1L, Long::sum);
            familyCounts.computeIfAbsent(family, ignored -> initializedCounts())
                    .merge(status, 1L, Long::sum);
            if ("RESOLVED_LOCAL".equals(status)) {
                if (localValid) validLocal++;
                else if (target != null) invalidLocalTargets.add(target);
            }
        }

        private boolean reference(boolean valid, String failure) {
            governedReferences++;
            if (valid) validGovernedReferences++;
            else fail(failure == null ? "missing_target" : failure);
            return valid;
        }

        private void fail(String family) { add(family, 1); }

        private void add(String family, long count) {
            failures.merge(family, count, Long::sum);
        }
    }

    private record RootMeta(String buildUnitId, String path, String sourceSetRole,
                            String origin, String inclusion) { }
    private record BuildUnitMeta(String modulePath, List<String> dependencyEdges,
                                 List<String> sealedClasspathOrigins) { }
    private record FileMeta(String rootId, String path, String sourceSetRole, String origin,
                            String componentRole, String inclusion, long canonicalLength,
                            long originalLength) { }
    private record EntityMeta(String kind, String name, String fileId, String ownerId,
                              String inclusion, long start, long end) { }
    private record ResolutionOutcome(String status, boolean localValid, String localTarget) { }
    private record SiteMeta(String callerId, String fileId, JsonNode declaredTarget) { }
    private record ExtensionMeta(String namespace, String baseAnalysisId, String sourceFileId,
                                 Set<String> subjects) { }
    private record DeclarationMeta(String kind, String baseEntityId, String ownerId,
                                   String wrapperId, String name) { }
    private record ProjectionEvidence(String sha256, String baseCanonicalSha256,
                                      String extensionsTokenSha256) { }

    private static final class PayloadHeader {
        private String baseAnalysisId;
        private String sourceFileId;
    }

    private static final class NonClosingInputStream extends FilterInputStream {
        private NonClosingInputStream(InputStream source) { super(source); }
        @Override public void close() { }
    }

    /** Token framing is independent of JSON whitespace and preserves exact field/value order. */
    private static final class DigestingParser extends JsonParserDelegate {
        private final MessageDigest digest;
        private boolean enabled;

        private DigestingParser(JsonParser delegate, MessageDigest digest) {
            super(delegate);
            this.digest = digest;
        }

        private void enableDigestForCurrentToken() throws IOException {
            enabled = true;
            frame(currentToken());
        }

        private void disableDigest() { enabled = false; }

        @Override public JsonToken nextToken() throws IOException {
            JsonToken token = super.nextToken();
            if (enabled && token != null) frame(token);
            return token;
        }

        @Override public String nextFieldName() throws IOException {
            return nextToken() == JsonToken.FIELD_NAME ? currentName() : null;
        }

        @Override public boolean nextFieldName(SerializableString expected) throws IOException {
            return nextToken() == JsonToken.FIELD_NAME
                    && expected.getValue().equals(currentName());
        }

        @Override public String nextTextValue() throws IOException {
            return nextToken() == JsonToken.VALUE_STRING ? getText() : null;
        }

        @Override public int nextIntValue(int defaultValue) throws IOException {
            return nextToken() == JsonToken.VALUE_NUMBER_INT ? getIntValue() : defaultValue;
        }

        @Override public long nextLongValue(long defaultValue) throws IOException {
            return nextToken() == JsonToken.VALUE_NUMBER_INT ? getLongValue() : defaultValue;
        }

        @Override public Boolean nextBooleanValue() throws IOException {
            JsonToken token = nextToken();
            return token == JsonToken.VALUE_TRUE ? Boolean.TRUE
                    : token == JsonToken.VALUE_FALSE ? Boolean.FALSE : null;
        }

        @Override public JsonParser skipChildren() throws IOException {
            if (currentToken() != JsonToken.START_OBJECT
                    && currentToken() != JsonToken.START_ARRAY) return this;
            int depth = 1;
            while (depth > 0) {
                JsonToken token = nextToken();
                if (token == null) throw malformed("JSON structure ended before its closing token");
                if (token == JsonToken.START_OBJECT || token == JsonToken.START_ARRAY) depth++;
                else if (token == JsonToken.END_OBJECT || token == JsonToken.END_ARRAY) depth--;
            }
            return this;
        }

        private void frame(JsonToken token) throws IOException {
            digest.update((byte) token.id());
            if (token == JsonToken.FIELD_NAME || token == JsonToken.VALUE_STRING
                    || token == JsonToken.VALUE_NUMBER_INT
                    || token == JsonToken.VALUE_NUMBER_FLOAT) {
                byte[] value = getText().getBytes(StandardCharsets.UTF_8);
                long length = value.length;
                for (int shift = 56; shift >= 0; shift -= 8)
                    digest.update((byte) (length >>> shift));
                digest.update(value);
            }
        }
    }
}
