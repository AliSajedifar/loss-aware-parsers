package org.mono2micro.parser.validation;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.mono2micro.parser.contract.resolution.ExternalOrigin;
import org.mono2micro.parser.contract.resolution.FlatResolutionTargetCodec;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.frontend.IndependentJavaOccurrenceCensus;
import org.mono2micro.parser.identity.IdentityKind;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.identity.SemanticKey;
import org.mono2micro.parser.representation.JavaAnnotationOccurrenceExtension;
import org.mono2micro.parser.representation.JavaStaticSemanticsExtension;
import org.mono2micro.parser.source.SourceDocument;

/** Independent JSON-tree validator for java-annotation-occurrence-extension-v1. */
public final class JavaAnnotationOccurrenceJsonValidator {
    private static final Set<String> PAYLOAD_FIELDS = Set.of("application_values", "assurance",
            "base_analysis_id", "default_values", "occurrence_terminals", "profile_id",
            "requirement_refs", "schema_version", "source_file_id");

    public ValidationReport validate(JsonNode bundle) {
        List<String> errors = new ArrayList<>();
        Map<String, JsonNode> files = byId(bundle.path("source_files"));
        Map<String, JsonNode> roots = byId(bundle.path("source_roots"));
        Map<String, List<JsonNode>> fileDecisions = new HashMap<>();
        Map<String, List<JsonNode>> rootDecisions = new HashMap<>();
        for (JsonNode decision : bundle.path("scope_decisions")) {
            if ("SOURCE_FILE".equals(text(decision, "subject_kind")))
                fileDecisions.computeIfAbsent(text(decision, "subject_id"), ignored -> new ArrayList<>())
                        .add(decision);
            if ("SOURCE_ROOT".equals(text(decision, "subject_kind")))
                rootDecisions.computeIfAbsent(text(decision, "subject_id"), ignored -> new ArrayList<>())
                        .add(decision);
        }
        Map<String, JsonNode> entities = new HashMap<>();
        Map<String, Long> entityCounts = new HashMap<>();
        Map<String, DeclarationReference> declarations = new HashMap<>();
        Map<String, Long> declarationCounts = new HashMap<>();
        for (JsonNode entity : bundle.path("entities")) {
            String id = text(entity, "id");
            entities.putIfAbsent(id, entity);
            entityCounts.merge(id, 1L, Long::sum);
            declarations.putIfAbsent(id, new DeclarationReference(
                    text(entity, "file_id"), text(entity, "kind")));
            declarationCounts.merge(id, 1L, Long::sum);
        }
        Map<String, StaticAnnotationReference> annotations = new HashMap<>();
        Map<String, Long> annotationCounts = new HashMap<>();
        Map<String, Long> baseOccurrenceTerminals = new HashMap<>();
        bundle.path("annotation_facts").forEach(value -> baseOccurrenceTerminals.merge(
                text(value, "file_id"), applicationOccurrenceCount(value.path("member_values")),
                Math::addExact));
        List<JsonNode> extensions = new ArrayList<>();
        for (JsonNode extension : bundle.path("extensions")) {
            String namespace = text(extension, "namespace");
            if (JavaAnnotationOccurrenceExtension.NAMESPACE.equals(namespace)) extensions.add(extension);
            if ("org.mono2micro.java.staticsemantics".equals(namespace)) {
                String fileId = text(extension.path("payload"), "source_file_id");
                for (JsonNode value : extension.path("payload").path("declarations"))
                {
                    String id = text(value, "id");
                    declarations.putIfAbsent(id, new DeclarationReference(fileId,
                            text(value, "kind")));
                    declarationCounts.merge(id, 1L, Long::sum);
                }
                for (JsonNode value : extension.path("payload").path("annotation_targets")) {
                    String id = text(value, "id");
                    annotations.putIfAbsent(id, new StaticAnnotationReference(fileId, value));
                    annotationCounts.merge(id, 1L, Long::sum);
                }
            }
        }
        boolean active = false;
        for (JsonNode profile : bundle.path("analysis").path("active_profiles"))
            if (JavaStaticSemanticsExtension.PROFILE_ID.equals(profile.asText())) active = true;
        long parsed = files.values().stream().filter(value ->
                !"NOT_ATTEMPTED".equals(text(value, "parse_status"))).count();
        if (active && extensions.size() != parsed)
            errors.add("Every parsed Java source requires one annotation-occurrence extension");
        if (!active && !extensions.isEmpty())
            errors.add("Annotation-occurrence extensions require the validated Java profile");
        Set<String> diagnostics = new HashSet<>();
        bundle.path("diagnostics").forEach(value -> diagnostics.add(text(value, "diagnostic_id")));
        Map<String, String> rootStates = new HashMap<>();
        bundle.path("source_roots").forEach(value -> rootStates.put(
                text(value, "id"), text(value, "inclusion_state")));
        Set<String> excludedRoots = new HashSet<>();
        bundle.path("scope_decisions").forEach(value -> {
            if ("SOURCE_ROOT".equals(text(value, "subject_kind"))
                    && "EXCLUDED".equals(text(value, "inclusion_state")))
                excludedRoots.add(text(value, "subject_id"));
        });
        AuthoritativeModuleVisibility.Graph visibility = moduleVisibility(bundle, errors);
        ReferenceContext references = new ReferenceContext(entities, entityCounts, files, roots,
                fileDecisions, rootDecisions, rootStates, excludedRoots, visibility, null);
        Map<String, Long> occurrenceFactCounts = new HashMap<>();
        extensions.forEach(extension -> {
            extension.path("payload").path("application_values").forEach(value ->
                    occurrenceFactCounts.merge(text(value, "id"), 1L, Long::sum));
            extension.path("payload").path("default_values").forEach(value ->
                    occurrenceFactCounts.merge(text(value, "id"), 1L, Long::sum));
        });
        occurrenceFactCounts.forEach((id, count) -> {
            if (count != 1L) errors.add("Annotation occurrence fact ID is non-unique: " + id);
        });
        for (JsonNode extension : extensions)
            validateExtension(extension, text(bundle.path("analysis"), "analysis_id"),
                    files, declarations, declarationCounts, annotations, annotationCounts,
                    baseOccurrenceTerminals, references, diagnostics, errors);
        errors.addAll(new AnnotationRepresentationJsonValidator().validate(bundle));
        return new ValidationReport(errors);
    }

    private void validateExtension(JsonNode extension, String analysisId,
                                   Map<String, JsonNode> files,
                                   Map<String, DeclarationReference> declarations,
                                   Map<String, Long> declarationCounts,
                                   Map<String, StaticAnnotationReference> annotations,
                                   Map<String, Long> annotationCounts,
                                   Map<String, Long> baseOccurrenceTerminals,
                                   ReferenceContext references, Set<String> diagnostics,
                                   List<String> errors) {
        JsonNode payload = extension.path("payload");
        Set<String> fields = new HashSet<>();
        payload.fieldNames().forEachRemaining(fields::add);
        Set<String> allowedFields = new HashSet<>(PAYLOAD_FIELDS);
        if ("1.1.0".equals(text(extension, "version"))) {
            allowedFields.add("representation_contract"); allowedFields.add("representation_coverage");
        }
        if (!fields.equals(allowedFields))
            errors.add("Annotation-occurrence payload does not use the exact v1 allowlist");
        String fileId = text(payload, "source_file_id");
        JsonNode file = files.get(fileId);
        if (file == null || extension.path("subjects").size() != 1
                || !fileId.equals(extension.path("subjects").path(0).asText())) {
            errors.add("Annotation-occurrence extension does not close to one SourceFile"); return;
        }
        references = references.forSourceFile(fileId);
        if (!("1.0.0".equals(text(extension, "version")) || "1.1.0".equals(text(extension, "version")))
                || !extension.path("required_semantics").asBoolean()
                || !JavaAnnotationOccurrenceExtension.PROFILE_ID.equals(text(extension, "profile_id"))
                || !"INDEPENDENT_JDT_SOURCE_OCCURRENCE_ASSURANCE".equals(text(extension, "provenance"))
                || !analysisId.equals(text(payload, "base_analysis_id"))
                || !JavaAnnotationOccurrenceExtension.SCHEMA_VERSION.equals(text(payload, "schema_version")))
            errors.add("Annotation-occurrence extension wrapper binding is invalid");
        SemanticKey wrapper = SemanticKey.of(IdentityKind.EXTENSION, Map.of(
                "analysis", analysisId, "file", fileId,
                "schema", JavaAnnotationOccurrenceExtension.SCHEMA_VERSION));
        if (!text(extension, "id").equals(new IdentityService().idFor(wrapper).value()))
            errors.add("Annotation-occurrence extension ID is not recomputable");

        SourceDocument source = SourceDocument.decode(fileId,
                Base64.getDecoder().decode(text(file, "original_content_base64")), text(file, "encoding"));
        Map<String, Long> applicationsPerAnnotation = new HashMap<>();
        payload.path("application_values").forEach(fact -> applicationsPerAnnotation.merge(
                text(fact, "annotation_target_fact_id"), 1L, Long::sum));
        annotations.forEach((annotationId, annotation) -> {
            if (fileId.equals(annotation.fileId())
                    && applicationsPerAnnotation.getOrDefault(annotationId, 0L) != 1L)
                errors.add("Static annotation target must have exactly one occurrence application: "
                        + annotationId);
        });
        for (JsonNode fact : payload.path("application_values")) {
            String factId = text(fact, "id");
            String targetId = text(fact, "target_id");
            String annotationId = text(fact, "annotation_target_fact_id");
            DeclarationReference declaration = declarations.get(targetId);
            StaticAnnotationReference annotation = annotations.get(annotationId);
            if (declaration == null || declarationCounts.getOrDefault(targetId, 0L) != 1L
                    || annotation == null || annotationCounts.getOrDefault(annotationId, 0L) != 1L)
                errors.add("Annotation application extension reference is absent: " + text(fact, "id"));
            if (declaration != null && !fileId.equals(declaration.fileId()))
                errors.add("Annotation application target is outside its extension file: " + factId);
            if (declaration != null && !text(fact, "target_kind").equals(declaration.kind()))
                errors.add("Annotation application target has the wrong declaration kind: " + factId);
            if (annotation != null) {
                JsonNode flat = annotation.fact();
                if (!fileId.equals(annotation.fileId())
                        || !targetId.equals(text(flat, "target_id"))
                        || !text(fact, "target_kind").equals(text(flat, "target_kind"))
                        || !text(fact, "annotation_type").equals(text(flat, "annotation_type"))
                        || !fact.path("span").equals(flat.path("span"))
                        || !text(fact, "exact_source_slice").equals(
                        text(flat, "exact_source_slice")))
                    errors.add("Annotation application/static projection linkage disagrees: " + factId);
                if (!extensionResolutionStatus(fact.path("type_resolution")).equals(
                        text(flat, "resolution_status"))
                        || !java.util.Objects.equals(extensionResolvedTarget(
                        fact.path("type_resolution")), nullableText(flat, "resolved_target")))
                    errors.add("Annotation application/static resolution linkage disagrees: " + factId);
            }
            validateResolution(fact.path("type_resolution"), "TYPE", references,
                    diagnostics, factId + " type", errors);
            validateAnnotationValues(fact.path("member_values"), references,
                    diagnostics, factId + " value", errors);
            verifySlice(source, fact.path("span"), fact.path("exact_source_slice"), errors);
            SemanticKey key = SemanticKey.of(IdentityKind.EXTENSION, Map.of(
                    "annotation-target-fact", text(fact, "annotation_target_fact_id"),
                    "extension", JavaAnnotationOccurrenceExtension.SCHEMA_VERSION));
            if (!text(fact, "semantic_key").equals(key.canonicalString())
                    || !text(fact, "id").equals(new IdentityService().idFor(key).value()))
                errors.add("Annotation application value identity is not recomputable: " + text(fact, "id"));
        }
        for (JsonNode fact : payload.path("default_values")) {
            String declarationId = text(fact, "declaration_id");
            DeclarationReference declaration = declarations.get(declarationId);
            if (declaration == null
                    || declarationCounts.getOrDefault(declarationId, 0L) != 1L)
                errors.add("Annotation default declaration is absent: " + text(fact, "id"));
            else if (!fileId.equals(declaration.fileId()))
                errors.add("Annotation default declaration is outside its extension file: "
                        + text(fact, "id"));
            validateAnnotationValue(fact.path("value"), references, diagnostics,
                    text(fact, "id") + " value", errors);
            verifySlice(source, fact.path("member_name_span"), fact.path("exact_member_name"), errors);
            verifySlice(source, fact.path("value_span"), fact.path("exact_value_slice"), errors);
            verifySlice(source, fact.path("declaration_span"), fact.path("exact_declaration_slice"), errors);
            SemanticKey key = SemanticKey.of(IdentityKind.EXTENSION, Map.of(
                    "declaration", text(fact, "declaration_id"),
                    "extension", JavaAnnotationOccurrenceExtension.SCHEMA_VERSION,
                    "member", text(fact, "member_name"),
                    "span", fact.path("value_span").path("start_utf8_byte").asLong() + ":"
                            + fact.path("value_span").path("end_utf8_byte").asLong()));
            if (!text(fact, "semantic_key").equals(key.canonicalString())
                    || !text(fact, "id").equals(new IdentityService().idFor(key).value()))
                errors.add("Annotation default identity is not recomputable: " + text(fact, "id"));
        }
        Set<String> terminalKeys = new HashSet<>();
        for (JsonNode fact : payload.path("occurrence_terminals")) {
            String targetId = text(fact, "target_id");
            DeclarationReference declaration = declarations.get(targetId);
            if (declaration == null
                    || declarationCounts.getOrDefault(targetId, 0L) != 1L)
                errors.add("Annotation occurrence target is absent: " + text(fact, "target_id"));
            else if (!fileId.equals(declaration.fileId()))
                errors.add("Annotation occurrence target is outside its extension file: " + targetId);
            if (fact.has("span")) verifySlice(source, fact.path("span"),
                    fact.path("exact_source_slice"), errors);
            String key = fact.toString();
            if (!terminalKeys.add(key)) errors.add("Duplicate annotation occurrence terminal");
        }
        JsonNode assurance = payload.path("assurance");
        if (!IndependentJavaOccurrenceCensus.CONTRACT_VERSION.equals(text(assurance, "contract_version"))
                || assurance.path("census_occurrences").asLong()
                != assurance.path("terminal_occurrences").asLong()
                || assurance.path("missing_occurrences").asLong() != 0
                || assurance.path("extra_occurrences").asLong() != 0
                || assurance.path("duplicate_terminals").asLong() != 0
                || assurance.path("span_mismatches").asLong() != 0
                || assurance.path("owner_mismatches").asLong() != 0
                || assurance.path("kind_mismatches").asLong() != 0)
            errors.add("Independent occurrence assurance does not close");
        long expectedOccurrenceTerminals = baseOccurrenceTerminals.getOrDefault(fileId, 0L);
        for (JsonNode application : payload.path("application_values"))
            expectedOccurrenceTerminals = Math.addExact(expectedOccurrenceTerminals,
                    applicationOccurrenceCount(application.path("member_values")));
        for (JsonNode defaultValue : payload.path("default_values"))
            expectedOccurrenceTerminals = Math.addExact(expectedOccurrenceTerminals,
                    1L + valueOccurrenceCount(defaultValue.path("value").path("normalized_value")));
        if (expectedOccurrenceTerminals != payload.path("occurrence_terminals").size())
            errors.add("Annotation occurrence terminal projection does not close");
    }

    private static long applicationOccurrenceCount(JsonNode values) {
        long count = 0;
        for (JsonNode value : values) {
            if (!"EXPLICIT".equals(textValue(value, "origin"))) continue;
            count = Math.addExact(count,
                    1L + valueOccurrenceCount(value.path("normalized_value")));
        }
        return count;
    }

    private static long valueOccurrenceCount(JsonNode value) {
        return switch (textValue(value, "kind")) {
            case "ARRAY" -> {
                long count = 1;
                for (JsonNode element : value.path("elements"))
                    count = Math.addExact(count, valueOccurrenceCount(element));
                yield count;
            }
            case "NESTED_ANNOTATION" -> Math.addExact(
                    1L, applicationOccurrenceCount(value.path("member_values")));
            default -> 1L;
        };
    }

    private static String textValue(JsonNode value, String field) {
        JsonNode result = value.path(field);
        return result.isTextual() ? result.asText() : null;
    }

    private void validateAnnotationValues(
            JsonNode values, ReferenceContext references, Set<String> diagnostics,
            String label, List<String> errors) {
        for (JsonNode value : values)
            validateAnnotationValue(value, references, diagnostics,
                    label + "/" + text(value, "member_name"), errors);
    }

    private void validateAnnotationValue(
            JsonNode value, ReferenceContext references, Set<String> diagnostics,
            String label, List<String> errors) {
        JsonNode normalized = value.path("normalized_value");
        validateResolution(value.path("resolution"), annotationValueTargetKind(normalized),
                references, diagnostics, label, errors);
        validateNormalizedValue(normalized, references, diagnostics, label, errors);
        JsonNode target = value.path("resolution").path("target");
        if ("ENUM_CONSTANT".equals(text(normalized, "kind"))
                && !target.isMissingNode() && !target.isNull()
                && !enumResolutionConsistent(target, normalized, references.entities()))
            errors.add(label + " enum resolution target disagrees with its normalized value");
    }

    private String annotationValueTargetKind(JsonNode normalized) {
        String kind = text(normalized, "kind");
        if (kind == null) return null;
        return switch (kind) {
            case "CONSTANT" -> "FIELD";
            case "CLASS_LITERAL", "NESTED_ANNOTATION" -> "TYPE";
            default -> null;
        };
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
            if (java.util.Objects.equals(actualId, enumTypeId)) return true;
            JsonNode canonicalConstant = entities.get(actualId);
            return canonicalConstant != null && "FIELD".equals(text(canonicalConstant, "kind"))
                    && java.util.Objects.equals(
                    enumTypeId, text(canonicalConstant, "owner_id"))
                    && java.util.Objects.equals(text(normalized, "constant_name"),
                    text(canonicalConstant, "name"));
        }
        if (actual.equals(enumType)) return true;
        if (!compatibleNonLocalEnumReferences(actual, enumType)) return false;
        String actualDescriptor = referenceDescriptor(actual);
        String enumDescriptor = referenceDescriptor(enumType);
        return actualDescriptor != null && enumDescriptor != null
                && actualDescriptor.equals(enumDescriptor + "." + text(normalized, "constant_name"));
    }

    private boolean compatibleNonLocalEnumReferences(JsonNode actual, JsonNode enumType) {
        String actualKind = text(actual, "reference_kind");
        String enumTypeKind = text(enumType, "reference_kind");
        if ("EXTERNAL".equals(actualKind) && "EXTERNAL".equals(enumTypeKind))
            return java.util.Objects.equals(
                    text(actual, "origin"), text(enumType, "origin"));
        if ("PROJECT_EXCLUDED".equals(actualKind)
                && "PROJECT_EXCLUDED".equals(enumTypeKind))
            return java.util.Objects.equals(text(actual, "scope_root_id"),
                    text(enumType, "scope_root_id"));
        return false;
    }

    private String referenceDescriptor(JsonNode reference) {
        JsonNode descriptor = reference.get("descriptor");
        return descriptor != null && descriptor.isTextual() ? descriptor.asText() : null;
    }

    private void validateNormalizedValue(
            JsonNode value, ReferenceContext references, Set<String> diagnostics,
            String label, List<String> errors) {
        String kind = text(value, "kind");
        if (kind == null) return;
        switch (kind) {
            case "ENUM_CONSTANT" -> validateReference(value.path("enum_type"), "TYPE",
                    references, label + " enum type", errors);
            case "CLASS_LITERAL" -> validateReference(value.path("type_reference"), "TYPE",
                    references, label + " class literal", errors);
            case "ARRAY" -> value.path("elements").forEach(element -> validateNormalizedValue(
                    element, references, diagnostics,
                    label + " array element", errors));
            case "NESTED_ANNOTATION" -> {
                validateReference(value.path("annotation_type"), "TYPE", references,
                        label + " nested annotation type", errors);
                validateAnnotationValues(value.path("member_values"), references,
                        diagnostics, label + " nested annotation", errors);
            }
            case "CONSTANT" -> {
                validateReference(value.path("constant_reference"), "FIELD", references,
                        label + " constant", errors);
                validateNormalizedValue(value.path("value"), references, diagnostics,
                        label + " constant value", errors);
            }
            default -> { }
        }
    }

    private void validateAdmittedClosure(JsonNode entity, ReferenceContext references,
                                          String label, List<String> errors) {
        String entityId = text(entity, "id");
        if (!"INCLUDED".equals(text(entity, "inclusion_state")))
            errors.add(label + " local target entity is not INCLUDED: " + entityId);
        String fileId = text(entity, "file_id");
        JsonNode file = references.files().get(fileId);
        if (file == null) {
            errors.add(label + " local target SourceFile is absent: " + fileId);
            return;
        }
        if (!"INCLUDED".equals(text(file, "inclusion_state")))
            errors.add(label + " local target SourceFile is not INCLUDED: " + fileId);
        String rootId = text(file, "source_root_id");
        JsonNode root = references.roots().get(rootId);
        if (root == null) {
            errors.add(label + " local target SourceRoot is absent: " + rootId);
            return;
        }
        if (!"INCLUDED".equals(text(root, "inclusion_state")))
            errors.add(label + " local target SourceRoot is not INCLUDED: " + rootId);
        List<JsonNode> fileScopeDecisions = references.fileDecisions()
                .getOrDefault(fileId, List.of());
        if (fileScopeDecisions.size() != 1) {
            errors.add(label + " local target SourceFile must have exactly one SOURCE_FILE scope decision: "
                    + fileId);
        } else if (!"INCLUDED".equals(text(fileScopeDecisions.getFirst(), "inclusion_state"))) {
            errors.add(label + " local target SourceFile scope decision is not INCLUDED: " + fileId);
        }
        String rootState = text(root, "inclusion_state");
        List<JsonNode> rootScope = references.rootDecisions()
                .getOrDefault(rootId, List.of());
        if (rootScope.size() != 1 || !java.util.Objects.equals(
                rootState, text(rootScope.getFirst(), "inclusion_state")))
            errors.add(label + " local target SourceRoot lacks one matching scope decision: "
                    + rootId);
    }

    private void validateResolution(
            JsonNode resolution, String expectedKind, ReferenceContext references,
            Set<String> diagnostics,
            String label, List<String> errors) {
        if (!resolution.isObject()) {
            errors.add(label + " resolution must be an object");
            return;
        }
        JsonNode statusNode = resolution.get("status");
        if (statusNode == null || !statusNode.isTextual()
                || !JavaStaticSemanticsExtension.RESOLUTION_STATUSES
                .contains(statusNode.textValue()))
            errors.add(label + " resolution status is absent, non-textual, or unknown");
        for (String field : List.of("requested", "attempted")) {
            JsonNode value = resolution.get(field);
            if (value == null || !value.isBoolean())
                errors.add(label + " resolution " + field + " must be an explicit boolean");
        }
        if (!resolution.path("candidates").isArray())
            errors.add(label + " resolution candidates must be an explicit array");
        if (!resolution.path("diagnostic_ids").isArray())
            errors.add(label + " resolution diagnostic_ids must be an explicit array");
        JsonNode target = resolution.path("target");
        validateReference(target, expectedKind, references, label + " target", errors);
        validateReference(resolution.path("declaring_type_reference"), "TYPE", references,
                label + " declaring type", errors);
        validateReference(resolution.path("receiver_type_reference"), "TYPE", references,
                label + " receiver type", errors);
        resolution.path("candidates").forEach(value -> validateReference(value, expectedKind,
                references, label + " candidate", errors));
        resolution.path("diagnostic_ids").forEach(value -> {
            if (!diagnostics.contains(value.asText()))
                errors.add(label + " diagnostic is absent: " + value.asText());
        });
        String status = text(resolution, "status");
        String referenceKind = text(target, "reference_kind");
        if (("RESOLVED_LOCAL".equals(status) && !"LOCAL".equals(referenceKind))
                || ("RESOLVED_PROJECT_EXCLUDED".equals(status)
                && !"PROJECT_EXCLUDED".equals(referenceKind))
                || ("RESOLVED_EXTERNAL".equals(status) && !"EXTERNAL".equals(referenceKind)))
            errors.add(label + " resolution status/target tag mismatch");
        if (Set.of("RECOVERED_PARTIAL", "AMBIGUOUS", "UNRESOLVED", "NOT_ATTEMPTED", "FAILED")
                .contains(status) && resolution.path("diagnostic_ids").isEmpty())
            errors.add(label + " incomplete resolution lacks a diagnostic");
        int candidates = resolution.path("candidates").size();
        boolean hasTarget = resolution.has("target") && !target.isNull();
        boolean requested = resolution.path("requested").asBoolean();
        boolean attempted = resolution.path("attempted").asBoolean();
        if (Set.of("RESOLVED_LOCAL", "RESOLVED_PROJECT_EXCLUDED", "RESOLVED_EXTERNAL")
                .contains(status) && (!hasTarget || candidates != 0 || !requested || !attempted))
            errors.add(label + " resolved status violates target cardinality");
        if ("RECOVERED_PARTIAL".equals(status)
                && (!requested || !attempted || candidates > 1 || !resolution.has("cause_code")))
            errors.add(label + " partial recovery violates cardinality");
        if ("AMBIGUOUS".equals(status) && (hasTarget || !requested || !attempted
                || (candidates < 2 && !"UNENUMERATED_AMBIGUITY".equals(
                text(resolution, "cause_code")))))
            errors.add(label + " ambiguity violates candidate cardinality");
        if ("UNRESOLVED".equals(status) && (hasTarget || candidates != 0 || !requested
                || !attempted || !resolution.has("cause_code")))
            errors.add(label + " unresolved status violates target cardinality");
        if ("NOT_ATTEMPTED".equals(status) && (hasTarget || candidates != 0 || attempted
                || !resolution.has("cause_code")))
            errors.add(label + " not-attempted status violates target cardinality");
        if (Set.of("NOT_APPLICABLE", "EXCLUDED", "FAILED").contains(status)
                && (hasTarget || candidates != 0 || !resolution.has("cause_code")))
            errors.add(label + " status violates empty-target cardinality");
    }

    private void validateReference(
            JsonNode reference, String expectedKind, ReferenceContext references,
            String label, List<String> errors) {
        if (reference == null || reference.isMissingNode() || reference.isNull()) return;
        if (!reference.isObject()) {
            errors.add(label + " reference must be an object");
            return;
        }
        String kind = text(reference, "reference_kind");
        if ("LOCAL".equals(kind)) {
            String id = text(reference, "stable_id");
            if (id == null || !id.matches("[a-z][a-z0-9_-]*:[0-9a-f]{64}")) {
                errors.add(label + " local target identity is malformed: " + id);
                return;
            }
            JsonNode entity = references.entities().get(id);
            if (entity == null || references.entityCounts().getOrDefault(id, 0L) != 1L)
                errors.add(label + " local target is absent or non-unique: " + id);
            else {
                if (expectedKind != null && !expectedKind.equals(text(entity, "kind")))
                    errors.add(label + " local target has the wrong entity kind: " + id);
                validateAdmittedClosure(entity, references, label, errors);
                if (references.visibility() == null
                        || !references.visibility().visible(
                        references.sourceFileId(), text(entity, "file_id")))
                    errors.add(label + " local target is not visible from its source module: "
                            + id);
            }
        } else if ("PROJECT_EXCLUDED".equals(kind)) {
            String id = text(reference, "stable_id");
            String root = text(reference, "scope_root_id");
            if (references.entities().containsKey(id))
                errors.add(label + " project-excluded target is present locally");
            if (!"EXCLUDED".equals(references.rootStates().get(root))
                    || !references.excludedRoots().contains(root))
                errors.add(label + " project-excluded scope evidence is invalid");
        } else if ("EXTERNAL".equals(kind)) {
            String externalId = text(reference, "external_id");
            String origin = text(reference, "origin");
            if (externalId == null || !externalId.matches("external:[0-9a-f]{64}"))
                errors.add(label + " external identity is malformed");
            if (!ExternalOrigin.isPublishable(origin))
                errors.add(label + " external origin is malformed or unattributed");
            if (references.entities().containsKey(externalId))
                errors.add(label + " external target collides with a local entity");
        } else if ("CANDIDATES".equals(kind)) {
            if (!reference.path("values").isArray() || reference.path("values").size() < 2)
                errors.add(label + " candidate reference must contain at least two values");
            reference.path("values").forEach(value -> validateReference(value, expectedKind,
                    references, label, errors));
        } else if (!"UNRESOLVED".equals(kind)) {
            errors.add(label + " reference kind is absent or unknown");
        }
    }

    private String extensionResolutionStatus(JsonNode resolution) {
        return hasUnattributedExternal(resolution) ? "UNRESOLVED" : text(resolution, "status");
    }

    private String extensionResolvedTarget(JsonNode resolution) {
        if (hasUnattributedExternal(resolution)) return null;
        if (resolution.has("target") && !resolution.path("target").isNull())
            return extensionTargetDescriptor(resolution.path("target"));
        if (resolution.path("candidates").isEmpty()) return null;
        List<String> values = new ArrayList<>();
        resolution.path("candidates").forEach(value -> values.add(extensionTargetDescriptor(value)));
        return values.stream().sorted().collect(java.util.stream.Collectors.joining("|"));
    }

    private boolean hasUnattributedExternal(JsonNode resolution) {
        if (resolution.has("target") && hasUnattributedExternalReference(resolution.path("target")))
            return true;
        for (JsonNode candidate : resolution.path("candidates"))
            if (hasUnattributedExternalReference(candidate)) return true;
        return false;
    }

    private boolean hasUnattributedExternalReference(JsonNode reference) {
        String kind = text(reference, "reference_kind");
        if ("EXTERNAL".equals(kind)) {
            String origin = text(reference, "origin");
            return !ExternalOrigin.isPublishable(origin);
        }
        if ("CANDIDATES".equals(kind))
            for (JsonNode value : reference.path("values"))
                if (hasUnattributedExternalReference(value)) return true;
        return false;
    }

    private String extensionTargetDescriptor(JsonNode reference) {
        try {
            return switch (text(reference, "reference_kind")) {
                case "LOCAL" -> text(reference, "stable_id");
                case "PROJECT_EXCLUDED" -> FlatResolutionTargetCodec.encodeProjectExcluded(
                        new SymbolReference.ProjectExcluded(text(reference, "stable_id"),
                                text(reference, "scope_root_id"),
                                text(reference, "descriptor")));
                case "EXTERNAL" -> FlatResolutionTargetCodec.encodeExternal(
                        new SymbolReference.External(text(reference, "external_id"),
                                text(reference, "descriptor"), text(reference, "origin")));
                case "UNRESOLVED", "CANDIDATES" -> text(reference, "descriptor");
                default -> null;
            };
        } catch (IllegalArgumentException | NullPointerException invalid) {
            return null;
        }
    }

    private void verifySlice(SourceDocument source, JsonNode span, JsonNode exact,
                             List<String> errors) {
        if (span.isMissingNode() || span.isNull() || !exact.isTextual()) {
            errors.add("Annotation occurrence source evidence is incomplete"); return;
        }
        long start = span.path("start_utf8_byte").asLong(-1);
        long end = span.path("end_utf8_byte").asLong(-1);
        byte[] bytes = source.text().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (!source.fileId().equals(text(span, "file_id")) || start < 0 || end < start
                || end > bytes.length || !new String(bytes, Math.toIntExact(start),
                Math.toIntExact(end - start), java.nio.charset.StandardCharsets.UTF_8).equals(exact.asText()))
            errors.add("Annotation occurrence source slice is not reversible");
    }

    private Map<String, JsonNode> byId(JsonNode values) {
        Map<String, JsonNode> result = new HashMap<>();
        for (JsonNode value : values) result.put(text(value, "id"), value);
        return result;
    }
    private String text(JsonNode value, String field) {
        JsonNode result = value.path(field);
        return result.isTextual() ? result.asText() : null;
    }
    private String nullableText(JsonNode value, String field) {
        JsonNode result = value.get(field);
        return result == null || result.isNull() ? null : result.asText();
    }
    private record DeclarationReference(String fileId, String kind) { }
    private record StaticAnnotationReference(String fileId, JsonNode fact) { }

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

    private record ReferenceContext(
            Map<String, JsonNode> entities,
            Map<String, Long> entityCounts,
            Map<String, JsonNode> files,
            Map<String, JsonNode> roots,
            Map<String, List<JsonNode>> fileDecisions,
            Map<String, List<JsonNode>> rootDecisions,
            Map<String, String> rootStates,
            Set<String> excludedRoots,
            AuthoritativeModuleVisibility.Graph visibility,
            String sourceFileId) {
        private ReferenceContext forSourceFile(String fileId) {
            return new ReferenceContext(entities, entityCounts, files, roots,
                    fileDecisions, rootDecisions, rootStates, excludedRoots,
                    visibility, fileId);
        }
    }
}
