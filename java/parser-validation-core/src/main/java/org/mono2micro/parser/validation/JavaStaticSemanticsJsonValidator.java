package org.mono2micro.parser.validation;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.mono2micro.parser.contract.GeneratedSourceProvenanceManifest;
import org.mono2micro.parser.contract.GeneratedSourceProvenanceManifest.ProcessorArtifact;
import org.mono2micro.parser.contract.resolution.ExternalOrigin;
import org.mono2micro.parser.contract.resolution.FlatResolutionTargetCodec;
import org.mono2micro.parser.frontend.JavaStructuralRelationCandidate;
import org.mono2micro.parser.identity.IdentityKind;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.identity.SemanticKey;
import org.mono2micro.parser.representation.JavaAnnotationOccurrenceExtension;
import org.mono2micro.parser.representation.JavaStaticSemanticsExtension;
import org.mono2micro.parser.frontend.JavaInvocationProjectionPolicy;

/** Independent JSON-tree validator for java-static-semantics-extension-v1. */
public final class JavaStaticSemanticsJsonValidator {
    private static final String NAMESPACE = "org.mono2micro.java.staticsemantics";
    private static final Set<String> PAYLOAD_FIELDS = Set.of("annotation_targets", "base_analysis_id",
            "coverage_families", "declarations", "generated_source_provenance",
            "invocation_details", "native_candidate_universe", "profile_id", "requirement_refs",
            "schema_version", "source_file_id", "structural_relations");

    public ValidationReport validate(JsonNode bundle) {
        List<String> errors = new ArrayList<>();
        Map<String, JsonNode> files = byId(bundle.path("source_files"));
        Map<String, JsonNode> roots = byId(bundle.path("source_roots"));
        Map<String, List<JsonNode>> fileDecisions = decisionsBySubject(
                bundle.path("scope_decisions"), "SOURCE_FILE");
        Map<String, List<JsonNode>> rootDecisions = decisionsBySubject(
                bundle.path("scope_decisions"), "SOURCE_ROOT");
        Map<String, JsonNode> entityRecords = byId(bundle.path("entities"));
        Map<String, Long> entityIdCounts = new HashMap<>();
        bundle.path("entities").forEach(value ->
                entityIdCounts.merge(text(value, "id"), 1L, Long::sum));
        Set<String> baseEntities = entityRecords.keySet();
        Map<String, String> entityFiles = new HashMap<>();
        entityRecords.forEach((id, value) -> entityFiles.put(id, text(value, "file_id")));
        Map<String, JsonNode> baseTypes = new HashMap<>();
        for (JsonNode type : bundle.path("java_types"))
            baseTypes.put(text(type, "entity_id"), type);
        Map<String, JsonNode> baseSites = byId(bundle.path("invocation_sites"));
        Map<String, List<JsonNode>> declaredCalls = new HashMap<>();
        for (JsonNode relation : bundle.path("relations"))
            if ("INVOKES_DECLARED".equals(text(relation, "kind")))
                declaredCalls.computeIfAbsent(text(relation, "site_id"),
                        ignored -> new ArrayList<>()).add(relation);
        Set<String> baseDiagnostics = new HashSet<>();
        bundle.path("diagnostics").forEach(value ->
                baseDiagnostics.add(text(value, "diagnostic_id")));
        List<JsonNode> extensions = new ArrayList<>();
        List<JsonNode> annotationExtensions = new ArrayList<>();
        Map<String, JsonNode> annotationResolutions = new HashMap<>();
        for (JsonNode extension : bundle.path("extensions")) {
            if (NAMESPACE.equals(text(extension, "namespace"))) extensions.add(extension);
            if (JavaAnnotationOccurrenceExtension.NAMESPACE.equals(
                    text(extension, "namespace"))) {
                annotationExtensions.add(extension);
                for (JsonNode application : extension.path("payload").path("application_values"))
                    annotationResolutions.putIfAbsent(
                            text(application, "annotation_target_fact_id"),
                            application.path("type_resolution"));
            }
        }
        boolean active = false;
        for (JsonNode profile : bundle.path("analysis").path("active_profiles"))
            if (JavaStaticSemanticsExtension.PROFILE_ID.equals(profile.asText())) active = true;
        long parsedSourceFiles = files.values().stream()
                .filter(value -> !"NOT_ATTEMPTED".equals(text(value, "parse_status"))).count();
        if (active && extensions.size() != parsedSourceFiles)
            errors.add("Every parsed source file requires exactly one Java static-semantics extension");
        if (!active && !extensions.isEmpty())
            errors.add("Java static-semantics extensions require the validated profile to be active");
        AuthoritativeModuleVisibility.Graph visibility = moduleVisibility(bundle, errors);
        validateStaticFactIdUniqueness(extensions, errors);
        validateAnnotationValueConsistency(annotationExtensions, entityRecords, errors);
        for (JsonNode extension : extensions)
            validateExtension(extension, text(bundle.path("analysis"), "analysis_id"), files,
                    baseEntities, entityRecords, entityIdCounts, baseTypes, entityFiles,
                     baseSites, declaredCalls,
                     baseDiagnostics, annotationResolutions, roots, fileDecisions,
                     rootDecisions, visibility, errors);
        return new ValidationReport(errors);
    }

    private void validateExtension(JsonNode extension, String analysisId, Map<String, JsonNode> files,
                                   Set<String> baseEntities, Map<String, JsonNode> entityRecords,
                                   Map<String, Long> entityIdCounts,
                                   Map<String, JsonNode> baseTypes,
                                   Map<String, String> entityFiles,
                                   Map<String, JsonNode> baseSites,
                                    Map<String, List<JsonNode>> declaredCalls,
                                    Set<String> baseDiagnostics,
                                    Map<String, JsonNode> annotationResolutions,
                                    Map<String, JsonNode> roots,
                                    Map<String, List<JsonNode>> fileDecisions,
                                    Map<String, List<JsonNode>> rootDecisions,
                                    AuthoritativeModuleVisibility.Graph visibility,
                                    List<String> errors) {
        JsonNode payload = extension.path("payload");
        Set<String> fields = new HashSet<>();
        payload.fieldNames().forEachRemaining(fields::add);
        if (!fields.equals(PAYLOAD_FIELDS)) errors.add("Java extension payload does not use the exact v1 allowlist");
        String sourceId = text(payload, "source_file_id");
        JsonNode file = files.get(sourceId);
        if (file == null || extension.path("subjects").size() != 1
                || !sourceId.equals(extension.path("subjects").path(0).asText())) {
            errors.add("Java extension source/subject does not close to a base SourceFile"); return;
        }
        if (!"1.0.0".equals(text(extension, "version"))
                || !JavaStaticSemanticsExtension.PROFILE_ID.equals(text(extension, "profile_id"))
                || !extension.path("required_semantics").asBoolean()
                || !"ECLIPSE_JDT_AST_BINDING".equals(text(extension, "provenance"))
                || !analysisId.equals(text(payload, "base_analysis_id"))
                || !JavaStaticSemanticsExtension.SCHEMA_VERSION.equals(text(payload, "schema_version"))
                || !JavaStaticSemanticsExtension.PROFILE_ID.equals(text(payload, "profile_id")))
            errors.add("Java extension wrapper/base/profile/schema binding is invalid");
        SemanticKey wrapperKey = SemanticKey.of(IdentityKind.EXTENSION, Map.of(
                "analysis", analysisId, "file", sourceId,
                "schema", JavaStaticSemanticsExtension.SCHEMA_VERSION));
        if (!text(extension, "id").equals(new IdentityService().idFor(wrapperKey).value()))
            errors.add("Java extension ID is not recomputable");

        Map<String, JsonNode> declarationsById = byId(payload.path("declarations"));
        Set<String> declarationIds = declarationsById.keySet();
        Set<String> allDeclarations = new HashSet<>(baseEntities);
        allDeclarations.addAll(declarationIds);
        for (JsonNode fact : payload.path("declarations")) {
            if ("TYPE_PARAMETER".equals(text(fact, "kind"))) {
                JsonNode owner = entityRecords.get(text(fact, "owner_id"));
                if (fact.path("implicit").asBoolean() || nullableText(fact, "base_entity_id") != null
                        || !fact.path("name_span").isObject()
                        || !text(fact, "name").equals(text(fact, "exact_name_slice"))
                        || !text(fact, "declared_type_syntax").equals(text(fact, "exact_source_slice"))
                        || owner == null || !contains(owner.path("span"), fact.path("declaration_span")))
                    errors.add("Invalid owned type-parameter declaration: " + text(fact, "id"));
            } else if (nullableText(fact, "type_parameter_erasure") != null)
                errors.add("Erasure evidence belongs only to a type parameter: " + text(fact, "id"));
            String expectedBaseKind = declarationBaseKind(text(fact, "kind"));
            String baseId = nullableText(fact, "base_entity_id");
            JsonNode baseEntity = baseId == null ? null : entityRecords.get(baseId);
            if (baseId != null && baseEntity == null) {
                errors.add("Java declaration base reference is absent: " + text(fact, "id"));
            } else if (baseEntity != null) {
                if (expectedBaseKind == null || !expectedBaseKind.equals(text(baseEntity, "kind")))
                    errors.add("Java declaration base reference has the wrong entity kind: "
                            + text(fact, "id"));
                if (!sourceId.equals(text(baseEntity, "file_id")))
                    errors.add("Java declaration base reference is outside its extension file: "
                            + text(fact, "id"));
                if (!Objects.equals(nullableText(baseEntity, "owner_id"),
                        nullableText(fact, "owner_id")))
                    errors.add("Java declaration base owner disagrees with its extension detail: "
                            + text(fact, "id"));
            } else if (expectedBaseKind != null) {
                errors.add("Java declaration detail lacks its base entity: " + text(fact, "id"));
            }
            if (fact.has("owner_id") && !allDeclarations.contains(text(fact, "owner_id")))
                errors.add("Java declaration owner reference is absent: " + text(fact, "id"));
            JsonNode baseOwner = entityRecords.get(nullableText(fact, "owner_id"));
            if (baseOwner != null && !sourceId.equals(text(baseOwner, "file_id")))
                errors.add("Java declaration owner is outside its extension file: " + text(fact, "id"));
            String ownerId = nullableText(fact, "owner_id");
            String ownerKind = declarationOwnerKind(ownerId, entityRecords, declarationsById);
            if (!legalDeclarationOwner(text(fact, "kind"), ownerId, ownerKind))
                errors.add("Java declaration kind has an illegal owner kind/null shape: "
                        + text(fact, "id"));
            verifySlice(file, fact.path("declaration_span"), fact.path("exact_source_slice"),
                    text(fact, "id"), errors);
            verifySlice(file, fact.path("name_span"), fact.path("exact_name_slice"),
                    text(fact, "id") + " name", errors);
            if (!declarationId(text(file, "semantic_key"), fact).equals(text(fact, "id")))
                errors.add("Java declaration ID is not recomputable: " + text(fact, "id"));
        }
        validateTypeProjection(sourceId, payload.path("declarations"),
                payload.path("native_candidate_universe"), baseTypes, entityFiles, errors);
        for (JsonNode fact : payload.path("structural_relations")) {
            String expectedTargetKind = relationTargetKind(text(fact, "kind"));
            if (expectedTargetKind == null)
                errors.add("Unknown JPR-REL-004 kind: " + text(fact, "kind"));
            if (!allDeclarations.contains(text(fact, "source_declaration_id")))
                errors.add("Java relation source reference is absent: " + text(fact, "id"));
            if (entityFiles.containsKey(text(fact, "source_declaration_id"))
                    && !sourceId.equals(entityFiles.get(text(fact, "source_declaration_id"))))
                errors.add("Java relation source declaration is outside its extension file: "
                        + text(fact, "id"));
            fact.path("diagnostic_ids").forEach(value -> {
                if (!baseDiagnostics.contains(value.asText()))
                    errors.add("Java relation diagnostic reference is absent: " + value.asText());
            });
            JsonNode parameterTarget = declarationsById.get(nullableText(fact, "resolved_target"));
            if (parameterTarget != null && "TYPE_PARAMETER".equals(text(parameterTarget, "kind"))) {
                validateTypeParameterReference(fact, parameterTarget, declarationsById, entityRecords,
                        files, roots, fileDecisions, rootDecisions, errors);
            } else validateFlatResolution(text(fact, "id"), text(fact, "resolution_status"),
                    nullableText(fact, "resolved_target"),
                    expectedTargetKind,
                    text(fact, "terminal"), fact.path("diagnostic_ids").size(),
                    entityRecords, entityIdCounts, files, roots, fileDecisions,
                    rootDecisions, visibility, sourceId, errors);
            verifySlice(file, fact.path("span"), fact.path("exact_source_slice"), text(fact, "id"), errors);
            SemanticKey key = SemanticKey.of(IdentityKind.RELATION, Map.of(
                    "extension", JavaStaticSemanticsExtension.SCHEMA_VERSION,
                    "kind", text(fact, "kind"), "requested", text(fact, "requested_target"),
                    "source", text(fact, "source_declaration_id"), "span", spanKey(fact.path("span"))));
            verifyIdentity(fact, key, "Java relation", errors);
        }
        for (JsonNode fact : payload.path("annotation_targets")) {
            JsonNode targetDeclaration = declarationsById.get(text(fact, "target_id"));
            if (targetDeclaration == null) {
                errors.add("Java annotation extension target is absent: " + text(fact, "id"));
            } else if (!text(fact, "target_kind").equals(text(targetDeclaration, "kind"))) {
                errors.add("Java annotation target kind disagrees with its declaration: "
                        + text(fact, "id"));
            }
            JsonNode annotationResolution = annotationResolutions.get(text(fact, "id"));
            JsonNode diagnosticIds = annotationResolution == null
                    ? com.fasterxml.jackson.databind.node.MissingNode.getInstance()
                    : annotationResolution.path("diagnostic_ids");
            diagnosticIds.forEach(value -> {
                if (!baseDiagnostics.contains(value.asText()))
                    errors.add("Java annotation diagnostic reference is absent: " + value.asText());
            });
            validateFlatResolution(text(fact, "id"), text(fact, "resolution_status"),
                    nullableText(fact, "resolved_target"), "TYPE", text(fact, "terminal"),
                    diagnosticIds.size(), entityRecords, entityIdCounts, files, roots,
                    fileDecisions, rootDecisions, visibility, sourceId, errors);
            verifySlice(file, fact.path("span"), fact.path("exact_source_slice"), text(fact, "id"), errors);
            SemanticKey key = SemanticKey.of(IdentityKind.ANNOTATION_FACT, Map.of(
                    "extension", JavaStaticSemanticsExtension.SCHEMA_VERSION,
                    "span", spanKey(fact.path("span")), "target", text(fact, "target_id"),
                    "type", text(fact, "annotation_type")));
            verifyIdentity(fact, key, "Java annotation", errors);
        }
        for (JsonNode fact : payload.path("invocation_details")) {
            JsonNode site = baseSites.get(text(fact, "base_invocation_site_id"));
            if (site == null) {
                errors.add("Java invocation detail base site is absent: " + text(fact, "id"));
            } else {
                if (!sourceId.equals(text(site, "file_id")))
                    errors.add("Java invocation detail base site is outside its extension file: "
                            + text(fact, "id"));
                JsonNode caller = entityRecords.get(text(site, "caller_id"));
                if (caller == null || !sourceId.equals(text(caller, "file_id")))
                    errors.add("Java invocation detail caller is outside its extension file: "
                            + text(fact, "id"));
            }
            verifySlice(file, fact.path("constructed_type_span"), fact.path("exact_type_slice"),
                    text(fact, "id"), errors);
            SemanticKey key = SemanticKey.of(IdentityKind.EXTENSION, Map.of(
                    "base-site", text(fact, "base_invocation_site_id"),
                    "exact-kind", text(fact, "exact_kind"),
                    "extension", JavaStaticSemanticsExtension.SCHEMA_VERSION));
            verifyIdentity(fact, key, "Java invocation detail", errors);
        }
        validateInvocationProjection(sourceId, payload.path("invocation_details"),
                payload.path("structural_relations"), baseSites, declaredCalls, errors);
        validateCoverage(payload, errors);
        validateGeneratedSourceProvenance(payload.path("generated_source_provenance"), errors);
        JsonNode provenance = payload.path("generated_source_provenance");
        provenance.path("expected_unmaterialized_targets").forEach(target -> {
            boolean linked = false;
            for (JsonNode relation : payload.path("structural_relations")) {
                if (target.asText().equals(text(relation, "requested_target"))
                        && !relation.path("diagnostic_ids").isEmpty()) linked = true;
            }
            if (!linked) errors.add("Generated member gap is not linked to a relation: "
                    + target.asText());
        });
    }

    private void validateInvocationProjection(
            String sourceId, JsonNode details, JsonNode structuralRelations,
            Map<String, JsonNode> sites, Map<String, List<JsonNode>> declaredCalls,
            List<String> errors) {
        Set<String> sourceSites = new HashSet<>();
        sites.values().stream().filter(value -> sourceId.equals(text(value, "file_id")))
                .forEach(value -> sourceSites.add(text(value, "id")));
        Set<String> detailSites = new HashSet<>();
        for (JsonNode detail : details) {
            String siteId = text(detail, "base_invocation_site_id");
            if (!detailSites.add(siteId))
                errors.add("Duplicate Java invocation detail for site: " + siteId);
            JsonNode site = sites.get(siteId);
            if (site == null) continue;
            long calls = declaredCalls.getOrDefault(siteId, List.of()).size();
            long references = 0;
            for (JsonNode relation : structuralRelations)
                if ("REFERENCES_EXECUTABLE".equals(text(relation, "kind"))
                        && text(relation, "source_declaration_id").equals(text(site, "caller_id"))
                        && spanKey(relation.path("span")).equals(spanKey(site.path("span"))))
                    references++;
            String exactKind = text(detail, "exact_kind");
            if (!JavaInvocationProjectionPolicy.isSupported(exactKind))
                errors.add("Unsupported Java invocation exact kind: " + exactKind);
            else if (!JavaInvocationProjectionPolicy.baseKind(exactKind).name()
                    .equals(text(site, "kind")))
                errors.add("Java invocation base/exact vocabulary mismatch: " + siteId);
            else if (JavaInvocationProjectionPolicy.isExecutableReference(exactKind)) {
                if (!"METHOD_REFERENCE".equals(text(site, "kind")) || calls != 0 || references != 1)
                    errors.add("Executable reference call/structural projection mismatch: " + siteId);
            } else if ("METHOD_REFERENCE".equals(text(site, "kind"))
                    || calls != 1 || references != 0) {
                errors.add("Executed call/reference projection mismatch: " + siteId);
            }
        }
        if (!sourceSites.equals(detailSites))
            errors.add("Java invocation detail/site projection is not one-to-one for " + sourceId);
    }

    private void validateTypeProjection(
            String sourceId, JsonNode declarations, JsonNode nativeCandidates,
            Map<String, JsonNode> types,
            Map<String, String> entityFiles, List<String> errors) {
        Set<String> sourceTypes = new HashSet<>();
        types.keySet().stream().filter(id -> sourceId.equals(entityFiles.get(id)))
                .forEach(sourceTypes::add);
        Map<String, List<JsonNode>> details = new HashMap<>();
        for (JsonNode declaration : declarations)
            if ("TYPE_DETAIL".equals(text(declaration, "kind")))
                details.computeIfAbsent(text(declaration, "base_entity_id"),
                        ignored -> new ArrayList<>()).add(declaration);
        for (String typeId : sourceTypes) {
            List<JsonNode> matches = details.getOrDefault(typeId, List.of());
            if (matches.size() != 1) {
                errors.add("Base Java type must have exactly one TYPE_DETAIL: " + typeId);
                continue;
            }
            if (!normalized(types.get(typeId).path("modifiers")).equals(
                    normalized(matches.get(0).path("modifiers"))))
                errors.add("Base Java type/TYPE_DETAIL modifier mismatch: " + typeId);
        }
        details.keySet().stream().filter(id -> id.isBlank() || !sourceTypes.contains(id))
                .forEach(id -> errors.add("TYPE_DETAIL does not bind a Java type in its source: " + id));
    }

    private Set<String> normalized(JsonNode modifiers) {
        Set<String> result = new HashSet<>();
        modifiers.forEach(value -> result.add(value.asText().toUpperCase(Locale.ROOT)));
        return Set.copyOf(result);
    }

    private void validateTypeParameterReference(JsonNode fact, JsonNode parameter,
            Map<String, JsonNode> declarations, Map<String, JsonNode> entities,
            Map<String, JsonNode> files, Map<String, JsonNode> roots,
            Map<String, List<JsonNode>> fileDecisions, Map<String, List<JsonNode>> rootDecisions,
            List<String> errors) {
        JsonNode owner = entities.get(text(parameter, "owner_id"));
        boolean valid = "TYPE".equals(relationTargetKind(text(fact, "kind")))
                && "RESOLVED_LOCAL".equals(text(fact, "resolution_status"))
                && "EMITTED".equals(text(fact, "terminal"))
                && text(parameter, "name").equals(text(fact, "requested_target"))
                && owner != null && contains(owner.path("span"), fact.path("span"))
                && admittedLocal(owner, files, roots, fileDecisions, rootDecisions);
        if (valid) for (var other : declarations.values()) {
            var otherOwner = entities.get(text(other, "owner_id"));
            if ("TYPE_PARAMETER".equals(text(other, "kind")) && text(other, "name").equals(text(parameter, "name"))
                    && !text(other, "id").equals(text(parameter, "id")) && otherOwner != null
                    && contains(otherOwner.path("span"), fact.path("span"))
                    && contains(owner.path("span"), otherOwner.path("span"))) valid = false;
        }
        if (!valid) errors.add("Java type-parameter target has wrong kind, name, status or lexical owner: " + text(fact, "id"));
    }

    private static boolean contains(JsonNode owner, JsonNode occurrence) {
        return owner.isObject() && occurrence.isObject()
                && owner.path("file_id").asText().equals(occurrence.path("file_id").asText())
                && owner.path("start_utf8_byte").asLong() <= occurrence.path("start_utf8_byte").asLong()
                && owner.path("end_utf8_byte").asLong() >= occurrence.path("end_utf8_byte").asLong();
    }

    private void validateFlatResolution(
            String factId, String status, String target, String expectedKind, String terminal,
            int diagnosticCount, Map<String, JsonNode> entities,
            Map<String, Long> entityIdCounts, Map<String, JsonNode> files,
            Map<String, JsonNode> roots, Map<String, List<JsonNode>> fileDecisions,
            Map<String, List<JsonNode>> rootDecisions,
            AuthoritativeModuleVisibility.Graph visibility, String sourceFileId,
            List<String> errors) {
        String expectedTerminal;
        try {
            expectedTerminal = switch (org.mono2micro.parser.contract.resolution.ResolutionStatus
                    .valueOf(status)) {
                case RESOLVED_LOCAL, NOT_APPLICABLE -> "EMITTED";
                case RESOLVED_PROJECT_EXCLUDED, RESOLVED_EXTERNAL -> "EXTERNAL_TERMINAL";
                case RECOVERED_PARTIAL, UNRESOLVED -> "UNRESOLVED_TERMINAL";
                case AMBIGUOUS -> "AMBIGUOUS_TERMINAL";
                case EXCLUDED -> "SKIPPED_BY_POLICY";
                case NOT_ATTEMPTED, FAILED -> "UNSUPPORTED_TERMINAL";
            };
        } catch (RuntimeException invalid) {
            errors.add("Java extension resolution status is unknown: " + factId);
            return;
        }
        if (!expectedTerminal.equals(terminal))
            errors.add("Java extension resolution terminal/status mismatch: " + factId);
        boolean present = target != null;
        if (Set.of("RECOVERED_PARTIAL", "AMBIGUOUS", "UNRESOLVED", "NOT_ATTEMPTED", "FAILED")
                .contains(status) && diagnosticCount == 0)
            errors.add("Java extension incomplete resolution lacks a diagnostic: " + factId);
        switch (status) {
            case "RESOLVED_LOCAL" -> {
                JsonNode entity = present ? entities.get(target) : null;
                if (entity == null || entityIdCounts.getOrDefault(target, 0L) != 1L)
                    errors.add("Java extension local target is absent or non-unique: " + factId);
                else {
                    if (expectedKind != null && !expectedKind.equals(text(entity, "kind")))
                        errors.add("Java extension local target has the wrong entity kind: " + factId);
                    if (!admittedLocal(entity, files, roots, fileDecisions, rootDecisions))
                        errors.add("Java extension local target is outside admitted scope: " + factId);
                    if (visibility == null || !visibility.visible(
                            sourceFileId, text(entity, "file_id")))
                        errors.add("Java extension local target is not visible from its source module: "
                                + factId);
                }
            }
            case "RESOLVED_EXTERNAL" -> {
                var decoded = FlatResolutionTargetCodec.decodeExternal(target);
                if (decoded.isEmpty()
                        || !ExternalOrigin.isPublishable(decoded.get().origin()))
                    errors.add("Java extension external target is malformed or unattributed: " + factId);
                else if (entities.containsKey(decoded.get().externalId()))
                    errors.add("Java extension external target collides with a local entity: " + factId);
            }
            case "RESOLVED_PROJECT_EXCLUDED" -> {
                var decoded = FlatResolutionTargetCodec.decodeProjectExcluded(target);
                if (decoded.isEmpty()) {
                    errors.add("Java extension project-excluded target lacks verifiable "
                            + "scope_root evidence: " + factId);
                } else {
                    var excluded = decoded.get();
                    if (!excludedTargetKind(excluded.stableId(), expectedKind))
                        errors.add("Java extension project-excluded target has the wrong entity "
                                + "kind: " + factId);
                    if (entities.containsKey(excluded.stableId()))
                        errors.add("Java extension project-excluded target is present in local scope: "
                                + factId);
                    JsonNode root = roots.get(excluded.scopeRootId());
                    if (root == null)
                        errors.add("Java extension project-excluded scope_root is unknown: " + factId);
                    else if (!"EXCLUDED".equals(text(root, "inclusion_state")))
                        errors.add("Java extension project-excluded scope_root is not EXCLUDED: "
                                + factId);
                    List<JsonNode> decisions = rootDecisions.getOrDefault(
                            excluded.scopeRootId(), List.of());
                    if (decisions.size() != 1 || !"EXCLUDED".equals(
                            text(decisions.getFirst(), "inclusion_state")))
                        errors.add("Java extension project-excluded scope_root lacks exactly one "
                                + "EXCLUDED scope decision: " + factId);
                }
            }
            case "RECOVERED_PARTIAL" -> {
                if (present) validateRecoveredPartialTarget(factId, target, expectedKind,
                        entities, entityIdCounts, files, roots, fileDecisions, rootDecisions,
                        visibility, sourceFileId, errors);
            }
            case "AMBIGUOUS" -> {
                if (present)
                    errors.add("Java extension ambiguous status carries a singular target: "
                            + factId);
            }
            default -> {
                if (present)
                    errors.add("Java extension non-resolved status carries a target: " + factId);
            }
        }
    }

    private void validateRecoveredPartialTarget(
            String factId, String target, String expectedKind,
            Map<String, JsonNode> entities, Map<String, Long> entityIdCounts,
            Map<String, JsonNode> files, Map<String, JsonNode> roots,
            Map<String, List<JsonNode>> fileDecisions,
            Map<String, List<JsonNode>> rootDecisions,
            AuthoritativeModuleVisibility.Graph visibility, String sourceFileId,
            List<String> errors) {
        var external = FlatResolutionTargetCodec.decodeExternal(target);
        if (external.isPresent()) {
            if (!ExternalOrigin.isPublishable(external.get().origin()))
                errors.add("Java extension recovered-partial external target is unattributed: "
                        + factId);
            else if (entities.containsKey(external.get().externalId()))
                errors.add("Java extension recovered-partial external target collides with a "
                        + "local entity: " + factId);
            return;
        }
        var excluded = FlatResolutionTargetCodec.decodeProjectExcluded(target);
        if (excluded.isPresent()) {
            var value = excluded.get();
            if (!excludedTargetKind(value.stableId(), expectedKind))
                errors.add("Java extension recovered-partial project-excluded target has the "
                        + "wrong entity kind: " + factId);
            if (entities.containsKey(value.stableId()))
                errors.add("Java extension recovered-partial project-excluded target is present "
                        + "in local scope: " + factId);
            JsonNode root = roots.get(value.scopeRootId());
            if (root == null)
                errors.add("Java extension recovered-partial project-excluded scope_root is "
                        + "unknown: " + factId);
            else if (!"EXCLUDED".equals(text(root, "inclusion_state")))
                errors.add("Java extension recovered-partial project-excluded scope_root is not "
                        + "EXCLUDED: " + factId);
            List<JsonNode> decisions = rootDecisions.getOrDefault(value.scopeRootId(), List.of());
            if (decisions.size() != 1 || !"EXCLUDED".equals(
                    text(decisions.getFirst(), "inclusion_state")))
                errors.add("Java extension recovered-partial project-excluded scope_root lacks "
                        + "exactly one EXCLUDED scope decision: " + factId);
            return;
        }
        if (!target.matches("[a-z][a-z0-9_-]*:[0-9a-f]{64}")) {
            errors.add("Java extension recovered-partial target is malformed: " + factId);
            return;
        }
        if (!excludedTargetKind(target, expectedKind)) {
            errors.add("Java extension recovered-partial local target has the wrong entity kind: "
                    + factId);
            return;
        }
        JsonNode entity = entities.get(target);
        if (entity == null || entityIdCounts.getOrDefault(target, 0L) != 1L) {
            errors.add("Java extension recovered-partial local target is absent or non-unique: "
                    + factId);
        } else {
            if (expectedKind != null && !expectedKind.equals(text(entity, "kind")))
                errors.add("Java extension recovered-partial local target has the wrong entity "
                        + "kind: " + factId);
            if (!admittedLocal(entity, files, roots, fileDecisions, rootDecisions))
                errors.add("Java extension recovered-partial local target is outside admitted "
                        + "scope: " + factId);
            if (visibility == null || !visibility.visible(
                    sourceFileId, text(entity, "file_id")))
                errors.add("Java extension recovered-partial local target is not visible from "
                        + "its source module: " + factId);
        }
    }

    private boolean isAttributedExternalTarget(String target) {
        return FlatResolutionTargetCodec.decodeExternal(target)
                .map(value -> ExternalOrigin.isPublishable(value.origin()))
                .orElse(false);
    }

    private boolean excludedTargetKind(String stableId, String expectedKind) {
        if (expectedKind == null) return true;
        return switch (expectedKind) {
            case "TYPE" -> stableId.startsWith("type:");
            case "EXECUTABLE" -> stableId.startsWith("exec:");
            case "FIELD" -> stableId.startsWith("field:");
            default -> false;
        };
    }

    private boolean admittedLocal(
            JsonNode entity, Map<String, JsonNode> files, Map<String, JsonNode> roots,
            Map<String, List<JsonNode>> fileDecisions,
            Map<String, List<JsonNode>> rootDecisions) {
        if (!"INCLUDED".equals(text(entity, "inclusion_state"))) return false;
        JsonNode file = files.get(text(entity, "file_id"));
        if (file == null || !"INCLUDED".equals(text(file, "inclusion_state"))) return false;
        JsonNode root = roots.get(text(file, "source_root_id"));
        if (root == null || !"INCLUDED".equals(text(root, "inclusion_state"))) return false;
        List<JsonNode> decisions = fileDecisions.getOrDefault(text(file, "id"), List.of());
        if (decisions.size() != 1
                || !"INCLUDED".equals(text(decisions.getFirst(), "inclusion_state"))) return false;
        List<JsonNode> rootScope = rootDecisions.getOrDefault(
                text(root, "id"), List.of());
        return rootScope.size() == 1
                && "INCLUDED".equals(text(rootScope.getFirst(), "inclusion_state"));
    }

    private AuthoritativeModuleVisibility.Graph moduleVisibility(
            JsonNode bundle, List<String> errors) {
        Map<String, String> modulePaths = new HashMap<>();
        Map<String, List<String>> dependencyEdges = new HashMap<>();
        for (JsonNode unit : bundle.path("build_units")) {
            String id = text(unit, "id");
            modulePaths.put(id, text(unit, "module_path"));
            List<String> edges = new ArrayList<>();
            JsonNode values = unit.get("dependency_edges");
            if (values == null || !values.isArray()) {
                errors.add("BuildUnit dependency_edges must be an explicit array: " + id);
            } else {
                values.forEach(value -> {
                    if (!value.isTextual())
                        errors.add("BuildUnit dependency edge must be textual: " + id);
                    else edges.add(value.textValue());
                });
            }
            dependencyEdges.put(id, List.copyOf(edges));
        }
        Map<String, String> rootModules = new HashMap<>();
        bundle.path("source_roots").forEach(root ->
                rootModules.put(text(root, "id"), text(root, "build_unit_id")));
        Map<String, String> fileRoots = new HashMap<>();
        bundle.path("source_files").forEach(file ->
                fileRoots.put(text(file, "id"), text(file, "source_root_id")));
        try {
            return AuthoritativeModuleVisibility.fromCanonical(
                    modulePaths, dependencyEdges, rootModules, fileRoots);
        } catch (IllegalArgumentException invalid) {
            errors.add("Canonical module visibility is invalid: " + invalid.getMessage());
            return null;
        }
    }

    private void validateCoverage(JsonNode payload, List<String> errors) {
        Map<String, List<String>> terminals = new HashMap<>();
        JavaStructuralRelationCandidate.ACTIVE_KINDS.forEach(kind ->
                terminals.put("relation." + kind, new ArrayList<>()));
        for (JsonNode value : payload.path("declarations")) terminals.computeIfAbsent(
                "declaration." + text(value, "kind"), ignored -> new ArrayList<>()).add("EMITTED");
        for (JsonNode value : payload.path("structural_relations")) terminals.computeIfAbsent(
                "relation." + text(value, "kind"), ignored -> new ArrayList<>())
                .add(text(value, "terminal"));
        List<String> annotations = new ArrayList<>();
        for (JsonNode value : payload.path("annotation_targets")) annotations.add(text(value, "terminal"));
        terminals.put("annotation.target", annotations);
        List<String> invocations = new ArrayList<>();
        payload.path("invocation_details").forEach(value -> invocations.add("EMITTED"));
        terminals.put("invocation.detail", invocations);
        Map<String, JsonNode> asserted = new HashMap<>();
        payload.path("coverage_families").forEach(value -> asserted.put(text(value, "family"), value));
        Map<String, Long> nativeCounts = new HashMap<>();
        Set<String> nativeFingerprints = new HashSet<>();
        for (JsonNode candidate : payload.path("native_candidate_universe")) {
            String fingerprint = text(candidate, "candidate_sha256");
            if (!fingerprint.matches("[0-9a-f]{64}") || !nativeFingerprints.add(fingerprint))
                errors.add("Java native candidate fingerprint is invalid or duplicated");
            nativeCounts.merge(text(candidate, "family"), 1L, Long::sum);
        }
        Set<String> families = new HashSet<>(terminals.keySet());
        families.addAll(nativeCounts.keySet());
        if (!asserted.keySet().equals(families)) {
            errors.add("Java extension coverage family set is incomplete or unknown"); return;
        }
        families.forEach(family -> {
            List<String> values = terminals.getOrDefault(family, List.of());
            JsonNode value = asserted.get(family);
            Map<String, Long> counts = new HashMap<>();
            for (String terminal : values) counts.merge(terminal, 1L, Long::sum);
            long observed = nativeCounts.getOrDefault(family, 0L);
            long terminalCount = values.size();
            boolean equal = value.path("observed_native").asLong(-1) == observed
                    && value.path("emitted").asLong(-1) == counts.getOrDefault("EMITTED", 0L)
                    && value.path("dropped_explicit").asLong(-1) == counts.getOrDefault("DROPPED_EXPLICIT", 0L)
                    && value.path("skipped_by_policy").asLong(-1) == counts.getOrDefault("SKIPPED_BY_POLICY", 0L)
                    && value.path("unresolved_terminal").asLong(-1) == counts.getOrDefault("UNRESOLVED_TERMINAL", 0L)
                    && value.path("ambiguous_terminal").asLong(-1) == counts.getOrDefault("AMBIGUOUS_TERMINAL", 0L)
                    && value.path("external_terminal").asLong(-1) == counts.getOrDefault("EXTERNAL_TERMINAL", 0L)
                    && value.path("unsupported_terminal").asLong(-1) == counts.getOrDefault("UNSUPPORTED_TERMINAL", 0L)
                    && value.path("unobservable").asLong(-1) == counts.getOrDefault("UNOBSERVABLE", 0L)
                    && value.path("terminal_count").asLong(-1) == terminalCount
                    && value.path("silent_loss").asLong(-1) == observed - terminalCount;
            if (!equal) errors.add("Java extension coverage family is not independently derived: " + family);
        });
    }

    private String declarationBaseKind(String declarationKind) {
        return switch (declarationKind) {
            case "TYPE_DETAIL" -> "TYPE";
            case "EXECUTABLE_DETAIL" -> "EXECUTABLE";
            case "FIELD_DETAIL" -> "FIELD";
            default -> null;
        };
    }

    private String declarationOwnerKind(
            String ownerId, Map<String, JsonNode> entities,
            Map<String, JsonNode> declarations) {
        if (ownerId == null) return null;
        JsonNode entity = entities.get(ownerId);
        if (entity != null) return text(entity, "kind");
        JsonNode declaration = declarations.get(ownerId);
        return declaration == null ? null : text(declaration, "kind");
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

    private String relationTargetKind(String relationKind) {
        if (!JavaStructuralRelationCandidate.ACTIVE_KINDS.contains(relationKind)) return null;
        return "REFERENCES_EXECUTABLE".equals(relationKind) ? "EXECUTABLE" : "TYPE";
    }

    private Map<String, List<JsonNode>> decisionsBySubject(JsonNode values, String subjectKind) {
        Map<String, List<JsonNode>> result = new HashMap<>();
        for (JsonNode value : values) {
            if (!subjectKind.equals(text(value, "subject_kind"))) continue;
            result.computeIfAbsent(text(value, "subject_id"), ignored -> new ArrayList<>())
                    .add(value);
        }
        return result;
    }

    private void validateStaticFactIdUniqueness(
            List<JsonNode> extensions, List<String> errors) {
        Map<String, Long> counts = new HashMap<>();
        for (JsonNode extension : extensions) {
            JsonNode payload = extension.path("payload");
            for (String family : List.of("declarations", "structural_relations",
                    "annotation_targets", "invocation_details")) {
                payload.path(family).forEach(value ->
                        counts.merge(text(value, "id"), 1L, Long::sum));
            }
        }
        counts.entrySet().stream().filter(value -> value.getValue() != 1L)
                .map(Map.Entry::getKey).sorted().forEach(id ->
                        errors.add("Java static-semantics fact ID is non-unique across families: " + id));
    }

    private void validateAnnotationValueConsistency(
            List<JsonNode> annotationExtensions, Map<String, JsonNode> entities,
            List<String> errors) {
        for (JsonNode extension : annotationExtensions) {
            JsonNode payload = extension.path("payload");
            for (JsonNode application : payload.path("application_values")) {
                for (JsonNode value : application.path("member_values")) {
                    validateAnnotationValueConsistency(value, entities,
                            "Annotation application value " + text(application, "id") + "/"
                                    + text(value, "member_name"), errors);
                }
            }
            for (JsonNode defaultValue : payload.path("default_values")) {
                JsonNode value = defaultValue.path("value");
                validateAnnotationValueConsistency(value, entities,
                        "Annotation default value " + text(defaultValue, "id") + "/"
                                + text(value, "member_name"), errors);
            }
        }
    }

    private void validateAnnotationValueConsistency(
            JsonNode value, Map<String, JsonNode> entities,
            String label, List<String> errors) {
        JsonNode normalized = value.path("normalized_value");
        JsonNode expected = switch (text(normalized, "kind")) {
            case "CLASS_LITERAL" -> normalized.path("type_reference");
            case "CONSTANT" -> normalized.path("constant_reference");
            case "ENUM_CONSTANT" -> normalized.path("enum_type");
            case "NESTED_ANNOTATION" -> normalized.path("annotation_type");
            default -> com.fasterxml.jackson.databind.node.MissingNode.getInstance();
        };
        JsonNode actual = value.path("resolution").path("target");
        if (!expected.isMissingNode() && !expected.isNull()
                && !actual.isMissingNode() && !actual.isNull()) {
            boolean consistent = "ENUM_CONSTANT".equals(text(normalized, "kind"))
                    ? enumResolutionConsistent(actual, normalized, entities)
                    : actual.equals(expected);
            if (!consistent)
                errors.add(label + " resolution target disagrees with its normalized reference");
        }
        if ("NESTED_ANNOTATION".equals(text(normalized, "kind"))) {
            for (JsonNode member : normalized.path("member_values")) {
                validateAnnotationValueConsistency(member, entities,
                        label + "/" + text(member, "member_name"), errors);
            }
        }
    }

    private boolean enumResolutionConsistent(
            JsonNode actual, JsonNode normalized, Map<String, JsonNode> entities) {
        JsonNode enumType = normalized.path("enum_type");
        boolean actualLocal = "LOCAL".equals(text(actual, "reference_kind"));
        boolean enumTypeLocal = "LOCAL".equals(text(enumType, "reference_kind"));
        if (actualLocal || enumTypeLocal) {
            if (!actualLocal || !enumTypeLocal) return false;
            String enumTypeId = text(enumType, "stable_id");
            String actualId = text(actual, "stable_id");
            JsonNode canonicalEnumType = entities.get(enumTypeId);
            if (canonicalEnumType == null || !"TYPE".equals(text(canonicalEnumType, "kind")))
                return false;
            if (Objects.equals(actualId, enumTypeId)) return true;
            JsonNode canonicalConstant = entities.get(actualId);
            return canonicalConstant != null && "FIELD".equals(text(canonicalConstant, "kind"))
                    && Objects.equals(enumTypeId, text(canonicalConstant, "owner_id"))
                    && Objects.equals(text(normalized, "constant_name"),
                    text(canonicalConstant, "name"));
        }
        if (actual.equals(enumType)) return true;
        if (!compatibleNonLocalEnumReferences(actual, enumType)) return false;
        String actualDescriptor = nullableText(actual, "descriptor");
        String enumDescriptor = nullableText(enumType, "descriptor");
        return actualDescriptor != null && enumDescriptor != null
                && actualDescriptor.equals(enumDescriptor + "." + text(normalized, "constant_name"));
    }

    private boolean compatibleNonLocalEnumReferences(JsonNode actual, JsonNode enumType) {
        String actualKind = text(actual, "reference_kind");
        String enumTypeKind = text(enumType, "reference_kind");
        if ("EXTERNAL".equals(actualKind) && "EXTERNAL".equals(enumTypeKind))
            return Objects.equals(text(actual, "origin"), text(enumType, "origin"));
        if ("PROJECT_EXCLUDED".equals(actualKind)
                && "PROJECT_EXCLUDED".equals(enumTypeKind))
            return Objects.equals(text(actual, "scope_root_id"),
                    text(enumType, "scope_root_id"));
        return false;
    }

    private void validateGeneratedSourceProvenance(JsonNode value, List<String> errors) {
        try {
            List<ProcessorArtifact> processors = new ArrayList<>();
            for (JsonNode processor : value.path("processor_artifacts")) {
                List<String> classes = new ArrayList<>();
                processor.path("processor_classes").forEach(child -> classes.add(child.asText()));
                processors.add(new ProcessorArtifact(text(processor, "artifact_origin"), classes));
            }
            List<String> generatedPaths = new ArrayList<>();
            value.path("observed_generated_java_paths").forEach(
                    child -> generatedPaths.add(child.asText()));
            List<String> generatedRoots = new ArrayList<>();
            value.path("generated_source_roots").forEach(
                    child -> generatedRoots.add(child.asText()));
            GeneratedSourceProvenanceManifest derived =
                    GeneratedSourceProvenanceManifest.of(processors, generatedRoots, generatedPaths);
            boolean hasProcessors = !processors.isEmpty();
            boolean diagnostic = value.has("diagnostic_code")
                    && "M2M-GENERATED-SOURCE-GAP".equals(text(value, "diagnostic_code"));
            if (!derived.contractVersion().equals(text(value, "contract_version"))
                    || !derived.generatedJavaAdmissionPolicy().equals(
                    text(value, "generated_java_admission_policy"))
                    || value.path("annotation_processor_execution").asBoolean(true)
                    || !derived.completenessState().equals(text(value, "completeness_state"))
                    || !derived.provenanceSha256().equals(text(value, "provenance_sha256"))
                    || value.path("observed_generated_java_count").asInt(-1)
                    != generatedPaths.size()
                    || value.path("expected_unmaterialized_generated_member_count").asInt(-1)
                    != value.path("expected_unmaterialized_targets").size()
                    || hasProcessors != diagnostic
                    || (!hasProcessors && !value.path("expected_unmaterialized_targets").isEmpty()))
                throw new IllegalArgumentException("generated-source provenance differs");
        } catch (RuntimeException invalid) {
            errors.add("Java generated-source provenance is not derived or fail-closed");
        }
    }

    private String declarationId(String fileKey, JsonNode fact) {
        IdentityKind kind = switch (text(fact, "kind")) {
            case "PARAMETER" -> IdentityKind.PARAMETER;
            case "INITIALIZER" -> IdentityKind.INITIALIZER;
            case "RECORD_COMPONENT" -> IdentityKind.RECORD_COMPONENT;
            case "LOCAL" -> IdentityKind.LOCAL_DECLARATION;
            case "TYPE_USE" -> IdentityKind.TYPE_USE;
            case "PACKAGE" -> IdentityKind.PACKAGE;
            default -> IdentityKind.EXTENSION;
        };
        String owner = fact.has("owner_id") ? text(fact, "owner_id") : "<file>";
        SemanticKey key = SemanticKey.of(kind, Map.of("file", fileKey, "kind", text(fact, "kind"),
                "name", text(fact, "name"), "owner", owner,
                "ordinal", fact.path("source_order_ordinal").asText(),
                "span", fact.has("declaration_span") ? spanKey(fact.path("declaration_span")) : "<implicit>"));
        return text(fact, "semantic_key").equals(key.canonicalString())
                ? new IdentityService().idFor(key).value() : "<semantic-key-mismatch>";
    }

    private void verifyIdentity(JsonNode fact, SemanticKey key, String label, List<String> errors) {
        if (!text(fact, "semantic_key").equals(key.canonicalString())
                || !text(fact, "id").equals(new IdentityService().idFor(key).value()))
            errors.add(label + " identity is not recomputable: " + text(fact, "id"));
    }

    private void verifySlice(JsonNode file, JsonNode span, JsonNode slice, String label, List<String> errors) {
        if ((span.isMissingNode() || span.isNull()) && (slice.isMissingNode() || slice.isNull())) return;
        if (span.isMissingNode() || span.isNull() || slice.isMissingNode() || slice.isNull()
                || !text(file, "id").equals(text(span, "file_id"))) {
            errors.add("Java extension span is not reversible: " + label); return;
        }
        byte[] bytes = text(file, "canonical_utf8_text").getBytes(StandardCharsets.UTF_8);
        long start = span.path("start_utf8_byte").asLong(-1);
        long end = span.path("end_utf8_byte").asLong(-1);
        if (start < 0 || end < start || end > bytes.length || start > Integer.MAX_VALUE || end > Integer.MAX_VALUE
                || !new String(bytes, (int) start, (int) (end - start), StandardCharsets.UTF_8)
                .equals(slice.asText())) errors.add("Java extension span is not reversible: " + label);
    }

    private String spanKey(JsonNode span) {
        return span.path("start_utf8_byte").asLong() + ":" + span.path("end_utf8_byte").asLong();
    }
    private Map<String, JsonNode> byId(JsonNode values) {
        Map<String, JsonNode> result = new HashMap<>();
        values.forEach(value -> result.put(text(value, "id"), value));
        return result;
    }
    private String nullableText(JsonNode value, String field) {
        JsonNode child = value.get(field);
        return child == null || child.isNull() ? null : child.asText();
    }
    private String text(JsonNode value, String field) { return value.path(field).asText(); }
}
