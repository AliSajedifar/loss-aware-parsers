package org.mono2micro.parser.validation;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.mono2micro.parser.contract.resolution.ExternalOrigin;
import org.mono2micro.parser.diagnostics.DiagnosticCode;
import org.mono2micro.parser.diagnostics.DiagnosticFactory;
import org.mono2micro.parser.diagnostics.DiagnosticStage;
import org.mono2micro.parser.source.SourcePosition;
import org.mono2micro.parser.source.SourceSpan;

public final class JsonSemanticInvariantValidator {
    private static final String JAVA_STATIC_SEMANTICS_NAMESPACE =
            "org.mono2micro.java.staticsemantics";
    private static final String JAVA_ANNOTATION_OCCURRENCES_NAMESPACE =
            "org.mono2micro.java.annotationoccurrences";
    private final Set<String> supportedRequiredExtensions;

    public JsonSemanticInvariantValidator() { this(Set.of(
            JAVA_STATIC_SEMANTICS_NAMESPACE, JAVA_ANNOTATION_OCCURRENCES_NAMESPACE)); }
    public JsonSemanticInvariantValidator(Set<String> supportedRequiredExtensions) {
        this.supportedRequiredExtensions = Set.copyOf(supportedRequiredExtensions);
    }

    public ValidationReport validate(JsonNode bundle) {
        if ("1.0".equals(bundle.path("analysis").path("schema_version").asText())) return validateLegacy(bundle);
        ValidationContext context = new ValidationContext();
        List<String> errors = new ArrayList<>();
        errors.addAll(IdentityReconstructionValidator.validate(bundle));
        validateRequirements(bundle, errors);
        Set<String> allIds = new HashSet<>();
        Set<String> diagnostics = collectIds(bundle.path("diagnostics"), "diagnostic_id", allIds, errors, false);
        Map<String, JsonNode> snapshots = collect(bundle.path("repository_snapshots"), allIds, errors, true);
        Map<String, JsonNode> units = collect(bundle.path("build_units"), allIds, errors, true);
        Map<String, JsonNode> roots = collect(bundle.path("source_roots"), allIds, errors, true);
        Map<String, JsonNode> decisions = collect(bundle.path("scope_decisions"), allIds, errors, true);
        Map<String, JsonNode> files = collect(bundle.path("source_files"), allIds, errors, true);
        Map<String, JsonNode> entities = collect(bundle.path("entities"), allIds, errors, true);
        Map<String, JsonNode> annotations = collect(bundle.path("annotation_facts"), allIds, errors, true);
        Map<String, JsonNode> lexicalFacts = collect(bundle.path("lexical_facts"), allIds, errors, true);
        Map<String, JsonNode> commentFacts = collect(bundle.path("comment_facts"), allIds, errors, true);
        Map<String, JsonNode> sites = collect(bundle.path("invocation_sites"), allIds, errors, true);
        Map<String, JsonNode> relations = collect(bundle.path("relations"), allIds, errors, true);
        Map<String, JsonNode> extensions = collect(bundle.path("extensions"), allIds, errors, false);
        Map<String, Integer> entityIdCounts = countBy(bundle.path("entities"), "id");
        Map<String, String> rootStates = new HashMap<>();
        roots.values().forEach(root -> rootStates.putIfAbsent(
                text(root, "id"), text(root, "inclusion_state")));
        Set<String> excludedDecisionRoots = new HashSet<>();
        decisions.values().stream()
                .filter(decision -> "SOURCE_ROOT".equals(text(decision, "subject_kind"))
                        && "EXCLUDED".equals(text(decision, "inclusion_state")))
                .map(decision -> text(decision, "subject_id"))
                .forEach(excludedDecisionRoots::add);
        ReferenceScope referenceScope = new ReferenceScope(
                Map.copyOf(rootStates), Set.copyOf(excludedDecisionRoots),
                moduleVisibility(units, roots, files, errors));
        Map<String, List<JsonNode>> fileDecisions = new HashMap<>();
        Map<String, List<JsonNode>> rootDecisions = new HashMap<>();
        decisions.values().forEach(decision -> {
            Map<String, List<JsonNode>> target = "SOURCE_FILE".equals(text(decision, "subject_kind"))
                    ? fileDecisions : "SOURCE_ROOT".equals(text(decision, "subject_kind"))
                    ? rootDecisions : null;
            if (target != null) target.computeIfAbsent(text(decision, "subject_id"),
                    ignored -> new ArrayList<>()).add(decision);
        });
        files.values().forEach(file -> {
            List<JsonNode> matching = fileDecisions.getOrDefault(text(file, "id"), List.of());
            if (matching.size() != 1)
                errors.add("SourceFile must have exactly one SOURCE_FILE scope decision: " + text(file, "id"));
            else if (!text(file, "inclusion_state").equals(text(matching.getFirst(), "inclusion_state")))
                errors.add("SourceFile inclusion disagrees with its scope decision: " + text(file, "id"));
        });
        roots.values().forEach(root -> {
            List<JsonNode> matching = rootDecisions.getOrDefault(text(root, "id"), List.of());
            if (matching.size() != 1)
                errors.add("SourceRoot must have exactly one SOURCE_ROOT scope decision: " + text(root, "id"));
            else if (!text(root, "inclusion_state").equals(text(matching.getFirst(), "inclusion_state")))
                errors.add("SourceRoot inclusion disagrees with its scope decision: " + text(root, "id"));
        });
        Set<String> admittedEntityIds = new HashSet<>();
        entities.values().stream().filter(entity -> admitted(entity, entityIdCounts, files, roots,
                        fileDecisions, rootDecisions))
                .map(entity -> text(entity, "id")).forEach(admittedEntityIds::add);

        if (snapshots.size() != 1) errors.add("Exactly one RepositorySnapshot is required");
        units.values().forEach(unit -> {
            requireMember(snapshots.keySet(), text(unit, "repository_snapshot_id"), "BuildUnit snapshot", errors);
            requireDiagnostics(unit.path("diagnostic_ids"), diagnostics, "BuildUnit", errors);
            if (!"COMPLETE".equals(text(unit, "completeness_status")) && unit.path("diagnostic_ids").isEmpty())
                errors.add("Incomplete BuildUnit lacks attributable diagnostic: " + text(unit, "id"));
        });
        roots.values().forEach(root -> requireMember(units.keySet(), text(root, "build_unit_id"),
                "SourceRoot BuildUnit", errors));
        String scopeHash = bundle.path("analysis").path("scope_manifest_hash").asText();
        decisions.values().forEach(decision -> {
            String subjectKind = text(decision, "subject_kind");
            JsonNode subject = "SOURCE_FILE".equals(subjectKind)
                    ? files.get(text(decision, "subject_id"))
                    : "SOURCE_ROOT".equals(subjectKind)
                    ? roots.get(text(decision, "subject_id")) : null;
            if (subject == null) {
                errors.add(subjectKind + " ScopeDecision does not join its declared collection: "
                        + text(decision, "id"));
            } else {
                for (String field : List.of("path", "inclusion_state", "source_set_role", "origin"))
                    if (!text(decision, field).equals(text(subject, field)))
                        errors.add(subjectKind + " ScopeDecision disagrees with its subject "
                                + field + ": " + text(decision, "id"));
                if ("SOURCE_FILE".equals(subjectKind)
                        && !text(decision, "component_role")
                        .equals(text(subject, "component_role")))
                    errors.add("SOURCE_FILE ScopeDecision disagrees with its subject component_role: "
                            + text(decision, "id"));
            }
            if (!Set.of("SOURCE_FILE", "SOURCE_ROOT").contains(subjectKind))
                errors.add("Unknown ScopeDecision subject kind: " + subjectKind);
            boolean found = false;
            for (JsonNode evidence : decision.path("evidence_refs"))
                if (scopeManifestEvidence(evidence.asText(), scopeHash)) found = true;
            if (!found) errors.add("ScopeDecision lacks the active manifest provenance: " + text(decision, "id"));
        });
        validateProjectExcludedReferences(bundle, roots, decisions, errors);
        files.values().forEach(file -> {
            requireMember(roots.keySet(), text(file, "source_root_id"), "SourceFile SourceRoot", errors);
            requireDiagnostics(file.path("diagnostic_ids"), diagnostics, "SourceFile", errors);
            try {
                byte[] original = java.util.Base64.getDecoder().decode(text(file, "original_content_base64"));
                SourceFileValidation source = SourceFileValidation.decode(text(file, "id"), original,
                        text(file, "encoding"), text(file, "canonical_utf8_text"));
                context.put(text(file, "id"), source);
                if (source.canonicalByteLength() != file.path("canonical_utf8_length").asLong())
                    errors.add("SourceFile canonical UTF-8 length mismatch: " + text(file, "id"));
                if (source.originalByteLength() != file.path("original_byte_length").asLong()
                        || !source.originalDigest().equals(text(file, "original_hash")))
                    errors.add("SourceFile original bytes do not match length/hash provenance: " + text(file, "id"));
                if (!source.document().text().equals(text(file, "canonical_utf8_text")))
                    errors.add("SourceFile decoded text does not match original-byte provenance: " + text(file, "id"));
            } catch (IllegalArgumentException invalidBase64) {
                errors.add("SourceFile original_content_base64 is invalid: " + text(file, "id"));
            } catch (RuntimeException invalidSource) {
                errors.add("SourceFile cannot reconstruct its coordinate map: " + text(file, "id"));
            }
        });

        entities.values().forEach(entity -> {
            JsonNode file = files.get(text(entity, "file_id"));
            if (file == null) errors.add("Entity has dangling file: " + text(entity, "id"));
            if (entity.has("owner_id")) requireMember(entities.keySet(), text(entity, "owner_id"), "Entity owner", errors);
            validateSpanAndSlice(entity.path("span"), entity.path("exact_source_slice"), file,
                    "Entity " + text(entity, "id"), context, errors);
            for (JsonNode extension : entity.path("extension_refs"))
                requireMember(extensions.keySet(), extension.asText(), "Entity extension", errors);
            if ("EXECUTABLE".equals(text(entity, "kind")) && !entity.has("owner_id"))
                errors.add("Executable entity lacks an owner: " + text(entity, "id"));
        });

        Map<String, Integer> typeCounts = countBy(bundle.path("java_types"), "entity_id");
        Map<String, JsonNode> javaTypeById = new HashMap<>();
        for (JsonNode type : bundle.path("java_types")) javaTypeById.put(text(type, "entity_id"), type);
        Map<String, Integer> executableCounts = countBy(bundle.path("executables"), "entity_id");
        Map<String, Integer> fieldCounts = countBy(bundle.path("fields"), "entity_id");
        entities.values().forEach(entity -> {
            String id = text(entity, "id");
            if ("TYPE".equals(text(entity, "kind")) && typeCounts.getOrDefault(id, 0) != 1)
                errors.add("TYPE entity must have exactly one JavaType record: " + id);
            if ("EXECUTABLE".equals(text(entity, "kind")) && executableCounts.getOrDefault(id, 0) != 1)
                errors.add("EXECUTABLE entity must have exactly one Executable record: " + id);
            if ("FIELD".equals(text(entity, "kind")) && fieldCounts.getOrDefault(id, 0) != 1)
                errors.add("FIELD entity must have exactly one Field record: " + id);
        });
        for (JsonNode type : bundle.path("java_types")) {
            String entityId = text(type, "entity_id");
            JsonNode entity = entities.get(entityId);
            if (entity == null || !"TYPE".equals(text(entity, "kind"))) {
                errors.add("JavaType does not extend a TYPE entity: " + entityId);
                continue;
            }
            String nesting = text(type, "nesting_kind");
            String owner = entity.path("owner_id").asText(null);
            if ("TOP_LEVEL".equals(nesting)) {
                if (owner != null || type.has("enclosing_type_id") || type.has("enclosing_executable_id"))
                    errors.add("TOP_LEVEL type has an enclosing owner: " + entityId);
            } else if ("MEMBER".equals(nesting)) {
                if (!type.has("enclosing_type_id") || type.has("enclosing_executable_id")
                        || !text(type, "enclosing_type_id").equals(owner))
                    errors.add("MEMBER type has inconsistent owner: " + entityId);
            } else if ("LOCAL".equals(nesting) || "ANONYMOUS".equals(nesting)) {
                // Java permits a local or anonymous type inside a method or constructor body and
                // inside a class-body initializer or field initializer. Only the first has an
                // enclosing executable, so exactly one enclosing id must be present and it must be
                // the entity owner.
                boolean executable = type.has("enclosing_executable_id");
                boolean enclosingType = type.has("enclosing_type_id");
                String enclosing = executable ? text(type, "enclosing_executable_id")
                        : enclosingType ? text(type, "enclosing_type_id") : null;
                if (executable == enclosingType || !java.util.Objects.equals(enclosing, owner))
                    errors.add(nesting + " type has inconsistent enclosing owner: " + entityId);
            }
        }

        Map<String, Integer> constructors = new HashMap<>();
        for (JsonNode executable : bundle.path("executables"))
            if ("CONSTRUCTOR".equals(text(executable, "executable_kind")))
                constructors.merge(text(executable, "owner_type_id"), 1, Integer::sum);
        for (JsonNode executable : bundle.path("executables")) {
            String entityId = text(executable, "entity_id");
            String ownerId = text(executable, "owner_type_id");
            JsonNode entity = entities.get(entityId);
            JsonNode owner = entities.get(ownerId);
            if (entity == null || !"EXECUTABLE".equals(text(entity, "kind")))
                errors.add("Executable detail does not extend an EXECUTABLE entity: " + entityId);
            if (owner == null || !"TYPE".equals(text(owner, "kind")) || entity == null
                    || !ownerId.equals(entity.path("owner_id").asText()))
                errors.add("Executable owner is inconsistent: " + entityId);
            validateSpanAndSlice(executable.path("declaration_span"), executable.path("exact_source_slice"),
                    entity == null ? null : files.get(text(entity, "file_id")), "Executable " + entityId,
                    context, errors);
            validateSpanAndSlice(executable.path("body_span"), null,
                    entity == null ? null : files.get(text(entity, "file_id")), "Executable body " + entityId,
                    context, errors);
            if (executable.has("body_span") && (!executable.has("declaration_span")
                    || executable.path("body_span").path("start_utf8_byte").asLong()
                    < executable.path("declaration_span").path("start_utf8_byte").asLong()
                    || executable.path("body_span").path("end_utf8_byte").asLong()
                    > executable.path("declaration_span").path("end_utf8_byte").asLong()))
                errors.add("Executable body span is outside its declaration: " + entityId);
            if (executable.path("implicit").asBoolean()) {
                if (!"LANGUAGE_IMPLICIT".equals(text(executable, "origin"))
                        || executable.has("declaration_span") || executable.has("exact_source_slice"))
                    errors.add("Implicit executable provenance is inconsistent: " + entityId);
                if ("CONSTRUCTOR".equals(text(executable, "executable_kind"))) {
                    JsonNode ownerType = javaTypeById.get(ownerId);
                    if (ownerType != null && !"RECORD".equals(text(ownerType, "declaration_kind"))
                            && constructors.getOrDefault(ownerId, 0) != 1)
                        errors.add("Implicit constructor cannot coexist with another constructor: " + entityId);
                }
            } else if (!executable.has("declaration_span") || !executable.has("exact_source_slice")
                    || "LANGUAGE_IMPLICIT".equals(entity == null ? "" : text(entity, "origin"))
                    || !text(executable, "origin").equals(entity == null ? "" : text(entity, "origin"))) {
                errors.add("Explicit executable lacks consistent source provenance: " + entityId);
            }
        }

        for (JsonNode field : bundle.path("fields")) {
            requireRequirement(field, "JPR-ENT-003", "Field", errors);
            String entityId = text(field, "entity_id");
            String ownerId = text(field, "owner_type_id");
            JsonNode entity = entities.get(entityId);
            JsonNode owner = entities.get(ownerId);
            if (entity == null || !"FIELD".equals(text(entity, "kind")))
                errors.add("Field detail does not extend a FIELD entity: " + entityId);
            if (owner == null || !"TYPE".equals(text(owner, "kind")) || entity == null
                    || !ownerId.equals(entity.path("owner_id").asText()))
                errors.add("Field owner is inconsistent: " + entityId);
            validateSpanAndSlice(field.path("declaration_span"), field.path("exact_source_slice"),
                    entity == null ? null : files.get(text(entity, "file_id")), "Field " + entityId,
                    context, errors);
            validateResolution(field.path("declared_type"), entities, admittedEntityIds,
                    "TYPE", diagnostics, referenceScope,
                    entityFile(entityId, entities),
                    "Field declared type", errors);
        }

        Map<String, List<JsonNode>> constructorsByOwner = new HashMap<>();
        for (JsonNode executable : bundle.path("executables"))
            if ("CONSTRUCTOR".equals(text(executable, "executable_kind")))
                constructorsByOwner.computeIfAbsent(text(executable, "owner_type_id"), ignored -> new ArrayList<>())
                        .add(executable);
        for (JsonNode type : bundle.path("java_types")) {
            if (!Set.of("CLASS", "ENUM", "RECORD").contains(text(type, "declaration_kind"))
                    || "ANONYMOUS".equals(text(type, "nesting_kind")))
                continue;
            List<JsonNode> ownerConstructors = constructorsByOwner.getOrDefault(text(type, "entity_id"), List.of());
            long implicit = ownerConstructors.stream().filter(value -> value.path("implicit").asBoolean()).count();
            long explicit = ownerConstructors.size() - implicit;
            if ("RECORD".equals(text(type, "declaration_kind"))) {
                if (ownerConstructors.isEmpty() || implicit > 1)
                    errors.add("Record requires exactly one canonical/compact constructor path: "
                            + text(type, "entity_id"));
            } else if (explicit == 0 && implicit != 1)
                errors.add(text(type, "declaration_kind")
                        + " without explicit constructor requires exactly one implicit constructor: "
                        + text(type, "entity_id"));
            if (!"RECORD".equals(text(type, "declaration_kind")) && explicit > 0 && implicit > 0)
                errors.add("Implicit constructor coexists with explicit constructor: " + text(type, "entity_id"));
        }

        annotations.values().forEach(annotation -> {
            requireRequirement(annotation, "JPR-ANN-001", "Annotation", errors);
            validateEntityTargetInFile(text(annotation, "target_id"),
                    Set.of("TYPE", "EXECUTABLE", "FIELD"), text(annotation, "file_id"),
                    entities, admittedEntityIds,
                    "Annotation target " + text(annotation, "id"), errors);
            validateSpanAndSlice(annotation.path("span"), annotation.path("exact_source_slice"),
                    files.get(text(annotation, "file_id")), "Annotation " + text(annotation, "id"),
                    context, errors);
            validateResolution(annotation.path("annotation_type"), entities, admittedEntityIds,
                    "TYPE", diagnostics, referenceScope,
                    text(annotation, "file_id"),
                    "Annotation type", errors);
            validateCanonicalMemberOrder(annotation.path("member_values"),
                    "Annotation " + text(annotation, "id"), errors);
            validateAnnotationValues(annotation.path("member_values"), entities,
                    admittedEntityIds, diagnostics, referenceScope,
                    text(annotation, "file_id"),
                    "Annotation value " + text(annotation, "id"), errors);
        });
        lexicalFacts.values().forEach(lexical -> {
            if (!Set.of("TYPE", "METHOD", "FIELD", "PARAMETER", "LOCAL")
                    .contains(text(lexical, "identifier_role")))
                errors.add("Unknown LexicalFact identifier role: " + text(lexical, "identifier_role"));
            validateEntityTargetInFile(text(lexical, "target_id"),
                    lexicalTargetKinds(text(lexical, "identifier_role")), text(lexical, "file_id"),
                    entities, admittedEntityIds,
                    "LexicalFact target " + text(lexical, "id"), errors);
            validateSpanAndSlice(lexical.path("span"), lexical.path("exact_source_slice"),
                    files.get(text(lexical, "file_id")), "LexicalFact " + text(lexical, "id"),
                    context, errors);
            if (!text(lexical, "raw_text").equals(text(lexical, "exact_source_slice")))
                errors.add("LexicalFact raw text differs from its exact source slice: " + text(lexical, "id"));
        });
        commentFacts.values().forEach(comment -> {
            requireRequirement(comment, "JPR-LEX-002", "Comment", errors);
            validateSpanAndSlice(comment.path("span"), comment.path("exact_source_slice"),
                    files.get(text(comment, "file_id")), "CommentFact " + text(comment, "id"),
                    context, errors);
            if (!text(comment, "raw_text").equals(text(comment, "exact_source_slice")))
                errors.add("CommentFact raw text differs from its exact source slice: " + text(comment, "id"));
            validateCommentAssociation(comment, entities, admittedEntityIds, errors);
        });

        sites.values().forEach(site -> {
            requireRequirement(site, "JPR-REL-002", "InvocationSite", errors);
            requireRequirement(site, "JPR-RES-001", "InvocationSite", errors);
            validateEntityTargetInFile(text(site, "caller_id"), Set.of("EXECUTABLE"),
                    text(site, "file_id"), entities, admittedEntityIds,
                    "Invocation caller " + text(site, "id"), errors);
            validateSpanAndSlice(site.path("span"), site.path("exact_source_slice"),
                    files.get(text(site, "file_id")), "InvocationSite " + text(site, "id"),
                    context, errors);
            validateResolution(site.path("declared_target"), entities, admittedEntityIds,
                    "EXECUTABLE", diagnostics, referenceScope,
                    text(site, "file_id"),
                    "InvocationSite", errors);
            validateExecutableOwner(site.path("declared_target"), entities,
                    "InvocationSite " + text(site, "id"), errors);
            if (!site.path("receiver_static_type_reference")
                    .equals(site.path("declared_target").path("receiver_type_reference")))
                errors.add("InvocationSite receiver static type disagrees with known resolution evidence: "
                        + text(site, "id"));
        });
        Map<String, Integer> relationsPerSite = new HashMap<>();
        for (JsonNode relation : bundle.path("relations"))
            if (relation.has("site_id")) relationsPerSite.merge(text(relation, "site_id"), 1, Integer::sum);
        Set<String> occurrenceKeys = new HashSet<>();
        relations.values().forEach(relation -> {
            String relationId = text(relation, "id");
            requireRequirement(relation, "INVOKES_DECLARED".equals(text(relation, "kind"))
                    ? "JPR-REL-002" : "JPR-REL-001", "Relation", errors);
            requireMember(allIds, text(relation, "source_id"), "Relation source", errors);
            JsonNode targetReference = relation.path("target_reference");
            if ("LOCAL".equals(text(targetReference, "reference_kind")))
                requireMember(allIds, text(targetReference, "stable_id"), "Relation local target", errors);
            String expectedTargetKind = relationTargetKind(text(relation, "kind"));
            if (expectedTargetKind == null)
                errors.add("Unknown Relation kind: " + text(relation, "kind"));
            validateReference(targetReference, entities, admittedEntityIds, expectedTargetKind,
                    referenceScope, relationSourceFile(text(relation, "source_id"), entities, files),
                    "Relation target " + relationId, errors);
            if (!"INVOKES_DECLARED".equals(text(relation, "kind"))) {
                if (!"LOCAL".equals(text(targetReference, "reference_kind"))
                        || !entities.containsKey(text(targetReference, "stable_id")))
                    errors.add("Declaration relation requires a local entity target: " + relationId);
                validateDeclarationRelation(text(relation, "source_id"), text(relation, "kind"),
                        targetReference, entities, files, relationId, errors);
                return;
            }
            requireMember(sites.keySet(), text(relation, "site_id"), "Relation site", errors);
            JsonNode site = sites.get(text(relation, "site_id"));
            if (site != null && (!text(relation, "source_id").equals(text(site, "caller_id"))
                    || !relation.path("declared_target").equals(site.path("declared_target"))
                    || !site.path("receiver_static_type_reference")
                    .equals(site.path("declared_target").path("receiver_type_reference"))
                    || !targetConsistent(targetReference, relation.path("declared_target"))))
                errors.add("Relation occurrence disagrees with its InvocationSite: " + relationId);
            String key = text(relation, "site_id") + "|" + text(relation, "kind") + "|"
                    + relation.path("occurrence_index").asInt();
            if (!occurrenceKeys.add(key)) errors.add("Duplicate relation occurrence: " + key);
            validateResolution(relation.path("declared_target"), entities, admittedEntityIds,
                    "EXECUTABLE", diagnostics, referenceScope,
                    relationSourceFile(text(relation, "source_id"), entities, files),
                    "Relation", errors);
            validateExecutableOwner(relation.path("declared_target"), entities,
                    "Relation " + relationId, errors);
        });
        sites.keySet().forEach(site -> {
            int expected = "METHOD_REFERENCE".equals(text(sites.get(site), "kind")) ? 0 : 1;
            if (relationsPerSite.getOrDefault(site, 0) != expected)
                errors.add("InvocationSite declared-call relation cardinality differs from kind: " + site);
        });

        for (JsonNode diagnostic : bundle.path("diagnostics")) {
            try {
                DiagnosticCode code = DiagnosticCode.valueOf(text(diagnostic, "code")
                        .substring("M2M-".length()).replace('-', '_'));
                Map<String, String> parameters = new HashMap<>();
                diagnostic.path("parameters").fields().forEachRemaining(entry ->
                        parameters.put(entry.getKey(), entry.getValue().asText()));
                List<String> relatedIds = new ArrayList<>();
                diagnostic.path("related_fact_ids").forEach(value -> relatedIds.add(value.asText()));
                SourceSpan location = diagnostic.has("location")
                        ? diagnosticSpan(diagnostic.path("location")) : null;
                String recomputed = DiagnosticFactory.recomputeId(code,
                        DiagnosticStage.valueOf(text(diagnostic, "stage")), location, parameters, relatedIds);
                if (!recomputed.equals(text(diagnostic, "diagnostic_id")))
                    errors.add("Diagnostic ID is not recomputable: " + text(diagnostic, "diagnostic_id"));
                if (!code.category().name().equals(text(diagnostic, "category")))
                    errors.add("Diagnostic category does not match code: " + text(diagnostic, "diagnostic_id"));
            } catch (RuntimeException unknownCode) {
                errors.add("Unknown diagnostic code: " + text(diagnostic, "code"));
            }
            if (diagnostic.has("location"))
                validateSpanAndSlice(diagnostic.path("location"), null,
                        files.get(text(diagnostic.path("location"), "file_id")), "Diagnostic", context, errors);
            for (JsonNode related : diagnostic.path("related_fact_ids"))
                requireMember(allIds, related.asText(), "Diagnostic related fact", errors);
        }
        validateCoverage(bundle, files.keySet(), diagnostics, errors);
        validateMode(bundle, errors);
        extensions.values().forEach(extension -> {
            String namespace = text(extension, "namespace");
            if (extension.path("required_semantics").asBoolean() && !supportedRequiredExtensions.contains(namespace))
                errors.add("Unknown required extension: " + namespace);
            for (JsonNode subject : extension.path("subjects"))
                requireMember(allIds, subject.asText(), "Extension subject", errors);
        });
        errors.addAll(new JavaStaticSemanticsJsonValidator().validate(bundle).errors());
        errors.addAll(new JavaAnnotationOccurrenceJsonValidator().validate(bundle).errors());
        return new ValidationReport(errors);
    }

    private SourceSpan diagnosticSpan(JsonNode span) {
        JsonNode start = span.path("start_position");
        JsonNode end = span.path("end_position");
        return new SourceSpan(text(span, "file_id"), span.path("start_utf8_byte").asLong(),
                span.path("end_utf8_byte").asLong(), span.path("start_original_byte").asLong(),
                span.path("end_original_byte").asLong(),
                new SourcePosition(start.path("line").asInt(), start.path("column").asInt()),
                new SourcePosition(end.path("line").asInt(), end.path("column").asInt()));
    }

    private void validateRequirements(JsonNode bundle, List<String> errors) {
        Set<String> active = new HashSet<>();
        for (JsonNode requirement : bundle.path("analysis").path("active_requirements")) active.add(requirement.asText());
        for (String family : List.of("repository_snapshots", "build_units", "source_roots", "scope_decisions",
                "source_files", "entities", "java_types", "executables", "fields", "annotation_facts", "lexical_facts",
                "comment_facts", "invocation_sites", "relations", "diagnostics", "extensions")) {
            for (JsonNode record : bundle.path(family)) validateRequirementRefs(record, active, family, errors);
        }
        validateRequirementRefs(bundle.path("coverage"), active, "coverage", errors);
        for (JsonNode record : bundle.path("repository_snapshots")) requireExact(record,
                List.of("JPR-SCOPE-001", "JPR-BUILD-001", "JPR-DET-001"), "repository_snapshot", errors);
        for (JsonNode record : bundle.path("build_units")) requireExact(record,
                List.of("JPR-BUILD-001", "JPR-BUILD-002", "JPR-BUILD-003"), "build_unit", errors);
        for (JsonNode record : bundle.path("source_roots")) requireExact(record,
                List.of("JPR-SCOPE-001", "JPR-SCOPE-002", "JPR-BUILD-002"), "source_root", errors);
        for (JsonNode record : bundle.path("scope_decisions")) requireExact(record,
                List.of("JPR-SCOPE-001", "JPR-SCOPE-002"), "scope_decision", errors);
        for (JsonNode record : bundle.path("source_files")) requireExact(record,
                List.of("JPR-ID-001", "JPR-LEX-001", "JPR-SCOPE-002"), "source_file", errors);
        for (JsonNode record : bundle.path("entities")) requireExact(record, switch (text(record, "kind")) {
            case "TYPE" -> List.of("JPR-ENT-001", "JPR-ID-001", "JPR-LEX-001", "JPR-REL-001");
            case "EXECUTABLE" -> List.of("JPR-ENT-002", "JPR-ID-001", "JPR-LEX-001", "JPR-REL-001");
            case "FIELD" -> List.of("JPR-ENT-003", "JPR-ID-001", "JPR-LEX-001", "JPR-REL-001");
            default -> List.of();
        }, "entity", errors);
        for (JsonNode record : bundle.path("java_types")) requireExact(record,
                List.of("JPR-ENT-001", "JPR-ID-001", "JPR-REL-001"), "java_type", errors);
        for (JsonNode record : bundle.path("executables")) requireExact(record,
                List.of("JPR-ENT-002", "JPR-ID-001", "JPR-LEX-001"), "executable", errors);
        for (JsonNode record : bundle.path("fields")) requireExact(record,
                List.of("JPR-ENT-003", "JPR-ID-001", "JPR-LEX-001", "JPR-RES-001"), "field", errors);
        for (JsonNode record : bundle.path("annotation_facts")) requireExact(record,
                List.of("JPR-ANN-001", "JPR-LEX-001", "JPR-RES-001"), "annotation", errors);
        for (JsonNode record : bundle.path("comment_facts")) requireExact(record,
                List.of("JPR-LEX-001", "JPR-LEX-002"), "comment", errors);
        for (JsonNode record : bundle.path("lexical_facts")) requireExact(record,
                List.of("JPR-LEX-001", "JPR-LEX-002"), "lexical", errors);
        for (JsonNode record : bundle.path("invocation_sites")) requireExact(record,
                List.of("JPR-LEX-001", "JPR-REL-002", "JPR-RES-001", "JPR-RES-002"), "site", errors);
        for (JsonNode record : bundle.path("relations")) requireExact(record,
                "INVOKES_DECLARED".equals(text(record, "kind"))
                        ? List.of("JPR-REL-002", "JPR-RES-001", "JPR-RES-002")
                        : List.of("JPR-REL-001"), "relation", errors);
        for (JsonNode record : bundle.path("diagnostics")) requireExact(record,
                "COVERAGE".equals(text(record, "category"))
                        ? List.of("JPR-COV-001", "JPR-DIAG-001") : List.of("JPR-DIAG-001"),
                "diagnostic", errors);
        requireExact(bundle.path("coverage"),
                List.of("JPR-COV-001", "JPR-DIAG-001", "JPR-VAL-001"), "coverage", errors);
        for (JsonNode record : bundle.path("extensions")) requireExact(record,
                List.of("JPR-REP-001", "JPR-REP-002"), "extension", errors);
    }

    private void requireExact(JsonNode record, List<String> expected, String label, List<String> errors) {
        Set<String> actual = new HashSet<>();
        for (JsonNode ref : record.path("requirement_refs")) actual.add(ref.asText());
        if (!actual.equals(Set.copyOf(expected)))
            errors.add("Non-canonical requirement references on " + label + ": " + actual
                    + " expected " + expected);
    }

    private void validateRequirementRefs(JsonNode record, Set<String> active, String label, List<String> errors) {
        JsonNode refs = record.path("requirement_refs");
        if (!refs.isArray() || refs.isEmpty()) errors.add("Missing requirement references: " + label);
        for (JsonNode ref : refs) if (!active.contains(ref.asText()))
            errors.add("Inactive requirement reference " + ref.asText() + " on " + label);
    }

    private void requireRequirement(JsonNode record, String required, String label, List<String> errors) {
        for (JsonNode ref : record.path("requirement_refs")) if (required.equals(ref.asText())) return;
        errors.add(label + " lacks mandatory requirement link " + required);
    }

    private void validateCoverage(JsonNode bundle, Set<String> files, Set<String> diagnostics,
                                  List<String> errors) {
        JsonNode coverage = bundle.path("coverage");
        boolean canonical = false;
        for (JsonNode event : coverage.path("events"))
            if (text(event.path("candidate"), "kind").contains(".")) canonical = true;
        if (canonical && finalProfileActive(bundle)) validateDerivedCanonicalCoverage(coverage, errors);
        if (!coverage.path("conserved").asBoolean()
                || coverage.path("observed_candidates").asLong() != coverage.path("terminal_candidates").asLong()
                || coverage.path("events").size() != coverage.path("terminal_candidates").asLong())
            errors.add("Coverage does not conserve");
        Set<String> candidateKeys = new HashSet<>();
        Set<String> coveredFiles = new HashSet<>();
        Set<String> scopeFiles = new HashSet<>();
        Map<String, Long> buckets = new HashMap<>();
        Map<String, Set<String>> canonicalSourceKeys = jsonCanonicalCoverageSourceKeys(bundle);
        boolean incomplete = false;
        for (JsonNode event : coverage.path("events")) {
            JsonNode candidate = event.path("candidate");
            String key = text(candidate, "dimension") + "|" + text(candidate, "kind") + "|" + text(candidate, "source_key");
            if (!candidateKeys.add(key)) errors.add("Duplicate coverage candidate: " + key);
            String family = text(candidate, "dimension") + "/" + text(candidate, "kind");
            Set<String> allowedKeys = canonicalSourceKeys.get(family);
            String state = text(event, "terminal_state");
            if (allowedKeys != null && !allowedKeys.contains(text(candidate, "source_key"))
                    && "EMITTED".equals(state))
                errors.add("Non-canonical coverage source_key for " + family + ": "
                        + text(candidate, "source_key"));
            buckets.merge(text(candidate, "dimension") + "/" + text(candidate, "kind") + "/" + state, 1L, Long::sum);
            if ("FILE".equals(text(candidate, "dimension"))) coveredFiles.add(text(candidate, "source_key"));
            if ("SCOPE".equals(text(candidate, "dimension"))) scopeFiles.add(text(candidate, "source_key"));
            if (!"EMITTED".equals(state) && !event.has("cause_code")) errors.add("Non-emitted coverage event lacks a cause: " + key);
            if (!Set.of("EMITTED", "EXCLUDED", "SKIPPED_BY_POLICY").contains(state)) incomplete = true;
            requireDiagnostics(event.path("diagnostic_ids"), diagnostics, "Coverage event", errors);
        }
        Map<String, Long> declared = new HashMap<>();
        coverage.path("terminal_buckets").fields().forEachRemaining(entry -> declared.put(entry.getKey(), entry.getValue().asLong()));
        if (!buckets.equals(declared)) errors.add("Coverage bucket counts do not match events");
        Set<String> parsedFiles = new HashSet<>();
        for (JsonNode file : bundle.path("source_files"))
            if (!"NOT_ATTEMPTED".equals(text(file, "parse_status"))) parsedFiles.add(text(file, "id"));
        if (!coveredFiles.equals(parsedFiles)) errors.add("Parsed source files do not have exactly one file coverage event");
        if (!scopeFiles.equals(files)) errors.add("Source files do not have exactly one scope coverage event");
        if (coverage.path("silent_loss_count").asLong() != 0) errors.add("Coverage reports silent loss");
        if (canonical) validateCanonicalCoverageVocabulary(bundle, canonicalSourceKeys, errors);
        else validateLegacyCoverageVocabulary(bundle, errors);
        if (incomplete && !hasDisposition(bundle, "MODE_DOWNGRADED")
                && !hasDisposition(bundle, "FACT_DROPPED") && !hasDisposition(bundle, "FILE_PARTIAL"))
            errors.add("Incomplete coverage requires a normalized degradation/loss diagnostic");
    }

    private void validateDerivedCanonicalCoverage(JsonNode coverage, List<String> errors) {
        Map<String, Long> eventCounts = new HashMap<>();
        Set<String> candidateKeys = new HashSet<>();
        long unobservable = 0;
        for (JsonNode event : coverage.path("events")) {
            JsonNode candidate = event.path("candidate");
            eventCounts.merge(text(candidate, "kind"), 1L, Long::sum);
            candidateKeys.add(text(candidate, "dimension") + "|" + text(candidate, "kind") + "|"
                    + text(candidate, "source_key"));
            if ("UNOBSERVABLE_DENOMINATOR".equals(text(event, "terminal_state"))) unobservable++;
        }
        Map<String, String> encodedDefinitions = new HashMap<>();
        coverage.path("denominator_definitions").fields().forEachRemaining(entry ->
                encodedDefinitions.put(entry.getKey(), entry.getValue().asText(null)));
        boolean numeric = encodedDefinitions.values().stream().allMatch(value ->
                value != null && value.matches("count=(0|[1-9][0-9]*)"));
        boolean descriptive = encodedDefinitions.values().stream().allMatch(value ->
                value != null && !value.isBlank() && !value.startsWith("count="));
        if (!numeric && !descriptive)
            errors.add("Coverage denominator definitions mix or misuse encodings");
        Map<String, Long> denominators = new HashMap<>();
        long nativeTotal = 0;
        for (Map.Entry<String, String> definition : encodedDefinitions.entrySet()) {
            try {
                long count = numeric
                        ? Long.parseLong(definition.getValue().substring("count=".length()))
                        : eventCounts.getOrDefault(definition.getKey(), 0L);
                nativeTotal = Math.addExact(nativeTotal, count);
                denominators.put(definition.getKey(), count);
            } catch (ArithmeticException | NumberFormatException exception) {
                errors.add("Coverage denominator is out of range: " + definition.getKey());
            }
        }
        long terminal = coverage.path("events").size();
        long silentLoss = Math.max(0L, nativeTotal - terminal);
        boolean checksPass = denominators.keySet().equals(eventCounts.keySet());
        for (Map.Entry<String, Long> denominator : denominators.entrySet()) {
            boolean expected = eventCounts.getOrDefault(denominator.getKey(), 0L).equals(denominator.getValue());
            JsonNode asserted = coverage.path("conservation_checks").get(denominator.getKey());
            if (asserted == null || asserted.asBoolean() != expected)
                errors.add("Coverage conservation check is not derived for " + denominator.getKey());
            checksPass &= expected;
        }
        boolean conserved = checksPass && candidateKeys.size() == terminal && terminal == nativeTotal;
        if (coverage.path("observed_candidates").asLong(-1) != nativeTotal
                || coverage.path("terminal_candidates").asLong(-1) != terminal
                || coverage.path("unobservable_denominators").asLong(-1) != unobservable
                || coverage.path("silent_loss_count").asLong(-1) != silentLoss
                || coverage.path("conserved").asBoolean() != conserved
                || !text(coverage, "invariant_status").equals(conserved ? "SATISFIED" : "VIOLATED")) {
            errors.add("Coverage producer verdict fields do not equal independently recomputed values");
        }
    }

    private void validateLegacyCoverageVocabulary(JsonNode bundle, List<String> errors) {
        JsonNode coverage = bundle.path("coverage");
        Set<String> parsedFiles = new HashSet<>();
        for (JsonNode file : bundle.path("source_files"))
            if (!"NOT_ATTEMPTED".equals(text(file, "parse_status"))) parsedFiles.add(text(file, "id"));
        Map<String, Long> expectedDenominators = Map.of(
                "SCOPE/scope-file", (long) bundle.path("source_files").size(),
                "FILE/source-file", (long) parsedFiles.size(),
                "ENTITY/declaration", (long) bundle.path("entities").size()
                        + jsonNonMaterializedEntityCandidates(bundle),
                "RELATION/declaration", countRelations(bundle, false),
                "RELATION/invocation", countRelations(bundle, true),
                "ANNOTATION/annotation", (long) bundle.path("annotation_facts").size(),
                "LEXICAL/comment", (long) bundle.path("comment_facts").size(),
                "LEXICAL/identifier", (long) bundle.path("lexical_facts").size(),
                "RESOLUTION/attempt", jsonResolutionFactCount(bundle));
        expectedDenominators.forEach((key, actualFacts) -> {
            String value = coverage.path("denominator_definitions").path(key).asText(null);
            if (!java.util.Objects.equals(value, "count=" + actualFacts))
                errors.add("Coverage denominator/fact mismatch for " + key + ": " + value + " vs " + actualFacts);
            long events = 0;
            for (JsonNode event : coverage.path("events")) {
                JsonNode candidate = event.path("candidate");
                if (key.startsWith("RESOLUTION/") ? "RESOLUTION".equals(text(candidate, "dimension"))
                        : key.equals(text(candidate, "dimension") + "/" + text(candidate, "kind"))) events++;
            }
            if (events != actualFacts)
                errors.add("Coverage event/fact mismatch for " + key + ": " + events + " vs " + actualFacts);
        });
    }

    private void validateCanonicalCoverageVocabulary(JsonNode bundle,
                                                       Map<String, Set<String>> canonicalSourceKeys,
                                                       List<String> errors) {
        JsonNode coverage = bundle.path("coverage");
        long parsedFiles = 0;
        for (JsonNode file : bundle.path("source_files"))
            if (!"NOT_ATTEMPTED".equals(text(file, "parse_status"))) parsedFiles++;
        Map<String, Long> expected = new HashMap<>(Map.of(
                "scope.file", (long) bundle.path("source_files").size(),
                "file.parse", parsedFiles,
                "entity.declaration", (long) bundle.path("entities").size()
                        + jsonNonMaterializedEntityCandidates(bundle),
                "relation.declaration", countRelations(bundle, false),
                "relation.invocation", canonicalCandidateCount(coverage.path("events"),
                        "relation.invocation", canonicalSourceKeys.get("RELATION/relation.invocation")),
                "annotation.value", canonicalCandidateCount(coverage.path("events"), "annotation.value",
                        canonicalSourceKeys.get("ANNOTATION/annotation.value")),
                "comment.record", (long) bundle.path("comment_facts").size(),
                "lexical.identifier", (long) bundle.path("lexical_facts").size(),
                "resolution.candidate", canonicalCandidateCount(coverage.path("events"),
                        "resolution.candidate", canonicalSourceKeys.get("RESOLUTION/resolution.candidate"))));
        Map<String, Long> eventCounts = new HashMap<>();
        for (JsonNode event : coverage.path("events"))
            eventCounts.merge(text(event.path("candidate"), "kind"), 1L, Long::sum);
        if (finalProfileActive(bundle))
            expected.put("annotation.record", canonicalCandidateCount(coverage.path("events"),
                    "annotation.record", canonicalSourceKeys.get("ANNOTATION/annotation.record")));
        else if (eventCounts.containsKey("annotation.record")
                || coverage.path("denominator_definitions").has("annotation.record"))
            expected.put("annotation.record", eventCounts.getOrDefault("annotation.record", 0L));
        if (eventCounts.containsKey("normalization.native-denominator"))
            expected.put("normalization.native-denominator",
                    eventCounts.get("normalization.native-denominator"));
        expected.forEach((kind, factCount) -> {
            long eventCount = eventCounts.getOrDefault(kind, 0L);
            if (eventCount != factCount)
                errors.add("Coverage event/fact mismatch for " + kind + ": " + eventCount + " vs " + factCount);
        });
        eventCounts.keySet().stream().filter(kind -> !expected.containsKey(kind))
                .forEach(kind -> errors.add("Unknown canonical coverage candidate kind: " + kind));
        Set<String> declaredKinds = new HashSet<>();
        coverage.path("denominator_definitions").fieldNames().forEachRemaining(declaredKinds::add);
        if (!declaredKinds.equals(eventCounts.keySet()))
            errors.add("Coverage denominator definitions do not match canonical event kinds: "
                    + declaredKinds + " vs " + eventCounts.keySet());
        Set<String> checkedKinds = new HashSet<>();
        coverage.path("conservation_checks").fieldNames().forEachRemaining(checkedKinds::add);
        if (!checkedKinds.equals(declaredKinds))
            errors.add("Coverage conservation checks do not match canonical denominator definitions");
    }

    private long jsonNonMaterializedEntityCandidates(JsonNode bundle) {
        long count = 0;
        for (JsonNode event : bundle.path("coverage").path("events")) {
            if ("ENTITY".equals(text(event.path("candidate"), "dimension"))
                    && ("SKIPPED_BY_POLICY".equals(text(event, "terminal_state"))
                    || jsonDiagnosedAnonymousConstructorGap(bundle, event))) count++;
        }
        return count;
    }

    private boolean jsonDiagnosedAnonymousConstructorGap(JsonNode bundle, JsonNode event) {
        if (!"DROPPED_EXPLICIT".equals(text(event, "terminal_state"))
                || !"ANONYMOUS_CONSTRUCTOR_NOT_MATERIALIZED".equals(text(event, "cause_code"))) return false;
        for (JsonNode type : bundle.path("java_types")) {
            String owner = text(type, "entity_id");
            if (!"ANONYMOUS".equals(text(type, "nesting_kind"))
                    || !(owner + "#<init>").equals(text(event.path("candidate"), "source_key"))) continue;
            boolean materialized = false;
            for (JsonNode executable : bundle.path("executables"))
                if (owner.equals(text(executable, "owner_type_id"))
                        && "CONSTRUCTOR".equals(text(executable, "executable_kind"))) materialized = true;
            if (materialized) return false;
            for (JsonNode diagnostic : bundle.path("diagnostics"))
                if (org.mono2micro.parser.diagnostics.DiagnosticCode.GENERATED_MEMBER_GAP.stableCode().equals(text(diagnostic, "code"))
                        && "FACT_DROPPED".equals(text(diagnostic, "disposition"))
                        && owner.equals(text(diagnostic.path("parameters"), "owner_entity_id"))
                        && "CONSTRUCTOR".equals(text(diagnostic.path("parameters"), "member_kind"))
                        && containsText(event.path("diagnostic_ids"), text(diagnostic, "diagnostic_id"))
                        && containsText(diagnostic.path("related_fact_ids"), owner)) return true;
        }
        return false;
    }

    private boolean containsText(JsonNode values, String expected) {
        for (JsonNode value : values) if (expected.equals(value.asText())) return true;
        return false;
    }

    private boolean finalProfileActive(JsonNode bundle) {
        for (JsonNode profile : bundle.path("analysis").path("active_profiles"))
            if (org.mono2micro.parser.representation.JavaStaticSemanticsExtension.PROFILE_ID
                    .equals(profile.asText())) return true;
        return false;
    }

    private long canonicalCandidateCount(JsonNode events, String kind, Set<String> materializedSourceKeys) {
        long count = materializedSourceKeys.size();
        for (JsonNode event : events) {
            if (kind.equals(text(event.path("candidate"), "kind"))
                    && !"EMITTED".equals(text(event, "terminal_state"))
                    && !materializedSourceKeys.contains(text(event.path("candidate"), "source_key"))) count++;
        }
        return count;
    }

    private Map<String, Set<String>> jsonCanonicalCoverageSourceKeys(JsonNode bundle) {
        Map<String, Set<String>> result = new HashMap<>();
        result.put("SCOPE/scope-file", values(bundle.path("source_files"), "id"));
        result.put("SCOPE/scope.file", result.get("SCOPE/scope-file"));
        Set<String> parsedFiles = new HashSet<>();
        for (JsonNode file : bundle.path("source_files"))
            if (!"NOT_ATTEMPTED".equals(text(file, "parse_status"))) parsedFiles.add(text(file, "id"));
        result.put("FILE/source-file", parsedFiles);
        result.put("FILE/file.parse", parsedFiles);
        Set<String> entities = values(bundle.path("entities"), "id");
        for (JsonNode type : bundle.path("java_types"))
            if ("ANONYMOUS".equals(text(type, "nesting_kind"))) entities.add(text(type, "entity_id") + "#<init>");
        result.put("ENTITY/declaration", entities);
        result.put("ENTITY/entity.declaration", entities);
        Set<String> declarationRelations = new HashSet<>();
        Set<String> invocationRelations = new HashSet<>();
        for (JsonNode relation : bundle.path("relations"))
            ("INVOKES_DECLARED".equals(text(relation, "kind"))
                    ? invocationRelations : declarationRelations).add(text(relation, "id"));
        result.put("RELATION/declaration", declarationRelations);
        result.put("RELATION/relation.declaration", declarationRelations);
        result.put("RELATION/invocation", invocationRelations);
        result.put("RELATION/relation.invocation", invocationRelations);
        result.put("ANNOTATION/annotation", values(bundle.path("annotation_facts"), "id"));
        result.put("ANNOTATION/annotation.record", result.get("ANNOTATION/annotation"));
        result.put("LEXICAL/comment", values(bundle.path("comment_facts"), "id"));
        result.put("LEXICAL/comment.record", result.get("LEXICAL/comment"));
        result.put("LEXICAL/identifier", values(bundle.path("lexical_facts"), "id"));
        result.put("LEXICAL/lexical.identifier", result.get("LEXICAL/identifier"));
        Set<String> fields = new HashSet<>();
        for (JsonNode field : bundle.path("fields")) fields.add(text(field, "entity_id") + "#declaredType");
        result.put("RESOLUTION/declared-type", fields);
        Set<String> sites = new HashSet<>();
        for (JsonNode site : bundle.path("invocation_sites")) sites.add(text(site, "id") + "#declaredTarget");
        result.put("RESOLUTION/declared-target", sites);
        Set<String> annotationTypes = new HashSet<>();
        Set<String> annotationValues = new HashSet<>();
        for (JsonNode annotation : bundle.path("annotation_facts")) {
            String id = text(annotation, "id");
            annotationTypes.add(id + "#annotationType");
            jsonAnnotationMemberSourceKeys(id + "#value:", annotation.path("member_values"), annotationValues);
        }
        result.put("RESOLUTION/annotation-type", annotationTypes);
        result.put("RESOLUTION/annotation-value", annotationValues);
        Set<String> annotationStructuralValues = new HashSet<>();
        for (JsonNode annotation : bundle.path("annotation_facts"))
            jsonAnnotationMemberStructuralSourceKeys(text(annotation, "id") + "#value:",
                    annotation.path("member_values"), annotationStructuralValues);
        result.put("ANNOTATION/annotation.value", annotationStructuralValues);
        Set<String> resolutionCandidates = new HashSet<>();
        resolutionCandidates.addAll(fields);
        resolutionCandidates.addAll(sites);
        resolutionCandidates.addAll(annotationTypes);
        resolutionCandidates.addAll(annotationValues);
        result.put("RESOLUTION/resolution.candidate", resolutionCandidates);
        return result;
    }

    private Set<String> values(JsonNode records, String field) {
        Set<String> result = new HashSet<>();
        for (JsonNode record : records) result.add(text(record, field));
        return result;
    }

    private void jsonAnnotationMemberSourceKeys(String parent, JsonNode members, Set<String> into) {
        for (JsonNode member : members) {
            String path = parent + "|member=" + text(member, "member_name");
            into.add(path);
            jsonAnnotationValueSourceKeys(path, member.path("normalized_value"), into);
        }
    }

    private void jsonAnnotationValueSourceKeys(String parent, JsonNode value, Set<String> into) {
        switch (text(value, "kind")) {
            case "NESTED_ANNOTATION" -> jsonAnnotationMemberSourceKeys(parent, value.path("member_values"), into);
            case "ARRAY" -> {
                int index = 0;
                for (JsonNode element : value.path("elements"))
                    jsonAnnotationValueSourceKeys(parent + "|element=" + index++, element, into);
            }
            case "CONSTANT" -> jsonAnnotationValueSourceKeys(parent + "|constant", value.path("value"), into);
            default -> { }
        }
    }

    private void jsonAnnotationMemberStructuralSourceKeys(String parent, JsonNode members, Set<String> into) {
        for (JsonNode member : members) {
            String path = parent + "|member=" + text(member, "member_name");
            into.add(path);
            jsonAnnotationStructuralSourceKeys(path, member.path("normalized_value"), into);
        }
    }

    private void jsonAnnotationStructuralSourceKeys(String parent, JsonNode value, Set<String> into) {
        switch (text(value, "kind")) {
            case "NESTED_ANNOTATION" ->
                    jsonAnnotationMemberStructuralSourceKeys(parent, value.path("member_values"), into);
            case "ARRAY" -> {
                int index = 0;
                for (JsonNode element : value.path("elements")) {
                    String path = parent + "|element=" + index++;
                    into.add(path);
                    jsonAnnotationStructuralSourceKeys(path, element, into);
                }
            }
            case "CONSTANT" -> {
                String path = parent + "|constant";
                into.add(path);
                jsonAnnotationStructuralSourceKeys(path, value.path("value"), into);
            }
            default -> { }
        }
    }

    private boolean scopeManifestEvidence(String reference, String scopeManifestHash) {
        return reference.equals("scope-manifest:" + scopeManifestHash)
                || reference.matches("fixture:[A-Za-z0-9][A-Za-z0-9._-]*:variant:"
                + "[A-Za-z0-9][A-Za-z0-9._-]*");
    }

    private void validateProjectExcludedReferences(JsonNode node, Map<String, JsonNode> roots,
                                                    Map<String, JsonNode> decisions, List<String> errors) {
        Set<String> excludedDecisionRoots = new HashSet<>();
        decisions.values().forEach(decision -> {
            if ("SOURCE_ROOT".equals(text(decision, "subject_kind"))
                    && "EXCLUDED".equals(text(decision, "inclusion_state")))
                excludedDecisionRoots.add(text(decision, "subject_id"));
        });
        validateProjectExcludedNode(node, roots, excludedDecisionRoots, "", errors);
    }

    private void validateProjectExcludedNode(JsonNode node, Map<String, JsonNode> roots,
                                             Set<String> excludedDecisionRoots, String path,
                                             List<String> errors) {
        if (node.isObject()) {
            String kind = node.path("reference_kind").asText(node.path("referenceKind").asText());
            if ("PROJECT_EXCLUDED".equals(kind)) {
                String rootId = node.path("scope_root_id").asText(node.path("scopeRootId").asText());
                JsonNode root = roots.get(rootId);
                if (rootId.isBlank() || root == null)
                    errors.add(path + " PROJECT_EXCLUDED scope_root_id is absent or unknown");
                else if (!"EXCLUDED".equals(text(root, "inclusion_state")))
                    errors.add(path + " PROJECT_EXCLUDED root is not EXCLUDED");
                if (!excludedDecisionRoots.contains(rootId))
                    errors.add(path + " PROJECT_EXCLUDED root lacks an EXCLUDED scope decision");
            }
            node.fields().forEachRemaining(entry -> validateProjectExcludedNode(entry.getValue(), roots,
                    excludedDecisionRoots, path + "/" + entry.getKey(), errors));
        } else if (node.isArray()) {
            for (int index = 0; index < node.size(); index++)
                validateProjectExcludedNode(node.get(index), roots, excludedDecisionRoots,
                        path + "/" + index, errors);
        }
    }

    private void validateMode(JsonNode bundle, List<String> errors) {
        JsonNode analysis = bundle.path("analysis");
        String requested = text(analysis, "requested_mode");
        String achieved = text(analysis, "achieved_mode");
        if ("DEGRADED".equals(requested) && "FULL".equals(achieved)) errors.add("Achieved mode exceeds requested mode");
        if ("FULL".equals(requested) && "DEGRADED".equals(achieved)) {
            boolean found = false;
            for (JsonNode diagnostic : bundle.path("diagnostics"))
                if ("M2M-MODE-DOWNGRADED".equals(text(diagnostic, "code"))
                        && "MODE_DOWNGRADED".equals(text(diagnostic, "disposition"))) found = true;
            if (!found) errors.add("FULL to DEGRADED requires MODE_DOWNGRADED diagnostic");
        }
        if ("FULL".equals(achieved)) {
            if (bundle.path("coverage").path("unobservable_denominators").asLong() != 0)
                errors.add("Achieved FULL conflicts with unobservable denominators");
            for (JsonNode file : bundle.path("source_files"))
                if ("INCLUDED".equals(text(file, "inclusion_state"))
                        && !"PARSED_FULL".equals(text(file, "parse_status")))
                    errors.add("Achieved FULL conflicts with partial included files");
            for (JsonNode relation : bundle.path("relations")) {
                if (!relation.has("declared_target")) continue;
                if (incomplete(relation.path("declared_target")))
                    errors.add("Achieved FULL conflicts with incomplete resolution");
            }
            for (JsonNode field : bundle.path("fields"))
                if (incomplete(field.path("declared_type")))
                    errors.add("Achieved FULL conflicts with incomplete field resolution");
            for (JsonNode annotation : bundle.path("annotation_facts")) {
                if (incomplete(annotation.path("annotation_type")))
                    errors.add("Achieved FULL conflicts with incomplete annotation resolution");
                for (JsonNode value : flattenAnnotationValues(annotation.path("member_values")))
                    if (incomplete(value.path("resolution")))
                        errors.add("Achieved FULL conflicts with incomplete annotation-value resolution");
            }
        }
    }

    private boolean incomplete(JsonNode resolution) {
        return Set.of("RECOVERED_PARTIAL", "AMBIGUOUS", "UNRESOLVED", "NOT_ATTEMPTED", "FAILED")
                .contains(text(resolution, "status"));
    }

    private AuthoritativeModuleVisibility.Graph moduleVisibility(
            Map<String, JsonNode> units, Map<String, JsonNode> roots,
            Map<String, JsonNode> files, List<String> errors) {
        Map<String, String> modulePaths = new HashMap<>();
        Map<String, List<String>> dependencyEdges = new HashMap<>();
        units.forEach((id, unit) -> {
            modulePaths.put(id, text(unit, "module_path"));
            List<String> edges = new ArrayList<>();
            JsonNode declaredEdges = unit.get("dependency_edges");
            if (declaredEdges == null || !declaredEdges.isArray()) {
                errors.add("BuildUnit dependency_edges must be an explicit array: " + id);
            } else {
                declaredEdges.forEach(edge -> {
                    if (!edge.isTextual())
                        errors.add("BuildUnit dependency edge must be textual: " + id);
                    else edges.add(edge.textValue());
                });
            }
            dependencyEdges.put(id, List.copyOf(edges));
        });
        Map<String, String> rootModules = new HashMap<>();
        roots.forEach((id, root) -> rootModules.put(id, text(root, "build_unit_id")));
        Map<String, String> fileRoots = new HashMap<>();
        files.forEach((id, file) -> fileRoots.put(id, text(file, "source_root_id")));
        try {
            return AuthoritativeModuleVisibility.fromCanonical(
                    modulePaths, dependencyEdges, rootModules, fileRoots);
        } catch (IllegalArgumentException invalid) {
            errors.add("Canonical module visibility is invalid: " + invalid.getMessage());
            return null;
        }
    }

    private String entityFile(String entityId, Map<String, JsonNode> entities) {
        JsonNode entity = entities.get(entityId);
        return entity == null ? null : text(entity, "file_id");
    }

    private String relationSourceFile(
            String sourceId, Map<String, JsonNode> entities,
            Map<String, JsonNode> files) {
        if (files.containsKey(sourceId)) return sourceId;
        return entityFile(sourceId, entities);
    }

    private void validateResolution(JsonNode resolution, Map<String, JsonNode> entities,
                                    Set<String> admittedEntityIds,
                                    String expectedTargetKind, Set<String> diagnostics,
                                    ReferenceScope referenceScope,
                                    String sourceFileId,
                                    String label, List<String> errors) {
        if (!resolution.isObject()) {
            errors.add(label + " resolution must be an object");
            return;
        }
        requireResolutionShape(resolution, label, errors);
        String status = text(resolution, "status");
        JsonNode target = resolution.path("target");
        boolean requested = resolution.path("requested").asBoolean();
        boolean attempted = resolution.path("attempted").asBoolean();
        int candidateCount = resolution.path("candidates").size();
        validateReference(target, entities, admittedEntityIds, expectedTargetKind,
                referenceScope, sourceFileId, label + " target", errors);
        for (String field : List.of("declaring_type_reference", "receiver_type_reference"))
            validateReference(resolution.path(field), entities, admittedEntityIds, "TYPE",
                    referenceScope, sourceFileId, label + " " + field, errors);
        for (JsonNode candidate : resolution.path("candidates"))
            validateReference(candidate, entities, admittedEntityIds, expectedTargetKind,
                    referenceScope, sourceFileId, label + " candidate", errors);
        if (!resolutionTargetDescriptorConsistent(resolution, expectedTargetKind))
            errors.add(label + " resolution descriptor disagrees with its target descriptor");
        requireDiagnostics(resolution.path("diagnostic_ids"), diagnostics, label, errors);
        if (Set.of("RECOVERED_PARTIAL", "AMBIGUOUS", "UNRESOLVED", "NOT_ATTEMPTED", "FAILED").contains(status)
                && resolution.path("diagnostic_ids").isEmpty())
            errors.add(label + " incomplete resolution lacks a diagnostic");
        if ("RESOLVED_LOCAL".equals(status) && !"LOCAL".equals(text(target, "reference_kind")))
            errors.add(label + " has wrong local target tag");
        if ("RESOLVED_PROJECT_EXCLUDED".equals(status) && !"PROJECT_EXCLUDED".equals(text(target, "reference_kind")))
            errors.add(label + " has wrong excluded target tag");
        if ("RESOLVED_EXTERNAL".equals(status) && !"EXTERNAL".equals(text(target, "reference_kind")))
            errors.add(label + " has wrong external target tag");
        if (Set.of("RESOLVED_LOCAL", "RESOLVED_PROJECT_EXCLUDED", "RESOLVED_EXTERNAL").contains(status)
                && (target.isMissingNode() || candidateCount != 0 || !requested || !attempted))
            errors.add(label + " resolved status violates target cardinality");
        if ("RECOVERED_PARTIAL".equals(status)
                && (!requested || !attempted || candidateCount > 1 || !resolution.has("cause_code")))
            errors.add(label + " partial recovery violates cardinality");
        if ("AMBIGUOUS".equals(status)
                && (!target.isMissingNode() || !requested || !attempted
                || (candidateCount < 2 && !"UNENUMERATED_AMBIGUITY".equals(text(resolution, "cause_code")))))
            errors.add(label + " ambiguity violates candidate cardinality");
        if ("UNRESOLVED".equals(status)
                && (!target.isMissingNode() || candidateCount != 0 || !requested || !attempted
                || !resolution.has("descriptor") || !resolution.has("cause_code")))
            errors.add(label + " unresolved status violates target cardinality");
        if ("NOT_ATTEMPTED".equals(status)
                && (!target.isMissingNode() || candidateCount != 0 || attempted || !resolution.has("cause_code")))
            errors.add(label + " not-attempted status violates target cardinality");
        if (Set.of("NOT_APPLICABLE", "EXCLUDED", "FAILED").contains(status)
                && (!target.isMissingNode() || candidateCount != 0 || !resolution.has("cause_code")))
            errors.add(label + " status violates empty-target cardinality");
    }

    private void requireResolutionShape(JsonNode resolution, String label,
                                        List<String> errors) {
        JsonNode status = resolution.get("status");
        if (status == null || !status.isTextual()
                || !org.mono2micro.parser.representation.JavaStaticSemanticsExtension
                .RESOLUTION_STATUSES.contains(status.textValue()))
            errors.add(label + " resolution status is absent, non-textual, or unknown");
        for (String field : List.of("requested", "attempted")) {
            JsonNode value = resolution.get(field);
            if (value == null || !value.isBoolean())
                errors.add(label + " resolution " + field + " must be an explicit boolean");
        }
        JsonNode candidates = resolution.get("candidates");
        if (candidates == null || !candidates.isArray())
            errors.add(label + " resolution candidates must be an explicit array");
        JsonNode diagnosticIds = resolution.get("diagnostic_ids");
        if (diagnosticIds == null || !diagnosticIds.isArray())
            errors.add(label + " resolution diagnostic_ids must be an explicit array");
        for (String field : List.of("target", "declaring_type_reference",
                "receiver_type_reference")) {
            JsonNode value = resolution.get(field);
            if (value != null && !value.isObject())
                errors.add(label + " resolution " + field + " must be an object when present");
        }
    }

    private boolean resolutionTargetDescriptorConsistent(
            JsonNode resolution, String expectedTargetKind) {
        JsonNode target = resolution.path("target");
        if (target.isMissingNode() || target.isNull() || expectedTargetKind == null) return true;
        String targetDescriptor = referenceDescriptor(target);
        String resolutionDescriptor = text(resolution, "descriptor");
        if (java.util.Objects.equals(resolutionDescriptor, targetDescriptor)) return true;
        JsonNode declaring = resolution.path("declaring_type_reference");
        if (!"EXECUTABLE".equals(expectedTargetKind)
                || !"LOCAL".equals(text(target, "reference_kind"))
                || !"LOCAL".equals(text(declaring, "reference_kind"))
                || targetDescriptor == null) return false;
        return java.util.Objects.equals(resolutionDescriptor,
                text(declaring, "descriptor") + "." + targetDescriptor);
    }

    private void validateReference(JsonNode reference, Map<String, JsonNode> entities,
                                   Set<String> admittedEntityIds,
                                   String expectedKind, ReferenceScope referenceScope,
                                   String sourceFileId,
                                   String label, List<String> errors) {
        if (reference == null || reference.isMissingNode() || reference.isNull()) return;
        if (!reference.isObject()) {
            errors.add(label + " reference must be an object");
            return;
        }
        String kind = text(reference, "reference_kind");
        if ("LOCAL".equals(kind)) {
            String id = text(reference, "stable_id");
            JsonNode target = entities.get(id);
            if (target == null) errors.add("Dangling " + label + " local target: " + id);
            else {
                if (expectedKind != null && !expectedKind.equals(text(target, "kind")))
                    errors.add(label + " local target has the wrong entity kind: " + id);
                if (!admittedEntityIds.contains(id))
                    errors.add(label + " local target is outside admitted scope: " + id);
                if (referenceScope.visibility() != null
                        && !referenceScope.visibility().visible(sourceFileId,
                        text(target, "file_id")))
                    errors.add(label + " local target is not visible from its source module: " + id);
            }
        } else if ("PROJECT_EXCLUDED".equals(kind)) {
            if (entities.containsKey(text(reference, "stable_id")))
                errors.add(label + " PROJECT_EXCLUDED target is present in the admitted universe");
            String rootId = text(reference, "scope_root_id");
            String state = referenceScope.rootStates().get(rootId);
            if (state == null)
                errors.add(label + " PROJECT_EXCLUDED scope_root_id is unknown");
            else if (!"EXCLUDED".equals(state))
                errors.add(label + " PROJECT_EXCLUDED root is not EXCLUDED");
            if (!referenceScope.excludedDecisionRoots().contains(rootId))
                errors.add(label + " PROJECT_EXCLUDED root lacks an EXCLUDED scope decision");
        } else if ("EXTERNAL".equals(kind)) {
            if (!text(reference, "external_id").matches("external:[0-9a-f]{64}"))
                errors.add(label + " external identity is malformed");
            if (!ExternalOrigin.isPublishable(text(reference, "origin")))
                errors.add(label + " external origin is malformed or unattributed");
            if (entities.containsKey(text(reference, "external_id")))
                errors.add(label + " external target collides with a local entity");
        } else if ("CANDIDATES".equals(kind)) {
            if (!reference.path("values").isArray() || reference.path("values").size() < 2)
                errors.add(label + " candidate reference must contain at least two values");
            for (JsonNode candidate : reference.path("values"))
                validateReference(candidate, entities, admittedEntityIds, expectedKind,
                        referenceScope, sourceFileId, label, errors);
        } else if (!"UNRESOLVED".equals(kind)) {
            errors.add(label + " reference kind is absent or unknown");
        }
    }

    private void validateEntityTargetInFile(
            String targetId, Set<String> expectedKinds, String fileId,
            Map<String, JsonNode> entities, Set<String> admittedEntityIds,
            String label, List<String> errors) {
        JsonNode target = entities.get(targetId);
        if (target == null) {
            errors.add("Dangling " + label + ": " + targetId);
            return;
        }
        if (!admittedEntityIds.contains(targetId))
            errors.add(label + " is not a unique admitted entity: " + targetId);
        if (!expectedKinds.contains(text(target, "kind")))
            errors.add(label + " has an incompatible entity kind: " + text(target, "kind"));
        if (!java.util.Objects.equals(fileId, text(target, "file_id")))
            errors.add(label + " is not in the fact's source file: " + targetId);
    }

    private Set<String> lexicalTargetKinds(String role) {
        return switch (role) {
            case "TYPE" -> Set.of("TYPE");
            case "METHOD", "PARAMETER", "LOCAL" -> Set.of("EXECUTABLE");
            case "FIELD" -> Set.of("FIELD");
            default -> Set.of();
        };
    }

    private void validateCommentAssociation(
            JsonNode comment, Map<String, JsonNode> entities,
            Set<String> admittedEntityIds, List<String> errors) {
        String commentId = text(comment, "id");
        String fileId = text(comment, "file_id");
        String containment = comment.has("containment_owner_id")
                ? text(comment, "containment_owner_id") : null;
        String doc = comment.has("doc_target_id") ? text(comment, "doc_target_id") : null;
        JsonNode adjacency = comment.path("adjacency_target_ids");
        if (!adjacency.isArray()) {
            errors.add("Comment adjacency_target_ids must be an explicit array: " + commentId);
            return;
        }
        List<String> adjacentIds = new ArrayList<>();
        adjacency.forEach(value -> adjacentIds.add(value.asText()));
        List<String> targets = new ArrayList<>();
        if (containment != null) targets.add(containment);
        if (doc != null) targets.add(doc);
        targets.addAll(adjacentIds);
        for (String id : targets) {
            JsonNode entity = entities.get(id);
            if (entity == null || !admittedEntityIds.contains(id))
                errors.add("Comment association target is absent, non-unique, or outside admitted scope: "
                        + commentId + " -> " + id);
            else if (!fileId.equals(text(entity, "file_id")))
                errors.add("Comment association target is outside the comment source file: "
                        + commentId + " -> " + id);
        }
        String status = text(comment, "association_status");
        boolean shape = switch (status) {
            case "FILE_OWNED" -> containment == null && doc == null && adjacentIds.isEmpty();
            case "OWNED" -> containment == null && doc != null
                    && adjacentIds.equals(List.of(doc))
                    || containment != null && doc == null && adjacentIds.isEmpty();
            case "AMBIGUOUS" -> containment != null && doc == null && !adjacentIds.isEmpty();
            default -> false;
        };
        if (!shape)
            errors.add("Comment association status/cardinality is invalid: " + commentId);
        if ("AMBIGUOUS".equals(status) && containment != null) {
            for (String adjacent : adjacentIds) {
                JsonNode entity = entities.get(adjacent);
                if (entity != null && !containment.equals(text(entity, "owner_id")))
                    errors.add("Comment adjacency target is not directly owned by its containment owner: "
                            + commentId + " -> " + adjacent);
            }
        }
    }

    private String relationTargetKind(String kind) {
        return switch (kind) {
            case "DECLARES_TYPE" -> "TYPE";
            case "DECLARES_EXECUTABLE", "INVOKES_DECLARED" -> "EXECUTABLE";
            case "DECLARES_FIELD" -> "FIELD";
            default -> null;
        };
    }

    private void validateDeclarationRelation(
            String sourceId, String kind, JsonNode reference,
            Map<String, JsonNode> entities, Map<String, JsonNode> files,
            String relationId, List<String> errors) {
        if (!"LOCAL".equals(text(reference, "reference_kind"))) return;
        JsonNode target = entities.get(text(reference, "stable_id"));
        if (target == null) return;
        JsonNode owner = target.get("owner_id");
        if ("DECLARES_TYPE".equals(kind) && (owner == null || owner.isNull())) {
            if (!files.containsKey(sourceId)
                    || !java.util.Objects.equals(sourceId, text(target, "file_id")))
                errors.add("Top-level DECLARES_TYPE source must be the target source file: " + relationId);
            return;
        }
        if (owner == null || owner.isNull() || !java.util.Objects.equals(sourceId, owner.asText()))
            errors.add("Declaration relation source must be the target owner: " + relationId);
    }

    private void validateExecutableOwner(JsonNode resolution, Map<String, JsonNode> entities,
                                         String label, List<String> errors) {
        JsonNode target = resolution.path("target");
        JsonNode declaring = resolution.path("declaring_type_reference");
        if (!"LOCAL".equals(text(target, "reference_kind"))) return;
        if (!"LOCAL".equals(text(declaring, "reference_kind"))) {
            errors.add(label + " local executable target lacks a local declaring type");
            return;
        }
        JsonNode executable = entities.get(text(target, "stable_id"));
        JsonNode declaringType = entities.get(text(declaring, "stable_id"));
        if (declaringType == null || !"TYPE".equals(text(declaringType, "kind"))
                || executable != null && !text(executable, "owner_id")
                .equals(text(declaring, "stable_id")))
            errors.add(label + " local executable target disagrees with its declaring type");
    }

    private void validateAnnotationValues(JsonNode values, Map<String, JsonNode> entities,
                                          Set<String> admittedEntityIds,
                                          Set<String> diagnostics, ReferenceScope referenceScope,
                                          String sourceFileId,
                                          String label,
                                          List<String> errors) {
        for (JsonNode value : values) {
            String valueLabel = label + "/" + text(value, "member_name");
            JsonNode normalized = value.path("normalized_value");
            validateResolution(value.path("resolution"), entities, admittedEntityIds,
                    annotationValueTargetKind(normalized), diagnostics, referenceScope,
                    sourceFileId,
                    valueLabel, errors);
            validateNormalizedAnnotationValue(normalized, entities, admittedEntityIds, diagnostics,
                    referenceScope, sourceFileId, valueLabel, errors);
            validateAnnotationResolutionConsistency(value.path("resolution"), normalized,
                    entities, valueLabel, errors);
        }
    }

    private String annotationValueTargetKind(JsonNode normalized) {
        return switch (text(normalized, "kind")) {
            case "CONSTANT" -> "FIELD";
            case "CLASS_LITERAL", "NESTED_ANNOTATION" -> "TYPE";
            default -> null;
        };
    }

    private void validateNormalizedAnnotationValue(JsonNode normalized,
                                                   Map<String, JsonNode> entities,
                                                   Set<String> admittedEntityIds,
                                                   Set<String> diagnostics,
                                                   ReferenceScope referenceScope, String sourceFileId,
                                                   String label,
                                                   List<String> errors) {
        switch (text(normalized, "kind")) {
            case "ENUM_CONSTANT" -> validateReference(normalized.path("enum_type"), entities,
                    admittedEntityIds,
                    "TYPE", referenceScope, sourceFileId, label + " enum type", errors);
            case "CLASS_LITERAL" -> validateReference(normalized.path("type_reference"), entities,
                    admittedEntityIds,
                    "TYPE", referenceScope, sourceFileId, label + " class literal", errors);
            case "ARRAY" -> {
                for (JsonNode element : normalized.path("elements"))
                    validateNormalizedAnnotationValue(element, entities, admittedEntityIds, diagnostics,
                            referenceScope, sourceFileId, label + " array element", errors);
            }
            case "NESTED_ANNOTATION" -> {
                validateReference(normalized.path("annotation_type"), entities, admittedEntityIds, "TYPE",
                        referenceScope, sourceFileId, label + " nested annotation type", errors);
                validateAnnotationValues(normalized.path("member_values"), entities,
                        admittedEntityIds, diagnostics, referenceScope, sourceFileId,
                        label + " nested annotation", errors);
            }
            case "CONSTANT" -> {
                validateReference(normalized.path("constant_reference"), entities,
                        admittedEntityIds, "FIELD",
                        referenceScope, sourceFileId, label + " constant", errors);
                validateNormalizedAnnotationValue(normalized.path("value"), entities,
                        admittedEntityIds, diagnostics, referenceScope, sourceFileId,
                        label + " constant value", errors);
            }
            default -> { }
        }
    }

    private void validateAnnotationResolutionConsistency(JsonNode resolution, JsonNode normalized,
                                                         Map<String, JsonNode> entities,
                                                         String label, List<String> errors) {
        JsonNode expected = switch (text(normalized, "kind")) {
            case "CLASS_LITERAL" -> normalized.path("type_reference");
            case "NESTED_ANNOTATION" -> normalized.path("annotation_type");
            case "CONSTANT" -> normalized.path("constant_reference");
            default -> null;
        };
        JsonNode target = resolution.path("target");
        if (expected != null && !target.isMissingNode() && !expected.equals(target))
            errors.add(label + " normalized value disagrees with its resolution target");
        if ("ENUM_CONSTANT".equals(text(normalized, "kind"))
                && !target.isMissingNode() && !target.isNull()
                && !enumResolutionConsistent(target, normalized, entities))
            errors.add(label + " enum resolution target disagrees with its normalized value");
    }

    private boolean enumResolutionConsistent(
            JsonNode actual, JsonNode normalized, Map<String, JsonNode> entities) {
        JsonNode enumType = normalized.path("enum_type");
        if (actual.equals(enumType)) return true;
        if ("LOCAL".equals(text(actual, "reference_kind"))
                && "LOCAL".equals(text(enumType, "reference_kind"))) {
            JsonNode constant = entities.get(text(actual, "stable_id"));
            if (constant != null && "FIELD".equals(text(constant, "kind"))
                    && text(enumType, "stable_id").equals(text(constant, "owner_id"))
                    && text(normalized, "constant_name").equals(text(constant, "name"))) return true;
        }
        String actualDescriptor = referenceDescriptor(actual);
        String enumDescriptor = referenceDescriptor(enumType);
        return actualDescriptor != null && enumDescriptor != null
                && actualDescriptor.equals(enumDescriptor + "." + text(normalized, "constant_name"));
    }

    private String referenceDescriptor(JsonNode reference) {
        JsonNode descriptor = reference.get("descriptor");
        return descriptor != null && descriptor.isTextual() ? descriptor.asText() : null;
    }

    private boolean admitted(JsonNode entity, Map<String, Integer> entityIdCounts,
                             Map<String, JsonNode> files, Map<String, JsonNode> roots,
                             Map<String, List<JsonNode>> fileDecisions,
                             Map<String, List<JsonNode>> rootDecisions) {
        String entityId = text(entity, "id");
        if (entityIdCounts.getOrDefault(entityId, 0) != 1
                || !"INCLUDED".equals(text(entity, "inclusion_state"))) return false;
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

    private boolean targetConsistent(JsonNode reference, JsonNode resolution) {
        if (resolution.has("target")) return reference.equals(resolution.path("target"));
        if (!resolution.path("candidates").isEmpty())
            return "CANDIDATES".equals(text(reference, "reference_kind"))
                    && reference.path("values").equals(resolution.path("candidates"));
        String descriptor = resolution.has("descriptor") ? text(resolution, "descriptor") : text(resolution, "status");
        return "UNRESOLVED".equals(text(reference, "reference_kind"))
                && descriptor.equals(text(reference, "descriptor"));
    }

    private long countRelations(JsonNode bundle, boolean invocation) {
        long count = 0;
        for (JsonNode relation : bundle.path("relations"))
            if (invocation == "INVOKES_DECLARED".equals(text(relation, "kind"))) count++;
        return count;
    }

    private long jsonResolutionFactCount(JsonNode bundle) {
        long count = bundle.path("invocation_sites").size() + bundle.path("fields").size()
                + bundle.path("annotation_facts").size();
        for (JsonNode annotation : bundle.path("annotation_facts"))
            count += flattenAnnotationValues(annotation.path("member_values")).size();
        return count;
    }

    /**
     * Mirrors {@code AnnotationMemberOrder.flatten} on the JSON side: every annotation-value node
     * reachable through nested annotations, ordered array elements and constant wrappers. The typed
     * and JSON denominators must enumerate the same universe, so both recurse through ARRAY and
     * CONSTANT and not only through NESTED_ANNOTATION.
     */
    private List<JsonNode> flattenAnnotationValues(JsonNode memberValues) {
        List<JsonNode> flattened = new java.util.ArrayList<>();
        for (JsonNode value : memberValues) {
            flattened.add(value);
            collectAnnotationValues(value.path("normalized_value"), flattened);
        }
        return flattened;
    }

    /**
     * An annotation member mapping is canonically ordered by member name at every nesting level
     * (JPR-DET-001: nondeterministic native ordering is canonicalized, not trusted). Serialized
     * bytes that present the mapping in frontend enumeration order are rejected here rather than
     * being accepted as an equally valid encoding. Array value elements are ordered by construction
     * and are deliberately not checked.
     */
    private void validateCanonicalMemberOrder(JsonNode memberValues, String label, List<String> errors) {
        String previous = null;
        for (JsonNode value : memberValues) {
            String memberName = text(value, "member_name");
            if (previous != null && previous.compareTo(memberName) >= 0) {
                errors.add(label + " member values are not in canonical member-name order: "
                        + previous + " before " + memberName);
            }
            previous = memberName;
            collectNestedMemberMappings(value.path("normalized_value"), label, errors);
        }
    }

    private void collectNestedMemberMappings(JsonNode normalized, String label, List<String> errors) {
        switch (text(normalized, "kind")) {
            case "NESTED_ANNOTATION" -> validateCanonicalMemberOrder(normalized.path("member_values"), label, errors);
            case "ARRAY" -> {
                for (JsonNode element : normalized.path("elements"))
                    collectNestedMemberMappings(element, label, errors);
            }
            case "CONSTANT" -> collectNestedMemberMappings(normalized.path("value"), label, errors);
            default -> { }
        }
    }

    private void collectAnnotationValues(JsonNode normalized, List<JsonNode> into) {
        switch (text(normalized, "kind")) {
            case "NESTED_ANNOTATION" -> into.addAll(flattenAnnotationValues(normalized.path("member_values")));
            case "ARRAY" -> {
                for (JsonNode element : normalized.path("elements")) collectAnnotationValues(element, into);
            }
            case "CONSTANT" -> collectAnnotationValues(normalized.path("value"), into);
            default -> { }
        }
    }

    private void validateSpanAndSlice(JsonNode span, JsonNode claimedSlice, JsonNode file,
                                      String label, ValidationContext context, List<String> errors) {
        if (span == null || span.isMissingNode()) {
            if (claimedSlice != null && !claimedSlice.isMissingNode()) errors.add(label + " has a slice without a span");
            return;
        }
        if (file == null || !text(span, "file_id").equals(text(file, "id"))) {
            errors.add("Invalid source span for " + label);
            return;
        }
        long start = span.path("start_utf8_byte").asLong();
        long end = span.path("end_utf8_byte").asLong();
        long originalStart = span.path("start_original_byte").asLong();
        long originalEnd = span.path("end_original_byte").asLong();
        if (start > end || end > file.path("canonical_utf8_length").asLong()
                || originalStart > originalEnd || originalEnd > file.path("original_byte_length").asLong()) {
            errors.add("Invalid source span for " + label);
            return;
        }
        try {
            var document = context.source(text(file, "id")).document();
            int startUtf16 = document.coordinates().utf16OffsetFromUtf8(Math.toIntExact(start));
            int endUtf16 = document.coordinates().utf16OffsetFromUtf8(Math.toIntExact(end));
            var mapped = document.coordinates().spanFromUtf16(text(file, "id"), startUtf16, endUtf16);
            if (mapped.startOriginalByte() != originalStart || mapped.endOriginalByte() != originalEnd
                    || mapped.startPosition().line() != span.path("start_position").path("line").asLong()
                    || mapped.startPosition().column() != span.path("start_position").path("column").asLong()
                    || mapped.endPosition().line() != span.path("end_position").path("line").asLong()
                    || mapped.endPosition().column() != span.path("end_position").path("column").asLong()) {
                errors.add("Source span coordinate layers disagree for " + label);
                return;
            }
        } catch (RuntimeException invalidCoordinate) {
            errors.add("Source span is not on a reversible Unicode scalar boundary for " + label);
            return;
        }
        if (claimedSlice != null && !claimedSlice.isMissingNode()) {
            if (!context.source(text(file, "id")).canonicalRangeEquals(start, end, claimedSlice.asText()))
                errors.add("Exact source slice mismatch for " + label);
        }
    }

    private Map<String, JsonNode> collect(JsonNode array, Set<String> allIds, List<String> errors,
                                          boolean verifyIdentity) {
        Map<String, JsonNode> result = new HashMap<>();
        for (JsonNode record : array) {
            String id = text(record, "id");
            addUnique(id, allIds, errors);
            if (result.putIfAbsent(id, record) != null) errors.add("Duplicate id: " + id);
            if (verifyIdentity) verifyIdentity(record, errors);
        }
        return result;
    }

    private Set<String> collectIds(JsonNode array, String field, Set<String> allIds,
                                   List<String> errors, boolean verifyIdentity) {
        Set<String> result = new HashSet<>();
        for (JsonNode record : array) {
            String id = text(record, field);
            addUnique(id, allIds, errors);
            result.add(id);
            if (verifyIdentity) verifyIdentity(record, errors);
        }
        return result;
    }

    private Map<String, Integer> countBy(JsonNode array, String field) {
        Map<String, Integer> result = new HashMap<>();
        for (JsonNode record : array) result.merge(text(record, field), 1, Integer::sum);
        return result;
    }

    private boolean hasDisposition(JsonNode bundle, String disposition) {
        for (JsonNode diagnostic : bundle.path("diagnostics"))
            if (disposition.equals(text(diagnostic, "disposition"))) return true;
        return false;
    }

    private void requireDiagnostics(JsonNode references, Set<String> diagnostics,
                                    String label, List<String> errors) {
        for (JsonNode reference : references)
            requireMember(diagnostics, reference.asText(), label + " diagnostic", errors);
    }

    private void requireMember(Set<String> universe, String value, String label, List<String> errors) {
        if (!universe.contains(value)) errors.add("Dangling " + label + ": " + value);
    }

    private void addUnique(String id, Set<String> ids, List<String> errors) {
        if (!ids.add(id)) errors.add("Duplicate id: " + id);
    }

    private void verifyIdentity(JsonNode record, List<String> errors) {
        String id = text(record, "id");
        String key = text(record, "semantic_key");
        int separator = key.indexOf('|');
        int idSeparator = id.indexOf(':');
        if (separator < 1 || idSeparator < 1) { errors.add("Malformed identity material: " + id); return; }
        String expected = id.substring(0, idSeparator) + ":" + sha256(
                "identity-scheme=" + key.substring(0, separator) + "\n" + key);
        if (!expected.equals(id)) errors.add("Identity digest mismatch: " + id);
    }

    private record ReferenceScope(
            Map<String, String> rootStates, Set<String> excludedDecisionRoots,
            AuthoritativeModuleVisibility.Graph visibility) { }

    private String text(JsonNode node, String field) {
        return node.path(field).asText();
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private ValidationReport validateLegacy(JsonNode bundle) {
        List<String> errors = new ArrayList<>();
        Set<String> allIds = new HashSet<>();
        Map<String, Long> fileLengths = new HashMap<>();
        Set<String> entities = new HashSet<>();
        Set<String> sites = new HashSet<>();
        for (JsonNode file : bundle.path("source_files")) {
            addUnique(text(file, "id"), allIds, errors);
            fileLengths.put(text(file, "id"), file.path("canonical_utf8_length").asLong());
        }
        for (JsonNode entity : bundle.path("entities")) {
            String id = text(entity, "id"); addUnique(id, allIds, errors); entities.add(id); verifyIdentity(entity, errors);
        }
        for (JsonNode site : bundle.path("invocation_sites")) {
            String id = text(site, "id"); addUnique(id, allIds, errors); sites.add(id); verifyIdentity(site, errors);
        }
        for (JsonNode relation : bundle.path("relations")) {
            addUnique(text(relation, "id"), allIds, errors); verifyIdentity(relation, errors);
            requireMember(entities, text(relation, "source_id"), "relation source", errors);
            requireMember(sites, text(relation, "site_id"), "relation site", errors);
        }
        JsonNode coverage = bundle.path("coverage");
        if (!coverage.path("conserved").asBoolean()
                || coverage.path("observed_candidates").asLong() != coverage.path("terminal_candidates").asLong())
            errors.add("Coverage does not conserve");
        return new ValidationReport(errors);
    }
}
