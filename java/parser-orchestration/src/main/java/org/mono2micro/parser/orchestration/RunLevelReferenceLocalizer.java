package org.mono2micro.parser.orchestration;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.mono2micro.parser.contract.AnalysisMode;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.coverage.CandidateKey;
import org.mono2micro.parser.coverage.CoverageDimension;
import org.mono2micro.parser.coverage.CoverageEvent;
import org.mono2micro.parser.coverage.CoverageSummary;
import org.mono2micro.parser.coverage.TerminalState;
import org.mono2micro.parser.diagnostics.DiagnosticCode;
import org.mono2micro.parser.diagnostics.DiagnosticDisposition;
import org.mono2micro.parser.diagnostics.DiagnosticFactory;
import org.mono2micro.parser.diagnostics.DiagnosticRecord;
import org.mono2micro.parser.diagnostics.DiagnosticSeverity;
import org.mono2micro.parser.diagnostics.DiagnosticStage;
import org.mono2micro.parser.identity.IdentityKind;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.identity.SemanticKey;
import org.mono2micro.parser.representation.AnnotationFactRecord;
import org.mono2micro.parser.representation.AnalysisManifest;
import org.mono2micro.parser.representation.AnnotationNormalizedValue;
import org.mono2micro.parser.representation.AnnotationValueRecord;
import org.mono2micro.parser.representation.ArrayAnnotationValue;
import org.mono2micro.parser.representation.ClassLiteralAnnotationValue;
import org.mono2micro.parser.representation.ConstantAnnotationValue;
import org.mono2micro.parser.representation.EntityRecord;
import org.mono2micro.parser.representation.EnumAnnotationValue;
import org.mono2micro.parser.representation.ExtensionRecord;
import org.mono2micro.parser.representation.FieldRecord;
import org.mono2micro.parser.representation.InvocationSiteRecord;
import org.mono2micro.parser.representation.JavaAnnotationOccurrenceExtension;
import org.mono2micro.parser.representation.JavaStaticSemanticsExtension;
import org.mono2micro.parser.representation.LiteralAnnotationValue;
import org.mono2micro.parser.representation.NestedAnnotationValue;
import org.mono2micro.parser.representation.RelationRecord;
import org.mono2micro.parser.representation.RepresentationBundle;

/** Consumes opaque source-binding aliases exactly once and produces the final run-level bundle. */
public final class RunLevelReferenceLocalizer {
    private static final String JAVA_STATIC_SEMANTICS_NAMESPACE =
            "org.mono2micro.java.staticsemantics";
    private static final String JAVA_ANNOTATION_OCCURRENCES_NAMESPACE =
            "org.mono2micro.java.annotationoccurrences";
    private static final String SOURCE_BINDING_ORIGIN =
            "jdt-source-binding@sha256:[0-9a-f]{64}";
    private static final String SOURCE_BINDING_ORIGIN_MARKER = "jdt-source-binding@sha256:";

    public RepresentationBundle localize(AggregatedPreLocalizationBundle provisional) {
        RepresentationBundle input = provisional.unwrapForLocalization();
        AliasIndex aliases = new AliasIndex(
                provisional.localReferenceAliasesForLocalization());
        Map<String, String> sourceOwnership =
                provisional.sourceModuleOwnershipForLocalization();
        Map<String, List<String>> moduleDependencies =
                provisional.moduleDependenciesForLocalization();
        Map<String, EntityRecord> entities = uniqueEntities(input);
        validateAliases(aliases, entities);

        List<DiagnosticRecord> diagnostics = new ArrayList<>(input.diagnostics());
        Map<String, ResolutionResult<SymbolReference>> changedFields = new HashMap<>();
        Set<String> changedAnchors = new java.util.TreeSet<>();
        List<FieldRecord> fields = input.fields().stream().map(value -> {
            ResolutionResult<SymbolReference> target = resolution(value.declaredType(), "TYPE",
                    requireEntityFile(value.entityId(), entities), aliases, entities,
                    sourceOwnership, moduleDependencies);
            if (lateFieldTransition(value.declaredType(), target)) {
                target = completeFieldDiagnostic(value, target, diagnostics);
                changedFields.put(value.entityId() + "#declaredType", target);
                changedAnchors.add(value.entityId());
            }
            return new FieldRecord(value.entityId(), value.ownerTypeId(), value.sourceOrderOrdinal(),
                    value.declaredTypeSyntax(), target, value.declarationSpan(),
                    value.exactSourceSlice(), value.origin(), value.requirementRefs());
        }).toList();
        List<AnnotationFactRecord> annotations = input.annotationFacts().stream().map(value ->
                new AnnotationFactRecord(value.id(), value.semanticKey(), value.targetId(),
                        value.fileId(), value.span(), value.exactSourceSlice(),
                        resolution(value.annotationType(), "TYPE", value.fileId(), aliases,
                                entities, sourceOwnership, moduleDependencies),
                        annotationValues(value.memberValues(), value.fileId(), aliases, entities,
                                sourceOwnership, moduleDependencies),
                        value.requirementRefs())).toList();
        Map<String, ResolutionResult<SymbolReference>> changedInvocations = new HashMap<>();
        List<InvocationSiteRecord> sites = input.invocationSites().stream().map(value -> {
            ResolutionResult<SymbolReference> target = resolution(
                    value.declaredTarget(), "EXECUTABLE", value.fileId(), aliases, entities,
                    sourceOwnership, moduleDependencies);
            target = completeInvocationDiagnostic(value, target, diagnostics);
            if (lateIncomplete(target) && !target.equals(value.declaredTarget()))
                changedInvocations.put(value.id(), target);
            return new InvocationSiteRecord(value.id(), value.semanticKey(), value.callerId(),
                    value.fileId(), value.kind(), value.lexicalName(), value.lexicalDescriptor(),
                    value.span(), value.exactSourceSlice(), value.receiverSourceSlice(),
                    value.argumentCount(), target.receiverTypeReference(), target,
                    value.requirementRefs());
        }).toList();
        Map<String, InvocationSiteRecord> sitesById = sites.stream().collect(
                java.util.stream.Collectors.toMap(InvocationSiteRecord::id, value -> value));

        Map<String, String> relationIds = new HashMap<>();
        List<RelationRecord> relations = new ArrayList<>();
        IdentityService identities = new IdentityService();
        for (RelationRecord value : input.relations()) {
            if (!"INVOKES_DECLARED".equals(value.kind())) {
                String sourceFileId = requireSourceFile(
                        value.sourceId(), entities, sourceOwnership);
                SymbolReference target = reference(value.targetReference(), null, sourceFileId,
                        aliases, entities, sourceOwnership, moduleDependencies);
                if (!target.equals(value.targetReference()))
                    throw new IllegalArgumentException(
                            "A declaration relation unexpectedly contained a prelocal source alias");
                relations.add(value);
                continue;
            }
            InvocationSiteRecord site = sitesById.get(value.siteId());
            if (site == null)
                throw new IllegalArgumentException("Invocation relation references an unknown site");
            ResolutionResult<SymbolReference> targetResolution = site.declaredTarget();
            SymbolReference target = terminalReference(targetResolution);
            SemanticKey key = SemanticKey.of(IdentityKind.RELATION, Map.of(
                    "kind", "INVOKES_DECLARED", "source", value.sourceId(),
                    "site", value.siteId(), "target", targetIdentity(target)));
            String id = identities.register(key, targetResolution.status().name()).value();
            relationIds.put(value.id(), id);
            relations.add(new RelationRecord(id, key.canonicalString(), value.kind(), value.sourceId(),
                    target, value.siteId(), value.occurrenceIndex(), value.evidenceChannel(),
                    targetResolution, value.requirementRefs()));
        }

        List<ExtensionRecord> extensions = input.extensions().stream()
                .map(value -> extension(value, aliases, entities,
                        sourceOwnership, moduleDependencies, diagnostics, changedAnchors)).toList();
        CoverageSummary coverage = coverage(input.coverage(), relationIds, changedInvocations,
                changedFields, relations);
        changedAnchors.addAll(changedInvocations.keySet());
        annotations.stream().filter(value -> lateIncomplete(value.annotationType())
                || value.memberValues().stream().anyMatch(this::incompleteAnnotationValue))
                .forEach(value -> changedAnchors.add(value.id()));
        extensions.stream().filter(value -> JAVA_ANNOTATION_OCCURRENCES_NAMESPACE.equals(value.namespace()))
                .forEach(extension -> {
                    typedPayloadList(extension, "application_values", JavaAnnotationOccurrenceExtension.ApplicationValueFact.class)
                            .stream().filter(value -> lateIncomplete(value.typeResolution())
                                    || value.memberValues().stream().anyMatch(this::incompleteAnnotationValue))
                            .forEach(value -> changedAnchors.add(value.id()));
                    typedPayloadList(extension, "default_values", JavaAnnotationOccurrenceExtension.DefaultValueFact.class)
                            .stream().filter(value -> incompleteAnnotationValue(value.value()))
                            .forEach(value -> changedAnchors.add(value.id()));
                });
        AnalysisManifest analysis = localizationMode(input.analysis(), changedAnchors, diagnostics);
        RepresentationBundle localized = new RepresentationBundle(analysis,
                input.repositorySnapshots(), input.buildUnits(), input.sourceRoots(),
                input.scopeDecisions(), input.sourceFiles(), input.entities(), input.javaTypes(),
                input.executables(), fields, annotations, input.lexicalFacts(), input.commentFacts(),
                sites, relations, diagnostics, coverage, extensions);
        assertAliasesConsumed(localized, aliases.aliases());
        return localized;
    }

    /** Extraction precedes run-level alias visibility, so a late incomplete call needs evidence here. */
    private ResolutionResult<SymbolReference> completeInvocationDiagnostic(
            InvocationSiteRecord site, ResolutionResult<SymbolReference> target,
            List<DiagnosticRecord> diagnostics) {
        if (!lateIncomplete(target) || !target.diagnosticIds().isEmpty()) return target;
        DiagnosticCode code = target.status() == ResolutionStatus.AMBIGUOUS
                ? DiagnosticCode.SYMBOL_AMBIGUOUS : DiagnosticCode.SYMBOL_UNRESOLVED;
        String descriptor = target.descriptor() == null || target.descriptor().isBlank()
                ? site.lexicalDescriptor() : target.descriptor();
        Map<String, String> parameters = code == DiagnosticCode.SYMBOL_UNRESOLVED
                ? Map.of("descriptor", descriptor, "expected_kind", "EXECUTABLE")
                : Map.of("status", target.status().name(), "cause", target.causeCode(),
                        "candidate", site.lexicalDescriptor());
        DiagnosticRecord diagnostic = DiagnosticFactory.create(code, DiagnosticSeverity.WARNING,
                DiagnosticStage.RESOLUTION, site.span(), parameters, List.of(site.id()),
                DiagnosticDisposition.MODE_DOWNGRADED);
        addDiagnostic(diagnostics, diagnostic);
        return target.withDiagnosticIds(List.of(diagnostic.diagnosticId()));
    }

    private boolean lateIncomplete(ResolutionResult<SymbolReference> target) {
        return target.status() == ResolutionStatus.UNRESOLVED
                || target.status() == ResolutionStatus.AMBIGUOUS;
    }

    private void addDiagnostic(List<DiagnosticRecord> diagnostics, DiagnosticRecord diagnostic) {
        DiagnosticRecord existing = diagnostics.stream().filter(value ->
                value.diagnosticId().equals(diagnostic.diagnosticId())).findFirst().orElse(null);
        if (existing == null) diagnostics.add(diagnostic);
        else if (!existing.equals(diagnostic))
            throw new IllegalArgumentException("Resolution diagnostic identity collides with different evidence");
    }

    private boolean lateFieldTransition(ResolutionResult<SymbolReference> before,
            ResolutionResult<SymbolReference> after) {
        return lateIncomplete(after) && (before.status() != after.status()
                || !java.util.Objects.equals(before.target(), after.target())
                || !before.candidates().equals(after.candidates()));
    }

    private ResolutionResult<SymbolReference> completeFieldDiagnostic(FieldRecord field,
            ResolutionResult<SymbolReference> target, List<DiagnosticRecord> diagnostics) {
        if (!target.diagnosticIds().isEmpty()) return target;
        String descriptor = target.descriptor() == null || target.descriptor().isBlank()
                ? field.declaredTypeSyntax() : target.descriptor();
        DiagnosticRecord diagnostic = localizedDiagnostic(target.status().name(), target.causeCode(),
                descriptor, "TYPE", field.declaredTypeSyntax(), field.declarationSpan(), field.entityId());
        addDiagnostic(diagnostics, diagnostic);
        return target.withDiagnosticIds(List.of(diagnostic.diagnosticId()));
    }

    private DiagnosticRecord localizedDiagnostic(String status, String cause, String descriptor,
            String expectedKind, String candidate, org.mono2micro.parser.source.SourceSpan span,
            String anchor) {
        DiagnosticCode code = ResolutionStatus.AMBIGUOUS.name().equals(status)
                ? DiagnosticCode.SYMBOL_AMBIGUOUS : DiagnosticCode.SYMBOL_UNRESOLVED;
        Map<String, String> parameters = code == DiagnosticCode.SYMBOL_UNRESOLVED
                ? Map.of("descriptor", descriptor, "expected_kind", expectedKind)
                : Map.of("status", status, "cause", cause, "candidate", candidate);
        return DiagnosticFactory.create(code, DiagnosticSeverity.WARNING, DiagnosticStage.RESOLUTION,
                span, parameters, List.of(anchor), DiagnosticDisposition.MODE_DOWNGRADED);
    }

    private AnalysisManifest localizationMode(AnalysisManifest input,
            Set<String> changedAnchors, List<DiagnosticRecord> diagnostics) {
        if (changedAnchors.isEmpty() || input.achievedMode() != AnalysisMode.FULL) return input;
        addDiagnostic(diagnostics, DiagnosticFactory.create(DiagnosticCode.MODE_DOWNGRADED,
                DiagnosticSeverity.WARNING, DiagnosticStage.REQUEST, null,
                Map.of("requested_mode", input.requestedMode().name(),
                        "achieved_mode", AnalysisMode.DEGRADED.name(),
                        "cause", "INCOMPLETE_SEMANTIC_EVIDENCE"),
                changedAnchors.stream().sorted().toList(),
                DiagnosticDisposition.MODE_DOWNGRADED));
        return new AnalysisManifest(input.analysisId(), input.schemaVersion(), input.identityVersion(),
                input.requestedMode(), AnalysisMode.DEGRADED, input.scientificConfigHash(),
                input.implementationConfigHash(), input.scopeManifestHash(), input.semanticEnvironment(),
                input.activeRequirements(), input.activeProfiles());
    }

    private Map<String, EntityRecord> uniqueEntities(RepresentationBundle input) {
        Map<String, EntityRecord> entities = new LinkedHashMap<>();
        for (EntityRecord entity : input.entities()) {
            if (entities.putIfAbsent(entity.id(), entity) != null)
                throw new IllegalArgumentException("Duplicate run-level entity ID: " + entity.id());
        }
        return Map.copyOf(entities);
    }

    private void validateAliases(AliasIndex aliases, Map<String, EntityRecord> entities) {
        aliases.byModule().forEach((module, values) -> values.forEach((alias, canonicalIds) -> {
            if (module == null || module.isBlank()
                    || !alias.matches("external:[0-9a-f]{64}"))
                throw new IllegalArgumentException("Invalid opaque source-binding alias");
            for (String canonicalId : canonicalIds) {
                EntityRecord entity = entities.get(canonicalId);
                if (entity == null || !"INCLUDED".equals(entity.inclusionState()))
                    throw new IllegalArgumentException(
                            "Opaque source-binding alias does not name one admitted entity");
            }
        }));
    }

    private String requireEntityFile(String entityId, Map<String, EntityRecord> entities) {
        EntityRecord entity = entities.get(entityId);
        if (entity == null || entity.fileId() == null || entity.fileId().isBlank())
            throw new IllegalArgumentException(
                    "Reference-bearing record has no admitted source entity: " + entityId);
        return entity.fileId();
    }

    private String requireSourceFile(
            String sourceId, Map<String, EntityRecord> entities,
            Map<String, String> sourceOwnership) {
        EntityRecord entity = entities.get(sourceId);
        if (entity != null && entity.fileId() != null && !entity.fileId().isBlank())
            return entity.fileId();
        if (sourceOwnership.containsKey(sourceId)) return sourceId;
        throw new IllegalArgumentException(
                "Reference-bearing record has no admitted source entity or file: " + sourceId);
    }

    private boolean visible(String sourceFileId, String targetFileId,
                            Map<String, String> sourceOwnership,
                            Map<String, List<String>> moduleDependencies) {
        String sourceModule = sourceOwnership.get(sourceFileId);
        String targetModule = sourceOwnership.get(targetFileId);
        if (sourceModule == null || targetModule == null) return false;
        Set<String> visible = new java.util.HashSet<>();
        collectVisible(sourceModule, moduleDependencies, visible);
        return visible.contains(targetModule);
    }

    private void collectVisible(String module,
                                Map<String, List<String>> moduleDependencies,
                                Set<String> visible) {
        if (!visible.add(module)) return;
        for (String dependency : moduleDependencies.getOrDefault(module, List.of()))
            collectVisible(dependency, moduleDependencies, visible);
    }

    private ResolutionResult<SymbolReference> resolution(
            ResolutionResult<SymbolReference> input, String expectedKind,
            String sourceFileId, AliasIndex aliases,
            Map<String, EntityRecord> entities, Map<String, String> sourceOwnership,
            Map<String, List<String>> moduleDependencies) {
        boolean opaqueTarget = isOpaqueSourceAlias(input.target(), aliases);
        SymbolReference target = reference(input.target(), expectedKind, sourceFileId,
                aliases, entities, sourceOwnership, moduleDependencies);
        List<SymbolReference> candidates = new ArrayList<>();
        boolean expandedAmbiguity = false;
        for (SymbolReference value : input.candidates()) {
            SymbolReference localized = reference(value, expectedKind, sourceFileId, aliases,
                    entities, sourceOwnership, moduleDependencies);
            expandedAmbiguity |= localized instanceof SymbolReference.Candidates;
            addCandidate(candidates, localized);
        }
        if (target instanceof SymbolReference.Candidates multiple) {
            expandedAmbiguity = true;
            candidates.addAll(multiple.values());
            target = null;
        }
        candidates = orderedDistinct(candidates);
        SymbolReference declaring = reference(
                input.declaringTypeReference(), "TYPE", sourceFileId, aliases, entities,
                sourceOwnership, moduleDependencies);
        SymbolReference receiver = reference(
                input.receiverTypeReference(), "TYPE", sourceFileId, aliases, entities,
                sourceOwnership, moduleDependencies);
        ResolutionStatus status = input.status();
        String causeCode = input.causeCode();
        if (status == ResolutionStatus.RESOLVED_EXTERNAL
                && target instanceof SymbolReference.Local) status = ResolutionStatus.RESOLVED_LOCAL;
        if (expandedAmbiguity || candidates.size() > 1) {
            status = ResolutionStatus.AMBIGUOUS;
            target = null;
            causeCode = "EXACT_VISIBLE_SOURCE_ALIAS_AMBIGUOUS";
        } else if (opaqueTarget && target instanceof SymbolReference.Unresolved) {
            status = ResolutionStatus.UNRESOLVED;
            target = null;
            candidates = List.of();
            causeCode = "EXACT_SOURCE_ALIAS_NOT_VISIBLE";
        }
        if (status == ResolutionStatus.AMBIGUOUS && candidates.size() < 2)
            causeCode = "UNENUMERATED_AMBIGUITY";
        if (status == ResolutionStatus.UNRESOLVED) candidates = List.of();
        return new ResolutionResult<>(input.requested(), input.attempted(), status, target,
                candidates, input.descriptor(), causeCode, input.diagnosticIds(),
                declaring, receiver, input.nativeEvidenceReference());
    }

    private SymbolReference reference(
            SymbolReference input, String expectedKind, String sourceFileId,
            AliasIndex aliases, Map<String, EntityRecord> entities,
            Map<String, String> sourceOwnership,
            Map<String, List<String>> moduleDependencies) {
        if (input == null) return null;
        if (input instanceof SymbolReference.Candidates candidates) {
            List<SymbolReference> localized = new ArrayList<>();
            for (SymbolReference value : candidates.values())
                addCandidate(localized, reference(value, expectedKind, sourceFileId, aliases,
                        entities, sourceOwnership, moduleDependencies));
            localized = orderedDistinct(localized);
            if (localized.size() > 1)
                return new SymbolReference.Candidates(localized, candidates.descriptor());
            if (localized.size() == 1) return localized.getFirst();
            return new SymbolReference.Unresolved(candidates.descriptor(),
                    expectedKind == null ? "SYMBOL" : expectedKind);
        }
        String alias = switch (input) {
            case SymbolReference.External external -> external.externalId();
            case SymbolReference.Local local -> local.stableId();
            default -> null;
        };
        boolean sourceBinding = input instanceof SymbolReference.External external
                && external.origin() != null && external.origin().matches(SOURCE_BINDING_ORIGIN);
        if (alias == null || !sourceBinding && !aliases.contains(alias)) return input;
        if (!sourceBinding)
            throw new IllegalArgumentException(
                    "Opaque source-binding alias lost its attributed source origin");
        String descriptor = ((SymbolReference.External) input).descriptor();
        List<String> canonicalIds = visibleCandidates(alias, expectedKind, sourceFileId,
                aliases, entities, sourceOwnership, moduleDependencies);
        if (canonicalIds.isEmpty())
            return new SymbolReference.Unresolved(descriptor,
                    expectedKind == null ? "SYMBOL" : expectedKind);
        // Exact alias selection supplies identity; retain the incoming field-reference descriptor.
        if (input instanceof SymbolReference.External && "FIELD".equals(expectedKind)
                && canonicalIds.size() == 1)
            return new SymbolReference.Local(canonicalIds.getFirst(), descriptor);
        List<SymbolReference> matches = canonicalIds.stream()
                .map(id -> (SymbolReference) new SymbolReference.Local(id,
                        RepresentationAssembler.declarationDescriptor(entities.get(id)))).toList();
        return matches.size() == 1 ? matches.getFirst()
                : new SymbolReference.Candidates(matches, descriptor);
    }

    private boolean isOpaqueSourceAlias(SymbolReference reference, AliasIndex aliases) {
        return reference instanceof SymbolReference.External external
                && (external.origin() != null && external.origin().matches(SOURCE_BINDING_ORIGIN)
                || aliases.contains(external.externalId()));
    }

    private List<String> visibleCandidates(
            String alias, String expectedKind, String sourceFileId, AliasIndex aliases,
            Map<String, EntityRecord> entities, Map<String, String> sourceOwnership,
            Map<String, List<String>> moduleDependencies) {
        String sourceModule = sourceOwnership.get(sourceFileId);
        if (sourceModule == null)
            throw new IllegalArgumentException(
                    "Reference-bearing source file has no semantic-module owner");
        Set<String> visibleModules = new java.util.TreeSet<>();
        collectVisible(sourceModule, moduleDependencies, visibleModules);
        Set<String> matches = new java.util.TreeSet<>();
        for (String module : visibleModules) {
            for (String canonicalId : aliases.canonicalIds(module, alias)) {
                EntityRecord entity = entities.get(canonicalId);
                if (entity == null || !"INCLUDED".equals(entity.inclusionState()))
                    throw new IllegalArgumentException(
                            "Opaque source-binding alias names a non-admitted entity");
                if (!module.equals(sourceOwnership.get(entity.fileId())))
                    throw new IllegalArgumentException(
                            "Opaque source-binding alias escaped its declaring semantic module");
                if (expectedKind == null || expectedKind.equals(entity.kind()))
                    matches.add(canonicalId);
            }
        }
        return List.copyOf(matches);
    }

    private void addCandidate(List<SymbolReference> output, SymbolReference value) {
        if (value instanceof SymbolReference.Candidates candidates) {
            candidates.values().forEach(candidate -> addCandidate(output, candidate));
        } else if (!(value instanceof SymbolReference.Unresolved) && value != null) {
            output.add(value);
        }
    }

    private List<SymbolReference> orderedDistinct(List<SymbolReference> values) {
        return values.stream().distinct().sorted(java.util.Comparator.comparing(
                this::referenceIdentity)).toList();
    }

    private String referenceIdentity(SymbolReference value) {
        return switch (value) {
            case SymbolReference.Local local -> "LOCAL\n" + local.stableId();
            case SymbolReference.ProjectExcluded excluded ->
                    "PROJECT_EXCLUDED\n" + excluded.stableId();
            case SymbolReference.External external ->
                    "EXTERNAL\n" + external.externalId() + "\n" + external.descriptor();
            case SymbolReference.Unresolved unresolved ->
                    "UNRESOLVED\n" + unresolved.expectedKind() + "\n" + unresolved.descriptor();
            case SymbolReference.Candidates candidates ->
                    "CANDIDATES\n" + candidates.descriptor();
        };
    }

    private boolean incompleteAnnotationValue(AnnotationValueRecord value) {
        return lateIncomplete(value.resolution()) || incompleteAnnotationValue(value.normalizedValue());
    }

    private boolean incompleteAnnotationValue(org.mono2micro.parser.representation.AnnotationNormalizedValue value) {
        return switch (value) {
            case NestedAnnotationValue nested -> incompleteReference(nested.annotationType())
                    || nested.memberValues().stream().anyMatch(this::incompleteAnnotationValue);
            case ArrayAnnotationValue array -> array.elements().stream().anyMatch(this::incompleteAnnotationValue);
            case ConstantAnnotationValue constant -> incompleteReference(constant.constantReference())
                    || incompleteAnnotationValue(constant.value());
            case ClassLiteralAnnotationValue literal -> incompleteReference(literal.typeReference());
            case EnumAnnotationValue enumValue -> incompleteReference(enumValue.enumType());
            default -> false;
        };
    }

    private boolean incompleteReference(SymbolReference reference) {
        return reference instanceof SymbolReference.Unresolved || reference instanceof SymbolReference.Candidates;
    }

    private List<AnnotationValueRecord> annotationValues(
            List<AnnotationValueRecord> values, String sourceFileId,
            AliasIndex aliases, Map<String, EntityRecord> entities,
            Map<String, String> sourceOwnership,
            Map<String, List<String>> moduleDependencies) {
        return values.stream().map(value -> annotationValue(value, sourceFileId, aliases,
                entities, sourceOwnership, moduleDependencies)).toList();
    }

    private AnnotationValueRecord annotationValue(
            AnnotationValueRecord value, String sourceFileId,
            AliasIndex aliases, Map<String, EntityRecord> entities,
            Map<String, String> sourceOwnership,
            Map<String, List<String>> moduleDependencies) {
        String expectedKind = switch (value.normalizedValue()) {
            case ClassLiteralAnnotationValue ignoredClassLiteral -> "TYPE";
            case NestedAnnotationValue ignoredNestedAnnotation -> "TYPE";
            case ConstantAnnotationValue ignored -> "FIELD";
            default -> null;
        };
        return new AnnotationValueRecord(value.memberName(), value.valueKind(),
                value.rawExpression(), annotationNormalizedValue(
                value.normalizedValue(), sourceFileId, aliases, entities,
                sourceOwnership, moduleDependencies), value.origin(),
                resolution(value.resolution(), expectedKind, sourceFileId, aliases, entities,
                        sourceOwnership, moduleDependencies));
    }

    private AnnotationNormalizedValue annotationNormalizedValue(
            AnnotationNormalizedValue value, String sourceFileId,
            AliasIndex aliases, Map<String, EntityRecord> entities,
            Map<String, String> sourceOwnership,
            Map<String, List<String>> moduleDependencies) {
        return switch (value) {
            case LiteralAnnotationValue literal -> literal;
            case EnumAnnotationValue enumValue -> new EnumAnnotationValue(
                    reference(enumValue.enumType(), "TYPE", sourceFileId, aliases, entities,
                            sourceOwnership, moduleDependencies),
                    enumValue.constantName());
            case ClassLiteralAnnotationValue classValue -> new ClassLiteralAnnotationValue(
                    reference(classValue.typeReference(), "TYPE", sourceFileId, aliases, entities,
                            sourceOwnership, moduleDependencies));
            case ArrayAnnotationValue array -> new ArrayAnnotationValue(array.elements().stream()
                    .map(element -> annotationNormalizedValue(element, sourceFileId, aliases, entities,
                            sourceOwnership, moduleDependencies)).toList());
            case NestedAnnotationValue nested -> new NestedAnnotationValue(
                    reference(nested.annotationType(), "TYPE", sourceFileId, aliases, entities,
                            sourceOwnership, moduleDependencies),
                    annotationValues(nested.memberValues(), sourceFileId, aliases, entities,
                            sourceOwnership, moduleDependencies));
            case ConstantAnnotationValue constant -> new ConstantAnnotationValue(
                    reference(constant.constantReference(), "FIELD", sourceFileId, aliases, entities,
                            sourceOwnership, moduleDependencies),
                    annotationNormalizedValue(constant.value(), sourceFileId, aliases, entities,
                            sourceOwnership, moduleDependencies));
        };
    }

    private ExtensionRecord extension(ExtensionRecord extension,
                                      AliasIndex aliases,
                                      Map<String, EntityRecord> entities,
                                      Map<String, String> sourceOwnership,
                                      Map<String, List<String>> moduleDependencies,
                                      List<DiagnosticRecord> diagnostics, Set<String> changedAnchors) {
        if (JAVA_ANNOTATION_OCCURRENCES_NAMESPACE.equals(extension.namespace()))
            return annotationOccurrenceExtension(extension, aliases, entities,
                    sourceOwnership, moduleDependencies);
        if (!JAVA_STATIC_SEMANTICS_NAMESPACE.equals(extension.namespace())) {
            if (containsAlias(extension.payload(), aliases.aliases()))
                throw new IllegalArgumentException(
                        "Unknown extension contains an opaque source-binding alias");
            return extension;
        }
        List<JavaStaticSemanticsExtension.DeclarationFact> declarations = typedPayloadList(
                extension, "declarations", JavaStaticSemanticsExtension.DeclarationFact.class);
        List<JavaStaticSemanticsExtension.StructuralRelationFact> relations = typedPayloadList(
                extension, "structural_relations",
                JavaStaticSemanticsExtension.StructuralRelationFact.class).stream()
                .map(value -> structuralRelation(value,
                        requiredPayloadText(extension, "source_file_id"), aliases, entities,
                        sourceOwnership, moduleDependencies, diagnostics, changedAnchors)).toList();
        List<JavaStaticSemanticsExtension.AnnotationTargetFact> annotations = typedPayloadList(
                extension, "annotation_targets",
                JavaStaticSemanticsExtension.AnnotationTargetFact.class).stream()
                .map(value -> annotationTarget(value,
                        requiredPayloadText(extension, "source_file_id"), aliases, entities,
                        sourceOwnership, moduleDependencies)).toList();
        List<JavaStaticSemanticsExtension.InvocationDetailFact> invocations = typedPayloadList(
                extension, "invocation_details",
                JavaStaticSemanticsExtension.InvocationDetailFact.class);
        List<JavaStaticSemanticsExtension.NativeCandidateEvidence> nativeCandidates = typedPayloadList(
                extension, "native_candidate_universe",
                JavaStaticSemanticsExtension.NativeCandidateEvidence.class);
        List<JavaStaticSemanticsExtension.FamilyCoverage> originalCoverage = typedPayloadList(
                extension, "coverage_families", JavaStaticSemanticsExtension.FamilyCoverage.class);
        Object provenance = extension.payload().get("generated_source_provenance");
        if (!(provenance instanceof JavaStaticSemanticsExtension.GeneratedSourceProvenanceFact generated))
            throw new IllegalArgumentException(
                    "Java extension generated-source provenance is not typed: " + extension.id());
        List<String> requirementRefs = typedPayloadList(extension, "requirement_refs", String.class);
        JavaStaticSemanticsExtension localized = new JavaStaticSemanticsExtension(
                requiredPayloadText(extension, "schema_version"),
                requiredPayloadText(extension, "profile_id"),
                requiredPayloadText(extension, "base_analysis_id"),
                requiredPayloadText(extension, "source_file_id"), declarations, relations,
                annotations, invocations, nativeCandidates, generated,
                JavaStaticSemanticsExtension.coverage(nativeCandidates,
                        extensionTerminals(originalCoverage, declarations, relations,
                                annotations, invocations)), requirementRefs);
        return copyExtension(extension, localized.toPayload());
    }

    private JavaStaticSemanticsExtension.StructuralRelationFact structuralRelation(
            JavaStaticSemanticsExtension.StructuralRelationFact value,
            String sourceFileId, AliasIndex aliases,
            Map<String, EntityRecord> entities, Map<String, String> sourceOwnership,
            Map<String, List<String>> moduleDependencies,
            List<DiagnosticRecord> diagnostics, Set<String> changedAnchors) {
        String expectedKind = "REFERENCES_EXECUTABLE".equals(value.kind())
                ? "EXECUTABLE" : "TYPE";
        ExtensionTarget target = extensionTarget(value.resolutionStatus(), value.resolvedTarget(),
                expectedKind, sourceFileId, aliases, entities,
                sourceOwnership, moduleDependencies);
        List<String> diagnosticIds = value.diagnosticIds();
        if ((ResolutionStatus.UNRESOLVED.name().equals(target.status())
                || ResolutionStatus.AMBIGUOUS.name().equals(target.status()))
                && (!target.status().equals(value.resolutionStatus())
                || !java.util.Objects.equals(target.target(), value.resolvedTarget()))) {
            String anchor = entities.containsKey(value.sourceDeclarationId())
                    ? value.sourceDeclarationId() : sourceFileId;
            changedAnchors.add(anchor);
            if (diagnosticIds.isEmpty()) {
                String descriptor = org.mono2micro.parser.contract.resolution.FlatResolutionTargetCodec
                        .decodeExternal(value.resolvedTarget()).map(external -> external.descriptor())
                        .orElse(value.requestedTarget());
                DiagnosticRecord diagnostic = localizedDiagnostic(target.status(),
                        "EXACT_VISIBLE_SOURCE_ALIAS_AMBIGUOUS", descriptor, expectedKind,
                        value.requestedTarget(), value.span(), anchor);
                addDiagnostic(diagnostics, diagnostic);
                diagnosticIds = List.of(diagnostic.diagnosticId());
            }
        }
        return new JavaStaticSemanticsExtension.StructuralRelationFact(
                value.id(), value.semanticKey(), value.kind(), value.sourceDeclarationId(),
                value.requestedTarget(), target.status(), target.target(), value.span(),
                value.exactSourceSlice(), extensionTerminal(target.status()),
                diagnosticIds, value.requirementRefs());
    }

    private JavaStaticSemanticsExtension.AnnotationTargetFact annotationTarget(
            JavaStaticSemanticsExtension.AnnotationTargetFact value,
            String sourceFileId, AliasIndex aliases,
            Map<String, EntityRecord> entities, Map<String, String> sourceOwnership,
            Map<String, List<String>> moduleDependencies) {
        ExtensionTarget target = extensionTarget(value.resolutionStatus(), value.resolvedTarget(),
                "TYPE", sourceFileId, aliases, entities,
                sourceOwnership, moduleDependencies);
        return new JavaStaticSemanticsExtension.AnnotationTargetFact(
                value.id(), value.semanticKey(), value.targetId(), value.targetKind(),
                value.annotationType(), target.status(), target.target(), value.span(),
                value.exactSourceSlice(), extensionTerminal(target.status()),
                value.requirementRefs());
    }

    /**
     * Localizes one flat Java-extension {@code resolved_target}.
     *
     * <p>The field carries the canonical flat encoding of a single external target, not a bare
     * alias, so the opaque source-binding alias has to be decoded out of it before the run-level
     * alias map can be consulted. A source-binding origin that survives this step would publish a
     * run-local registry key as if it were an artifact, so it fails closed here exactly as an
     * unregistered base-resolution alias does.
     */
    private ExtensionTarget extensionTarget(String status, String target, String expectedKind,
                                            String sourceFileId, AliasIndex aliases,
                                            Map<String, EntityRecord> entities,
                                            Map<String, String> sourceOwnership,
                                            Map<String, List<String>> moduleDependencies) {
        if (target == null) return new ExtensionTarget(status, null);
        var external = org.mono2micro.parser.contract.resolution.FlatResolutionTargetCodec
                .decodeExternal(target);
        if (external.isEmpty()) {
            if (target.contains(SOURCE_BINDING_ORIGIN_MARKER))
                throw new IllegalArgumentException(
                        "Opaque source-binding extension target is not canonically encoded: " + target);
            return new ExtensionTarget(status, target);
        }
        String alias = external.get().externalId();
        boolean sourceBinding = external.get().origin().matches(SOURCE_BINDING_ORIGIN);
        if (!sourceBinding && !aliases.contains(alias))
            return new ExtensionTarget(status, target);
        if (!sourceBinding)
            throw new IllegalArgumentException(
                    "Opaque source-binding extension target lost its attributed source origin");
        if (!ResolutionStatus.RESOLVED_EXTERNAL.name().equals(status)
                && !ResolutionStatus.RECOVERED_PARTIAL.name().equals(status)
                && !ResolutionStatus.AMBIGUOUS.name().equals(status))
            throw new IllegalArgumentException(
                    "Opaque source-binding extension target has an ineligible status");
        List<String> canonicalIds = visibleCandidates(alias, expectedKind, sourceFileId,
                aliases, entities, sourceOwnership, moduleDependencies);
        if (canonicalIds.isEmpty())
            return new ExtensionTarget(ResolutionStatus.UNRESOLVED.name(), null);
        if (canonicalIds.size() > 1)
            return new ExtensionTarget(ResolutionStatus.AMBIGUOUS.name(), null);
        return new ExtensionTarget(ResolutionStatus.RESOLVED_LOCAL.name(), canonicalIds.getFirst());
    }

    private ExtensionRecord annotationOccurrenceExtension(
            ExtensionRecord extension, AliasIndex aliases,
            Map<String, EntityRecord> entities, Map<String, String> sourceOwnership,
            Map<String, List<String>> moduleDependencies) {
        String sourceFileId = requiredPayloadText(extension, "source_file_id");
        List<JavaAnnotationOccurrenceExtension.ApplicationValueFact> applications =
                typedPayloadList(extension, "application_values",
                        JavaAnnotationOccurrenceExtension.ApplicationValueFact.class).stream()
                        .map(value -> new JavaAnnotationOccurrenceExtension.ApplicationValueFact(
                                value.id(), value.semanticKey(), value.annotationTargetFactId(),
                                value.targetId(), value.targetKind(), value.annotationType(),
                                resolution(value.typeResolution(), "TYPE", sourceFileId, aliases,
                                        entities, sourceOwnership, moduleDependencies),
                                value.span(), value.exactSourceSlice(),
                                annotationValues(value.memberValues(), sourceFileId, aliases, entities,
                                        sourceOwnership, moduleDependencies),
                                value.requirementRefs())).toList();
        List<JavaAnnotationOccurrenceExtension.DefaultValueFact> defaults =
                typedPayloadList(extension, "default_values",
                        JavaAnnotationOccurrenceExtension.DefaultValueFact.class).stream()
                        .map(value -> new JavaAnnotationOccurrenceExtension.DefaultValueFact(
                                value.id(), value.semanticKey(), value.declarationId(),
                                value.memberName(), value.memberNameSpan(), value.exactMemberName(),
                                value.valueSpan(), value.exactValueSlice(), value.declarationSpan(),
                                value.exactDeclarationSlice(),
                                annotationValue(value.value(), sourceFileId, aliases, entities,
                                        sourceOwnership, moduleDependencies),
                                value.requirementRefs())).toList();
        List<JavaAnnotationOccurrenceExtension.OccurrenceTerminalFact> terminals =
                typedPayloadList(extension, "occurrence_terminals",
                        JavaAnnotationOccurrenceExtension.OccurrenceTerminalFact.class);
        Object assurance = extension.payload().get("assurance");
        if (!(assurance instanceof JavaAnnotationOccurrenceExtension.AssuranceSummary typedAssurance))
            throw new IllegalArgumentException(
                    "Annotation-occurrence assurance is not typed: " + extension.id());
        List<String> requirementRefs = typedPayloadList(extension, "requirement_refs", String.class);
        JavaAnnotationOccurrenceExtension localized = new JavaAnnotationOccurrenceExtension(
                requiredPayloadText(extension, "schema_version"),
                requiredPayloadText(extension, "profile_id"),
                requiredPayloadText(extension, "base_analysis_id"),
                requiredPayloadText(extension, "source_file_id"), applications, defaults,
                terminals, typedAssurance, requirementRefs,
                extension.payload().containsKey("representation_coverage")
                        ? typedPayloadList(extension, "representation_coverage",
                        org.mono2micro.parser.representation.AnnotationRepresentationCoverage.Candidate.class) : null);
        return copyExtension(extension, localized.toPayload());
    }

    private ExtensionRecord copyExtension(ExtensionRecord original, Map<String, Object> payload) {
        return new ExtensionRecord(original.id(), original.namespace(), original.version(),
                original.profileId(), original.requiredSemantics(), original.subjects(),
                original.provenance(), original.requirementRefs(), payload);
    }

    private Map<String, List<String>> extensionTerminals(
            List<JavaStaticSemanticsExtension.FamilyCoverage> originalCoverage,
            List<JavaStaticSemanticsExtension.DeclarationFact> declarations,
            List<JavaStaticSemanticsExtension.StructuralRelationFact> relations,
            List<JavaStaticSemanticsExtension.AnnotationTargetFact> annotations,
            List<JavaStaticSemanticsExtension.InvocationDetailFact> invocations) {
        Map<String, List<String>> terminals = new LinkedHashMap<>();
        originalCoverage.forEach(value -> terminals.put(value.family(), new ArrayList<>()));
        declarations.forEach(value -> terminals.computeIfAbsent(
                "declaration." + value.kind(), ignored -> new ArrayList<>()).add("EMITTED"));
        relations.forEach(value -> terminals.computeIfAbsent(
                "relation." + value.kind(), ignored -> new ArrayList<>()).add(value.terminal()));
        annotations.forEach(value -> terminals.computeIfAbsent(
                "annotation.target", ignored -> new ArrayList<>()).add(value.terminal()));
        invocations.forEach(value -> terminals.computeIfAbsent(
                "invocation.detail", ignored -> new ArrayList<>()).add("EMITTED"));
        return terminals;
    }

    private String extensionTerminal(String status) {
        return switch (ResolutionStatus.valueOf(status)) {
            case RESOLVED_LOCAL, NOT_APPLICABLE -> "EMITTED";
            case RESOLVED_PROJECT_EXCLUDED, RESOLVED_EXTERNAL -> "EXTERNAL_TERMINAL";
            case RECOVERED_PARTIAL, UNRESOLVED -> "UNRESOLVED_TERMINAL";
            case AMBIGUOUS -> "AMBIGUOUS_TERMINAL";
            case EXCLUDED -> "SKIPPED_BY_POLICY";
            case NOT_ATTEMPTED, FAILED -> "UNSUPPORTED_TERMINAL";
        };
    }

    private CoverageSummary coverage(CoverageSummary input, Map<String, String> relationIds,
            Map<String, ResolutionResult<SymbolReference>> changedInvocations,
            Map<String, ResolutionResult<SymbolReference>> changedFields,
            List<RelationRecord> relations) {
        Map<String, ResolutionResult<SymbolReference>> changedResolutions = new HashMap<>(changedFields);
        changedInvocations.forEach((site, target) -> changedResolutions.put(site + "#declaredTarget", target));
        Map<String, ResolutionResult<SymbolReference>> changedRelations = new HashMap<>();
        relations.stream().filter(value -> changedInvocations.containsKey(value.siteId()))
                .forEach(value -> changedRelations.put(value.id(), value.declaredTarget()));
        List<CoverageEvent> events = input.events().stream().map(event -> {
            CandidateKey candidate = event.candidate();
            String replacement = candidate.dimension() == CoverageDimension.RELATION
                    && ("invocation".equals(candidate.kind())
                    || "relation.invocation".equals(candidate.kind()))
                    ? relationIds.get(candidate.sourceKey()) : null;
            CandidateKey localized = replacement == null ? candidate
                    : new CandidateKey(candidate.dimension(), candidate.kind(), replacement);
            ResolutionResult<SymbolReference> target = null;
            if (candidate.dimension() == CoverageDimension.RESOLUTION
                    && "resolution.candidate".equals(candidate.kind()))
                target = changedResolutions.get(candidate.sourceKey());
            else if (replacement != null) target = changedRelations.get(replacement);
            if (target != null) return new CoverageEvent(localized, TerminalState.EMITTED_UNRESOLVED,
                    target.causeCode(), target.diagnosticIds());
            return replacement == null ? event : new CoverageEvent(localized,
                    event.terminalState(), event.causeCode(), event.diagnosticIds());
        }).toList();
        return new CoverageSummary(input.contractVersion(), input.observedCandidates(),
                input.terminalCandidates(), CoverageSummary.terminalBucketsFor(events),
                input.unobservableDenominators(), input.conserved(), events,
                input.denominatorDefinitions(), input.conservationChecks(), input.silentLossCount(),
                input.invariantStatus(), input.requirementRefs());
    }

    private SymbolReference terminalReference(ResolutionResult<SymbolReference> resolution) {
        if (resolution.target() != null) return resolution.target();
        if (resolution.candidates().size() > 1)
            return new SymbolReference.Candidates(resolution.candidates(), resolution.descriptor());
        return new SymbolReference.Unresolved(resolution.descriptor() == null
                ? resolution.status().name() : resolution.descriptor(), "EXECUTABLE");
    }

    private String targetIdentity(SymbolReference target) {
        return switch (target) {
            case SymbolReference.Local local -> local.stableId();
            case SymbolReference.ProjectExcluded excluded -> excluded.stableId();
            case SymbolReference.External external -> external.descriptor();
            case SymbolReference.Unresolved unresolved -> unresolved.descriptor();
            case SymbolReference.Candidates candidates -> candidates.descriptor();
        };
    }

    private String requiredPayloadText(ExtensionRecord extension, String name) {
        Object value = extension.payload().get(name);
        if (!(value instanceof String text) || text.isBlank())
            throw new IllegalArgumentException(
                    "Java extension payload field is not text: " + name + " in " + extension.id());
        return text;
    }

    private <T> List<T> typedPayloadList(
            ExtensionRecord extension, String name, Class<T> type) {
        Object value = extension.payload().get(name);
        if (!(value instanceof List<?> values))
            throw new IllegalArgumentException(
                    "Java extension payload field is not a list: " + name + " in " + extension.id());
        List<T> typed = new ArrayList<>(values.size());
        for (Object item : values) {
            if (!type.isInstance(item))
                throw new IllegalArgumentException(
                        "Java extension payload field is not typed: " + name + " in " + extension.id());
            typed.add(type.cast(item));
        }
        return List.copyOf(typed);
    }

    private boolean containsAlias(Object value, Set<String> aliases) {
        if (value instanceof String text)
            return aliases.contains(text) || text.contains(SOURCE_BINDING_ORIGIN_MARKER);
        if (value instanceof Map<?, ?> map)
            return map.entrySet().stream().anyMatch(entry ->
                    containsAlias(entry.getKey(), aliases) || containsAlias(entry.getValue(), aliases));
        if (value instanceof Iterable<?> values)
            for (Object item : values) if (containsAlias(item, aliases)) return true;
        return false;
    }

    private void assertAliasesConsumed(RepresentationBundle bundle, Set<String> aliases) {
        bundle.fields().forEach(value -> assertResolutionConsumed(value.declaredType(), aliases));
        bundle.annotationFacts().forEach(value -> {
            assertResolutionConsumed(value.annotationType(), aliases);
            assertAnnotationValuesConsumed(value.memberValues(), aliases);
        });
        bundle.invocationSites().forEach(value -> assertResolutionConsumed(value.declaredTarget(), aliases));
        bundle.relations().forEach(value -> {
            assertReferenceConsumed(value.targetReference(), aliases);
            assertResolutionConsumed(value.declaredTarget(), aliases);
        });
        bundle.extensions().forEach(value -> {
            if (containsAlias(value.payload(), aliases))
                throw new IllegalStateException("Opaque source-binding alias survived localization");
        });
    }

    private void assertAnnotationValuesConsumed(
            List<AnnotationValueRecord> values, Set<String> aliases) {
        values.forEach(value -> {
            assertResolutionConsumed(value.resolution(), aliases);
            assertNormalizedValueConsumed(value.normalizedValue(), aliases);
        });
    }

    private void assertNormalizedValueConsumed(
            AnnotationNormalizedValue value, Set<String> aliases) {
        switch (value) {
            case LiteralAnnotationValue ignored -> { }
            case EnumAnnotationValue enumValue -> assertReferenceConsumed(enumValue.enumType(), aliases);
            case ClassLiteralAnnotationValue classValue ->
                    assertReferenceConsumed(classValue.typeReference(), aliases);
            case ArrayAnnotationValue array ->
                    array.elements().forEach(element -> assertNormalizedValueConsumed(element, aliases));
            case NestedAnnotationValue nested -> {
                assertReferenceConsumed(nested.annotationType(), aliases);
                assertAnnotationValuesConsumed(nested.memberValues(), aliases);
            }
            case ConstantAnnotationValue constant -> {
                assertReferenceConsumed(constant.constantReference(), aliases);
                assertNormalizedValueConsumed(constant.value(), aliases);
            }
        }
    }

    private void assertResolutionConsumed(
            ResolutionResult<SymbolReference> value, Set<String> aliases) {
        if (value == null) return;
        assertReferenceConsumed(value.target(), aliases);
        assertReferenceConsumed(value.declaringTypeReference(), aliases);
        assertReferenceConsumed(value.receiverTypeReference(), aliases);
        value.candidates().forEach(candidate -> assertReferenceConsumed(candidate, aliases));
    }

    private void assertReferenceConsumed(SymbolReference value, Set<String> aliases) {
        if (value instanceof SymbolReference.External external
                && aliases.contains(external.externalId())
                || value instanceof SymbolReference.Local local
                && aliases.contains(local.stableId()))
            throw new IllegalStateException("Opaque source-binding alias survived localization");
        if (value instanceof SymbolReference.Candidates candidates)
            candidates.values().forEach(candidate -> assertReferenceConsumed(candidate, aliases));
    }

    private static final class AliasIndex {
        private final Map<String, Map<String, List<String>>> byModule;
        private final Set<String> aliases;

        AliasIndex(Map<String, Map<String, List<String>>> source) {
            Map<String, Map<String, List<String>>> modules = new java.util.TreeMap<>();
            Set<String> allAliases = new java.util.TreeSet<>();
            source.forEach((module, values) -> {
                Map<String, List<String>> moduleAliases = new java.util.TreeMap<>();
                values.forEach((alias, canonicalIds) -> {
                    List<String> ordered = canonicalIds.stream().distinct().sorted().toList();
                    if (ordered.isEmpty())
                        throw new IllegalArgumentException(
                                "Opaque source-binding alias has no canonical declarations");
                    moduleAliases.put(alias, ordered);
                    allAliases.add(alias);
                });
                modules.put(module, Map.copyOf(moduleAliases));
            });
            this.byModule = Map.copyOf(modules);
            this.aliases = Set.copyOf(allAliases);
        }

        Map<String, Map<String, List<String>>> byModule() {
            return byModule;
        }

        Set<String> aliases() {
            return aliases;
        }

        boolean contains(String alias) {
            return aliases.contains(alias);
        }

        List<String> canonicalIds(String module, String alias) {
            return byModule.getOrDefault(module, Map.of()).getOrDefault(alias, List.of());
        }
    }

    private record ExtensionTarget(String status, String target) { }
}
