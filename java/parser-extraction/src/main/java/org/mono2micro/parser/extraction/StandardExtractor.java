package org.mono2micro.parser.extraction;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Comparator;
import org.mono2micro.parser.contract.resolution.ExternalOrigin;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.coverage.CandidateKey;
import org.mono2micro.parser.coverage.CoverageDimension;
import org.mono2micro.parser.coverage.CoverageInvariantException;
import org.mono2micro.parser.coverage.CoverageLedger;
import org.mono2micro.parser.coverage.DenominatorScope;
import org.mono2micro.parser.coverage.TerminalState;
import org.mono2micro.parser.diagnostics.DiagnosticCode;
import org.mono2micro.parser.diagnostics.DiagnosticDisposition;
import org.mono2micro.parser.diagnostics.DiagnosticFactory;
import org.mono2micro.parser.diagnostics.DiagnosticRecord;
import org.mono2micro.parser.diagnostics.DiagnosticSeverity;
import org.mono2micro.parser.diagnostics.DiagnosticStage;
import org.mono2micro.parser.frontend.DeclarationKind;
import org.mono2micro.parser.frontend.DeclarationCandidate;
import org.mono2micro.parser.frontend.InvocationCandidate;
import org.mono2micro.parser.frontend.AnnotationCandidate;
import org.mono2micro.parser.frontend.CommentCandidate;
import org.mono2micro.parser.frontend.JavaAnnotationSemanticsCandidate;
import org.mono2micro.parser.frontend.JavaStaticSemanticsCandidates;
import org.mono2micro.parser.frontend.JavaStructuralRelationCandidate;
import org.mono2micro.parser.frontend.ParsedUnit;
import org.mono2micro.parser.frontend.ResolutionQuery;
import org.mono2micro.parser.frontend.SemanticResolver;
import org.mono2micro.parser.identity.IdentityKeyBuilders;
import org.mono2micro.parser.identity.IdentityKind;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.identity.SemanticKey;
import org.mono2micro.parser.frontend.JavaInvocationProjectionPolicy;

public final class StandardExtractor {
    public ExtractionResult extract(ParsedUnit unit, SemanticResolver resolver, CoverageLedger coverage) {
        return extract(unit, resolver, coverage, unit.sourceId(), unit.packageName());
    }

    public ExtractionResult extract(ParsedUnit unit, SemanticResolver resolver, CoverageLedger coverage,
                                    String fileSemanticKey, String packageName) {
        IndependentOccurrenceAssuranceReport occurrenceAssurance =
                IndependentJavaOccurrenceAssurance.enforce(unit);
        validateNativeConservation(unit, "declaration", unit.declarations().size());
        validateNativeConservation(unit, "invocation", unit.invocations().size());
        validateNativeConservation(unit, "annotation", unit.annotations().size());
        validateNativeConservation(unit, "comment", unit.comments().size());
        List<DeclarationCandidate> declarations = withImplicitConstructors(unit.declarations());
        long declarationDrops = drops(unit, "declaration");
        long invocationDrops = drops(unit, "invocation");
        long annotationDrops = drops(unit, "annotation");
        long commentDrops = drops(unit, "comment");
        long anonymousConstructorCandidates = declarations.stream()
                .filter(value -> isType(value.kind()) && "ANONYMOUS".equals(value.nestingKind()))
                .filter(value -> declarations.stream().noneMatch(member ->
                        member.kind() == DeclarationKind.CONSTRUCTOR
                                && java.util.Objects.equals(member.ownerToken(), value.token()))).count();
        coverage.declareDenominator(CoverageDimension.ENTITY, "entity.declaration",
                declarations.size() + anonymousConstructorCandidates + declarationDrops);
        coverage.declareDenominator(CoverageDimension.RELATION, "relation.declaration", declarations.size());
        coverage.declareDenominator(CoverageDimension.RELATION, "relation.invocation",
                unit.invocations().size() + invocationDrops);
        coverage.declareDenominator(CoverageDimension.ANNOTATION, "annotation.record",
                unit.annotations().size() + annotationDrops);
        coverage.declareDenominator(CoverageDimension.ANNOTATION, "annotation.value", unit.annotations().stream()
                .mapToLong(value -> AnnotationValueTraversal.structuralCount(value.memberValues())).sum());
        coverage.declareDenominator(CoverageDimension.LEXICAL, "comment.record",
                unit.comments().size() + commentDrops);
        coverage.declareDenominator(CoverageDimension.LEXICAL, "lexical.identifier", unit.lexicalFacts().size());
        long resolutionCandidates = unit.invocations().size()
                + declarations.stream().filter(value -> value.kind() == DeclarationKind.FIELD).count()
                + unit.annotations().size()
                + unit.annotations().stream()
                .mapToLong(value -> AnnotationValueTraversal.count(value.memberValues())).sum();
        coverage.declareDenominator(CoverageDimension.RESOLUTION, "resolution.candidate", resolutionCandidates,
                DenominatorScope.DIMENSION);
        Map<Long, DeclarationCandidate> declarationsByToken = new HashMap<>();
        for (DeclarationCandidate candidate : declarations) {
            if (declarationsByToken.putIfAbsent(candidate.token(), candidate) != null)
                throw new CoverageInvariantException("Duplicate callback-local declaration token");
        }
        Map<Long, String> declarationKeys = new HashMap<>();
        for (DeclarationCandidate candidate : declarations)
            declarationSourceKey(unit.sourceId(), candidate, declarationsByToken, declarationKeys, new HashSet<>());
        Map<Long, String> stableEntityIds = new HashMap<>();
        for (DeclarationCandidate candidate : declarations)
            stableEntityId(candidate, declarationsByToken, stableEntityIds, fileSemanticKey, packageName);
        Map<String, SymbolReference.Local> localSymbols = localSymbols(
                stableEntityIds, unit.localReferenceDeclarationTokens());
        Map<String, String> localReferenceAliases = localReferenceAliases(
                unit.localReferenceDeclarationTokens(), stableEntityIds);
        List<DiagnosticRecord> diagnostics = new ArrayList<>();
        for (DeclarationCandidate candidate : declarations) {
            if (!isType(candidate.kind()) || !"ANONYMOUS".equals(candidate.nestingKind())) continue;
            if (declarations.stream().anyMatch(member -> member.kind() == DeclarationKind.CONSTRUCTOR
                    && java.util.Objects.equals(member.ownerToken(), candidate.token()))) continue;
            String ownerId = stableEntityId(candidate, declarationsByToken, stableEntityIds,
                    fileSemanticKey, packageName);
            var diagnostic = DiagnosticFactory.create(DiagnosticCode.GENERATED_MEMBER_GAP,
                    DiagnosticSeverity.WARNING, DiagnosticStage.EXTRACTION, candidate.span(),
                    Map.of("owner_entity_id", ownerId, "member_kind", "CONSTRUCTOR"), List.of(ownerId),
                    DiagnosticDisposition.FACT_DROPPED);
            diagnostics.add(diagnostic);
            var skipped = key(CoverageDimension.ENTITY, "entity.declaration", ownerId + "#<init>");
            coverage.observe(skipped);
            coverage.terminalize(skipped, TerminalState.DROPPED_EXPLICIT, "ANONYMOUS_CONSTRUCTOR_NOT_MATERIALIZED",
                    List.of(diagnostic.diagnosticId()));
        }
        for (var drop : unit.normalizationDrops()) {
            var diagnostic = DiagnosticFactory.create(DiagnosticCode.NORMALIZATION_DROP, DiagnosticSeverity.WARNING,
                    DiagnosticStage.EXTRACTION, null,
                    Map.of("family", drop.family(), "candidate", drop.candidateKey(),
                            "cause", drop.causeCode()), List.of(), DiagnosticDisposition.FACT_DROPPED);
            diagnostics.add(diagnostic);
            var key = new CandidateKey(NormalizationCoverageVocabulary.canonicalDimension(drop.family()),
                    NormalizationCoverageVocabulary.canonicalKind(drop.family()),
                    unit.sourceId() + "|drop|" + drop.candidateKey());
            coverage.observe(key);
            coverage.terminalize(key, TerminalState.DROPPED_EXPLICIT, drop.causeCode(),
                    List.of(diagnostic.diagnosticId()));
        }
        JavaStaticSemanticsCandidates javaSemantics = normalizeJavaStaticSemantics(
                unit.javaStaticSemantics(), unit.sourceId(), resolver, diagnostics,
                structuralTypeParameterSymbols(unit.javaStaticSemantics(), localSymbols, stableEntityIds,
                        fileSemanticKey), stableEntityIds);
        var entities = new ArrayList<EntityDraft>();
        var fields = new ArrayList<FieldDraft>();
        var declarationRelations = new ArrayList<DeclarationRelationDraft>();
        for (var candidate : declarations) {
            String declarationSource = stableEntityIds.get(candidate.token());
            var entityKey = key(CoverageDimension.ENTITY, "entity.declaration", declarationSource);
            coverage.observe(entityKey);
            entities.add(new EntityDraft(candidate.token(), candidate.kind(), candidate.simpleName(),
                    candidate.ownerToken(), candidate.parameterTypes(), candidate.typeParameterCount(),
                    candidate.varargs(), candidate.span(), candidate.bodySpan(), candidate.provenance(),
                    candidate.nestingKind(), candidate.implicit(), candidate.sourceOrderOrdinal(),
                    candidate.declaredTypeSyntax()));
            coverage.terminalize(entityKey, TerminalState.EMITTED);

            var relationKey = key(CoverageDimension.RELATION, "relation.declaration",
                    declarationRelationId(unit.sourceId(), candidate, declarationsByToken, stableEntityIds));
            coverage.observe(relationKey);
            declarationRelations.add(new DeclarationRelationDraft(candidate.token(), candidate.ownerToken(),
                    declarationRelationKind(candidate.kind())));
            coverage.terminalize(relationKey, TerminalState.EMITTED);

            if (candidate.kind() == DeclarationKind.FIELD) {
                var resolutionKey = key(CoverageDimension.RESOLUTION, "resolution.candidate",
                        declarationSource + "#declaredType");
                coverage.observe(resolutionKey);
                var resolved = normalizeDiagnostic(normalizeLocalReferences(resolver.resolve(
                        new ResolutionQuery(candidate.token(), "DECLARED_TYPE")), localSymbols),
                        candidate.span(), diagnostics,
                        resolutionKey.canonicalString(), "TYPE", declarationSource);
                coverage.terminalize(resolutionKey, terminalState(resolved.status()), cause(resolved),
                        resolved.diagnosticIds());
                fields.add(new FieldDraft(candidate.token(), requireOwner(candidate.ownerToken()),
                        candidate.simpleName(), candidate.sourceOrderOrdinal(), candidate.declaredTypeSyntax(),
                        candidate.span(), candidate.provenance(), resolved));
            }
        }
        var relations = new ArrayList<RelationDraft>();
        Map<Long, String> invocationExactKinds = javaSemantics.invocations().stream()
                .collect(java.util.stream.Collectors.toMap(
                        value -> value.invocationToken(), value -> value.exactKind()));
        Map<String, Integer> invocationOrdinals = new HashMap<>();
        var orderedInvocations = unit.invocations().stream().sorted(Comparator
                .comparingLong((InvocationCandidate value) -> value.span().startUtf8Byte())
                .thenComparingLong(value -> value.span().endUtf8Byte())
                .thenComparing(value -> value.kind().name())
                .thenComparing(InvocationCandidate::lexicalDescriptor)).toList();
        for (var candidate : orderedInvocations) {
            DeclarationCandidate caller = declarationsByToken.get(candidate.callerToken());
            if (caller == null) throw new CoverageInvariantException("Invocation caller token is unobserved");
            String ordinalKey = candidate.span().startUtf8Byte() + ":" + candidate.span().endUtf8Byte()
                    + ":" + candidate.kind();
            int occurrenceIndex = invocationOrdinals.merge(ordinalKey, 1, Integer::sum) - 1;
            SemanticKey siteKey = IdentityKeyBuilders.sourceSite(fileSemanticKey,
                    stableEntityKey(caller, declarationsByToken, stableEntityIds, fileSemanticKey, packageName)
                            .canonicalString(),
                    candidate.kind().name(), candidate.span().startUtf8Byte(), candidate.span().endUtf8Byte(),
                    occurrenceIndex);
            String siteId = stableId(siteKey);
            var resolutionKey = key(CoverageDimension.RESOLUTION, "resolution.candidate",
                    siteId + "#declaredTarget");
            coverage.observe(resolutionKey);
            var resolution = normalizeDiagnostic(normalizeLocalReferences(resolver.resolve(
                    new ResolutionQuery(candidate.token(), "DECLARED_TARGET")), localSymbols),
                    candidate.span(), diagnostics,
                    resolutionKey.canonicalString(), "EXECUTABLE", siteId);
            TerminalState terminal = terminalState(resolution.status());
            String cause = cause(resolution);
            coverage.terminalize(resolutionKey, terminal, cause, resolution.diagnosticIds());
            String exactKind = invocationExactKinds.get(candidate.token());
            if (exactKind == null && unit.independentOccurrenceCensus() == null)
                exactKind = switch (candidate.kind()) {
                    case METHOD_CALL -> "METHOD_INVOCATION";
                    case CONSTRUCTOR_CALL -> "CONSTRUCTOR_INVOCATION";
                    case METHOD_REFERENCE -> "METHOD_REFERENCE";
                };
            if (exactKind == null) throw new CoverageInvariantException(
                    "Invocation exact-kind detail is unobserved");
            boolean executedCall = JavaInvocationProjectionPolicy.emitsDeclaredCall(exactKind);
            SemanticKey relationSemanticKey = SemanticKey.of(IdentityKind.RELATION, executedCall
                    ? Map.of("kind", "INVOKES_DECLARED",
                            "source", stableEntityIds.get(candidate.callerToken()),
                            "site", siteId, "target", targetDescriptor(resolution))
                    : Map.of("kind", "EXECUTABLE_REFERENCE_NOT_CALL", "site", siteId));
            var relationKey = key(CoverageDimension.RELATION, "relation.invocation", stableId(relationSemanticKey));
            coverage.observe(relationKey);
            relations.add(new RelationDraft(candidate.token(), candidate.callerToken(), candidate.kind(), exactKind,
                    candidate.lexicalDescriptor(), candidate.lexicalName(), candidate.span(),
                    candidate.receiverSpan(), candidate.argumentCount(), resolution));
            if (executedCall)
                coverage.terminalize(relationKey, terminal, cause, resolution.diagnosticIds());
            else coverage.terminalize(relationKey, TerminalState.SKIPPED_BY_POLICY,
                    "EXECUTABLE_REFERENCE_NOT_CALL", List.of());
        }
        var annotations = new ArrayList<AnnotationDraft>();
        Map<String, Integer> annotationOrdinals = new HashMap<>();
        for (var candidate : unit.annotations().stream()
                .sorted(Comparator.comparingLong(value -> value.span().startUtf8Byte())).toList()) {
            DeclarationCandidate target = declarationsByToken.get(candidate.targetToken());
            if (target == null) throw new CoverageInvariantException("Annotation target token is unobserved");
            String ordinalKey = stableEntityIds.get(candidate.targetToken()) + ":"
                    + candidate.span().startUtf8Byte() + ":" + candidate.span().endUtf8Byte();
            int ordinal = annotationOrdinals.merge(ordinalKey, 1, Integer::sum) - 1;
            SemanticKey annotationSemanticKey = IdentityKeyBuilders.annotationFact(fileSemanticKey,
                    stableEntityKey(target, declarationsByToken, stableEntityIds, fileSemanticKey, packageName)
                            .canonicalString(),
                    candidate.span().startUtf8Byte(), candidate.span().endUtf8Byte(), ordinal);
            String annotationId = stableId(annotationSemanticKey);
            var annotationKey = key(CoverageDimension.ANNOTATION, "annotation.record", annotationId);
            coverage.observe(annotationKey);
            var typeKey = key(CoverageDimension.RESOLUTION, "resolution.candidate",
                    annotationId + "#annotationType");
            coverage.observe(typeKey);
            var typeResolution = normalizeDiagnostic(normalizeLocalReferences(resolver.resolve(
                    new ResolutionQuery(candidate.token(), "ANNOTATION_TYPE")), localSymbols),
                    candidate.span(), diagnostics,
                    typeKey.canonicalString(), "ANNOTATION_TYPE", annotationId);
            coverage.terminalize(typeKey, terminalState(typeResolution.status()), cause(typeResolution),
                    typeResolution.diagnosticIds());
            coverage.terminalize(annotationKey, terminalState(typeResolution.status()), cause(typeResolution),
                    typeResolution.diagnosticIds());
            List<AnnotationValueDraft> values = candidate.memberValues().stream()
                    .map(value -> annotationValue(value, annotationId + "#value:", candidate.span(), resolver, coverage,
                            diagnostics, localSymbols))
                    .filter(value -> !("DEFAULT".equals(value.origin())
                            && value.resolution().status() == ResolutionStatus.NOT_ATTEMPTED
                            && "PROFILE_NOT_REQUESTED".equals(value.resolution().causeCode())))
                    .toList();
            annotations.add(new AnnotationDraft(candidate.token(), candidate.targetToken(), candidate.span(),
                    typeResolution, values));
        }
        List<JavaAnnotationOccurrenceDraft> javaAnnotationOccurrences =
                javaSemantics.annotations().stream().map(candidate -> {
                    List<AnnotationValueDraft> values = candidate.memberValues().stream()
                            .map(value -> extensionAnnotationValue(value, candidate.span(), resolver,
                                    diagnostics, localSymbols, stableEntityIds.getOrDefault(
                                            candidate.targetSemanticsToken(), unit.sourceId()))).toList();
                    return new JavaAnnotationOccurrenceDraft(candidate.token(),
                            candidate.targetSemanticsToken(), candidate.targetKind(),
                            candidate.annotationType(), normalizeLocalReferences(
                            candidate.typeResolution(), localSymbols), candidate.span(), values);
                }).toList();
        List<JavaAnnotationDefaultDraft> javaAnnotationDefaults =
                javaSemantics.annotationDefaults().stream().map(candidate ->
                        new JavaAnnotationDefaultDraft(candidate.declarationSemanticsToken(),
                                candidate.memberName(), candidate.memberNameSpan(), candidate.valueSpan(),
                                candidate.declarationSpan(), extensionAnnotationValue(candidate.value(),
                                candidate.valueSpan(), resolver, diagnostics, localSymbols,
                                stableEntityIds.getOrDefault(
                                        candidate.declarationSemanticsToken(), unit.sourceId())))).toList();
        var comments = new ArrayList<CommentDraft>();
        Map<String, Integer> commentOrdinals = new HashMap<>();
        for (var candidate : unit.comments().stream()
                .sorted(Comparator.comparingLong(value -> value.span().startUtf8Byte())).toList()) {
            String ordinalKey = candidate.span().startUtf8Byte() + ":" + candidate.span().endUtf8Byte();
            int ordinal = commentOrdinals.merge(ordinalKey, 1, Integer::sum) - 1;
            SemanticKey commentSemanticKey = IdentityKeyBuilders.commentFact(fileSemanticKey,
                    candidate.span().startUtf8Byte(), candidate.span().endUtf8Byte(), ordinal);
            var commentKey = key(CoverageDimension.LEXICAL, "comment.record", stableId(commentSemanticKey));
            coverage.observe(commentKey);
            comments.add(new CommentDraft(candidate.token(), candidate.span(), candidate.commentKind(),
                    candidate.containmentOwnerToken(), candidate.docTargetToken(),
                    candidate.adjacencyTargetTokens(), candidate.associationStatus()));
            coverage.terminalize(commentKey, TerminalState.EMITTED);
        }
        var lexicalFacts = new ArrayList<LexicalDraft>();
        for (var candidate : unit.lexicalFacts()) {
            if (!declarationsByToken.containsKey(candidate.targetToken()))
                throw new CoverageInvariantException("Lexical target token is unobserved");
            DeclarationCandidate target = declarationsByToken.get(candidate.targetToken());
            SemanticKey lexicalSemanticKey = IdentityKeyBuilders.lexicalFact(fileSemanticKey,
                    stableEntityKey(target, declarationsByToken, stableEntityIds, fileSemanticKey, packageName)
                            .canonicalString(),
                    candidate.role(), candidate.span().startUtf8Byte(), candidate.span().endUtf8Byte());
            var lexicalKey = key(CoverageDimension.LEXICAL, "lexical.identifier", stableId(lexicalSemanticKey));
            coverage.observe(lexicalKey);
            lexicalFacts.add(new LexicalDraft(candidate.targetToken(), candidate.role(), candidate.span()));
            coverage.terminalize(lexicalKey, TerminalState.EMITTED);
        }
        return new ExtractionResult(entities, fields, declarationRelations, relations, annotations, comments,
                lexicalFacts, diagnostics, javaSemantics, occurrenceAssurance,
                javaAnnotationOccurrences, javaAnnotationDefaults, localReferenceAliases);
    }

    // Type parameters are extension declarations, never base JavaType entities. Their exact
    // aliases are localized only for structural source occurrences in the declaring file.
    private Map<String, SymbolReference.Local> structuralTypeParameterSymbols(
            JavaStaticSemanticsCandidates semantics, Map<String, SymbolReference.Local> base,
            Map<Long, String> entities, String fileKey) {
        Map<String, SymbolReference.Local> result = new HashMap<>(base);
        for (var parameter : semantics.declarations()) {
            if (!"TYPE_PARAMETER".equals(parameter.kind()) || parameter.exactBindingAlias() == null) continue;
            String owner = entities.get(parameter.ownerDeclarationToken());
            if (owner == null) throw new CoverageInvariantException("Type-parameter owner is not represented");
            var span = parameter.declarationSpan();
            var key = SemanticKey.of(IdentityKind.EXTENSION, Map.of(
                    "file", fileKey, "kind", parameter.kind(), "name", parameter.name(), "owner", owner,
                    "ordinal", Integer.toString(parameter.sourceOrderOrdinal()),
                    "span", span.startUtf8Byte() + ":" + span.endUtf8Byte()));
            var symbol = new SymbolReference.Local(new IdentityService().idFor(key).value(), parameter.name());
            var old = result.putIfAbsent(parameter.exactBindingAlias(), symbol);
            if (old != null && !old.equals(symbol)) throw new CoverageInvariantException("Type-parameter alias collision");
        }
        return Map.copyOf(result);
    }

    private JavaStaticSemanticsCandidates normalizeJavaStaticSemantics(
            JavaStaticSemanticsCandidates input, String sourceFileId,
            SemanticResolver resolver, List<DiagnosticRecord> diagnostics,
            Map<String, SymbolReference.Local> localSymbols,
            Map<Long, String> stableEntityIds) {
        List<JavaStructuralRelationCandidate> relations = input.structuralRelations().stream()
                .map(candidate -> {
                    ResolutionResult<SymbolReference> resolution = normalizeDiagnostic(
                            normalizeLocalReferences(candidate.targetResolution(), localSymbols),
                            candidate.span(), diagnostics,
                            candidate.requestedTarget(),
                            "REFERENCES_EXECUTABLE".equals(candidate.kind())
                                    ? "EXECUTABLE" : "TYPE",
                            stableEntityIds.getOrDefault(
                                    candidate.sourceDeclarationToken(), sourceFileId));
                    return new JavaStructuralRelationCandidate(
                            candidate.token(), candidate.kind(),
                            candidate.sourceDeclarationToken(), candidate.requestedTarget(),
                            resolution, candidate.span());
                }).toList();
        List<JavaAnnotationSemanticsCandidate> annotations = input.annotations().stream()
                .map(candidate -> {
                    ResolutionResult<SymbolReference> resolution = normalizeDiagnostic(
                            normalizeLocalReferences(candidate.typeResolution(), localSymbols),
                            candidate.span(), diagnostics,
                            candidate.annotationType(), "ANNOTATION_TYPE",
                            stableEntityIds.getOrDefault(
                                    candidate.targetSemanticsToken(), sourceFileId));
                    return new JavaAnnotationSemanticsCandidate(
                            candidate.token(), candidate.targetSemanticsToken(),
                            candidate.targetKind(), candidate.annotationType(), resolution,
                            candidate.span(), candidate.memberValues());
                }).toList();
        return new JavaStaticSemanticsCandidates(input.declarations(), relations, annotations,
                input.invocations(), input.annotationDefaults(), input.annotationOccurrences(),
                input.nativeCandidateUniverse());
    }

    private List<DeclarationCandidate> withImplicitConstructors(List<DeclarationCandidate> input) {
        List<DeclarationCandidate> declarations = new ArrayList<>(input);
        long nextToken = input.stream().mapToLong(DeclarationCandidate::token).max().orElse(-1) + 1;
        List<DeclarationCandidate> types = input.stream().filter(value -> isType(value.kind()))
                .sorted(Comparator.comparingLong(DeclarationCandidate::token)).toList();
        for (DeclarationCandidate type : types) {
            if (type.kind() == DeclarationKind.ANNOTATION || type.kind() == DeclarationKind.INTERFACE
                    || "ANONYMOUS".equals(type.nestingKind())) continue;
            List<DeclarationCandidate> constructors = input.stream()
                    .filter(value -> value.kind() == DeclarationKind.CONSTRUCTOR
                            && java.util.Objects.equals(value.ownerToken(), type.token())).toList();
            boolean missing = switch (type.kind()) {
                case CLASS, ENUM -> constructors.isEmpty();
                case RECORD -> constructors.stream().noneMatch(value ->
                        value.parameterTypes().equals(type.recordComponentTypes()));
                default -> false;
            };
            if (!missing) continue;
            List<String> parameters = type.kind() == DeclarationKind.RECORD
                    ? type.recordComponentTypes() : List.of();
            declarations.add(new DeclarationCandidate(nextToken++, DeclarationKind.CONSTRUCTOR,
                    type.simpleName(), type.token(), parameters, 0, false, null, null,
                    "LANGUAGE_IMPLICIT", "NOT_APPLICABLE", true, 0, null, List.of()));
        }
        return declarations.stream().sorted(Comparator.comparingLong(DeclarationCandidate::token)).toList();
    }

    private boolean isType(DeclarationKind kind) {
        return switch (kind) {
            case CLASS, INTERFACE, ENUM, RECORD, ANNOTATION -> true;
            default -> false;
        };
    }

    private String stableEntityId(DeclarationCandidate candidate,
                                  Map<Long, DeclarationCandidate> declarations,
                                  Map<Long, String> memo, String fileSemanticKey, String packageName) {
        String existing = memo.get(candidate.token());
        if (existing != null) return existing;
        DeclarationCandidate owner = candidate.ownerToken() == null ? null : declarations.get(candidate.ownerToken());
        SemanticKey ownerKey = owner == null ? null : stableEntityKey(owner, declarations, memo,
                fileSemanticKey, packageName);
        SemanticKey key = stableEntityKey(candidate, declarations, memo, fileSemanticKey, packageName);
        String id = new IdentityService().idFor(key).value();
        memo.put(candidate.token(), id);
        return id;
    }

    private SemanticKey stableEntityKey(DeclarationCandidate candidate,
                                        Map<Long, DeclarationCandidate> declarations,
                                        Map<Long, String> memo, String fileSemanticKey, String packageName) {
        DeclarationCandidate owner = candidate.ownerToken() == null ? null : declarations.get(candidate.ownerToken());
        SemanticKey ownerKey = owner == null ? null : stableEntityKey(owner, declarations, memo,
                fileSemanticKey, packageName);
        if (candidate.kind() == DeclarationKind.METHOD || candidate.kind() == DeclarationKind.CONSTRUCTOR) {
            return IdentityKeyBuilders.executable(requireOwnerKey(ownerKey),
                    candidate.kind() == DeclarationKind.CONSTRUCTOR ? "<init>" : candidate.simpleName(),
                    candidate.parameterTypes(), candidate.typeParameterCount(), candidate.varargs());
        }
        if (candidate.kind() == DeclarationKind.FIELD)
            return IdentityKeyBuilders.field(requireOwnerKey(ownerKey), candidate.simpleName());
        if ("LOCAL".equals(candidate.nestingKind()) || "ANONYMOUS".equals(candidate.nestingKind())) {
            return IdentityKeyBuilders.localType(requireOwnerKey(ownerKey), candidate.kind().name(),
                    candidate.span().startUtf8Byte(), candidate.sourceOrderOrdinal(),
                    "ANONYMOUS".equals(candidate.nestingKind()) ? null : candidate.simpleName());
        }
        return IdentityKeyBuilders.type(fileSemanticKey, packageName,
                ownerKey == null ? "" : ownerKey.canonicalString(), candidate.kind().name(),
                candidate.simpleName());
    }

    private String declarationRelationId(String fileId, DeclarationCandidate candidate,
                                         Map<Long, DeclarationCandidate> declarations,
                                         Map<Long, String> stableEntityIds) {
        String sourceId = candidate.ownerToken() == null ? fileId : stableEntityIds.get(candidate.ownerToken());
        if (sourceId == null) throw new CoverageInvariantException("Declaration owner token is unobserved");
        String targetId = stableEntityIds.get(candidate.token());
        String relationKind = declarationRelationKind(candidate.kind());
        return stableId(SemanticKey.of(IdentityKind.RELATION, Map.of(
                "kind", relationKind, "source", sourceId, "target", targetId)));
    }

    private String targetDescriptor(ResolutionResult<SymbolReference> resolution) {
        SymbolReference target = resolution.target();
        if (target == null && !resolution.candidates().isEmpty())
            return resolution.descriptor();
        if (target == null)
            return resolution.descriptor() == null ? resolution.status().name() : resolution.descriptor();
        return switch (target) {
            case SymbolReference.Local local -> local.stableId();
            case SymbolReference.ProjectExcluded excluded -> excluded.stableId();
            case SymbolReference.External external -> external.descriptor();
            case SymbolReference.Unresolved unresolved -> unresolved.descriptor();
            case SymbolReference.Candidates candidates -> candidates.descriptor();
        };
    }

    private String stableId(SemanticKey key) {
        return new IdentityService().idFor(key).value();
    }

    private String requireOwnerKey(SemanticKey owner) {
        if (owner == null) throw new CoverageInvariantException("Declaration requires an owner");
        return owner.canonicalString();
    }

    private AnnotationValueDraft annotationValue(org.mono2micro.parser.frontend.AnnotationValueCandidate value,
                                                  String parentSourceKey,
                                                  org.mono2micro.parser.source.SourceSpan span,
                                                  SemanticResolver resolver, CoverageLedger coverage,
                                                  List<DiagnosticRecord> diagnostics,
                                                  Map<String, SymbolReference.Local> localSymbols) {
        String valueSourceKey = AnnotationValueTraversal.memberPath(parentSourceKey, value.memberName());
        var annotationValueKey = key(CoverageDimension.ANNOTATION, "annotation.value", valueSourceKey);
        var valueKey = key(CoverageDimension.RESOLUTION, "resolution.candidate", valueSourceKey);
        coverage.observe(annotationValueKey);
        coverage.observe(valueKey);
        var resolution = normalizeDiagnostic(normalizeLocalReferences(resolver.resolve(
                new ResolutionQuery(value.resolutionToken(), "ANNOTATION_VALUE")), localSymbols),
                span, diagnostics,
                valueKey.canonicalString(), "ANNOTATION_VALUE", annotationOwner(parentSourceKey));
        coverage.terminalize(valueKey, terminalState(resolution.status()), cause(resolution),
                resolution.diagnosticIds());
        if ("DEFAULT".equals(value.origin()) && resolution.status() == ResolutionStatus.NOT_ATTEMPTED)
            coverage.terminalize(annotationValueKey, TerminalState.NOT_ATTEMPTED, cause(resolution),
                    resolution.diagnosticIds());
        else coverage.terminalize(annotationValueKey, TerminalState.EMITTED);
        return new AnnotationValueDraft(value.memberName(), value.valueKind(), value.rawExpression(),
                annotationValue(value.normalizedValue(), valueSourceKey, span, resolver, coverage, diagnostics,
                        localSymbols),
                value.origin(), resolution);
    }

    private AnnotationValueDraft extensionAnnotationValue(
            org.mono2micro.parser.frontend.AnnotationValueCandidate value,
            org.mono2micro.parser.source.SourceSpan fallbackSpan,
            SemanticResolver resolver, List<DiagnosticRecord> diagnostics,
            Map<String, SymbolReference.Local> localSymbols, String relatedFactId) {
        org.mono2micro.parser.source.SourceSpan span = value.valueSpan() == null
                ? fallbackSpan : value.valueSpan();
        ResolutionResult<SymbolReference> resolution = normalizeDiagnostic(
                normalizeLocalReferences(resolver.resolve(
                        new ResolutionQuery(value.resolutionToken(), "ANNOTATION_VALUE")), localSymbols),
                span, diagnostics,
                AnnotationValueTraversal.memberPath(relatedFactId + "#value:", value.memberName()),
                "ANNOTATION_VALUE", relatedFactId);
        return new AnnotationValueDraft(value.memberName(), value.valueKind(), value.rawExpression(),
                extensionAnnotationValue(value.normalizedValue(), span, resolver, diagnostics, localSymbols,
                        relatedFactId),
                value.origin(), resolution);
    }

    private NormalizedAnnotationValueDraft extensionAnnotationValue(
            org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate value,
            org.mono2micro.parser.source.SourceSpan span,
            SemanticResolver resolver, List<DiagnosticRecord> diagnostics,
            Map<String, SymbolReference.Local> localSymbols, String relatedFactId) {
        return switch (value) {
            case org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate.Literal literal ->
                    new NormalizedAnnotationValueDraft.Literal(
                            literal.literalKind(), literal.canonicalValue());
            case org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate.EnumConstant enumValue ->
                    new NormalizedAnnotationValueDraft.EnumConstant(
                            localReference(enumValue.enumType(), localSymbols), enumValue.constantName());
            case org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate.ClassLiteral classValue ->
                    new NormalizedAnnotationValueDraft.ClassLiteral(localReference(classValue.typeReference(), localSymbols));
            case org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate.Array array ->
                    new NormalizedAnnotationValueDraft.Array(array.elements().stream().map(element ->
                            extensionAnnotationValue(element, span, resolver, diagnostics, localSymbols,
                                    relatedFactId)).toList());
            case org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate.NestedAnnotation nested ->
                    new NormalizedAnnotationValueDraft.NestedAnnotation(localReference(nested.annotationType(), localSymbols),
                            nested.memberValues().stream().map(member -> extensionAnnotationValue(
                                    member, span, resolver, diagnostics, localSymbols,
                                    relatedFactId)).toList());
            case org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate.Constant constant ->
                    new NormalizedAnnotationValueDraft.Constant(localReference(constant.constantReference(), localSymbols),
                            extensionAnnotationValue(constant.value(), span, resolver,
                                    diagnostics, localSymbols, relatedFactId));
        };
    }

    private NormalizedAnnotationValueDraft annotationValue(
            org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate value, String parentSourceKey,
            org.mono2micro.parser.source.SourceSpan span, SemanticResolver resolver, CoverageLedger coverage,
            List<DiagnosticRecord> diagnostics, Map<String, SymbolReference.Local> localSymbols) {
        return switch (value) {
            case org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate.Literal literal ->
                    new NormalizedAnnotationValueDraft.Literal(literal.literalKind(), literal.canonicalValue());
            case org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate.EnumConstant enumValue ->
                    new NormalizedAnnotationValueDraft.EnumConstant(
                            localReference(enumValue.enumType(), localSymbols), enumValue.constantName());
            case org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate.ClassLiteral classValue ->
                    new NormalizedAnnotationValueDraft.ClassLiteral(localReference(classValue.typeReference(), localSymbols));
            case org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate.Array array -> {
                List<NormalizedAnnotationValueDraft> elements = new ArrayList<>(array.elements().size());
                for (int index = 0; index < array.elements().size(); index++) {
                    String elementPath = AnnotationValueTraversal.elementPath(parentSourceKey, index);
                    elements.add(structuralAnnotationValue(array.elements().get(index), elementPath, span,
                            resolver, coverage, diagnostics, localSymbols));
                }
                yield new NormalizedAnnotationValueDraft.Array(elements);
            }
            case org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate.NestedAnnotation nested ->
                    new NormalizedAnnotationValueDraft.NestedAnnotation(localReference(nested.annotationType(), localSymbols),
                            nested.memberValues().stream().map(member -> annotationValue(member, parentSourceKey, span,
                                    resolver, coverage, diagnostics, localSymbols)).toList());
            case org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate.Constant constant ->
                    new NormalizedAnnotationValueDraft.Constant(localReference(constant.constantReference(), localSymbols),
                            structuralAnnotationValue(constant.value(),
                                    AnnotationValueTraversal.constantPath(parentSourceKey), span, resolver,
                                    coverage, diagnostics, localSymbols));
        };
    }

    private NormalizedAnnotationValueDraft structuralAnnotationValue(
            org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate value, String sourceKey,
            org.mono2micro.parser.source.SourceSpan span, SemanticResolver resolver, CoverageLedger coverage,
            List<DiagnosticRecord> diagnostics, Map<String, SymbolReference.Local> localSymbols) {
        var key = key(CoverageDimension.ANNOTATION, "annotation.value", sourceKey);
        coverage.observe(key);
        NormalizedAnnotationValueDraft normalized = annotationValue(value, sourceKey, span, resolver, coverage,
                diagnostics, localSymbols);
        coverage.terminalize(key, TerminalState.EMITTED);
        return normalized;
    }

    /**
     * Replaces callback-local frontend placeholders with the identity already derived by this
     * extractor for declarations in the current source file. Cross-file references remain in the
     * provider's non-local form until the run-level localizer sees the complete project universe.
     */
    private ResolutionResult<SymbolReference> normalizeLocalReferences(
            ResolutionResult<SymbolReference> resolution, Map<String, SymbolReference.Local> localSymbols) {
        SymbolReference target = localReference(resolution.target(), localSymbols);
        List<SymbolReference> candidates = resolution.candidates().stream()
                .map(value -> localReference(value, localSymbols)).toList();
        SymbolReference declaring = localReference(resolution.declaringTypeReference(), localSymbols);
        SymbolReference receiver = localReference(resolution.receiverTypeReference(), localSymbols);
        if (resolution.status() == ResolutionStatus.RESOLVED_LOCAL
                && !(target instanceof SymbolReference.Local)) {
            return new ResolutionResult<>(true, true, ResolutionStatus.RECOVERED_PARTIAL, null, List.of(),
                    resolution.descriptor(), "LOCAL_TARGET_ID_UNAVAILABLE", resolution.diagnosticIds(),
                    declaring, receiver, resolution.nativeEvidenceReference());
        }
        ResolutionStatus status = resolution.status() == ResolutionStatus.RESOLVED_EXTERNAL
                && target instanceof SymbolReference.Local
                ? ResolutionStatus.RESOLVED_LOCAL : resolution.status();
        ResolutionResult<SymbolReference> normalized = new ResolutionResult<>(
                resolution.requested(), resolution.attempted(), status, target,
                candidates, resolution.descriptor(), resolution.causeCode(), resolution.diagnosticIds(),
                declaring, receiver, resolution.nativeEvidenceReference());
        if (normalized.status() == ResolutionStatus.RESOLVED_EXTERNAL
                && normalized.target() instanceof SymbolReference.External external
                && (!external.externalId().matches("external:[0-9a-f]{64}")
                || !ExternalOrigin.isAttributed(external.origin()))) {
            return new ResolutionResult<>(normalized.requested(), normalized.attempted(),
                    ResolutionStatus.UNRESOLVED, null, List.of(), normalized.descriptor(),
                    "UNATTRIBUTED_EXTERNAL_ORIGIN", normalized.diagnosticIds(),
                    normalized.declaringTypeReference(), normalized.receiverTypeReference(),
                    normalized.nativeEvidenceReference());
        }
        return normalized;
    }

    private SymbolReference localReference(SymbolReference reference,
                                           Map<String, SymbolReference.Local> localSymbols) {
        String referenceId = switch (reference) {
            case SymbolReference.Local local -> local.stableId();
            case SymbolReference.External external -> external.externalId();
            case null, default -> null;
        };
        if (referenceId == null) return reference;
        String descriptor = switch (reference) {
            case SymbolReference.Local local -> local.descriptor();
            case SymbolReference.External external -> external.descriptor();
            default -> throw new IllegalStateException("Unexpected exact local-reference shape");
        };
        if (reference instanceof SymbolReference.Local local
                && localSymbols.values().stream().anyMatch(value ->
                value.stableId().equals(local.stableId()))) return local;
        SymbolReference.Local exactReplacement = localSymbols.get(referenceId);
        if (exactReplacement != null) {
            if (reference instanceof SymbolReference.External external
                    && (external.origin() == null || !external.origin().matches(
                    "jdt-source-binding@sha256:[0-9a-f]{64}")))
                throw new CoverageInvariantException(
                        "Exact local-reference alias lacks its source-binding origin");
            return new SymbolReference.Local(exactReplacement.stableId(), descriptor);
        }
        // Cross-file source bindings retain only their opaque JDT declaration-binding alias.
        // Descriptor text is display evidence and is never an identity-repair input.
        return reference;
    }

    private Map<String, String> localReferenceAliases(
            Map<String, Long> tokensByAlias, Map<Long, String> stableEntityIds) {
        Map<String, String> aliases = new HashMap<>();
        tokensByAlias.forEach((alias, declarationToken) -> {
            String canonicalId = stableEntityIds.get(declarationToken);
            if (canonicalId == null)
                throw new CoverageInvariantException(
                        "Exact local reference registry points to an unobserved declaration token");
            String previous = aliases.putIfAbsent(alias, canonicalId);
            if (previous != null && !previous.equals(canonicalId))
                throw new CoverageInvariantException(
                        "Exact local reference alias maps to multiple canonical entities");
        });
        return Map.copyOf(aliases);
    }

    private Map<String, SymbolReference.Local> localSymbols(
            Map<Long, String> stableEntityIds,
            Map<String, Long> localReferenceDeclarationTokens) {
        Map<String, SymbolReference.Local> symbols = new HashMap<>();
        localReferenceDeclarationTokens.forEach((referenceId, declarationToken) -> {
            String entityId = stableEntityIds.get(declarationToken);
            if (entityId == null)
                throw new CoverageInvariantException(
                        "Exact local reference registry points to an unobserved declaration token");
            SymbolReference.Local previous = symbols.putIfAbsent(referenceId,
                    new SymbolReference.Local(entityId, referenceId));
            if (previous != null && !previous.stableId().equals(entityId))
                throw new CoverageInvariantException(
                        "Exact local reference registry collides with another local symbol");
        });
        return Map.copyOf(symbols);
    }

    /**
     * Emits the resolution diagnostic JPR-DIAG-001 requires for a non-terminal resolution.
     *
     * <p>{@code sourceDerivedDescriptor} stands in only when the resolver supplied no descriptor of
     * its own, and it must be derived from source text or from a source-stable identity. The P0
     * invariant matrix requires that "callback-local frontend tokens are absent from canonical
     * identity/coverage/diagnostics" (Frontend SPI lifetime contract, JPR-DET-001), and diagnostic
     * identity is content-addressed over these parameters, so a frontend token reaching this
     * argument would make canonical bytes depend on callback-local numbering. A caller holding
     * nothing but an ephemeral frontend key passes {@code null} instead: the optional parameter is
     * then omitted rather than carrying the key into canonical output.
     */
    private ResolutionResult<SymbolReference> normalizeDiagnostic(ResolutionResult<SymbolReference> resolution,
                                                                   org.mono2micro.parser.source.SourceSpan span,
                                                                   List<DiagnosticRecord> diagnostics,
                                                                   String sourceDerivedDescriptor, String expectedKind,
                                                                   String relatedFactId) {
        if (!requiresDiagnostic(resolution.status()) || !resolution.diagnosticIds().isEmpty()) return resolution;
        DiagnosticCode code = resolution.status() == ResolutionStatus.AMBIGUOUS
                ? DiagnosticCode.SYMBOL_AMBIGUOUS : DiagnosticCode.SYMBOL_UNRESOLVED;
        String cause = cause(resolution);
        var diagnostic = DiagnosticFactory.create(code, DiagnosticSeverity.WARNING, DiagnosticStage.RESOLUTION,
                span, code == DiagnosticCode.SYMBOL_UNRESOLVED
                        ? Map.of("descriptor", unresolvedDescriptor(resolution, sourceDerivedDescriptor),
                                "expected_kind", expectedKind)
                        : ambiguousParameters(resolution, cause, sourceDerivedDescriptor),
                List.of(relatedFactId), DiagnosticDisposition.MODE_DOWNGRADED);
        DiagnosticRecord existing = diagnostics.stream()
                .filter(value -> value.diagnosticId().equals(diagnostic.diagnosticId()))
                .findFirst().orElse(null);
        if (existing == null) diagnostics.add(diagnostic);
        else if (!existing.equals(diagnostic)) {
            throw new CoverageInvariantException(
                    "Resolution diagnostic identity collides with different evidence");
        }
        return resolution.withDiagnosticIds(List.of(diagnostic.diagnosticId()));
    }

    /**
     * {@code M2M-SYMBOL-UNRESOLVED} carries a closed, published parameter key set
     * ({@code descriptor}, {@code expected_kind}), so the descriptor cannot be omitted. A resolver
     * descriptor is preserved whenever one is actually available; otherwise the caller's
     * source-derived descriptor stands in, which is why that argument is required on this path.
     */
    private String unresolvedDescriptor(ResolutionResult<SymbolReference> resolution,
                                        String sourceDerivedDescriptor) {
        if (resolution.descriptor() != null && !resolution.descriptor().isBlank())
            return resolution.descriptor();
        if (sourceDerivedDescriptor == null || sourceDerivedDescriptor.isBlank())
            throw new CoverageInvariantException(
                    "Unresolved-symbol diagnostic requires a resolver or source-derived descriptor");
        return sourceDerivedDescriptor;
    }

    /**
     * {@code M2M-SYMBOL-AMBIGUOUS} has no published closed parameter key set, so {@code candidate}
     * is optional; it is omitted when the caller has no source-derived descriptor to name.
     */
    private Map<String, String> ambiguousParameters(ResolutionResult<SymbolReference> resolution, String cause,
                                                    String sourceDerivedDescriptor) {
        return sourceDerivedDescriptor == null || sourceDerivedDescriptor.isBlank()
                ? Map.of("status", resolution.status().name(), "cause", cause)
                : Map.of("status", resolution.status().name(), "cause", cause,
                        "candidate", sourceDerivedDescriptor);
    }

    private String annotationOwner(String sourceKey) {
        int separator = sourceKey.indexOf('#');
        return separator < 0 ? sourceKey : sourceKey.substring(0, separator);
    }

    private boolean requiresDiagnostic(ResolutionStatus status) {
        return switch (status) {
            case RECOVERED_PARTIAL, AMBIGUOUS, UNRESOLVED, NOT_ATTEMPTED, FAILED -> true;
            default -> false;
        };
    }

    private TerminalState terminalState(ResolutionStatus status) {
        return switch (status) {
            case RESOLVED_LOCAL, RESOLVED_PROJECT_EXCLUDED, RESOLVED_EXTERNAL, NOT_APPLICABLE -> TerminalState.EMITTED;
            case RECOVERED_PARTIAL -> TerminalState.EMITTED_PARTIAL;
            case UNRESOLVED, AMBIGUOUS -> TerminalState.EMITTED_UNRESOLVED;
            case NOT_ATTEMPTED -> TerminalState.NOT_ATTEMPTED;
            case EXCLUDED -> TerminalState.EXCLUDED;
            case FAILED -> TerminalState.CLASSIFIED_FAILURE;
        };
    }

    private String cause(ResolutionResult<?> resolution) {
        if (terminalState(resolution.status()) == TerminalState.EMITTED) return null;
        return resolution.causeCode() == null ? resolution.status().name() : resolution.causeCode();
    }

    private String declarationRelationKind(DeclarationKind kind) {
        return switch (kind) {
            case CLASS, INTERFACE, ENUM, RECORD, ANNOTATION -> "DECLARES_TYPE";
            case METHOD, CONSTRUCTOR -> "DECLARES_EXECUTABLE";
            case FIELD -> "DECLARES_FIELD";
        };
    }

    private long requireOwner(Long owner) {
        if (owner == null) throw new IllegalArgumentException("Field candidate requires an owner token");
        return owner;
    }

    private void validateNativeConservation(ParsedUnit unit, String family, long normalizedCount) {
        Long nativeCount = unit.nativeCandidateCounts().get(family);
        if (nativeCount == null) return;
        long drops = unit.normalizationDrops().stream().filter(drop -> drop.family().equals(family)).count();
        if (nativeCount != normalizedCount + drops) {
            throw new CoverageInvariantException("SILENT_LOSS: native " + family + " candidates=" + nativeCount
                    + ", normalized=" + normalizedCount + ", explicitDrops=" + drops);
        }
    }

    private long drops(ParsedUnit unit, String family) {
        return unit.normalizationDrops().stream().filter(drop -> drop.family().equals(family)).count();
    }

    private CandidateKey key(CoverageDimension dimension, String kind, String sourceKey) {
        return new CandidateKey(dimension, kind, sourceKey);
    }

    private String declarationSourceKey(String sourceId, DeclarationCandidate candidate,
                                        Map<Long, DeclarationCandidate> candidates,
                                        Map<Long, String> memo, HashSet<Long> visiting) {
        String existing = memo.get(candidate.token());
        if (existing != null) return existing;
        if (!visiting.add(candidate.token())) throw new CoverageInvariantException("Declaration owner cycle");
        String owner = "<file>";
        if (candidate.ownerToken() != null) {
            DeclarationCandidate ownerCandidate = candidates.get(candidate.ownerToken());
            if (ownerCandidate == null) throw new CoverageInvariantException("Declaration owner token is unobserved");
            owner = declarationSourceKey(sourceId, ownerCandidate, candidates, memo, visiting);
        }
        String value = sourceId + "|declaration|owner=" + owner + "|kind=" + candidate.kind()
                + "|name=" + candidate.simpleName() + "|params=" + candidate.parameterTypes()
                + "|typeParameters=" + candidate.typeParameterCount() + "|varargs=" + candidate.varargs()
                + "|ordinal=" + candidate.sourceOrderOrdinal() + "|span=" + spanKey(candidate.span());
        visiting.remove(candidate.token());
        memo.put(candidate.token(), value);
        return value;
    }

    private String invocationSourceKey(String sourceId, InvocationCandidate candidate,
                                       Map<Long, String> declarationKeys) {
        String caller = declarationKeys.get(candidate.callerToken());
        if (caller == null) throw new CoverageInvariantException("Invocation caller token is unobserved");
        return sourceId + "|invocation|caller=" + caller + "|kind=" + candidate.kind()
                + "|descriptor=" + candidate.lexicalDescriptor() + "|span=" + spanKey(candidate.span());
    }

    private String annotationSourceKey(String sourceId, AnnotationCandidate candidate,
                                       Map<Long, String> declarationKeys) {
        String target = declarationKeys.get(candidate.targetToken());
        if (target == null) throw new CoverageInvariantException("Annotation target token is unobserved");
        return sourceId + "|annotation|target=" + target + "|span=" + spanKey(candidate.span());
    }

    private String commentSourceKey(String sourceId, CommentCandidate candidate) {
        return sourceId + "|comment|kind=" + candidate.commentKind() + "|span=" + spanKey(candidate.span());
    }

    private String spanKey(org.mono2micro.parser.source.SourceSpan span) {
        return span == null ? "<implicit>" : span.startUtf8Byte() + ":" + span.endUtf8Byte();
    }
}
