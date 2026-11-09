package org.mono2micro.parser.validation;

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
import java.util.function.Function;
import java.util.stream.Collectors;
import org.mono2micro.parser.contract.AnalysisMode;
import org.mono2micro.parser.contract.resolution.ExternalOrigin;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.coverage.CoverageEvent;
import org.mono2micro.parser.coverage.TerminalState;
import org.mono2micro.parser.diagnostics.DiagnosticCode;
import org.mono2micro.parser.diagnostics.DiagnosticDisposition;
import org.mono2micro.parser.diagnostics.DiagnosticFactory;
import org.mono2micro.parser.representation.EntityRecord;
import org.mono2micro.parser.representation.RepresentationBundle;
import org.mono2micro.parser.representation.ScopeDecisionRecord;
import org.mono2micro.parser.representation.SourceFileRecord;
import org.mono2micro.parser.representation.SourceRootRecord;
import org.mono2micro.parser.source.SourceSpan;

public final class SemanticInvariantValidator {
    private static final String JAVA_STATIC_SEMANTICS_NAMESPACE =
            "org.mono2micro.java.staticsemantics";
    private static final String JAVA_ANNOTATION_OCCURRENCES_NAMESPACE =
            "org.mono2micro.java.annotationoccurrences";
    private final Set<String> supportedRequiredExtensions;
    private final boolean validateRunLevelExtensionReferences;
    private final boolean allowTransientExternalOrigins;

    public SemanticInvariantValidator() { this(Set.of(
            JAVA_STATIC_SEMANTICS_NAMESPACE, JAVA_ANNOTATION_OCCURRENCES_NAMESPACE)); }
    public SemanticInvariantValidator(Set<String> supportedRequiredExtensions) {
        this(supportedRequiredExtensions, true, false);
    }
    private SemanticInvariantValidator(Set<String> supportedRequiredExtensions,
                                       boolean validateRunLevelExtensionReferences,
                                       boolean allowTransientExternalOrigins) {
        this.supportedRequiredExtensions = Set.copyOf(supportedRequiredExtensions);
        this.validateRunLevelExtensionReferences = validateRunLevelExtensionReferences;
        this.allowTransientExternalOrigins = allowTransientExternalOrigins;
    }
    public static SemanticInvariantValidator beforeRunLevelLocalization() {
        return new SemanticInvariantValidator(Set.of(
                JAVA_STATIC_SEMANTICS_NAMESPACE, JAVA_ANNOTATION_OCCURRENCES_NAMESPACE), false, true);
    }

    public ValidationReport validate(RepresentationBundle bundle) {
        ValidationContext context = new ValidationContext();
        List<String> errors = new ArrayList<>();
        errors.addAll(IdentityReconstructionValidator.validate(bundle));
        validateRequirements(bundle, errors);
        Set<String> allIds = new HashSet<>();
        Set<String> diagnosticIds = new HashSet<>();
        bundle.repositorySnapshots().forEach(record -> addIdentity(record.id(), record.semanticKey(), allIds, errors));
        bundle.buildUnits().forEach(record -> addIdentity(record.id(), record.semanticKey(), allIds, errors));
        bundle.sourceRoots().forEach(record -> addIdentity(record.id(), record.semanticKey(), allIds, errors));
        bundle.scopeDecisions().forEach(record -> addIdentity(record.id(), record.semanticKey(), allIds, errors));
        bundle.sourceFiles().forEach(record -> addIdentity(record.id(), record.semanticKey(), allIds, errors));
        bundle.entities().forEach(record -> addIdentity(record.id(), record.semanticKey(), allIds, errors));
        bundle.annotationFacts().forEach(record -> addIdentity(record.id(), record.semanticKey(), allIds, errors));
        bundle.lexicalFacts().forEach(record -> addIdentity(record.id(), record.semanticKey(), allIds, errors));
        bundle.commentFacts().forEach(record -> addIdentity(record.id(), record.semanticKey(), allIds, errors));
        bundle.invocationSites().forEach(record -> addIdentity(record.id(), record.semanticKey(), allIds, errors));
        bundle.relations().forEach(record -> addIdentity(record.id(), record.semanticKey(), allIds, errors));
        bundle.diagnostics().forEach(diagnostic -> {
            if (!diagnosticIds.add(diagnostic.diagnosticId()))
                errors.add("Duplicate diagnostic id: " + diagnostic.diagnosticId());
            addUnique(diagnostic.diagnosticId(), allIds, errors);
        });
        bundle.extensions().forEach(extension -> addUnique(extension.id(), allIds, errors));

        var snapshots = ids(bundle.repositorySnapshots(), record -> record.id());
        var buildUnits = ids(bundle.buildUnits(), record -> record.id());
        var roots = ids(bundle.sourceRoots(), record -> record.id());
        Map<String, String> rootStates = bundle.sourceRoots().stream().collect(Collectors.toMap(
                record -> record.id(), record -> record.inclusionState()));
        Set<String> excludedDecisionRoots = bundle.scopeDecisions().stream()
                .filter(value -> "SOURCE_ROOT".equals(value.subjectKind())
                        && "EXCLUDED".equals(value.inclusionState()))
                .map(value -> value.subjectId()).collect(Collectors.toSet());
        Map<String, SourceFileRecord> files = bundle.sourceFiles().stream()
                .collect(Collectors.toMap(SourceFileRecord::id, Function.identity(), (first, duplicate) -> first));
        Map<String, SourceRootRecord> rootRecords = bundle.sourceRoots().stream()
                .collect(Collectors.toMap(SourceRootRecord::id, Function.identity(), (first, duplicate) -> first));
        Map<String, EntityRecord> entities = bundle.entities().stream()
                .collect(Collectors.toMap(EntityRecord::id, Function.identity(), (first, duplicate) -> first));
        AuthoritativeModuleVisibility.Graph visibility = moduleVisibility(bundle, errors);
        Map<String, Long> entityIdCounts = bundle.entities().stream()
                .collect(Collectors.groupingBy(EntityRecord::id, Collectors.counting()));
        Map<String, List<ScopeDecisionRecord>> fileDecisions = bundle.scopeDecisions().stream()
                .filter(value -> "SOURCE_FILE".equals(value.subjectKind()))
                .collect(Collectors.groupingBy(ScopeDecisionRecord::subjectId));
        Map<String, List<ScopeDecisionRecord>> rootDecisions = bundle.scopeDecisions().stream()
                .filter(value -> "SOURCE_ROOT".equals(value.subjectKind()))
                .collect(Collectors.groupingBy(ScopeDecisionRecord::subjectId));
        bundle.sourceFiles().forEach(file -> {
            List<ScopeDecisionRecord> decisions = fileDecisions.getOrDefault(file.id(), List.of());
            if (decisions.size() != 1)
                errors.add("SourceFile must have exactly one SOURCE_FILE scope decision: " + file.id());
            else if (!file.inclusionState().equals(decisions.getFirst().inclusionState()))
                errors.add("SourceFile inclusion disagrees with its scope decision: " + file.id());
        });
        // Per-file observations intentionally precede run aggregation, where the complete root
        // universe is materialized. Any root decision already present is still joined below, but
        // exhaustive one-per-root closure is a final/run-level invariant.
        if (validateRunLevelExtensionReferences) {
            bundle.sourceRoots().forEach(root -> {
                List<ScopeDecisionRecord> decisions = rootDecisions.getOrDefault(
                        root.id(), List.of());
                if (decisions.size() != 1)
                    errors.add("SourceRoot must have exactly one SOURCE_ROOT scope decision: "
                            + root.id());
                else if (!root.inclusionState().equals(
                        decisions.getFirst().inclusionState()))
                    errors.add("SourceRoot inclusion disagrees with its scope decision: "
                            + root.id());
            });
        }
        Set<String> admittedEntityIds = bundle.entities().stream()
                .filter(entity -> admitted(entity, entityIdCounts, files, rootRecords, fileDecisions,
                        rootDecisions, validateRunLevelExtensionReferences))
                .map(EntityRecord::id).collect(Collectors.toSet());
        var sites = ids(bundle.invocationSites(), record -> record.id());
        var extensions = ids(bundle.extensions(), record -> record.id());

        if (bundle.repositorySnapshots().size() != 1) errors.add("Exactly one RepositorySnapshot is required");
        bundle.buildUnits().forEach(unit -> {
            requireMember(snapshots, unit.repositorySnapshotId(), "BuildUnit snapshot", errors);
            requireDiagnostics(unit.diagnosticIds(), diagnosticIds, "BuildUnit " + unit.id(), errors);
            if (!"COMPLETE".equals(unit.completenessStatus()) && unit.diagnosticIds().isEmpty())
                errors.add("Incomplete BuildUnit lacks attributable diagnostic: " + unit.id());
        });
        bundle.sourceRoots().forEach(root -> requireMember(buildUnits, root.buildUnitId(), "SourceRoot BuildUnit", errors));
        bundle.scopeDecisions().forEach(decision -> {
            switch (decision.subjectKind()) {
                case "SOURCE_FILE" -> {
                    SourceFileRecord file = files.get(decision.subjectId());
                    if (file == null)
                        errors.add("SOURCE_FILE ScopeDecision does not join a SourceFile: "
                                + decision.id());
                    else if (!decision.path().equals(file.path())
                            || !decision.inclusionState().equals(file.inclusionState())
                            || !decision.sourceSetRole().equals(file.sourceSetRole())
                            || !decision.origin().equals(file.origin())
                            || !decision.componentRole().equals(file.componentRole()))
                        errors.add("SOURCE_FILE ScopeDecision disagrees with its SourceFile: "
                                + decision.id());
                }
                case "SOURCE_ROOT" -> {
                    SourceRootRecord root = rootRecords.get(decision.subjectId());
                    if (root == null)
                        errors.add("SOURCE_ROOT ScopeDecision does not join a SourceRoot: "
                                + decision.id());
                    else if (!decision.path().equals(root.path())
                            || !decision.inclusionState().equals(root.inclusionState())
                            || !decision.sourceSetRole().equals(root.sourceSetRole())
                            || !decision.origin().equals(root.origin()))
                        errors.add("SOURCE_ROOT ScopeDecision disagrees with its SourceRoot: "
                                + decision.id());
                }
                default -> errors.add("Unknown ScopeDecision subject kind: "
                        + decision.subjectKind());
            }
            if (decision.evidenceRefs().stream().noneMatch(ref ->
                    scopeManifestEvidence(ref, bundle.analysis().scopeManifestHash())))
                errors.add("ScopeDecision lacks the active manifest provenance: " + decision.id());
        });
        bundle.sourceFiles().forEach(file -> {
            requireMember(roots, file.sourceRootId(), "SourceFile SourceRoot", errors);
            requireDiagnostics(file.diagnosticIds(), diagnosticIds, "SourceFile " + file.id(), errors);
            try {
                SourceFileValidation source = sourceValidation(file);
                context.put(file.id(), source);
                if (source.canonicalByteLength() != file.canonicalUtf8Length())
                    errors.add("SourceFile canonical UTF-8 length mismatch: " + file.id());
                if (!source.document().text().equals(file.canonicalUtf8Text()))
                    errors.add("SourceFile decoded text does not match original-byte provenance: " + file.id());
            } catch (RuntimeException invalidSource) {
                errors.add("SourceFile cannot reconstruct its coordinate map: " + file.id());
            }
        });

        bundle.entities().forEach(entity -> {
            SourceFileRecord file = files.get(entity.fileId());
            if (file == null) errors.add("Entity has dangling file: " + entity.id());
            if (entity.ownerId() != null && !entities.containsKey(entity.ownerId()))
                errors.add("Entity has dangling owner: " + entity.id());
            validateSpanAndSlice(entity.span(), entity.exactSourceSlice(), file, "Entity " + entity.id(),
                    context, errors);
            entity.extensionRefs().forEach(id -> requireMember(extensions, id, "Entity extension", errors));
            if ("EXECUTABLE".equals(entity.kind()) && entity.ownerId() == null)
                errors.add("Executable entity lacks an owner: " + entity.id());
        });

        Map<String, Long> typeCounts = bundle.javaTypes().stream()
                .collect(Collectors.groupingBy(record -> record.entityId(), Collectors.counting()));
        Map<String, org.mono2micro.parser.representation.JavaTypeRecord> javaTypeById = bundle.javaTypes().stream()
                .collect(Collectors.toMap(record -> record.entityId(), Function.identity()));
        Map<String, Long> executableCounts = bundle.executables().stream()
                .collect(Collectors.groupingBy(record -> record.entityId(), Collectors.counting()));
        Map<String, Long> fieldCounts = bundle.fields().stream()
                .collect(Collectors.groupingBy(record -> record.entityId(), Collectors.counting()));
        entities.values().forEach(entity -> {
            if ("TYPE".equals(entity.kind()) && typeCounts.getOrDefault(entity.id(), 0L) != 1)
                errors.add("TYPE entity must have exactly one JavaType record: " + entity.id());
            if ("EXECUTABLE".equals(entity.kind()) && executableCounts.getOrDefault(entity.id(), 0L) != 1)
                errors.add("EXECUTABLE entity must have exactly one Executable record: " + entity.id());
            if ("FIELD".equals(entity.kind()) && fieldCounts.getOrDefault(entity.id(), 0L) != 1)
                errors.add("FIELD entity must have exactly one Field record: " + entity.id());
        });
        bundle.javaTypes().forEach(type -> {
            EntityRecord entity = entities.get(type.entityId());
            if (entity == null || !"TYPE".equals(entity.kind())) {
                errors.add("JavaType does not extend a TYPE entity: " + type.entityId());
                return;
            }
            switch (type.nestingKind()) {
                case "TOP_LEVEL" -> {
                    if (entity.ownerId() != null || type.enclosingTypeId() != null || type.enclosingExecutableId() != null)
                        errors.add("TOP_LEVEL type has an enclosing owner: " + type.entityId());
                }
                case "MEMBER" -> {
                    if (type.enclosingTypeId() == null || type.enclosingExecutableId() != null
                            || !type.enclosingTypeId().equals(entity.ownerId()))
                        errors.add("MEMBER type has inconsistent owner: " + type.entityId());
                }
                case "LOCAL", "ANONYMOUS" -> {
                    // Java permits a local or anonymous type inside a method or constructor body and
                    // inside a class-body initializer or field initializer. Only the first has an
                    // enclosing executable, so exactly one enclosing id must be present and it must
                    // be the entity owner.
                    String enclosing = type.enclosingExecutableId() == null
                            ? type.enclosingTypeId() : type.enclosingExecutableId();
                    if (enclosing == null
                            || (type.enclosingExecutableId() != null && type.enclosingTypeId() != null)
                            || !enclosing.equals(entity.ownerId()))
                        errors.add(type.nestingKind() + " type has inconsistent enclosing owner: " + type.entityId());
                }
                default -> errors.add("Unknown type nesting kind: " + type.nestingKind());
            }
        });

        Map<String, Long> constructorCounts = bundle.executables().stream()
                .filter(executable -> "CONSTRUCTOR".equals(executable.executableKind()))
                .collect(Collectors.groupingBy(executable -> executable.ownerTypeId(), Collectors.counting()));
        bundle.executables().forEach(executable -> {
            EntityRecord entity = entities.get(executable.entityId());
            EntityRecord owner = entities.get(executable.ownerTypeId());
            if (entity == null || !"EXECUTABLE".equals(entity.kind()))
                errors.add("Executable detail does not extend an EXECUTABLE entity: " + executable.entityId());
            if (owner == null || !"TYPE".equals(owner.kind()) || entity == null
                    || !executable.ownerTypeId().equals(entity.ownerId()))
                errors.add("Executable owner is inconsistent: " + executable.entityId());
            SourceFileRecord file = entity == null ? null : files.get(entity.fileId());
            validateSpanAndSlice(executable.declarationSpan(), executable.exactSourceSlice(), file,
                    "Executable " + executable.entityId(), context, errors);
            validateSpanAndSlice(executable.bodySpan(), null, file,
                    "Executable body " + executable.entityId(), context, errors);
            if (executable.bodySpan() != null && (executable.declarationSpan() == null
                    || executable.bodySpan().startUtf8Byte() < executable.declarationSpan().startUtf8Byte()
                    || executable.bodySpan().endUtf8Byte() > executable.declarationSpan().endUtf8Byte()))
                errors.add("Executable body span is outside its declaration: " + executable.entityId());
            if (executable.implicit()) {
                if (!"LANGUAGE_IMPLICIT".equals(executable.origin())
                        || executable.declarationSpan() != null || executable.exactSourceSlice() != null)
                    errors.add("Implicit executable provenance is inconsistent: " + executable.entityId());
                if ("CONSTRUCTOR".equals(executable.executableKind())) {
                    var ownerType = javaTypeById.get(executable.ownerTypeId());
                    if (ownerType != null && !"RECORD".equals(ownerType.declarationKind())
                            && constructorCounts.getOrDefault(executable.ownerTypeId(), 0L) != 1)
                        errors.add("Implicit constructor cannot coexist with another constructor: "
                                + executable.entityId());
                }
            }
        });
        bundle.fields().forEach(field -> {
            requireRequirement(field.requirementRefs(), "JPR-ENT-003", "Field " + field.entityId(), errors);
            EntityRecord entity = entities.get(field.entityId());
            EntityRecord owner = entities.get(field.ownerTypeId());
            if (entity == null || !"FIELD".equals(entity.kind()))
                errors.add("Field detail does not extend a FIELD entity: " + field.entityId());
            if (owner == null || !"TYPE".equals(owner.kind()) || entity == null
                    || !field.ownerTypeId().equals(entity.ownerId()))
                errors.add("Field owner is inconsistent: " + field.entityId());
            validateSpanAndSlice(field.declarationSpan(), field.exactSourceSlice(),
                    entity == null ? null : files.get(entity.fileId()), "Field " + field.entityId(),
                    context, errors);
            validateResolution(field.declaredType(), entities, admittedEntityIds, "TYPE", diagnosticIds, rootStates,
                    excludedDecisionRoots, fieldFileId(field, entities), visibility,
                    "Field declared type " + field.entityId(), errors);
        });

        Map<String, List<org.mono2micro.parser.representation.ExecutableRecord>> constructorsByOwner =
                bundle.executables().stream().filter(value -> "CONSTRUCTOR".equals(value.executableKind()))
                        .collect(Collectors.groupingBy(value -> value.ownerTypeId()));
        bundle.javaTypes().stream().filter(type -> Set.of("CLASS", "ENUM", "RECORD")
                .contains(type.declarationKind()) && !"ANONYMOUS".equals(type.nestingKind())).forEach(type -> {
            List<org.mono2micro.parser.representation.ExecutableRecord> constructors =
                    constructorsByOwner.getOrDefault(type.entityId(), List.of());
            long implicit = constructors.stream().filter(value -> value.implicit()).count();
            long explicit = constructors.size() - implicit;
            if ("RECORD".equals(type.declarationKind())) {
                if (constructors.isEmpty() || implicit > 1)
                    errors.add("Record requires exactly one canonical/compact constructor path: " + type.entityId());
            } else if (explicit == 0 && implicit != 1)
                errors.add(type.declarationKind() + " without explicit constructor requires exactly one implicit constructor: "
                        + type.entityId());
            if (!"RECORD".equals(type.declarationKind()) && explicit > 0 && implicit > 0)
                errors.add("Implicit constructor coexists with explicit constructor: " + type.entityId());
        });

        bundle.annotationFacts().forEach(annotation -> {
            requireRequirement(annotation.requirementRefs(), "JPR-ANN-001", "Annotation " + annotation.id(), errors);
            validateEntityTargetInFile(annotation.targetId(),
                    Set.of("TYPE", "EXECUTABLE", "FIELD"), annotation.fileId(), entities,
                    admittedEntityIds, "Annotation target " + annotation.id(), errors);
            SourceFileRecord file = files.get(annotation.fileId());
            validateSpanAndSlice(annotation.span(), annotation.exactSourceSlice(), file,
                    "Annotation " + annotation.id(), context, errors);
            validateResolution(annotation.annotationType(), entities, admittedEntityIds, "TYPE", diagnosticIds,
                    rootStates, excludedDecisionRoots, annotation.fileId(), visibility,
                    "Annotation type " + annotation.id(), errors);
            validateAnnotationValues(annotation.memberValues(), entities, admittedEntityIds,
                    diagnosticIds, rootStates,
                    excludedDecisionRoots, annotation.fileId(), visibility,
                    "Annotation value " + annotation.id(), errors);
        });
        bundle.lexicalFacts().forEach(lexical -> {
            if (!Set.of("TYPE", "METHOD", "FIELD", "PARAMETER", "LOCAL").contains(lexical.identifierRole()))
                errors.add("Unknown LexicalFact identifier role: " + lexical.identifierRole());
            validateEntityTargetInFile(lexical.targetId(), lexicalTargetKinds(lexical.identifierRole()),
                    lexical.fileId(), entities, admittedEntityIds,
                    "LexicalFact target " + lexical.id(), errors);
            validateSpanAndSlice(lexical.span(), lexical.exactSourceSlice(), files.get(lexical.fileId()),
                    "LexicalFact " + lexical.id(), context, errors);
            if (!lexical.rawText().equals(lexical.exactSourceSlice()))
                errors.add("LexicalFact raw text differs from its exact source slice: " + lexical.id());
        });
        bundle.commentFacts().forEach(comment -> {
            requireRequirement(comment.requirementRefs(), "JPR-LEX-002", "Comment " + comment.id(), errors);
            validateSpanAndSlice(comment.span(), comment.exactSourceSlice(), files.get(comment.fileId()),
                    "CommentFact " + comment.id(), context, errors);
            if (!comment.rawText().equals(comment.exactSourceSlice()))
                errors.add("CommentFact raw text differs from its exact source slice: " + comment.id());
            validateCommentAssociation(comment.id(), comment.fileId(),
                    comment.containmentOwnerId(), comment.docTargetId(),
                    comment.adjacencyTargetIds(), comment.associationStatus(), entities,
                    admittedEntityIds, errors);
        });

        Map<String, org.mono2micro.parser.representation.InvocationSiteRecord> siteRecords = bundle.invocationSites()
                .stream().collect(Collectors.toMap(record -> record.id(), Function.identity(),
                        (first, duplicate) -> first));
        bundle.invocationSites().forEach(site -> {
            requireRequirement(site.requirementRefs(), "JPR-REL-002", "InvocationSite " + site.id(), errors);
            requireRequirement(site.requirementRefs(), "JPR-RES-001", "InvocationSite " + site.id(), errors);
            validateEntityTargetInFile(site.callerId(), Set.of("EXECUTABLE"), site.fileId(),
                    entities, admittedEntityIds, "Invocation caller " + site.id(), errors);
            validateSpanAndSlice(site.span(), site.exactSourceSlice(), files.get(site.fileId()),
                    "InvocationSite " + site.id(), context, errors);
            validateResolution(site.declaredTarget(), entities, admittedEntityIds, "EXECUTABLE", diagnosticIds,
                    rootStates, excludedDecisionRoots, site.fileId(), visibility,
                    "InvocationSite " + site.id(), errors);
            validateExecutableOwner(site.declaredTarget(), entities,
                    "InvocationSite " + site.id(), errors);
            if (!java.util.Objects.equals(site.receiverStaticTypeReference(),
                    site.declaredTarget().receiverTypeReference()))
                errors.add("InvocationSite receiver static type disagrees with known resolution evidence: "
                        + site.id());
        });
        Set<String> relationOccurrences = new HashSet<>();
        Map<String, Long> relationsPerSite = bundle.relations().stream()
                .filter(relation -> relation.siteId() != null)
                .collect(Collectors.groupingBy(relation -> relation.siteId(), Collectors.counting()));
        bundle.relations().forEach(relation -> {
            requireRequirement(relation.requirementRefs(),
                    "INVOKES_DECLARED".equals(relation.kind()) ? "JPR-REL-002" : "JPR-REL-001",
                    "Relation " + relation.id(), errors);
            requireMember(allIds, relation.sourceId(), "Relation source", errors);
            if (relation.targetReference() instanceof SymbolReference.Local local)
                requireMember(allIds, local.stableId(), "Relation local target", errors);
            String expectedTargetKind = relationTargetKind(relation.kind());
            if (expectedTargetKind == null)
                errors.add("Unknown Relation kind: " + relation.kind());
            validateReference(relation.targetReference(), entities, admittedEntityIds, expectedTargetKind,
                    rootStates, excludedDecisionRoots,
                    relationSourceFile(relation.sourceId(), entities, files), visibility,
                    "Relation target " + relation.id(), errors);
            if (!"INVOKES_DECLARED".equals(relation.kind())) {
                if (!(relation.targetReference() instanceof SymbolReference.Local local)
                        || !entities.containsKey(local.stableId()))
                    errors.add("Declaration relation requires a local entity target: " + relation.id());
                validateDeclarationRelation(relation.sourceId(), relation.kind(),
                        relation.targetReference(), entities, files, relation.id(), errors);
                return;
            }
            requireMember(sites, relation.siteId(), "Relation site", errors);
            var site = siteRecords.get(relation.siteId());
            if (site != null && (!relation.sourceId().equals(site.callerId())
                    || !java.util.Objects.equals(relation.declaredTarget(), site.declaredTarget())
                    || !java.util.Objects.equals(site.receiverStaticTypeReference(),
                    site.declaredTarget().receiverTypeReference())
                    || !targetConsistent(relation.targetReference(), relation.declaredTarget())))
                errors.add("Relation occurrence disagrees with its InvocationSite: " + relation.id());
            String occurrenceKey = relation.siteId() + "|" + relation.kind() + "|" + relation.occurrenceIndex();
            if (!relationOccurrences.add(occurrenceKey)) errors.add("Duplicate relation occurrence: " + occurrenceKey);
            validateResolution(relation.declaredTarget(), entities, admittedEntityIds,
                    "EXECUTABLE", diagnosticIds,
                    rootStates, excludedDecisionRoots,
                    relationSourceFile(relation.sourceId(), entities, files), visibility,
                    "Relation " + relation.id(), errors);
            validateExecutableOwner(relation.declaredTarget(), entities,
                    "Relation " + relation.id(), errors);
        });
        siteRecords.keySet().forEach(site -> {
            long expected = "METHOD_REFERENCE".equals(siteRecords.get(site).kind()) ? 0 : 1;
            if (relationsPerSite.getOrDefault(site, 0L) != expected)
                errors.add("InvocationSite declared-call relation cardinality differs from kind: " + site);
        });

        bundle.diagnostics().forEach(diagnostic -> {
            if (!diagnostic.diagnosticId().equals(DiagnosticFactory.recomputeId(diagnostic.code(),
                    diagnostic.stage(), diagnostic.location(), diagnostic.parameters(),
                    diagnostic.relatedFactIds())))
                errors.add("Diagnostic ID is not recomputable: " + diagnostic.diagnosticId());
            if (diagnostic.category() != diagnostic.code().category())
                errors.add("Diagnostic category does not match code: " + diagnostic.diagnosticId());
            if (diagnostic.location() != null)
                validateSpanAndSlice(diagnostic.location(), null, files.get(diagnostic.location().fileId()),
                        "Diagnostic " + diagnostic.diagnosticId(), context, errors);
            diagnostic.relatedFactIds().forEach(id -> requireMember(allIds, id, "Diagnostic related fact", errors));
        });

        validateCoverage(bundle, files.keySet(), diagnosticIds, errors);
        validateMode(bundle, errors);
        bundle.extensions().forEach(extension -> {
            if (extension.requiredSemantics() && !supportedRequiredExtensions.contains(extension.namespace()))
                errors.add("Unknown required extension: " + extension.namespace());
            extension.subjects().forEach(subject -> requireMember(allIds, subject, "Extension subject", errors));
        });
        errors.addAll(new JavaStaticSemanticsTypedValidator().validate(
                bundle, validateRunLevelExtensionReferences).errors());
        errors.addAll(new JavaAnnotationOccurrenceTypedValidator().validate(
                bundle, validateRunLevelExtensionReferences).errors());
        return new ValidationReport(errors);
    }

    private void validateRequirements(RepresentationBundle bundle, List<String> errors) {
        Set<String> active = Set.copyOf(bundle.analysis().activeRequirements());
        bundle.repositorySnapshots().forEach(record -> requireActive(record.requirementRefs(), active, record.id(), errors));
        bundle.buildUnits().forEach(record -> requireActive(record.requirementRefs(), active, record.id(), errors));
        bundle.sourceRoots().forEach(record -> requireActive(record.requirementRefs(), active, record.id(), errors));
        bundle.scopeDecisions().forEach(record -> requireActive(record.requirementRefs(), active, record.id(), errors));
        bundle.sourceFiles().forEach(record -> requireActive(record.requirementRefs(), active, record.id(), errors));
        bundle.entities().forEach(record -> requireActive(record.requirementRefs(), active, record.id(), errors));
        bundle.javaTypes().forEach(record -> requireActive(record.requirementRefs(), active, record.entityId(), errors));
        bundle.executables().forEach(record -> requireActive(record.requirementRefs(), active, record.entityId(), errors));
        bundle.fields().forEach(record -> requireActive(record.requirementRefs(), active, record.entityId(), errors));
        bundle.annotationFacts().forEach(record -> requireActive(record.requirementRefs(), active, record.id(), errors));
        bundle.lexicalFacts().forEach(record -> requireActive(record.requirementRefs(), active, record.id(), errors));
        bundle.commentFacts().forEach(record -> requireActive(record.requirementRefs(), active, record.id(), errors));
        bundle.invocationSites().forEach(record -> requireActive(record.requirementRefs(), active, record.id(), errors));
        bundle.relations().forEach(record -> requireActive(record.requirementRefs(), active, record.id(), errors));
        bundle.diagnostics().forEach(record -> requireActive(record.requirementRefs(), active, record.diagnosticId(), errors));
        requireActive(bundle.coverage().requirementRefs(), active, "coverage", errors);
        bundle.extensions().forEach(record -> requireActive(record.requirementRefs(), active, record.id(), errors));
        bundle.repositorySnapshots().forEach(record -> requireExact(record.requirementRefs(),
                List.of("JPR-SCOPE-001", "JPR-BUILD-001", "JPR-DET-001"), record.id(), errors));
        bundle.buildUnits().forEach(record -> requireExact(record.requirementRefs(),
                List.of("JPR-BUILD-001", "JPR-BUILD-002", "JPR-BUILD-003"), record.id(), errors));
        bundle.sourceRoots().forEach(record -> requireExact(record.requirementRefs(),
                List.of("JPR-SCOPE-001", "JPR-SCOPE-002", "JPR-BUILD-002"), record.id(), errors));
        bundle.scopeDecisions().forEach(record -> requireExact(record.requirementRefs(),
                List.of("JPR-SCOPE-001", "JPR-SCOPE-002"), record.id(), errors));
        bundle.sourceFiles().forEach(record -> requireExact(record.requirementRefs(),
                List.of("JPR-ID-001", "JPR-LEX-001", "JPR-SCOPE-002"), record.id(), errors));
        bundle.entities().forEach(record -> requireExact(record.requirementRefs(), switch (record.kind()) {
            case "TYPE" -> List.of("JPR-ENT-001", "JPR-ID-001", "JPR-LEX-001", "JPR-REL-001");
            case "EXECUTABLE" -> List.of("JPR-ENT-002", "JPR-ID-001", "JPR-LEX-001", "JPR-REL-001");
            case "FIELD" -> List.of("JPR-ENT-003", "JPR-ID-001", "JPR-LEX-001", "JPR-REL-001");
            default -> List.of();
        }, record.id(), errors));
        bundle.javaTypes().forEach(record -> requireExact(record.requirementRefs(),
                List.of("JPR-ENT-001", "JPR-ID-001", "JPR-REL-001"), record.entityId(), errors));
        bundle.executables().forEach(record -> requireExact(record.requirementRefs(),
                List.of("JPR-ENT-002", "JPR-ID-001", "JPR-LEX-001"), record.entityId(), errors));
        bundle.fields().forEach(record -> requireExact(record.requirementRefs(),
                List.of("JPR-ENT-003", "JPR-ID-001", "JPR-LEX-001", "JPR-RES-001"), record.entityId(), errors));
        bundle.annotationFacts().forEach(record -> requireExact(record.requirementRefs(),
                List.of("JPR-ANN-001", "JPR-LEX-001", "JPR-RES-001"), record.id(), errors));
        bundle.commentFacts().forEach(record -> requireExact(record.requirementRefs(),
                List.of("JPR-LEX-001", "JPR-LEX-002"), record.id(), errors));
        bundle.lexicalFacts().forEach(record -> requireExact(record.requirementRefs(),
                List.of("JPR-LEX-001", "JPR-LEX-002"), record.id(), errors));
        bundle.invocationSites().forEach(record -> requireExact(record.requirementRefs(),
                List.of("JPR-LEX-001", "JPR-REL-002", "JPR-RES-001", "JPR-RES-002"), record.id(), errors));
        bundle.relations().forEach(record -> requireExact(record.requirementRefs(),
                "INVOKES_DECLARED".equals(record.kind())
                        ? List.of("JPR-REL-002", "JPR-RES-001", "JPR-RES-002")
                        : List.of("JPR-REL-001"), record.id(), errors));
        bundle.diagnostics().forEach(record -> requireExact(record.requirementRefs(),
                record.category() == org.mono2micro.parser.diagnostics.DiagnosticCategory.COVERAGE
                        ? List.of("JPR-COV-001", "JPR-DIAG-001") : List.of("JPR-DIAG-001"),
                record.diagnosticId(), errors));
        requireExact(bundle.coverage().requirementRefs(),
                List.of("JPR-COV-001", "JPR-DIAG-001", "JPR-VAL-001"), "coverage", errors);
        bundle.extensions().forEach(record -> requireExact(record.requirementRefs(),
                List.of("JPR-REP-001", "JPR-REP-002"), record.id(), errors));
    }

    private void requireExact(List<String> refs, List<String> expected, String label, List<String> errors) {
        if (!Set.copyOf(refs).equals(Set.copyOf(expected)))
            errors.add("Non-canonical requirement references on " + label + ": " + refs + " expected " + expected);
    }

    private void requireActive(List<String> refs, Set<String> active, String label, List<String> errors) {
        if (refs.isEmpty()) errors.add("Missing requirement references: " + label);
        refs.stream().filter(ref -> !active.contains(ref))
                .forEach(ref -> errors.add("Inactive requirement reference " + ref + " on " + label));
    }

    private void requireRequirement(List<String> refs, String required, String label, List<String> errors) {
        if (!refs.contains(required)) errors.add(label + " lacks mandatory requirement link " + required);
    }

    private void validateCoverage(RepresentationBundle bundle, Set<String> fileIds,
                                  Set<String> diagnosticIds, List<String> errors) {
        var coverage = bundle.coverage();
        boolean finalProfile = bundle.analysis().activeProfiles().contains(
                org.mono2micro.parser.representation.JavaStaticSemanticsExtension.PROFILE_ID);
        if (finalProfile && coverage.events().stream().anyMatch(event ->
                event.candidate().kind().contains("."))) {
            var derived = org.mono2micro.parser.coverage.CoverageSummary.deriveCanonical(
                    coverage.events(), coverage.denominatorDefinitions());
            if (coverage.observedCandidates() != derived.observedNative()
                    || coverage.terminalCandidates() != derived.terminalCount()
                    || coverage.unobservableDenominators() != derived.unobservable()
                    || !coverage.conservationChecks().equals(derived.familyChecks())
                    || coverage.silentLossCount() != derived.silentLoss()
                    || coverage.conserved() != derived.conserved()
                    || coverage.invariantStatus() != (derived.conserved()
                    ? org.mono2micro.parser.coverage.CoverageInvariantStatus.SATISFIED
                    : org.mono2micro.parser.coverage.CoverageInvariantStatus.VIOLATED)) {
                errors.add("Coverage producer verdict fields do not equal independently recomputed values");
            }
        }
        if (!coverage.conserved() || coverage.observedCandidates() != coverage.terminalCandidates()
                || coverage.events().size() != coverage.terminalCandidates())
            errors.add("Coverage does not conserve");
        if (coverage.silentLossCount() != 0 || coverage.conservationChecks().values().stream().anyMatch(value -> !value))
            errors.add("Coverage reports silent loss or a failed conservation equation");
        Set<String> candidates = new HashSet<>();
        Map<String, Long> buckets = new HashMap<>();
        Set<String> coveredFiles = new HashSet<>();
        Set<String> scopeFiles = new HashSet<>();
        Map<String, Set<String>> canonicalSourceKeys = canonicalCoverageSourceKeys(bundle);
        for (CoverageEvent event : coverage.events()) {
            if (!candidates.add(event.candidate().canonicalString()))
                errors.add("Duplicate coverage candidate: " + event.candidate().canonicalString());
            String family = event.candidate().dimension() + "/" + event.candidate().kind();
            Set<String> allowedKeys = canonicalSourceKeys.get(family);
            if (allowedKeys != null && !allowedKeys.contains(event.candidate().sourceKey())
                    && event.terminalState() == TerminalState.EMITTED)
                errors.add("Non-canonical coverage source_key for " + family + ": "
                        + event.candidate().sourceKey());
            String bucket = event.candidate().dimension() + "/" + event.candidate().kind() + "/" + event.terminalState();
            buckets.merge(bucket, 1L, Long::sum);
            requireDiagnostics(event.diagnosticIds(), diagnosticIds,
                    "Coverage event " + event.candidate().canonicalString(), errors);
            if (event.candidate().dimension() == org.mono2micro.parser.coverage.CoverageDimension.FILE)
                coveredFiles.add(event.candidate().sourceKey());
            if (event.candidate().dimension() == org.mono2micro.parser.coverage.CoverageDimension.SCOPE)
                scopeFiles.add(event.candidate().sourceKey());
            if (event.terminalState() != TerminalState.EMITTED && event.causeCode() == null)
                errors.add("Non-emitted coverage event lacks a cause: " + event.candidate().canonicalString());
        }
        if (!buckets.equals(coverage.terminalBuckets())) errors.add("Coverage bucket counts do not match events");
        Set<String> parsedFiles = bundle.sourceFiles().stream()
                .filter(file -> file.parseStatus() != org.mono2micro.parser.representation.SourceParseStatus.NOT_ATTEMPTED)
                .map(SourceFileRecord::id).collect(Collectors.toSet());
        if (!coveredFiles.equals(parsedFiles)) errors.add("Parsed source files do not have exactly one file coverage event");
        if (!scopeFiles.equals(fileIds)) errors.add("Source files do not have exactly one scope coverage event");
        if (coverage.events().stream().anyMatch(event -> event.candidate().kind().contains("."))) {
            validateCanonicalCoverageVocabulary(bundle, errors);
        } else {
            validateLegacyCoverageVocabulary(bundle, errors);
        }
        boolean incomplete = coverage.events().stream().anyMatch(event -> event.terminalState() != TerminalState.EMITTED
                && event.terminalState() != TerminalState.EXCLUDED
                && event.terminalState() != TerminalState.SKIPPED_BY_POLICY);
        if (incomplete && bundle.diagnostics().stream().noneMatch(diagnostic ->
                diagnostic.disposition() == DiagnosticDisposition.MODE_DOWNGRADED
                        || diagnostic.disposition() == DiagnosticDisposition.FACT_DROPPED
                        || diagnostic.disposition() == DiagnosticDisposition.FILE_PARTIAL))
            errors.add("Incomplete coverage requires a normalized degradation/loss diagnostic");
    }

    private void validateLegacyCoverageVocabulary(RepresentationBundle bundle, List<String> errors) {
        var coverage = bundle.coverage();
        Set<String> parsedFiles = bundle.sourceFiles().stream()
                .filter(file -> file.parseStatus() != org.mono2micro.parser.representation.SourceParseStatus.NOT_ATTEMPTED)
                .map(SourceFileRecord::id).collect(Collectors.toSet());
        Map<String, Long> expectedDenominators = Map.of(
                "SCOPE/scope-file", (long) bundle.sourceFiles().size(),
                "FILE/source-file", (long) parsedFiles.size(),
                "ENTITY/declaration", (long) bundle.entities().size() + nonMaterializedEntityCandidates(bundle),
                "RELATION/declaration", bundle.relations().stream()
                        .filter(value -> !"INVOKES_DECLARED".equals(value.kind())).count(),
                "RELATION/invocation", bundle.relations().stream()
                        .filter(value -> "INVOKES_DECLARED".equals(value.kind())).count(),
                "ANNOTATION/annotation", (long) bundle.annotationFacts().size(),
                "LEXICAL/comment", (long) bundle.commentFacts().size(),
                "LEXICAL/identifier", (long) bundle.lexicalFacts().size(),
                "RESOLUTION/attempt", resolutionFactCount(bundle));
        expectedDenominators.forEach((key, actualFacts) -> {
            String value = coverage.denominatorDefinitions().get(key);
            if (value == null || !value.equals("count=" + actualFacts))
                errors.add("Coverage denominator/fact mismatch for " + key + ": " + value + " vs " + actualFacts);
            long eventCount = coverage.events().stream().filter(event ->
                    key.startsWith("RESOLUTION/")
                            ? event.candidate().dimension() == org.mono2micro.parser.coverage.CoverageDimension.RESOLUTION
                            : key.equals(event.candidate().dimension() + "/" + event.candidate().kind())).count();
            if (eventCount != actualFacts)
                errors.add("Coverage event/fact mismatch for " + key + ": " + eventCount + " vs " + actualFacts);
        });
    }

    private void validateCanonicalCoverageVocabulary(RepresentationBundle bundle, List<String> errors) {
        var coverage = bundle.coverage();
        Set<String> parsedFiles = bundle.sourceFiles().stream()
                .filter(file -> file.parseStatus() != org.mono2micro.parser.representation.SourceParseStatus.NOT_ATTEMPTED)
                .map(SourceFileRecord::id).collect(Collectors.toSet());
        Set<String> annotationStructuralPositions = new HashSet<>();
        bundle.annotationFacts().forEach(annotation -> annotationStructuralSourceKeys(
                annotation.id() + "#value:", annotation.memberValues(), annotationStructuralPositions));
        Map<String, Long> expected = new HashMap<>(Map.of(
                "scope.file", (long) bundle.sourceFiles().size(),
                "file.parse", (long) parsedFiles.size(),
                "entity.declaration", (long) bundle.entities().size() + nonMaterializedEntityCandidates(bundle),
                "relation.declaration", bundle.relations().stream()
                        .filter(value -> !"INVOKES_DECLARED".equals(value.kind())).count(),
                "relation.invocation", canonicalCandidateCount(coverage.events(), "relation.invocation",
                        canonicalCoverageSourceKeys(bundle).get("RELATION/relation.invocation")),
                "annotation.value", canonicalCandidateCount(coverage.events(), "annotation.value",
                        annotationStructuralPositions),
                "comment.record", (long) bundle.commentFacts().size(),
                "lexical.identifier", (long) bundle.lexicalFacts().size(),
                "resolution.candidate", canonicalCandidateCount(coverage.events(), "resolution.candidate",
                        canonicalCoverageSourceKeys(bundle).get("RESOLUTION/resolution.candidate"))));
        Map<String, Long> eventCounts = coverage.events().stream().collect(Collectors.groupingBy(
                event -> event.candidate().kind(), Collectors.counting()));
        boolean finalProfile = bundle.analysis().activeProfiles().contains(
                org.mono2micro.parser.representation.JavaStaticSemanticsExtension.PROFILE_ID);
        if (finalProfile)
            expected.put("annotation.record", canonicalCandidateCount(coverage.events(), "annotation.record",
                    canonicalCoverageSourceKeys(bundle).get("ANNOTATION/annotation.record")));
        else if (eventCounts.containsKey("annotation.record")
                || coverage.denominatorDefinitions().containsKey("annotation.record"))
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
        Set<String> declaredKinds = coverage.denominatorDefinitions().keySet();
        if (!declaredKinds.equals(eventCounts.keySet()))
            errors.add("Coverage denominator definitions do not match canonical event kinds: "
                    + declaredKinds + " vs " + eventCounts.keySet());
        if (!coverage.conservationChecks().keySet().equals(declaredKinds))
            errors.add("Coverage conservation checks do not match canonical denominator definitions");
    }

    private long nonMaterializedEntityCandidates(RepresentationBundle bundle) {
        return bundle.coverage().events().stream().filter(event -> event.candidate().dimension()
                        == org.mono2micro.parser.coverage.CoverageDimension.ENTITY)
                .filter(event -> event.terminalState() == TerminalState.SKIPPED_BY_POLICY
                        || isDiagnosedAnonymousConstructorGap(bundle, event)).count();
    }

    private boolean isDiagnosedAnonymousConstructorGap(RepresentationBundle bundle, CoverageEvent event) {
        if (event.terminalState() != TerminalState.DROPPED_EXPLICIT
                || !"ANONYMOUS_CONSTRUCTOR_NOT_MATERIALIZED".equals(event.causeCode())) return false;
        return bundle.javaTypes().stream().filter(type -> "ANONYMOUS".equals(type.nestingKind()))
                .anyMatch(type -> (type.entityId() + "#<init>").equals(event.candidate().sourceKey())
                        && bundle.executables().stream().noneMatch(executable ->
                                type.entityId().equals(executable.ownerTypeId())
                                        && "CONSTRUCTOR".equals(executable.executableKind()))
                        && bundle.diagnostics().stream().anyMatch(diagnostic ->
                                event.diagnosticIds().contains(diagnostic.diagnosticId())
                                        && diagnostic.code() == org.mono2micro.parser.diagnostics.DiagnosticCode.GENERATED_MEMBER_GAP
                                        && diagnostic.disposition() == DiagnosticDisposition.FACT_DROPPED
                                        && type.entityId().equals(diagnostic.parameters().get("owner_entity_id"))
                                        && "CONSTRUCTOR".equals(diagnostic.parameters().get("member_kind"))
                                        && diagnostic.relatedFactIds().contains(type.entityId())));
    }

    private long canonicalCandidateCount(List<CoverageEvent> events, String kind,
                                         Set<String> materializedSourceKeys) {
        return materializedSourceKeys.size() + events.stream()
                .filter(event -> kind.equals(event.candidate().kind()))
                .filter(event -> event.terminalState() != TerminalState.EMITTED)
                .filter(event -> !materializedSourceKeys.contains(event.candidate().sourceKey()))
                .count();
    }

    private Map<String, Set<String>> canonicalCoverageSourceKeys(RepresentationBundle bundle) {
        Map<String, Set<String>> result = new HashMap<>();
        result.put("SCOPE/scope-file", bundle.sourceFiles().stream().map(SourceFileRecord::id)
                .collect(Collectors.toSet()));
        result.put("SCOPE/scope.file", result.get("SCOPE/scope-file"));
        result.put("FILE/source-file", bundle.sourceFiles().stream()
                .filter(file -> file.parseStatus() != org.mono2micro.parser.representation.SourceParseStatus.NOT_ATTEMPTED)
                .map(SourceFileRecord::id).collect(Collectors.toSet()));
        result.put("FILE/file.parse", result.get("FILE/source-file"));
        Set<String> entityKeys = bundle.entities().stream().map(EntityRecord::id).collect(Collectors.toSet());
        bundle.javaTypes().stream().filter(type -> "ANONYMOUS".equals(type.nestingKind()))
                .map(type -> type.entityId() + "#<init>").forEach(entityKeys::add);
        result.put("ENTITY/declaration", entityKeys);
        result.put("ENTITY/entity.declaration", entityKeys);
        result.put("RELATION/declaration", bundle.relations().stream()
                .filter(relation -> !"INVOKES_DECLARED".equals(relation.kind()))
                .map(org.mono2micro.parser.representation.RelationRecord::id).collect(Collectors.toSet()));
        result.put("RELATION/relation.declaration", result.get("RELATION/declaration"));
        result.put("RELATION/invocation", bundle.relations().stream()
                .filter(relation -> "INVOKES_DECLARED".equals(relation.kind()))
                .map(org.mono2micro.parser.representation.RelationRecord::id).collect(Collectors.toSet()));
        result.put("RELATION/relation.invocation", result.get("RELATION/invocation"));
        result.put("ANNOTATION/annotation", bundle.annotationFacts().stream()
                .map(org.mono2micro.parser.representation.AnnotationFactRecord::id).collect(Collectors.toSet()));
        result.put("ANNOTATION/annotation.record", result.get("ANNOTATION/annotation"));
        result.put("LEXICAL/comment", bundle.commentFacts().stream()
                .map(org.mono2micro.parser.representation.CommentFactRecord::id).collect(Collectors.toSet()));
        result.put("LEXICAL/comment.record", result.get("LEXICAL/comment"));
        result.put("LEXICAL/identifier", bundle.lexicalFacts().stream()
                .map(org.mono2micro.parser.representation.LexicalFactRecord::id).collect(Collectors.toSet()));
        result.put("LEXICAL/lexical.identifier", result.get("LEXICAL/identifier"));
        result.put("RESOLUTION/declared-type", bundle.fields().stream()
                .map(field -> field.entityId() + "#declaredType")
                .collect(Collectors.toSet()));
        result.put("RESOLUTION/declared-target", bundle.invocationSites().stream()
                .map(site -> site.id() + "#declaredTarget").collect(Collectors.toSet()));
        result.put("RESOLUTION/annotation-type", bundle.annotationFacts().stream()
                .map(annotation -> annotation.id() + "#annotationType").collect(Collectors.toSet()));
        Set<String> values = new HashSet<>();
        bundle.annotationFacts().forEach(annotation -> annotationValueSourceKeys(
                annotation.id() + "#value:", annotation.memberValues(), values));
        result.put("RESOLUTION/annotation-value", values);
        Set<String> structuralValues = new HashSet<>();
        bundle.annotationFacts().forEach(annotation -> annotationStructuralSourceKeys(
                annotation.id() + "#value:", annotation.memberValues(), structuralValues));
        result.put("ANNOTATION/annotation.value", structuralValues);
        Set<String> resolutionCandidates = new HashSet<>();
        resolutionCandidates.addAll(result.get("RESOLUTION/declared-type"));
        resolutionCandidates.addAll(result.get("RESOLUTION/declared-target"));
        resolutionCandidates.addAll(result.get("RESOLUTION/annotation-type"));
        resolutionCandidates.addAll(values);
        result.put("RESOLUTION/resolution.candidate", resolutionCandidates);
        return result;
    }

    private void annotationValueSourceKeys(String parent,
                                           List<org.mono2micro.parser.representation.AnnotationValueRecord> members,
                                           Set<String> into) {
        for (var member : members) {
            String path = parent + "|member=" + member.memberName();
            into.add(path);
            annotationValueSourceKeys(path, member.normalizedValue(), into);
        }
    }

    private void annotationValueSourceKeys(String parent,
                                           org.mono2micro.parser.representation.AnnotationNormalizedValue value,
                                           Set<String> into) {
        switch (value) {
            case org.mono2micro.parser.representation.NestedAnnotationValue nested ->
                    annotationValueSourceKeys(parent, nested.memberValues(), into);
            case org.mono2micro.parser.representation.ArrayAnnotationValue array -> {
                for (int index = 0; index < array.elements().size(); index++)
                    annotationValueSourceKeys(parent + "|element=" + index, array.elements().get(index), into);
            }
            case org.mono2micro.parser.representation.ConstantAnnotationValue constant ->
                    annotationValueSourceKeys(parent + "|constant", constant.value(), into);
            case org.mono2micro.parser.representation.LiteralAnnotationValue ignored -> { }
            case org.mono2micro.parser.representation.EnumAnnotationValue ignored -> { }
            case org.mono2micro.parser.representation.ClassLiteralAnnotationValue ignored -> { }
        }
    }

    private void annotationStructuralSourceKeys(String parent,
                                                List<org.mono2micro.parser.representation.AnnotationValueRecord> members,
                                                Set<String> into) {
        for (var member : members) {
            String path = parent + "|member=" + member.memberName();
            into.add(path);
            annotationStructuralSourceKeys(path, member.normalizedValue(), into);
        }
    }

    private void annotationStructuralSourceKeys(String parent,
                                                org.mono2micro.parser.representation.AnnotationNormalizedValue value,
                                                Set<String> into) {
        switch (value) {
            case org.mono2micro.parser.representation.NestedAnnotationValue nested ->
                    annotationStructuralSourceKeys(parent, nested.memberValues(), into);
            case org.mono2micro.parser.representation.ArrayAnnotationValue array -> {
                for (int index = 0; index < array.elements().size(); index++) {
                    String path = parent + "|element=" + index;
                    into.add(path);
                    annotationStructuralSourceKeys(path, array.elements().get(index), into);
                }
            }
            case org.mono2micro.parser.representation.ConstantAnnotationValue constant -> {
                String path = parent + "|constant";
                into.add(path);
                annotationStructuralSourceKeys(path, constant.value(), into);
            }
            case org.mono2micro.parser.representation.LiteralAnnotationValue ignored -> { }
            case org.mono2micro.parser.representation.EnumAnnotationValue ignored -> { }
            case org.mono2micro.parser.representation.ClassLiteralAnnotationValue ignored -> { }
        }
    }

    private boolean scopeManifestEvidence(String reference, String scopeManifestHash) {
        return reference.equals("scope-manifest:" + scopeManifestHash)
                || reference.matches("fixture:[A-Za-z0-9][A-Za-z0-9._-]*:variant:"
                + "[A-Za-z0-9][A-Za-z0-9._-]*");
    }

    private long resolutionFactCount(RepresentationBundle bundle) {
        return bundle.invocationSites().size() + bundle.fields().size() + bundle.annotationFacts().size()
                + bundle.annotationFacts().stream().mapToLong(annotation ->
                org.mono2micro.parser.representation.AnnotationMemberOrder.count(annotation.memberValues())).sum();
    }

    private void validateMode(RepresentationBundle bundle, List<String> errors) {
        var analysis = bundle.analysis();
        boolean downgradeDiagnostic = bundle.diagnostics().stream()
                .anyMatch(diagnostic -> diagnostic.code() == DiagnosticCode.MODE_DOWNGRADED
                        && diagnostic.disposition() == DiagnosticDisposition.MODE_DOWNGRADED);
        if (analysis.requestedMode() == AnalysisMode.DEGRADED && analysis.achievedMode() == AnalysisMode.FULL)
            errors.add("Achieved mode exceeds requested mode");
        if (analysis.requestedMode() == AnalysisMode.FULL && analysis.achievedMode() == AnalysisMode.DEGRADED
                && !downgradeDiagnostic) errors.add("FULL to DEGRADED requires MODE_DOWNGRADED diagnostic");
        if (analysis.achievedMode() == AnalysisMode.FULL) {
            if (bundle.coverage().unobservableDenominators() != 0
                    || bundle.sourceFiles().stream().anyMatch(file -> "INCLUDED".equals(file.inclusionState())
                    && file.parseStatus() != org.mono2micro.parser.representation.SourceParseStatus.PARSED_FULL)
                    || bundle.invocationSites().stream().anyMatch(site -> incomplete(site.declaredTarget()))
                    || bundle.fields().stream().anyMatch(field -> incomplete(field.declaredType()))
                    || bundle.annotationFacts().stream().anyMatch(annotation -> incomplete(annotation.annotationType())
                    || org.mono2micro.parser.representation.AnnotationMemberOrder.anyMatch(
                            annotation.memberValues(), value -> incomplete(value.resolution()))))
                errors.add("Achieved FULL conflicts with incomplete normalized evidence");
        }
    }

    private boolean incomplete(ResolutionResult<?> resolution) {
        return switch (resolution.status()) {
            case RESOLVED_LOCAL, RESOLVED_PROJECT_EXCLUDED, RESOLVED_EXTERNAL, NOT_APPLICABLE, EXCLUDED -> false;
            case RECOVERED_PARTIAL, AMBIGUOUS, UNRESOLVED, NOT_ATTEMPTED, FAILED -> true;
        };
    }

    private boolean targetConsistent(SymbolReference reference,
                                     ResolutionResult<SymbolReference> resolution) {
        if (resolution.target() != null) return java.util.Objects.equals(reference, resolution.target());
        if (!resolution.candidates().isEmpty()) {
            if (allowTransientExternalOrigins && resolution.candidates().size() == 1
                    && resolution.candidates().getFirst() instanceof SymbolReference.External external
                    && external.origin() != null
                    && external.origin().startsWith("jdt-source-binding@sha256:")) {
                return java.util.Objects.equals(reference, external);
            }
            return reference instanceof SymbolReference.Candidates candidates
                    && candidates.values().equals(resolution.candidates());
        }
        return reference instanceof SymbolReference.Unresolved unresolved
                && java.util.Objects.equals(unresolved.descriptor(),
                resolution.descriptor() == null ? resolution.status().name() : resolution.descriptor());
    }

    private AuthoritativeModuleVisibility.Graph moduleVisibility(
            RepresentationBundle bundle, List<String> errors) {
        try {
            Map<String, String> modulePaths = new HashMap<>();
            Map<String, List<String>> dependencyEdges = new HashMap<>();
            bundle.buildUnits().forEach(unit -> {
                modulePaths.put(unit.id(), unit.modulePath());
                // A provisional file contains only its owning BuildUnit. The complete edge
                // endpoints are checked after aggregation; same-file ownership remains checked.
                dependencyEdges.put(unit.id(), validateRunLevelExtensionReferences
                        ? unit.dependencyEdges() : List.of());
            });
            Map<String, String> rootModules = new HashMap<>();
            bundle.sourceRoots().forEach(root -> rootModules.put(root.id(), root.buildUnitId()));
            Map<String, String> fileRoots = new HashMap<>();
            bundle.sourceFiles().forEach(file -> fileRoots.put(file.id(), file.sourceRootId()));
            return AuthoritativeModuleVisibility.fromCanonical(
                    modulePaths, dependencyEdges, rootModules, fileRoots);
        } catch (RuntimeException invalid) {
            errors.add("Authoritative module-visibility graph is invalid: "
                    + invalid.getMessage());
            return null;
        }
    }

    private String fieldFileId(org.mono2micro.parser.representation.FieldRecord field,
                               Map<String, EntityRecord> entities) {
        EntityRecord entity = entities.get(field.entityId());
        return entity == null ? null : entity.fileId();
    }

    private String relationSourceFile(String sourceId, Map<String, EntityRecord> entities,
                                      Map<String, SourceFileRecord> files) {
        EntityRecord entity = entities.get(sourceId);
        if (entity != null) return entity.fileId();
        return files.containsKey(sourceId) ? sourceId : null;
    }

    private void validateResolution(ResolutionResult<SymbolReference> resolution,
                                    Map<String, EntityRecord> entities, Set<String> admittedEntityIds,
                                    String expectedTargetKind,
                                    Set<String> diagnosticIds, Map<String, String> rootStates,
                                    Set<String> excludedDecisionRoots, String sourceFileId,
                                    AuthoritativeModuleVisibility.Graph visibility,
                                    String label, List<String> errors) {
        validateReference(resolution.target(), entities, admittedEntityIds, expectedTargetKind, rootStates,
                excludedDecisionRoots, sourceFileId, visibility, label + " target", errors);
        validateReference(resolution.declaringTypeReference(), entities, admittedEntityIds, "TYPE", rootStates,
                excludedDecisionRoots, sourceFileId, visibility, label + " declaring type", errors);
        validateReference(resolution.receiverTypeReference(), entities, admittedEntityIds, "TYPE", rootStates,
                excludedDecisionRoots, sourceFileId, visibility, label + " receiver type", errors);
        resolution.candidates().forEach(value -> validateReference(value, entities, admittedEntityIds,
                expectedTargetKind, rootStates, excludedDecisionRoots, sourceFileId, visibility,
                label + " candidate", errors));
        if (!resolutionTargetDescriptorConsistent(resolution, expectedTargetKind))
            errors.add(label + " resolution descriptor disagrees with its target descriptor");
        requireDiagnostics(resolution.diagnosticIds(), diagnosticIds, label, errors);
        switch (resolution.status()) {
            case RESOLVED_LOCAL -> {
                if (!(resolution.target() instanceof SymbolReference.Local)) errors.add(label + " has wrong local target tag");
            }
            case RESOLVED_PROJECT_EXCLUDED -> {
                if (!(resolution.target() instanceof SymbolReference.ProjectExcluded)) errors.add(label + " has wrong excluded target tag");
            }
            case RESOLVED_EXTERNAL -> {
                if (!(resolution.target() instanceof SymbolReference.External)) errors.add(label + " has wrong external target tag");
            }
            case RECOVERED_PARTIAL, AMBIGUOUS, UNRESOLVED, NOT_ATTEMPTED, FAILED -> {
                if (resolution.diagnosticIds().isEmpty()) errors.add(label + " incomplete resolution lacks a diagnostic");
            }
            case NOT_APPLICABLE, EXCLUDED -> { }
        }
    }

    private boolean resolutionTargetDescriptorConsistent(
            ResolutionResult<SymbolReference> resolution, String expectedTargetKind) {
        if (resolution.target() == null || expectedTargetKind == null) return true;
        String targetDescriptor = referenceDescriptor(resolution.target());
        if (java.util.Objects.equals(resolution.descriptor(), targetDescriptor)) return true;
        if (!"EXECUTABLE".equals(expectedTargetKind)
                || !(resolution.target() instanceof SymbolReference.Local)
                || !(resolution.declaringTypeReference() instanceof SymbolReference.Local declaring)
                || targetDescriptor == null) return false;
        return java.util.Objects.equals(resolution.descriptor(),
                declaring.descriptor() + "." + targetDescriptor);
    }

    private void validateReference(SymbolReference reference, Map<String, EntityRecord> entities,
                                   Set<String> admittedEntityIds,
                                   String expectedKind, Map<String, String> rootStates,
                                   Set<String> excludedDecisionRoots, String sourceFileId,
                                   AuthoritativeModuleVisibility.Graph visibility,
                                   String label, List<String> errors) {
        if (reference instanceof SymbolReference.Local local) {
            EntityRecord target = entities.get(local.stableId());
            if (target == null)
                errors.add("Dangling " + label + " local target: " + local.stableId());
            else {
                if (expectedKind != null && !expectedKind.equals(target.kind()))
                    errors.add(label + " local target has the wrong entity kind: " + local.stableId());
                if (!admittedEntityIds.contains(local.stableId()))
                    errors.add(label + " local target is outside admitted scope: " + local.stableId());
                if (visibility != null && !visibility.visible(sourceFileId, target.fileId()))
                    errors.add(label + " local target is not visible from its source module: "
                            + local.stableId());
            }
        } else if (reference instanceof SymbolReference.ProjectExcluded excluded) {
            if (entities.containsKey(excluded.stableId()))
                errors.add(label + " PROJECT_EXCLUDED target is present in the admitted universe");
            String state = rootStates.get(excluded.scopeRootId());
            if (state == null && validateRunLevelExtensionReferences)
                errors.add(label + " PROJECT_EXCLUDED scope_root_id is unknown");
            else if (state != null && !"EXCLUDED".equals(state))
                errors.add(label + " PROJECT_EXCLUDED root is not EXCLUDED");
            // Excluded roots, like included root decisions, are materialized by the run-level
            // topology boundary. Public serialization still requires both joins unconditionally.
            if (validateRunLevelExtensionReferences && !excludedDecisionRoots.contains(excluded.scopeRootId()))
                errors.add(label + " PROJECT_EXCLUDED root lacks an EXCLUDED scope decision");
        } else if (reference instanceof SymbolReference.External external) {
            if (!external.externalId().matches("external:[0-9a-f]{64}"))
                errors.add(label + " external identity is malformed");
            if (!(allowTransientExternalOrigins
                    ? ExternalOrigin.isAttributed(external.origin())
                    : ExternalOrigin.isPublishable(external.origin())))
                errors.add(label + " external origin is malformed or unattributed");
            if (entities.containsKey(external.externalId()))
                errors.add(label + " external target collides with a local entity");
        } else if (reference instanceof SymbolReference.Candidates candidates) {
            candidates.values().forEach(value -> validateReference(value, entities, admittedEntityIds, expectedKind,
                    rootStates, excludedDecisionRoots, sourceFileId, visibility, label, errors));
        }
    }

    private void validateEntityTargetInFile(
            String targetId, Set<String> expectedKinds, String fileId,
            Map<String, EntityRecord> entities, Set<String> admittedEntityIds,
            String label, List<String> errors) {
        EntityRecord target = entities.get(targetId);
        if (target == null) {
            errors.add("Dangling " + label + ": " + targetId);
            return;
        }
        if (!admittedEntityIds.contains(targetId))
            errors.add(label + " is not a unique admitted entity: " + targetId);
        if (!expectedKinds.contains(target.kind()))
            errors.add(label + " has an incompatible entity kind: " + target.kind());
        if (!java.util.Objects.equals(fileId, target.fileId()))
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
            String commentId, String fileId, String containmentOwnerId, String docTargetId,
            List<String> adjacencyTargetIds, String status,
            Map<String, EntityRecord> entities, Set<String> admittedEntityIds,
            List<String> errors) {
        List<String> targets = new ArrayList<>();
        if (containmentOwnerId != null) targets.add(containmentOwnerId);
        if (docTargetId != null) targets.add(docTargetId);
        targets.addAll(adjacencyTargetIds);
        for (String id : targets) {
            EntityRecord entity = entities.get(id);
            if (entity == null || !admittedEntityIds.contains(id))
                errors.add("Comment association target is absent, non-unique, or outside admitted scope: "
                        + commentId + " -> " + id);
            else if (!fileId.equals(entity.fileId()))
                errors.add("Comment association target is outside the comment source file: "
                        + commentId + " -> " + id);
        }
        boolean shape = switch (status) {
            case "FILE_OWNED" -> containmentOwnerId == null && docTargetId == null
                    && adjacencyTargetIds.isEmpty();
            case "OWNED" -> containmentOwnerId == null && docTargetId != null
                    && adjacencyTargetIds.equals(List.of(docTargetId))
                    || containmentOwnerId != null && docTargetId == null
                    && adjacencyTargetIds.isEmpty();
            case "AMBIGUOUS" -> containmentOwnerId != null && docTargetId == null
                    && !adjacencyTargetIds.isEmpty();
            default -> false;
        };
        if (!shape)
            errors.add("Comment association status/cardinality is invalid: " + commentId);
        if ("AMBIGUOUS".equals(status) && containmentOwnerId != null) {
            for (String adjacent : adjacencyTargetIds) {
                EntityRecord entity = entities.get(adjacent);
                if (entity != null && !containmentOwnerId.equals(entity.ownerId()))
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
            String sourceId, String kind, SymbolReference reference,
            Map<String, EntityRecord> entities, Map<String, SourceFileRecord> files,
            String relationId, List<String> errors) {
        if (!(reference instanceof SymbolReference.Local local)) return;
        EntityRecord target = entities.get(local.stableId());
        if (target == null) return;
        if ("DECLARES_TYPE".equals(kind) && target.ownerId() == null) {
            if (!files.containsKey(sourceId) || !java.util.Objects.equals(sourceId, target.fileId()))
                errors.add("Top-level DECLARES_TYPE source must be the target source file: " + relationId);
            return;
        }
        if (!java.util.Objects.equals(sourceId, target.ownerId()))
            errors.add("Declaration relation source must be the target owner: " + relationId);
    }

    private void validateExecutableOwner(ResolutionResult<SymbolReference> resolution,
                                         Map<String, EntityRecord> entities,
                                         String label, List<String> errors) {
        if (!(resolution.target() instanceof SymbolReference.Local target)) return;
        if (!(resolution.declaringTypeReference() instanceof SymbolReference.Local declaring)) {
            errors.add(label + " local executable target lacks a local declaring type");
            return;
        }
        EntityRecord executable = entities.get(target.stableId());
        EntityRecord declaringType = entities.get(declaring.stableId());
        if (declaringType == null || !"TYPE".equals(declaringType.kind())
                || executable != null && !java.util.Objects.equals(
                executable.ownerId(), declaring.stableId()))
            errors.add(label + " local executable target disagrees with its declaring type");
    }

    private void validateAnnotationValues(
            List<org.mono2micro.parser.representation.AnnotationValueRecord> values,
            Map<String, EntityRecord> entities, Set<String> admittedEntityIds,
            Set<String> diagnosticIds,
            Map<String, String> rootStates, Set<String> excludedDecisionRoots,
            String sourceFileId, AuthoritativeModuleVisibility.Graph visibility,
            String label, List<String> errors) {
        for (var value : values) {
            String valueLabel = label + "/" + value.memberName();
            String expected = annotationValueTargetKind(value.normalizedValue());
            validateResolution(value.resolution(), entities, admittedEntityIds,
                    expected, diagnosticIds, rootStates,
                    excludedDecisionRoots, sourceFileId, visibility, valueLabel, errors);
            validateNormalizedAnnotationValue(value.normalizedValue(), entities, admittedEntityIds,
                    diagnosticIds, rootStates,
                    excludedDecisionRoots, sourceFileId, visibility, valueLabel, errors);
            validateAnnotationResolutionConsistency(value.resolution(), value.normalizedValue(),
                    entities, valueLabel, errors);
        }
    }

    private String annotationValueTargetKind(
            org.mono2micro.parser.representation.AnnotationNormalizedValue value) {
        return switch (value) {
            case org.mono2micro.parser.representation.EnumAnnotationValue ignored -> null;
            case org.mono2micro.parser.representation.ClassLiteralAnnotationValue ignored -> "TYPE";
            case org.mono2micro.parser.representation.NestedAnnotationValue ignored -> "TYPE";
            case org.mono2micro.parser.representation.ConstantAnnotationValue ignored -> "FIELD";
            default -> null;
        };
    }

    private void validateNormalizedAnnotationValue(
            org.mono2micro.parser.representation.AnnotationNormalizedValue value,
            Map<String, EntityRecord> entities, Set<String> admittedEntityIds,
            Set<String> diagnosticIds,
            Map<String, String> rootStates,
            Set<String> excludedDecisionRoots, String sourceFileId,
            AuthoritativeModuleVisibility.Graph visibility,
            String label, List<String> errors) {
        switch (value) {
            case org.mono2micro.parser.representation.LiteralAnnotationValue ignored -> { }
            case org.mono2micro.parser.representation.EnumAnnotationValue enumValue ->
                    validateReference(enumValue.enumType(), entities, admittedEntityIds, "TYPE", rootStates,
                            excludedDecisionRoots, sourceFileId, visibility, label + " enum type", errors);
            case org.mono2micro.parser.representation.ClassLiteralAnnotationValue classValue ->
                    validateReference(classValue.typeReference(), entities, admittedEntityIds, "TYPE", rootStates,
                            excludedDecisionRoots, sourceFileId, visibility, label + " class literal", errors);
            case org.mono2micro.parser.representation.ArrayAnnotationValue array ->
                    array.elements().forEach(element -> validateNormalizedAnnotationValue(element,
                            entities, admittedEntityIds, diagnosticIds, rootStates, excludedDecisionRoots,
                            sourceFileId, visibility,
                            label + " array element", errors));
            case org.mono2micro.parser.representation.NestedAnnotationValue nested -> {
                validateReference(nested.annotationType(), entities, admittedEntityIds, "TYPE", rootStates,
                        excludedDecisionRoots, sourceFileId, visibility,
                        label + " nested annotation type", errors);
                validateAnnotationValues(nested.memberValues(), entities, admittedEntityIds,
                        diagnosticIds, rootStates,
                        excludedDecisionRoots, sourceFileId, visibility,
                        label + " nested annotation", errors);
            }
            case org.mono2micro.parser.representation.ConstantAnnotationValue constant -> {
                validateReference(constant.constantReference(), entities, admittedEntityIds, "FIELD", rootStates,
                        excludedDecisionRoots, sourceFileId, visibility, label + " constant", errors);
                validateNormalizedAnnotationValue(constant.value(), entities, admittedEntityIds,
                        diagnosticIds, rootStates,
                        excludedDecisionRoots, sourceFileId, visibility,
                        label + " constant value", errors);
            }
        }
    }

    private void validateAnnotationResolutionConsistency(
            ResolutionResult<SymbolReference> resolution,
            org.mono2micro.parser.representation.AnnotationNormalizedValue value,
            Map<String, EntityRecord> entities, String label, List<String> errors) {
        SymbolReference expected = switch (value) {
            case org.mono2micro.parser.representation.ClassLiteralAnnotationValue classValue ->
                    classValue.typeReference();
            case org.mono2micro.parser.representation.NestedAnnotationValue nested ->
                    nested.annotationType();
            case org.mono2micro.parser.representation.ConstantAnnotationValue constant ->
                    constant.constantReference();
            default -> null;
        };
        if (expected != null && resolution.target() != null
                && !expected.equals(resolution.target()))
            errors.add(label + " normalized value disagrees with its resolution target");
        if (value instanceof org.mono2micro.parser.representation.EnumAnnotationValue enumValue
                && resolution.target() != null
                && !enumResolutionConsistent(resolution.target(), enumValue, entities))
            errors.add(label + " enum resolution target disagrees with its normalized value");
    }

    private boolean enumResolutionConsistent(
            SymbolReference actual,
            org.mono2micro.parser.representation.EnumAnnotationValue normalized,
            Map<String, EntityRecord> entities) {
        if (java.util.Objects.equals(actual, normalized.enumType())) return true;
        if (actual instanceof SymbolReference.Local constant
                && normalized.enumType() instanceof SymbolReference.Local enumType) {
            EntityRecord entity = entities.get(constant.stableId());
            if (entity != null && "FIELD".equals(entity.kind())
                    && java.util.Objects.equals(entity.ownerId(), enumType.stableId())
                    && normalized.constantName().equals(entity.name())) return true;
        }
        String actualDescriptor = referenceDescriptor(actual);
        String enumDescriptor = referenceDescriptor(normalized.enumType());
        return actualDescriptor != null && enumDescriptor != null
                && actualDescriptor.equals(enumDescriptor + "." + normalized.constantName());
    }

    private String referenceDescriptor(SymbolReference reference) {
        return switch (reference) {
            case SymbolReference.Local local -> local.descriptor();
            case SymbolReference.ProjectExcluded excluded -> excluded.descriptor();
            case SymbolReference.External external -> external.descriptor();
            case SymbolReference.Unresolved unresolved -> unresolved.descriptor();
            case SymbolReference.Candidates candidates -> candidates.descriptor();
        };
    }

    private boolean admitted(EntityRecord entity, Map<String, Long> entityIdCounts,
                             Map<String, SourceFileRecord> files,
                             Map<String, SourceRootRecord> roots,
                             Map<String, List<ScopeDecisionRecord>> fileDecisions,
                             Map<String, List<ScopeDecisionRecord>> rootDecisions,
                             boolean requireRootDecision) {
        if (entityIdCounts.getOrDefault(entity.id(), 0L) != 1L
                || !"INCLUDED".equals(entity.inclusionState())) return false;
        SourceFileRecord file = files.get(entity.fileId());
        if (file == null || !"INCLUDED".equals(file.inclusionState())) return false;
        SourceRootRecord root = roots.get(file.sourceRootId());
        if (root == null || !"INCLUDED".equals(root.inclusionState())) return false;
        List<ScopeDecisionRecord> decisions = fileDecisions.getOrDefault(file.id(), List.of());
        if (decisions.size() != 1 || !"INCLUDED".equals(decisions.getFirst().inclusionState())) return false;
        List<ScopeDecisionRecord> rootScope = rootDecisions.getOrDefault(
                root.id(), List.of());
        return requireRootDecision
                ? rootScope.size() == 1
                        && "INCLUDED".equals(rootScope.getFirst().inclusionState())
                : rootScope.stream().allMatch(
                        value -> "INCLUDED".equals(value.inclusionState()));
    }

    private void validateSpanAndSlice(SourceSpan span, String claimedSlice, SourceFileRecord file,
                                      String label, ValidationContext context, List<String> errors) {
        if (span == null) {
            if (claimedSlice != null) errors.add(label + " has a slice without a span");
            return;
        }
        if (file == null || !span.fileId().equals(file.id()) || span.startUtf8Byte() > span.endUtf8Byte()
                || span.endUtf8Byte() > file.canonicalUtf8Length()
                || span.startOriginalByte() > span.endOriginalByte()
                || span.endOriginalByte() > file.originalByteLength()) {
            errors.add("Invalid source span for " + label);
            return;
        }
        try {
            var document = context.source(file.id()).document();
            int startUtf16 = document.coordinates().utf16OffsetFromUtf8(Math.toIntExact(span.startUtf8Byte()));
            int endUtf16 = document.coordinates().utf16OffsetFromUtf8(Math.toIntExact(span.endUtf8Byte()));
            if (!document.coordinates().spanFromUtf16(file.id(), startUtf16, endUtf16).equals(span)) {
                errors.add("Source span coordinate layers disagree for " + label);
                return;
            }
        } catch (RuntimeException invalidCoordinate) {
            errors.add("Source span is not on a reversible Unicode scalar boundary for " + label);
            return;
        }
        if (claimedSlice != null) {
            if (!context.source(file.id()).canonicalRangeEquals(
                    span.startUtf8Byte(), span.endUtf8Byte(), claimedSlice))
                errors.add("Exact source slice mismatch for " + label);
        }
    }

    private void addIdentity(String id, String semanticKey, Set<String> ids, List<String> errors) {
        addUnique(id, ids, errors);
        verifyIdentity(id, semanticKey, errors);
    }

    private SourceFileValidation sourceValidation(SourceFileRecord file) {
        return SourceFileValidation.decode(file.id(),
                java.util.Base64.getDecoder().decode(file.originalContentBase64()),
                file.encoding(), file.canonicalUtf8Text());
    }

    private void addUnique(String id, Set<String> ids, List<String> errors) {
        if (!ids.add(id)) errors.add("Duplicate id: " + id);
    }

    private <T> Set<String> ids(List<T> values, Function<T, String> mapper) {
        return values.stream().map(mapper).collect(Collectors.toSet());
    }

    private void requireMember(Set<String> universe, String value, String label, List<String> errors) {
        if (!universe.contains(value)) errors.add("Dangling " + label + ": " + value);
    }

    private void requireDiagnostics(List<String> references, Set<String> diagnosticIds,
                                    String label, List<String> errors) {
        references.forEach(id -> requireMember(diagnosticIds, id, label + " diagnostic", errors));
    }

    private void verifyIdentity(String id, String semanticKey, List<String> errors) {
        int keySeparator = semanticKey.indexOf('|');
        int idSeparator = id.indexOf(':');
        if (keySeparator < 1 || idSeparator < 1) {
            errors.add("Malformed identity material: " + id);
            return;
        }
        String scheme = semanticKey.substring(0, keySeparator);
        String expected = id.substring(0, idSeparator) + ":" + sha256(
                "identity-scheme=" + scheme + "\n" + semanticKey);
        if (!id.equals(expected)) errors.add("Identity digest mismatch: " + id);
    }

    private String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
