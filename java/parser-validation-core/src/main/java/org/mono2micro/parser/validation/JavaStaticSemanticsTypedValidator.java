package org.mono2micro.parser.validation;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.mono2micro.parser.contract.resolution.ExternalOrigin;
import org.mono2micro.parser.contract.resolution.FlatResolutionTargetCodec;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.frontend.JavaStructuralRelationCandidate;
import org.mono2micro.parser.identity.IdentityKind;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.identity.SemanticKey;
import org.mono2micro.parser.representation.AnnotationNormalizedValue;
import org.mono2micro.parser.representation.AnnotationValueRecord;
import org.mono2micro.parser.representation.ArrayAnnotationValue;
import org.mono2micro.parser.representation.ClassLiteralAnnotationValue;
import org.mono2micro.parser.representation.ConstantAnnotationValue;
import org.mono2micro.parser.representation.EnumAnnotationValue;
import org.mono2micro.parser.representation.ExtensionRecord;
import org.mono2micro.parser.representation.EntityRecord;
import org.mono2micro.parser.representation.JavaAnnotationOccurrenceExtension;
import org.mono2micro.parser.representation.JavaStaticSemanticsExtension;
import org.mono2micro.parser.frontend.JavaInvocationProjectionPolicy;
import org.mono2micro.parser.representation.InvocationSiteRecord;
import org.mono2micro.parser.representation.JavaTypeRecord;
import org.mono2micro.parser.representation.LiteralAnnotationValue;
import org.mono2micro.parser.representation.NestedAnnotationValue;
import org.mono2micro.parser.representation.RelationRecord;
import org.mono2micro.parser.representation.RepresentationBundle;
import org.mono2micro.parser.representation.ScopeDecisionRecord;
import org.mono2micro.parser.representation.SourceFileRecord;
import org.mono2micro.parser.representation.SourceRootRecord;
import org.mono2micro.parser.source.SourceDocument;

/** Independent typed validator for the Java extension payload. */
public final class JavaStaticSemanticsTypedValidator {
    private static final String NAMESPACE = "org.mono2micro.java.staticsemantics";
    private static final Set<String> PAYLOAD_FIELDS = Set.of("annotation_targets", "base_analysis_id",
            "coverage_families", "declarations", "generated_source_provenance",
            "invocation_details", "native_candidate_universe", "profile_id", "requirement_refs",
            "schema_version", "source_file_id", "structural_relations");

    public ValidationReport validate(RepresentationBundle bundle) {
        return validate(bundle, true);
    }

    ValidationReport validate(RepresentationBundle bundle, boolean validateReferentialClosure) {
        List<String> errors = new ArrayList<>();
        List<ExtensionRecord> extensions = bundle.extensions().stream()
                .filter(value -> NAMESPACE.equals(value.namespace())).toList();
        boolean active = bundle.analysis().activeProfiles().contains(JavaStaticSemanticsExtension.PROFILE_ID);
        long parsedSourceFiles = bundle.sourceFiles().stream()
                .filter(value -> value.parseStatus()
                        != org.mono2micro.parser.representation.SourceParseStatus.NOT_ATTEMPTED)
                .count();
        if (active && extensions.size() != parsedSourceFiles)
            errors.add("Every parsed source file requires exactly one Java static-semantics extension");
        if (!active && !extensions.isEmpty())
            errors.add("Java static-semantics extensions require the validated profile to be active");
        Map<String, SourceFileRecord> files = bundle.sourceFiles().stream()
                .collect(Collectors.toMap(SourceFileRecord::id, Function.identity(),
                        (first, duplicate) -> first));
        Map<String, SourceRootRecord> roots = bundle.sourceRoots().stream()
                .collect(Collectors.toMap(SourceRootRecord::id, Function.identity(),
                        (first, duplicate) -> first));
        Map<String, List<ScopeDecisionRecord>> fileDecisions = bundle.scopeDecisions().stream()
                .filter(value -> "SOURCE_FILE".equals(value.subjectKind()))
                .collect(Collectors.groupingBy(ScopeDecisionRecord::subjectId));
        Map<String, List<ScopeDecisionRecord>> rootDecisions = bundle.scopeDecisions().stream()
                .filter(value -> "SOURCE_ROOT".equals(value.subjectKind()))
                .collect(Collectors.groupingBy(ScopeDecisionRecord::subjectId));
        Map<String, EntityRecord> entityRecords = new HashMap<>();
        Map<String, Long> entityIdCounts = new HashMap<>();
        bundle.entities().forEach(value -> {
            entityRecords.putIfAbsent(value.id(), value);
            entityIdCounts.merge(value.id(), 1L, Long::sum);
        });
        Set<String> baseEntities = entityRecords.keySet();
        Map<String, String> entityFiles = bundle.entities().stream()
                .collect(Collectors.toMap(value -> value.id(), value -> value.fileId(),
                        (first, duplicate) -> first));
        Map<String, JavaTypeRecord> baseTypes = bundle.javaTypes().stream()
                .collect(Collectors.toMap(JavaTypeRecord::entityId, Function.identity(),
                        (first, duplicate) -> first));
        Map<String, InvocationSiteRecord> baseSites = bundle.invocationSites().stream()
                .collect(Collectors.toMap(InvocationSiteRecord::id, Function.identity(),
                        (first, duplicate) -> first));
        Map<String, List<RelationRecord>> declaredCalls = bundle.relations().stream()
                .filter(value -> "INVOKES_DECLARED".equals(value.kind()))
                .collect(Collectors.groupingBy(RelationRecord::siteId));
        Set<String> baseDiagnostics = bundle.diagnostics().stream().map(value -> value.diagnosticId())
                .collect(Collectors.toSet());
        Map<String, List<String>> annotationDiagnosticIds = annotationDiagnosticIds(bundle);
        AuthoritativeModuleVisibility.Graph visibility = validateReferentialClosure
                ? moduleVisibility(bundle, errors) : null;
        validateStaticFactIdUniqueness(extensions, errors);
        validateAnnotationValueConsistency(bundle, entityRecords, errors);
        for (ExtensionRecord extension : extensions)
            validate(extension, bundle.analysis().analysisId(), files, baseEntities,
                    entityRecords, entityIdCounts, baseTypes, entityFiles, baseSites,
                    declaredCalls, baseDiagnostics, annotationDiagnosticIds,
                    roots, fileDecisions, rootDecisions, validateReferentialClosure,
                    visibility, errors);
        return new ValidationReport(errors);
    }

    private void validate(ExtensionRecord extension, String analysisId,
                          Map<String, SourceFileRecord> files,
                          Set<String> baseEntities, Map<String, EntityRecord> entityRecords,
                          Map<String, Long> entityIdCounts, Map<String, JavaTypeRecord> baseTypes,
                          Map<String, String> entityFiles,
                          Map<String, InvocationSiteRecord> baseSites,
                          Map<String, List<RelationRecord>> declaredCalls,
                          Set<String> baseDiagnostics,
                          Map<String, List<String>> annotationDiagnosticIds,
                          Map<String, SourceRootRecord> roots,
                          Map<String, List<ScopeDecisionRecord>> fileDecisions,
                          Map<String, List<ScopeDecisionRecord>> rootDecisions,
                          boolean validateReferentialClosure,
                          AuthoritativeModuleVisibility.Graph visibility,
                          List<String> errors) {
        if (!"1.0.0".equals(extension.version())
                || !JavaStaticSemanticsExtension.PROFILE_ID.equals(extension.profileId())
                || !extension.requiredSemantics() || !"ECLIPSE_JDT_AST_BINDING".equals(extension.provenance()))
            errors.add("Java extension wrapper identity/provenance is invalid: " + extension.id());
        if (!extension.payload().keySet().equals(PAYLOAD_FIELDS))
            errors.add("Java extension payload does not use the exact v1 allowlist");
        String sourceId = string(extension.payload().get("source_file_id"));
        var file = files.get(sourceId);
        if (file == null || !extension.subjects().equals(List.of(sourceId))) {
            errors.add("Java extension source/subject does not close to a base SourceFile");
            return;
        }
        if (!analysisId.equals(extension.payload().get("base_analysis_id"))
                || !JavaStaticSemanticsExtension.SCHEMA_VERSION.equals(extension.payload().get("schema_version"))
                || !JavaStaticSemanticsExtension.PROFILE_ID.equals(extension.payload().get("profile_id")))
            errors.add("Java extension base/profile/schema binding is invalid");
        SemanticKey extensionKey = SemanticKey.of(IdentityKind.EXTENSION, Map.of(
                "analysis", analysisId, "file", sourceId,
                "schema", JavaStaticSemanticsExtension.SCHEMA_VERSION));
        if (!extension.id().equals(new IdentityService().idFor(extensionKey).value()))
            errors.add("Java extension ID is not recomputable");

        List<JavaStaticSemanticsExtension.DeclarationFact> declarations = typedList(
                extension.payload().get("declarations"), JavaStaticSemanticsExtension.DeclarationFact.class,
                "declarations", errors);
        List<JavaStaticSemanticsExtension.StructuralRelationFact> relations = typedList(
                extension.payload().get("structural_relations"),
                JavaStaticSemanticsExtension.StructuralRelationFact.class, "structural_relations", errors);
        List<JavaStaticSemanticsExtension.AnnotationTargetFact> annotations = typedList(
                extension.payload().get("annotation_targets"),
                JavaStaticSemanticsExtension.AnnotationTargetFact.class, "annotation_targets", errors);
        List<JavaStaticSemanticsExtension.InvocationDetailFact> invocations = typedList(
                extension.payload().get("invocation_details"),
                JavaStaticSemanticsExtension.InvocationDetailFact.class, "invocation_details", errors);
        List<JavaStaticSemanticsExtension.NativeCandidateEvidence> nativeCandidates = typedList(
                extension.payload().get("native_candidate_universe"),
                JavaStaticSemanticsExtension.NativeCandidateEvidence.class,
                "native_candidate_universe", errors);
        Object provenanceValue = extension.payload().get("generated_source_provenance");
        JavaStaticSemanticsExtension.GeneratedSourceProvenanceFact provenance =
                provenanceValue instanceof JavaStaticSemanticsExtension.GeneratedSourceProvenanceFact value
                        ? value : null;
        if (provenance == null)
            errors.add("Java extension generated-source provenance is not typed");
        List<JavaStaticSemanticsExtension.FamilyCoverage> coverage = typedList(
                extension.payload().get("coverage_families"),
                JavaStaticSemanticsExtension.FamilyCoverage.class, "coverage_families", errors);

        Set<String> declarationIds = declarations.stream().map(
                JavaStaticSemanticsExtension.DeclarationFact::id).collect(Collectors.toSet());
        Map<String, JavaStaticSemanticsExtension.DeclarationFact> declarationsById = declarations.stream()
                .collect(Collectors.toMap(JavaStaticSemanticsExtension.DeclarationFact::id,
                        Function.identity(), (first, duplicate) -> first));
        Set<String> allDeclarations = new HashSet<>(baseEntities);
        allDeclarations.addAll(declarationIds);
        SourceDocument document = SourceDocument.decode(sourceId,
                Base64.getDecoder().decode(file.originalContentBase64()), file.encoding());
        for (var fact : declarations) {
            if ("TYPE_PARAMETER".equals(fact.kind())) {
                var owner = entityRecords.get(fact.ownerId());
                if (fact.implicit() || fact.baseEntityId() != null || fact.nameSpan() == null
                        || !fact.name().equals(fact.exactNameSlice())
                        || !Objects.equals(fact.declaredTypeSyntax(), fact.exactSourceSlice())
                        || owner == null || !contains(owner.span(), fact.declarationSpan()))
                    errors.add("Invalid owned type-parameter declaration: " + fact.id());
            } else if (fact.typeParameterErasure() != null)
                errors.add("Erasure evidence belongs only to a type parameter: " + fact.id());
            String expectedBaseKind = declarationBaseKind(fact.kind());
            EntityRecord baseEntity = fact.baseEntityId() == null
                    ? null : entityRecords.get(fact.baseEntityId());
            if (fact.baseEntityId() != null && baseEntity == null) {
                errors.add("Java declaration base reference is absent: " + fact.id());
            } else if (baseEntity != null) {
                if (expectedBaseKind == null || !expectedBaseKind.equals(baseEntity.kind()))
                    errors.add("Java declaration base reference has the wrong entity kind: " + fact.id());
                if (!sourceId.equals(baseEntity.fileId()))
                    errors.add("Java declaration base reference is outside its extension file: " + fact.id());
                if (!Objects.equals(baseEntity.ownerId(), fact.ownerId()))
                    errors.add("Java declaration base owner disagrees with its extension detail: " + fact.id());
            } else if (expectedBaseKind != null) {
                errors.add("Java declaration detail lacks its base entity: " + fact.id());
            }
            if (fact.ownerId() != null && !allDeclarations.contains(fact.ownerId()))
                errors.add("Java declaration owner reference is absent: " + fact.id());
            EntityRecord baseOwner = entityRecords.get(fact.ownerId());
            if (baseOwner != null && !sourceId.equals(baseOwner.fileId()))
                errors.add("Java declaration owner is outside its extension file: " + fact.id());
            String ownerKind = declarationOwnerKind(
                    fact.ownerId(), entityRecords, declarationsById);
            if (!legalDeclarationOwner(fact.kind(), fact.ownerId(), ownerKind))
                errors.add("Java declaration kind has an illegal owner kind/null shape: "
                        + fact.id());
            verifySlice(document, fact.declarationSpan(), fact.exactSourceSlice(), fact.id(), errors);
            verifySlice(document, fact.nameSpan(), fact.exactNameSlice(), fact.id() + " name", errors);
            if (!recomputedDeclarationId(file.semanticKey(), fact).equals(fact.id()))
                errors.add("Java declaration ID is not recomputable: " + fact.id());
        }
        validateTypeProjection(sourceId, declarations, nativeCandidates, baseTypes,
                entityFiles, errors);
        for (var fact : relations) {
            String expectedTargetKind = relationTargetKind(fact.kind());
            if (expectedTargetKind == null)
                errors.add("Unknown JPR-REL-004 kind: " + fact.kind());
            if (!allDeclarations.contains(fact.sourceDeclarationId()))
                errors.add("Java relation source reference is absent: " + fact.id());
            if (entityFiles.containsKey(fact.sourceDeclarationId())
                    && !sourceId.equals(entityFiles.get(fact.sourceDeclarationId())))
                errors.add("Java relation source declaration is outside its extension file: " + fact.id());
            if (!baseDiagnostics.containsAll(fact.diagnosticIds()))
                errors.add("Java relation diagnostic reference is absent: " + fact.id());
            var parameterTarget = declarationsById.get(fact.resolvedTarget());
            if (parameterTarget != null && "TYPE_PARAMETER".equals(parameterTarget.kind())) {
                validateTypeParameterReference(fact, parameterTarget, declarations, entityRecords,
                        files, roots, fileDecisions, rootDecisions, validateReferentialClosure, errors);
            } else validateFlatResolution(fact.id(), fact.resolutionStatus(), fact.resolvedTarget(),
                    expectedTargetKind,
                    fact.terminal(), fact.diagnosticIds(), entityRecords, entityIdCounts,
                    files, roots, fileDecisions, rootDecisions,
                    validateReferentialClosure, visibility, sourceId, errors);
            verifySlice(document, fact.span(), fact.exactSourceSlice(), fact.id(), errors);
            SemanticKey key = SemanticKey.of(IdentityKind.RELATION, Map.of(
                    "extension", JavaStaticSemanticsExtension.SCHEMA_VERSION, "kind", fact.kind(),
                    "requested", fact.requestedTarget(), "source", fact.sourceDeclarationId(),
                    "span", fact.span().startUtf8Byte() + ":" + fact.span().endUtf8Byte()));
            if (!fact.semanticKey().equals(key.canonicalString())
                    || !fact.id().equals(new IdentityService().idFor(key).value()))
                errors.add("Java relation identity is not recomputable: " + fact.id());
        }
        for (var fact : annotations) {
            JavaStaticSemanticsExtension.DeclarationFact targetDeclaration =
                    declarationsById.get(fact.targetId());
            if (targetDeclaration == null) {
                errors.add("Java annotation extension target is absent: " + fact.id());
            } else if (!fact.targetKind().equals(targetDeclaration.kind())) {
                errors.add("Java annotation target kind disagrees with its declaration: " + fact.id());
            }
            List<String> diagnosticIds = annotationDiagnosticIds.getOrDefault(
                    fact.id(), List.of());
            if (!baseDiagnostics.containsAll(diagnosticIds))
                errors.add("Java annotation diagnostic reference is absent: " + fact.id());
            validateFlatResolution(fact.id(), fact.resolutionStatus(), fact.resolvedTarget(),
                    "TYPE", fact.terminal(), diagnosticIds, entityRecords,
                    entityIdCounts, files, roots, fileDecisions, rootDecisions,
                    validateReferentialClosure, visibility, sourceId, errors);
            verifySlice(document, fact.span(), fact.exactSourceSlice(), fact.id(), errors);
            SemanticKey key = SemanticKey.of(IdentityKind.ANNOTATION_FACT, Map.of(
                    "extension", JavaStaticSemanticsExtension.SCHEMA_VERSION,
                    "span", fact.span().startUtf8Byte() + ":" + fact.span().endUtf8Byte(),
                    "target", fact.targetId(), "type", fact.annotationType()));
            if (!fact.semanticKey().equals(key.canonicalString())
                    || !fact.id().equals(new IdentityService().idFor(key).value()))
                errors.add("Java annotation identity is not recomputable: " + fact.id());
        }
        for (var fact : invocations) {
            InvocationSiteRecord site = baseSites.get(fact.baseInvocationSiteId());
            if (site == null) {
                errors.add("Java invocation detail base site is absent: " + fact.id());
            } else {
                if (!sourceId.equals(site.fileId()))
                    errors.add("Java invocation detail base site is outside its extension file: " + fact.id());
                if (!sourceId.equals(entityFiles.get(site.callerId())))
                    errors.add("Java invocation detail caller is outside its extension file: " + fact.id());
            }
            verifySlice(document, fact.constructedTypeSpan(), fact.exactTypeSlice(), fact.id(), errors);
            SemanticKey key = SemanticKey.of(IdentityKind.EXTENSION, Map.of(
                    "base-site", fact.baseInvocationSiteId(), "exact-kind", fact.exactKind(),
                    "extension", JavaStaticSemanticsExtension.SCHEMA_VERSION));
            if (!fact.semanticKey().equals(key.canonicalString())
                    || !fact.id().equals(new IdentityService().idFor(key).value()))
                errors.add("Java invocation detail identity is not recomputable: " + fact.id());
        }
        validateInvocationProjection(sourceId, invocations, relations, baseSites,
                declaredCalls, errors);
        if (provenance != null) {
            for (String target : provenance.expectedUnmaterializedTargets()) {
                if (relations.stream().noneMatch(value -> value.requestedTarget().equals(target)
                        && !value.diagnosticIds().isEmpty()))
                    errors.add("Generated member gap is not linked to a relation: " + target);
            }
        }
        Map<String, List<String>> terminals = terminalMap(declarations, relations, annotations, invocations);
        List<JavaStaticSemanticsExtension.FamilyCoverage> derived =
                JavaStaticSemanticsExtension.coverage(nativeCandidates, terminals);
        if (!derived.equals(coverage)) errors.add("Java extension coverage families are not independently derived");
        Set<String> requiredRelationFamilies = JavaStructuralRelationCandidate.ACTIVE_KINDS.stream()
                .map(value -> "relation." + value).collect(Collectors.toSet());
        Set<String> actualFamilies = coverage.stream().map(
                JavaStaticSemanticsExtension.FamilyCoverage::family).collect(Collectors.toSet());
        if (!actualFamilies.containsAll(requiredRelationFamilies))
            errors.add("Java extension omits an active JPR-REL-004 coverage family");
        if (coverage.stream().anyMatch(value -> value.silentLoss() != 0
                || value.observedNative() != value.terminalCount()))
            errors.add("Java extension coverage does not conserve");
    }

    private Map<String, List<String>> annotationDiagnosticIds(RepresentationBundle bundle) {
        Map<String, List<String>> result = new HashMap<>();
        bundle.extensions().stream().filter(extension ->
                JavaAnnotationOccurrenceExtension.NAMESPACE.equals(extension.namespace()))
                .forEach(extension -> {
                    Object raw = extension.payload().get("application_values");
                    if (!(raw instanceof List<?> values)) return;
                    for (Object value : values) {
                        if (!(value instanceof JavaAnnotationOccurrenceExtension.ApplicationValueFact fact))
                            continue;
                        result.merge(fact.annotationTargetFactId(),
                                fact.typeResolution().diagnosticIds(), (left, right) -> {
                                    List<String> merged = new ArrayList<>(left);
                                    merged.addAll(right);
                                    return merged.stream().distinct().sorted().toList();
                                });
                    }
                });
        return Map.copyOf(result);
    }

    private void validateInvocationProjection(
            String sourceId, List<JavaStaticSemanticsExtension.InvocationDetailFact> details,
            List<JavaStaticSemanticsExtension.StructuralRelationFact> structuralRelations,
            Map<String, InvocationSiteRecord> sites,
            Map<String, List<RelationRecord>> declaredCalls, List<String> errors) {
        Set<String> sourceSites = sites.values().stream()
                .filter(value -> sourceId.equals(value.fileId()))
                .map(InvocationSiteRecord::id).collect(Collectors.toSet());
        Set<String> detailSites = new HashSet<>();
        for (var detail : details) {
            if (!detailSites.add(detail.baseInvocationSiteId()))
                errors.add("Duplicate Java invocation detail for site: "
                        + detail.baseInvocationSiteId());
            InvocationSiteRecord site = sites.get(detail.baseInvocationSiteId());
            if (site == null) continue;
            long calls = declaredCalls.getOrDefault(site.id(), List.of()).size();
            long references = structuralRelations.stream().filter(value ->
                    "REFERENCES_EXECUTABLE".equals(value.kind())
                            && value.sourceDeclarationId().equals(site.callerId())
                            && value.span().equals(site.span())).count();
            if (!JavaInvocationProjectionPolicy.isSupported(detail.exactKind()))
                errors.add("Unsupported Java invocation exact kind: " + detail.exactKind());
            else if (!JavaInvocationProjectionPolicy.baseKind(detail.exactKind()).name().equals(site.kind()))
                errors.add("Java invocation base/exact vocabulary mismatch: " + site.id());
            else if (JavaInvocationProjectionPolicy.isExecutableReference(detail.exactKind())) {
                if (!"METHOD_REFERENCE".equals(site.kind()) || calls != 0 || references != 1)
                    errors.add("Executable reference call/structural projection mismatch: " + site.id());
            } else if ("METHOD_REFERENCE".equals(site.kind()) || calls != 1 || references != 0) {
                errors.add("Executed call/reference projection mismatch: " + site.id());
            }
        }
        if (!sourceSites.equals(detailSites))
            errors.add("Java invocation detail/site projection is not one-to-one for " + sourceId);
    }

    private void validateTypeProjection(
            String sourceId, List<JavaStaticSemanticsExtension.DeclarationFact> declarations,
            List<JavaStaticSemanticsExtension.NativeCandidateEvidence> nativeCandidates,
            Map<String, JavaTypeRecord> types, Map<String, String> entityFiles,
            List<String> errors) {
        Set<String> sourceTypes = types.keySet().stream()
                .filter(id -> sourceId.equals(entityFiles.get(id))).collect(Collectors.toSet());
        Map<String, List<JavaStaticSemanticsExtension.DeclarationFact>> details = new HashMap<>();
        for (var declaration : declarations) {
            if (!"TYPE_DETAIL".equals(declaration.kind())) continue;
            if (declaration.baseEntityId() == null) {
                errors.add("TYPE_DETAIL does not bind a Java type in its source: null");
                continue;
            }
            details.computeIfAbsent(declaration.baseEntityId(), ignored -> new ArrayList<>())
                    .add(declaration);
        }
        for (String typeId : sourceTypes) {
            List<JavaStaticSemanticsExtension.DeclarationFact> matches =
                    details.getOrDefault(typeId, List.of());
            if (matches.size() != 1) {
                errors.add("Base Java type must have exactly one TYPE_DETAIL: " + typeId);
                continue;
            }
            if (!normalized(types.get(typeId).modifiers()).equals(
                    normalized(matches.get(0).modifiers())))
                errors.add("Base Java type/TYPE_DETAIL modifier mismatch: " + typeId);
        }
        details.keySet().stream().filter(id -> !sourceTypes.contains(id))
                .forEach(id -> errors.add("TYPE_DETAIL does not bind a Java type in its source: " + id));
    }

    private Set<String> normalized(List<String> modifiers) {
        return modifiers.stream().map(value -> value.toUpperCase(Locale.ROOT))
                .collect(Collectors.toSet());
    }

    private void validateTypeParameterReference(JavaStaticSemanticsExtension.StructuralRelationFact fact,
            JavaStaticSemanticsExtension.DeclarationFact parameter,
            List<JavaStaticSemanticsExtension.DeclarationFact> declarations, Map<String, EntityRecord> entities,
            Map<String, SourceFileRecord> files, Map<String, SourceRootRecord> roots,
            Map<String, List<ScopeDecisionRecord>> fileDecisions,
            Map<String, List<ScopeDecisionRecord>> rootDecisions, boolean validateReferentialClosure, List<String> errors) {
        var owner = entities.get(parameter.ownerId());
        boolean valid = "TYPE".equals(relationTargetKind(fact.kind()))
                && "RESOLVED_LOCAL".equals(fact.resolutionStatus()) && "EMITTED".equals(fact.terminal())
                && parameter.name().equals(fact.requestedTarget())
                && owner != null && contains(owner.span(), fact.span())
                && (!validateReferentialClosure || admittedLocal(owner, files, roots, fileDecisions, rootDecisions));
        if (valid) for (var other : declarations) {
            var otherOwner = entities.get(other.ownerId());
            if ("TYPE_PARAMETER".equals(other.kind()) && other.name().equals(parameter.name())
                    && !other.id().equals(parameter.id()) && otherOwner != null
                    && contains(otherOwner.span(), fact.span()) && contains(owner.span(), otherOwner.span()))
                valid = false;
        }
        if (!valid) errors.add("Java type-parameter target has wrong kind, name, status or lexical owner: " + fact.id());
    }

    private static boolean contains(org.mono2micro.parser.source.SourceSpan owner,
                                    org.mono2micro.parser.source.SourceSpan occurrence) {
        return owner != null && occurrence != null && owner.fileId().equals(occurrence.fileId())
                && owner.startUtf8Byte() <= occurrence.startUtf8Byte()
                && owner.endUtf8Byte() >= occurrence.endUtf8Byte();
    }

    private void validateFlatResolution(
            String factId, String status, String target, String expectedKind, String terminal,
            List<String> diagnosticIds, Map<String, EntityRecord> entities,
            Map<String, Long> entityIdCounts, Map<String, SourceFileRecord> files,
            Map<String, SourceRootRecord> roots,
            Map<String, List<ScopeDecisionRecord>> fileDecisions,
            Map<String, List<ScopeDecisionRecord>> rootDecisions,
            boolean validateReferentialClosure,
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
                .contains(status) && diagnosticIds.isEmpty())
            errors.add("Java extension incomplete resolution lacks a diagnostic: " + factId);
        switch (status) {
            case "RESOLVED_LOCAL" -> {
                if (!present)
                    errors.add("Java extension local target is absent or non-unique: " + factId);
                else if (validateReferentialClosure) {
                    EntityRecord entity = entities.get(target);
                    if (entity == null || entityIdCounts.getOrDefault(target, 0L) != 1L) {
                        errors.add("Java extension local target is absent or non-unique: " + factId);
                    } else {
                    if (expectedKind != null && !expectedKind.equals(entity.kind()))
                        errors.add("Java extension local target has the wrong entity kind: " + factId);
                    if (!admittedLocal(entity, files, roots, fileDecisions, rootDecisions))
                        errors.add("Java extension local target is outside admitted scope: " + factId);
                    if (visibility == null
                            || !visibility.visible(sourceFileId, entity.fileId()))
                        errors.add("Java extension local target is not visible from its source module: "
                                + factId);
                    }
                }
            }
            case "RESOLVED_EXTERNAL" -> {
                var decoded = FlatResolutionTargetCodec.decodeExternal(target);
                if (decoded.isEmpty()
                        || !(validateReferentialClosure
                        ? ExternalOrigin.isPublishable(decoded.get().origin())
                        : ExternalOrigin.isAttributed(decoded.get().origin())))
                    errors.add("Java extension external target is malformed or unattributed: " + factId);
                else if (validateReferentialClosure
                        && entities.containsKey(decoded.get().externalId()))
                    errors.add("Java extension external target collides with a local entity: " + factId);
            }
            case "RESOLVED_PROJECT_EXCLUDED" -> {
                var decoded = FlatResolutionTargetCodec.decodeProjectExcluded(target);
                if (decoded.isEmpty()) {
                    errors.add("Java extension project-excluded target lacks verifiable "
                            + "scope_root evidence: " + factId);
                } else if (validateReferentialClosure) {
                    var excluded = decoded.get();
                    if (!excludedTargetKind(excluded.stableId(), expectedKind))
                        errors.add("Java extension project-excluded target has the wrong entity "
                                + "kind: " + factId);
                    if (entities.containsKey(excluded.stableId()))
                        errors.add("Java extension project-excluded target is present in local scope: "
                                + factId);
                    SourceRootRecord root = roots.get(excluded.scopeRootId());
                    if (root == null)
                        errors.add("Java extension project-excluded scope_root is unknown: " + factId);
                    else if (!"EXCLUDED".equals(root.inclusionState()))
                        errors.add("Java extension project-excluded scope_root is not EXCLUDED: "
                                + factId);
                    List<ScopeDecisionRecord> decisions = rootDecisions.getOrDefault(
                            excluded.scopeRootId(), List.of());
                    if (decisions.size() != 1
                            || !"EXCLUDED".equals(decisions.getFirst().inclusionState()))
                        errors.add("Java extension project-excluded scope_root lacks exactly one "
                                + "EXCLUDED scope decision: " + factId);
                }
            }
            case "RECOVERED_PARTIAL" -> {
                if (present) validateRecoveredPartialTarget(factId, target, expectedKind,
                        entities, entityIdCounts, files, roots, fileDecisions, rootDecisions,
                        validateReferentialClosure, visibility, sourceFileId, errors);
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
            Map<String, EntityRecord> entities, Map<String, Long> entityIdCounts,
            Map<String, SourceFileRecord> files, Map<String, SourceRootRecord> roots,
            Map<String, List<ScopeDecisionRecord>> fileDecisions,
            Map<String, List<ScopeDecisionRecord>> rootDecisions,
            boolean validateReferentialClosure,
            AuthoritativeModuleVisibility.Graph visibility, String sourceFileId,
            List<String> errors) {
        var external = FlatResolutionTargetCodec.decodeExternal(target);
        if (external.isPresent()) {
            if (!(validateReferentialClosure
                    ? ExternalOrigin.isPublishable(external.get().origin())
                    : ExternalOrigin.isAttributed(external.get().origin())))
                errors.add("Java extension recovered-partial external target is unattributed: "
                        + factId);
            else if (validateReferentialClosure
                    && entities.containsKey(external.get().externalId()))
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
            if (validateReferentialClosure) {
                if (entities.containsKey(value.stableId()))
                    errors.add("Java extension recovered-partial project-excluded target is "
                            + "present in local scope: " + factId);
                SourceRootRecord root = roots.get(value.scopeRootId());
                if (root == null)
                    errors.add("Java extension recovered-partial project-excluded scope_root is "
                            + "unknown: " + factId);
                else if (!"EXCLUDED".equals(root.inclusionState()))
                    errors.add("Java extension recovered-partial project-excluded scope_root is "
                            + "not EXCLUDED: " + factId);
                List<ScopeDecisionRecord> decisions = rootDecisions.getOrDefault(
                        value.scopeRootId(), List.of());
                if (decisions.size() != 1
                        || !"EXCLUDED".equals(decisions.getFirst().inclusionState()))
                    errors.add("Java extension recovered-partial project-excluded scope_root "
                            + "lacks exactly one EXCLUDED scope decision: " + factId);
            }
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
        if (!validateReferentialClosure) return;
        EntityRecord entity = entities.get(target);
        if (entity == null || entityIdCounts.getOrDefault(target, 0L) != 1L) {
            errors.add("Java extension recovered-partial local target is absent or non-unique: "
                    + factId);
        } else {
            if (expectedKind != null && !expectedKind.equals(entity.kind()))
                errors.add("Java extension recovered-partial local target has the wrong entity "
                        + "kind: " + factId);
            if (!admittedLocal(entity, files, roots, fileDecisions, rootDecisions))
                errors.add("Java extension recovered-partial local target is outside admitted "
                        + "scope: " + factId);
            if (visibility == null || !visibility.visible(sourceFileId, entity.fileId()))
                errors.add("Java extension recovered-partial local target is not visible from "
                        + "its source module: " + factId);
        }
    }

    private boolean isAttributedExternalTarget(String target) {
        return FlatResolutionTargetCodec.decodeExternal(target)
                .map(value -> ExternalOrigin.isAttributed(value.origin()))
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
            EntityRecord entity, Map<String, SourceFileRecord> files,
            Map<String, SourceRootRecord> roots,
            Map<String, List<ScopeDecisionRecord>> fileDecisions,
            Map<String, List<ScopeDecisionRecord>> rootDecisions) {
        if (!"INCLUDED".equals(entity.inclusionState())) return false;
        SourceFileRecord file = files.get(entity.fileId());
        if (file == null || !"INCLUDED".equals(file.inclusionState())) return false;
        SourceRootRecord root = roots.get(file.sourceRootId());
        if (root == null || !"INCLUDED".equals(root.inclusionState())) return false;
        List<ScopeDecisionRecord> decisions = fileDecisions.getOrDefault(file.id(), List.of());
        if (decisions.size() != 1 || !"INCLUDED".equals(decisions.getFirst().inclusionState()))
            return false;
        List<ScopeDecisionRecord> rootScope = rootDecisions.getOrDefault(
                root.id(), List.of());
        return rootScope.size() == 1
                && "INCLUDED".equals(rootScope.getFirst().inclusionState());
    }

    private AuthoritativeModuleVisibility.Graph moduleVisibility(
            RepresentationBundle bundle, List<String> errors) {
        Map<String, String> modulePaths = new HashMap<>();
        Map<String, List<String>> dependencyEdges = new HashMap<>();
        bundle.buildUnits().forEach(unit -> {
            modulePaths.put(unit.id(), unit.modulePath());
            dependencyEdges.put(unit.id(), unit.dependencyEdges());
        });
        Map<String, String> rootModules = new HashMap<>();
        bundle.sourceRoots().forEach(root -> rootModules.put(root.id(), root.buildUnitId()));
        Map<String, String> fileRoots = new HashMap<>();
        bundle.sourceFiles().forEach(file -> fileRoots.put(file.id(), file.sourceRootId()));
        try {
            return AuthoritativeModuleVisibility.fromCanonical(
                    modulePaths, dependencyEdges, rootModules, fileRoots);
        } catch (IllegalArgumentException invalid) {
            errors.add("Canonical module visibility is invalid: " + invalid.getMessage());
            return null;
        }
    }

    private Map<String, List<String>> terminalMap(
            List<JavaStaticSemanticsExtension.DeclarationFact> declarations,
            List<JavaStaticSemanticsExtension.StructuralRelationFact> relations,
            List<JavaStaticSemanticsExtension.AnnotationTargetFact> annotations,
            List<JavaStaticSemanticsExtension.InvocationDetailFact> invocations) {
        Map<String, List<String>> result = new HashMap<>();
        JavaStructuralRelationCandidate.ACTIVE_KINDS.forEach(kind ->
                result.put("relation." + kind, new ArrayList<>()));
        declarations.forEach(value -> result.computeIfAbsent("declaration." + value.kind(),
                ignored -> new ArrayList<>()).add("EMITTED"));
        relations.forEach(value -> result.computeIfAbsent("relation." + value.kind(),
                ignored -> new ArrayList<>()).add(value.terminal()));
        result.put("annotation.target", annotations.stream().map(
                JavaStaticSemanticsExtension.AnnotationTargetFact::terminal).toList());
        result.put("invocation.detail", invocations.stream().map(value -> "EMITTED").toList());
        return result;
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
            String ownerId, Map<String, EntityRecord> entities,
            Map<String, JavaStaticSemanticsExtension.DeclarationFact> declarations) {
        if (ownerId == null) return null;
        EntityRecord entity = entities.get(ownerId);
        if (entity != null) return entity.kind();
        var declaration = declarations.get(ownerId);
        return declaration == null ? null : declaration.kind();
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

    private void validateStaticFactIdUniqueness(
            List<ExtensionRecord> extensions, List<String> errors) {
        Map<String, Long> counts = new HashMap<>();
        for (ExtensionRecord extension : extensions) {
            countTypedFactIds(extension.payload().get("declarations"),
                    JavaStaticSemanticsExtension.DeclarationFact.class,
                    JavaStaticSemanticsExtension.DeclarationFact::id, counts);
            countTypedFactIds(extension.payload().get("structural_relations"),
                    JavaStaticSemanticsExtension.StructuralRelationFact.class,
                    JavaStaticSemanticsExtension.StructuralRelationFact::id, counts);
            countTypedFactIds(extension.payload().get("annotation_targets"),
                    JavaStaticSemanticsExtension.AnnotationTargetFact.class,
                    JavaStaticSemanticsExtension.AnnotationTargetFact::id, counts);
            countTypedFactIds(extension.payload().get("invocation_details"),
                    JavaStaticSemanticsExtension.InvocationDetailFact.class,
                    JavaStaticSemanticsExtension.InvocationDetailFact::id, counts);
        }
        counts.entrySet().stream().filter(value -> value.getValue() != 1L)
                .map(Map.Entry::getKey).sorted().forEach(id ->
                        errors.add("Java static-semantics fact ID is non-unique across families: " + id));
    }

    private <T> void countTypedFactIds(
            Object raw, Class<T> type, Function<T, String> id,
            Map<String, Long> counts) {
        if (!(raw instanceof List<?> values)) return;
        for (Object value : values) {
            if (type.isInstance(value)) counts.merge(id.apply(type.cast(value)), 1L, Long::sum);
        }
    }

    private void validateAnnotationValueConsistency(
            RepresentationBundle bundle, Map<String, EntityRecord> entities,
            List<String> errors) {
        for (ExtensionRecord extension : bundle.extensions()) {
            if (!JavaAnnotationOccurrenceExtension.NAMESPACE.equals(extension.namespace())) continue;
            Object applications = extension.payload().get("application_values");
            if (applications instanceof List<?> values) {
                for (Object value : values) {
                    if (!(value instanceof JavaAnnotationOccurrenceExtension.ApplicationValueFact fact))
                        continue;
                    fact.memberValues().forEach(member -> validateAnnotationValueConsistency(
                            member, entities, "Annotation application value " + fact.id()
                                    + "/" + member.memberName(), errors));
                }
            }
            Object defaults = extension.payload().get("default_values");
            if (defaults instanceof List<?> values) {
                for (Object value : values) {
                    if (!(value instanceof JavaAnnotationOccurrenceExtension.DefaultValueFact fact))
                        continue;
                    validateAnnotationValueConsistency(fact.value(), entities,
                            "Annotation default value " + fact.id() + "/"
                                    + fact.value().memberName(), errors);
                }
            }
        }
    }

    private void validateAnnotationValueConsistency(
            AnnotationValueRecord value, Map<String, EntityRecord> entities,
            String label, List<String> errors) {
        AnnotationNormalizedValue normalized = value.normalizedValue();
        SymbolReference expected = switch (normalized) {
            case ClassLiteralAnnotationValue classValue -> classValue.typeReference();
            case ConstantAnnotationValue constant -> constant.constantReference();
            case EnumAnnotationValue enumValue -> enumValue.enumType();
            case NestedAnnotationValue nested -> nested.annotationType();
            case ArrayAnnotationValue ignored -> null;
            case LiteralAnnotationValue ignored -> null;
        };
        SymbolReference actual = value.resolution().target();
        if (expected != null && actual != null) {
            boolean consistent = normalized instanceof EnumAnnotationValue enumValue
                    ? enumResolutionConsistent(actual, enumValue, entities)
                    : Objects.equals(actual, expected);
            if (!consistent)
                errors.add(label + " resolution target disagrees with its normalized reference");
        }
        if (normalized instanceof NestedAnnotationValue nested) {
            nested.memberValues().forEach(member -> validateAnnotationValueConsistency(
                    member, entities, label + "/" + member.memberName(), errors));
        }
    }

    private boolean enumResolutionConsistent(
            SymbolReference actual, EnumAnnotationValue normalized,
            Map<String, EntityRecord> entities) {
        SymbolReference enumType = normalized.enumType();
        if (actual instanceof SymbolReference.Local
                || enumType instanceof SymbolReference.Local) {
            if (!(actual instanceof SymbolReference.Local localActual)
                    || !(enumType instanceof SymbolReference.Local localEnumType)) return false;
            EntityRecord canonicalEnumType = entities.get(localEnumType.stableId());
            if (canonicalEnumType == null || !"TYPE".equals(canonicalEnumType.kind())) return false;
            if (localActual.stableId().equals(localEnumType.stableId())) return true;
            EntityRecord canonicalConstant = entities.get(localActual.stableId());
            return canonicalConstant != null && "FIELD".equals(canonicalConstant.kind())
                    && Objects.equals(canonicalConstant.ownerId(), localEnumType.stableId())
                    && normalized.constantName().equals(canonicalConstant.name());
        }
        if (Objects.equals(actual, enumType)) return true;
        if (!compatibleNonLocalEnumReferences(actual, enumType)) return false;
        String actualDescriptor = referenceDescriptor(actual);
        String enumDescriptor = referenceDescriptor(enumType);
        return actualDescriptor != null && enumDescriptor != null
                && actualDescriptor.equals(enumDescriptor + "." + normalized.constantName());
    }

    private boolean compatibleNonLocalEnumReferences(
            SymbolReference actual, SymbolReference enumType) {
        if (actual instanceof SymbolReference.External actualExternal
                && enumType instanceof SymbolReference.External enumExternal)
            return Objects.equals(actualExternal.origin(), enumExternal.origin());
        if (actual instanceof SymbolReference.ProjectExcluded actualExcluded
                && enumType instanceof SymbolReference.ProjectExcluded enumExcluded)
            return Objects.equals(actualExcluded.scopeRootId(), enumExcluded.scopeRootId());
        return false;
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

    private String recomputedDeclarationId(String fileKey,
            JavaStaticSemanticsExtension.DeclarationFact fact) {
        IdentityKind kind = switch (fact.kind()) {
            case "PARAMETER" -> IdentityKind.PARAMETER;
            case "INITIALIZER" -> IdentityKind.INITIALIZER;
            case "RECORD_COMPONENT" -> IdentityKind.RECORD_COMPONENT;
            case "LOCAL" -> IdentityKind.LOCAL_DECLARATION;
            case "TYPE_USE" -> IdentityKind.TYPE_USE;
            case "PACKAGE" -> IdentityKind.PACKAGE;
            default -> IdentityKind.EXTENSION;
        };
        SemanticKey key = SemanticKey.of(kind, Map.of(
                "file", fileKey, "kind", fact.kind(), "name", fact.name(),
                "owner", fact.ownerId() == null ? "<file>" : fact.ownerId(),
                "ordinal", Integer.toString(fact.sourceOrderOrdinal()), "span", fact.declarationSpan() == null
                        ? "<implicit>" : fact.declarationSpan().startUtf8Byte() + ":"
                        + fact.declarationSpan().endUtf8Byte()));
        return fact.semanticKey().equals(key.canonicalString())
                ? new IdentityService().idFor(key).value() : "<semantic-key-mismatch>";
    }

    private void verifySlice(SourceDocument document, org.mono2micro.parser.source.SourceSpan span,
                             String slice, String label, List<String> errors) {
        if (span == null && slice == null) return;
        if (span == null || slice == null || !document.fileId().equals(span.fileId())
                || !document.slice(span).equals(slice)) errors.add("Java extension span is not reversible: " + label);
    }

    private <T> List<T> typedList(Object value, Class<T> type, String label, List<String> errors) {
        if (!(value instanceof List<?> values)) {
            errors.add("Java extension " + label + " is not a typed list"); return List.of();
        }
        List<T> result = new ArrayList<>();
        for (Object item : values) {
            if (!type.isInstance(item)) errors.add("Java extension " + label + " contains an untyped value");
            else result.add(type.cast(item));
        }
        return List.copyOf(result);
    }
    private String string(Object value) { return value instanceof String text ? text : null; }
}
