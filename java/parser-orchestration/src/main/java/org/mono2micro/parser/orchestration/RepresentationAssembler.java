package org.mono2micro.parser.orchestration;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.mono2micro.parser.contract.AnalysisIds;
import org.mono2micro.parser.contract.AnalysisMode;
import org.mono2micro.parser.contract.resolution.ExternalOrigin;
import org.mono2micro.parser.contract.resolution.FlatResolutionTargetCodec;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.coverage.CoverageSummary;
import org.mono2micro.parser.diagnostics.DiagnosticRecord;
import org.mono2micro.parser.diagnostics.DiagnosticCode;
import org.mono2micro.parser.diagnostics.DiagnosticDisposition;
import org.mono2micro.parser.diagnostics.DiagnosticFactory;
import org.mono2micro.parser.diagnostics.DiagnosticSeverity;
import org.mono2micro.parser.diagnostics.DiagnosticStage;
import org.mono2micro.parser.extraction.DeclarationRelationDraft;
import org.mono2micro.parser.extraction.AnnotationValueDraft;
import org.mono2micro.parser.extraction.NormalizedAnnotationValueDraft;
import org.mono2micro.parser.extraction.EntityDraft;
import org.mono2micro.parser.extraction.ExtractionResult;
import org.mono2micro.parser.extraction.FieldDraft;
import org.mono2micro.parser.extraction.RelationDraft;
import org.mono2micro.parser.frontend.DeclarationKind;
import org.mono2micro.parser.identity.IdentityKeyBuilders;
import org.mono2micro.parser.identity.IdentityKind;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.identity.SemanticKey;
import org.mono2micro.parser.representation.AnalysisManifest;
import org.mono2micro.parser.representation.AnnotationFactRecord;
import org.mono2micro.parser.representation.AnnotationNormalizedValue;
import org.mono2micro.parser.representation.AnnotationValueRecord;
import org.mono2micro.parser.representation.ArrayAnnotationValue;
import org.mono2micro.parser.representation.BuildUnitRecord;
import org.mono2micro.parser.representation.ClassLiteralAnnotationValue;
import org.mono2micro.parser.representation.CommentFactRecord;
import org.mono2micro.parser.representation.ConstantAnnotationValue;
import org.mono2micro.parser.representation.EntityRecord;
import org.mono2micro.parser.representation.ExecutableRecord;
import org.mono2micro.parser.representation.FieldRecord;
import org.mono2micro.parser.representation.InvocationSiteRecord;
import org.mono2micro.parser.representation.JavaTypeRecord;
import org.mono2micro.parser.representation.JavaAnnotationOccurrenceExtension;
import org.mono2micro.parser.frontend.JavaInvocationProjectionPolicy;
import org.mono2micro.parser.representation.JavaStaticSemanticsExtension;
import org.mono2micro.parser.representation.JavaStaticSemanticsExtension.NativeCandidateEvidence;
import org.mono2micro.parser.representation.ExtensionRecord;
import org.mono2micro.parser.representation.EnumAnnotationValue;
import org.mono2micro.parser.representation.LiteralAnnotationValue;
import org.mono2micro.parser.representation.LexicalFactRecord;
import org.mono2micro.parser.representation.NestedAnnotationValue;
import org.mono2micro.parser.representation.RelationRecord;
import org.mono2micro.parser.representation.RepresentationBundle;
import org.mono2micro.parser.representation.ScopeDecisionRecord;
import org.mono2micro.parser.representation.SemanticEnvironmentRecord;
import org.mono2micro.parser.representation.SourceFileRecord;
import org.mono2micro.parser.representation.SourceParseStatus;
import org.mono2micro.parser.representation.SourceRootRecord;
import org.mono2micro.parser.source.SourceDocument;
import org.mono2micro.parser.project.ResolutionEnvironment;

final class RepresentationAssembler {
    private static final List<String> SOURCE_REQUIREMENTS = List.of("JPR-ID-001", "JPR-LEX-001", "JPR-SCOPE-002");
    private static final String SOURCE_BINDING_ORIGIN =
            "jdt-source-binding@sha256:[0-9a-f]{64}";
    private final IdentityService identities;

    RepresentationAssembler(IdentityService identities) { this.identities = identities; }

    RepresentationBundle build(String analysisId, AnalysisInput input, AnalysisMode achieved,
                               ExtractionResult extraction, List<DiagnosticRecord> inputDiagnostics,
                               CoverageSummary coverage,
                               org.mono2micro.parser.frontend.ParseStatus parseStatus,
                               String packageName) {
        var request = input.request();
        var scientific = request.scientificConfiguration();
        var environment = request.semanticEnvironment();
        var buildUnit = input.buildUnit();
        SourceDocument source = input.source();

        SemanticKey unitKey = IdentityKeyBuilders.buildUnit(input.repositorySnapshot().id(),
                buildUnit.buildSystem().name(), buildUnit.path());
        requireIdentity(buildUnit.id(), unitKey, "BuildUnit");
        var root = buildUnit.sourceRoots().stream()
                .filter(candidate -> pathWithin(input.repositoryRelativePath(), candidate.path()))
                .max(Comparator.comparingInt(candidate -> candidate.path().length()))
                .orElseThrow(() -> new IllegalArgumentException("Source file is not contained by a declared SourceRoot"));
        SemanticKey rootKey = IdentityKeyBuilders.sourceRoot(buildUnit.id(), root.path(),
                root.role().name(), root.origin().name());
        requireIdentity(root.id(), rootKey, "SourceRoot");
        SemanticKey expectedFileKey = IdentityKeyBuilders.sourceFile(root.id(), input.repositoryRelativePath());
        if (!expectedFileKey.canonicalString().equals(input.fileSemanticKey()))
            throw new IllegalArgumentException("SourceFile semantic key does not match root/path provenance");
        requireIdentity(source.fileId(), expectedFileKey, "SourceFile");

        var diagnostics = new ArrayList<>(inputDiagnostics);
        Map<Long, EntityRecord> entityByToken = new HashMap<>();
        Map<Long, EntityDraft> draftByToken = new HashMap<>();
        List<JavaTypeRecord> javaTypes = new ArrayList<>();
        List<ExecutableRecord> executables = new ArrayList<>();
        extraction.entities().forEach(draft -> {
            if (draftByToken.putIfAbsent(draft.token(), draft) != null)
                throw new IllegalArgumentException("Duplicate declaration token: " + draft.token());
        });
        Map<Long, List<String>> typeModifiersByToken = new HashMap<>();
        extraction.javaStaticSemantics().declarations().stream()
                .filter(candidate -> "TYPE_DETAIL".equals(candidate.kind())).forEach(candidate -> {
                    if (candidate.baseDeclarationToken() == null)
                        throw new IllegalArgumentException("TYPE_DETAIL requires a base Java type token");
                    List<String> modifiers = candidate.modifiers().stream()
                            .map(value -> value.toLowerCase(Locale.ROOT)).sorted().toList();
                    if (typeModifiersByToken.putIfAbsent(
                            candidate.baseDeclarationToken(), modifiers) != null)
                        throw new IllegalArgumentException(
                                "Duplicate TYPE_DETAIL for base Java type token");
                });
        Set<Long> structurallyOccupiedTypes = new HashSet<>();
        extraction.fields().forEach(field -> structurallyOccupiedTypes.add(field.ownerToken()));
        extraction.annotations().forEach(annotation -> structurallyOccupiedTypes.add(annotation.targetToken()));
        for (EntityDraft draft : extraction.entities()) {
            materialize(draft, draftByToken, entityByToken, javaTypes, executables,
                    expectedFileKey.canonicalString(), packageName, source, typeModifiersByToken,
                    structurallyOccupiedTypes);
        }

        List<FieldRecord> fields = new ArrayList<>();
        for (FieldDraft field : extraction.fields()) {
            EntityRecord entity = requireEntity(field.token(), entityByToken, "field");
            EntityRecord owner = requireEntity(field.ownerToken(), entityByToken, "field owner");
            fields.add(new FieldRecord(entity.id(), owner.id(), field.ordinal(), field.declaredTypeSyntax(),
                    field.declaredType(), field.span(), source.slice(field.span()), canonicalOrigin(field.provenance(), false),
                    List.of("JPR-ENT-003", "JPR-ID-001", "JPR-LEX-001", "JPR-RES-001")));
        }

        List<AnnotationFactRecord> annotations = new ArrayList<>();
        Map<String, Integer> annotationOrdinals = new HashMap<>();
        for (var annotation : extraction.annotations().stream()
                .sorted(Comparator.comparingLong(value -> value.span().startUtf8Byte())).toList()) {
            EntityRecord target = requireEntity(annotation.targetToken(), entityByToken, "annotation target");
            String ordinalKey = target.id() + ":" + annotation.span().startUtf8Byte() + ":"
                    + annotation.span().endUtf8Byte();
            int ordinal = annotationOrdinals.merge(ordinalKey, 1, Integer::sum) - 1;
            SemanticKey key = IdentityKeyBuilders.annotationFact(expectedFileKey.canonicalString(),
                    target.semanticKey(), annotation.span().startUtf8Byte(), annotation.span().endUtf8Byte(), ordinal);
            String id = identities.register(key, annotation.annotationType().status().name()).value();
            annotations.add(new AnnotationFactRecord(id, key.canonicalString(), target.id(), source.fileId(),
                    annotation.span(), source.slice(annotation.span()), annotation.annotationType(),
                    annotation.memberValues().stream().map(this::annotationValue).toList(),
                    List.of("JPR-ANN-001", "JPR-LEX-001", "JPR-RES-001")));
        }

        List<CommentFactRecord> comments = new ArrayList<>();
        Map<String, Integer> commentOrdinals = new HashMap<>();
        for (var comment : extraction.comments().stream()
                .sorted(Comparator.comparingLong(value -> value.span().startUtf8Byte())).toList()) {
            String ordinalKey = comment.span().startUtf8Byte() + ":" + comment.span().endUtf8Byte();
            int ordinal = commentOrdinals.merge(ordinalKey, 1, Integer::sum) - 1;
            SemanticKey key = IdentityKeyBuilders.commentFact(expectedFileKey.canonicalString(),
                    comment.span().startUtf8Byte(), comment.span().endUtf8Byte(), ordinal);
            String id = identities.register(key, comment.commentKind()).value();
            String raw = source.slice(comment.span());
            comments.add(new CommentFactRecord(id, key.canonicalString(), source.fileId(), comment.span(), raw,
                    raw, comment.commentKind(), optionalEntityId(comment.containmentOwnerToken(), entityByToken),
                    optionalEntityId(comment.docTargetToken(), entityByToken),
                    comment.adjacencyTargetTokens().stream()
                            .map(token -> requireEntity(token, entityByToken, "comment adjacency target").id()).toList(),
                    comment.associationStatus(), List.of("JPR-LEX-002", "JPR-LEX-001")));
        }

        List<LexicalFactRecord> lexicalFacts = new ArrayList<>();
        java.util.Set<String> lexicalKeys = new java.util.HashSet<>();
        for (var lexical : extraction.lexicalFacts()) {
            EntityRecord target = requireEntity(lexical.targetToken(), entityByToken, "lexical target");
            SemanticKey key = IdentityKeyBuilders.lexicalFact(expectedFileKey.canonicalString(),
                    target.semanticKey(), lexical.role(), lexical.span().startUtf8Byte(),
                    lexical.span().endUtf8Byte());
            if (!lexicalKeys.add(key.canonicalString()))
                throw new IllegalArgumentException("Duplicate lexical semantic key: " + key.canonicalString());
            String raw = source.slice(lexical.span());
            String id = identities.register(key, lexical.role() + '|' + raw).value();
            lexicalFacts.add(new LexicalFactRecord(id, key.canonicalString(), target.id(), source.fileId(),
                    lexical.span(), raw, lexical.role(), raw, List.of("JPR-LEX-001", "JPR-LEX-002")));
        }

        var sites = new ArrayList<InvocationSiteRecord>();
        var relations = new ArrayList<RelationRecord>();
        for (DeclarationRelationDraft draft : extraction.declarationRelations()) {
            EntityRecord target = requireEntity(draft.declarationToken(), entityByToken, "declared entity");
            String sourceId = draft.ownerToken() == null ? source.fileId()
                    : requireEntity(draft.ownerToken(), entityByToken, "declaration owner").id();
            SymbolReference targetRef = new SymbolReference.Local(target.id(), declarationDescriptor(target));
            SemanticKey relationKey = SemanticKey.of(IdentityKind.RELATION, Map.of(
                    "kind", draft.relationKind(), "source", sourceId, "target", target.id()));
            String relationId = identities.register(relationKey, draft.relationKind()).value();
            relations.add(new RelationRecord(relationId, relationKey.canonicalString(), draft.relationKind(),
                    sourceId, targetRef, null, null, "JAVA_LEXICAL_DECLARATION", null,
                    List.of("JPR-REL-001")));
        }

        Map<String, Integer> sameSpanOrdinals = new HashMap<>();
        Map<Long, String> siteIdsByInvocationToken = new HashMap<>();
        var orderedRelations = extraction.relations().stream().sorted(Comparator
                .comparingLong((RelationDraft draft) -> draft.span().startUtf8Byte())
                .thenComparingLong(draft -> draft.span().endUtf8Byte())
                .thenComparing(draft -> draft.kind().name())
                .thenComparing(RelationDraft::lexicalDescriptor)).toList();
        for (RelationDraft draft : orderedRelations) {
            EntityRecord caller = requireEntity(draft.callerToken(), entityByToken, "invocation caller");
            String ordinalKey = draft.span().startUtf8Byte() + ":" + draft.span().endUtf8Byte() + ":" + draft.kind();
            int occurrenceIndex = sameSpanOrdinals.merge(ordinalKey, 1, Integer::sum) - 1;
            SemanticKey siteKey = IdentityKeyBuilders.sourceSite(expectedFileKey.canonicalString(),
                    caller.semanticKey(), draft.kind().name(), draft.span().startUtf8Byte(),
                    draft.span().endUtf8Byte(), occurrenceIndex);
            String siteId = identities.register(siteKey, draft.lexicalDescriptor()).value();
            siteIdsByInvocationToken.put(draft.token(), siteId);
            SymbolReference targetRef = targetReference(draft.declaredTarget());
            String receiverSlice = draft.receiverSpan() == null ? null : source.slice(draft.receiverSpan());
            sites.add(new InvocationSiteRecord(siteId, siteKey.canonicalString(), caller.id(), source.fileId(),
                    draft.kind().name(), draft.lexicalName(), draft.lexicalDescriptor(), draft.span(),
                    source.slice(draft.span()), receiverSlice, draft.argumentCount(),
                    draft.declaredTarget().receiverTypeReference(), draft.declaredTarget(),
                    List.of("JPR-LEX-001", "JPR-REL-002", "JPR-RES-001", "JPR-RES-002")));
            if (JavaInvocationProjectionPolicy.emitsDeclaredCall(draft.exactKind())) {
                SemanticKey relationKey = SemanticKey.of(IdentityKind.RELATION, Map.of(
                        "kind", "INVOKES_DECLARED", "source", caller.id(), "site", siteId,
                        "target", targetDescriptor(targetRef)));
                String relationId = identities.register(
                        relationKey, draft.declaredTarget().status().name()).value();
                relations.add(new RelationRecord(relationId, relationKey.canonicalString(),
                        "INVOKES_DECLARED", caller.id(), targetRef, siteId, occurrenceIndex,
                        "JAVA_DECLARED_TARGET", draft.declaredTarget(),
                        List.of("JPR-REL-002", "JPR-RES-001", "JPR-RES-002")));
            }
        }

        var file = new SourceFileRecord(source.fileId(), expectedFileKey.canonicalString(), root.id(),
                input.repositoryRelativePath(), source.contentHash(), source.originalBytes().length,
                source.originalCharset().name(), java.util.Base64.getEncoder().encodeToString(source.originalBytes()),
                source.canonicalUtf8Bytes().length, source.text(),
                input.scopeDecision().role().name(), input.scopeDecision().origin().name(), "APPLICATION",
                input.scopeDecision().inclusion().name(), SourceParseStatus.valueOf(parseStatus.name()),
                diagnosticsForFile(diagnostics, source.fileId()), SOURCE_REQUIREMENTS);

        var scopeKey = IdentityKeyBuilders.scopeDecision(source.fileId(), input.scopeManifest().checksum(),
                input.scopeDecision().inclusion().name());
        String scopeId = identities.register(scopeKey, input.scopeDecision().reason()).value();
        var scopeRecord = new ScopeDecisionRecord(scopeId, scopeKey.canonicalString(), source.fileId(),
                "SOURCE_FILE", input.scopeDecision().path(), input.scopeDecision().inclusion().name(),
                input.scopeDecision().role().name(), input.scopeDecision().origin().name(), "APPLICATION",
                input.scopeDecision().reason(), List.of("scope-manifest:" + input.scopeManifest().checksum()),
                List.of("JPR-SCOPE-001", "JPR-SCOPE-002"));

        var rootRecords = buildUnit.sourceRoots().stream().map(candidate -> {
            var key = IdentityKeyBuilders.sourceRoot(buildUnit.id(), candidate.path(), candidate.role().name(),
                    candidate.origin().name());
            requireIdentity(candidate.id(), key, "SourceRoot");
            return new SourceRootRecord(candidate.id(), key.canonicalString(), buildUnit.id(), candidate.path(),
                    candidate.role().name(), candidate.origin().name(), candidate.inclusion().name(),
                    List.of("JPR-SCOPE-001", "JPR-SCOPE-002", "JPR-BUILD-002"));
        }).toList();
        List<String> canonicalBuildClasspath = canonicalEntries(input,
                buildUnit.environment().classpath(), "classpath");
        List<String> canonicalBuildModulePath = canonicalEntries(input,
                buildUnit.environment().modulePath(), "module path");
        var effectiveCompleteness = input.generatedSourceProvenance()
                .hasUnmaterializedProcessorEffects()
                ? org.mono2micro.parser.project.Completeness.INCOMPLETE
                : buildUnit.environment().completeness();
        List<String> buildDiagnosticIds = java.util.stream.Stream.concat(
                        buildUnit.diagnosticIds().stream(), diagnostics.stream()
                                .filter(value -> value.code() == DiagnosticCode.GENERATED_SOURCE_GAP
                                        && buildUnit.id().equals(value.parameters().get("build_unit_id")))
                                .map(DiagnosticRecord::diagnosticId))
                .distinct().sorted().toList();
        var canonicalResolutionEnvironment = new ResolutionEnvironment(
                buildUnit.environment().jdkDescriptor(), canonicalBuildClasspath,
                canonicalBuildModulePath, buildUnit.environment().compilerOptions(),
                effectiveCompleteness);
        var buildRecord = new BuildUnitRecord(buildUnit.id(), unitKey.canonicalString(),
                input.repositorySnapshot().id(), buildUnit.buildSystem().name(), buildUnit.path(),
                buildUnit.languageLevel(), buildUnit.environment().compilerOptions(),
                canonicalBuildClasspath, canonicalBuildModulePath,
                buildUnit.dependencyEdges(), canonicalResolutionEnvironment.hash(),
                effectiveCompleteness.name(), buildDiagnosticIds,
                List.of("JPR-BUILD-001", "JPR-BUILD-002", "JPR-BUILD-003"));
        var environmentRecord = new SemanticEnvironmentRecord(AnalysisIds.semanticEnvironmentHash(environment),
                environment.jdkDistribution(), environment.jdkVersion(), environment.buildToolVersion(),
                environment.orderedClasspath(), environment.orderedModulePath(), environment.sourceHashes(),
                environment.generatedOutputHashes(), environment.frontendArtifacts());
        List<String> requirements = java.util.stream.Stream.concat(
                        scientific.baselineRequirements().stream(), scientific.profileRequirements().stream())
                .map(Object::toString).distinct().sorted().toList();
        var analysis = new AnalysisManifest(analysisId, scientific.schemaVersion(),
                scientific.identitySchemeVersion(), scientific.requestedMode(), achieved,
                AnalysisIds.scientificConfigurationHash(scientific),
                AnalysisIds.implementationConfigurationHash(request.implementationConfiguration()),
                scientific.scopeManifestHash(), environmentRecord, requirements, scientific.activeProfiles());

        List<ExtensionRecord> extensions;
        if (scientific.activeProfiles().contains(JavaStaticSemanticsExtension.PROFILE_ID)) {
            JavaStaticMaterialization javaStatic = javaStaticSemanticsExtension(
                    input, analysisId, source, expectedFileKey.canonicalString(), extraction,
                    entityByToken, siteIdsByInvocationToken, diagnostics);
            extensions = "NOT_AVAILABLE".equals(
                    extraction.independentOccurrenceAssurance().contractVersion())
                    ? List.of(javaStatic.extension())
                    : List.of(javaStatic.extension(), javaAnnotationOccurrenceExtension(
                            analysisId, source, extraction, javaStatic.declarationIds(),
                            javaStatic.annotationTargetFactIds(), annotations));
        } else extensions = List.of();

        return new RepresentationBundle(analysis, List.of(input.repositorySnapshot()), List.of(buildRecord),
                rootRecords, List.of(scopeRecord), List.of(file), new ArrayList<>(entityByToken.values()),
                javaTypes, executables, fields, annotations, lexicalFacts, comments, sites, relations, diagnostics,
                coverage, extensions);
    }

    private JavaStaticMaterialization javaStaticSemanticsExtension(
            AnalysisInput input, String analysisId, SourceDocument source,
            String fileSemanticKey, ExtractionResult extraction,
            Map<Long, EntityRecord> baseEntities, Map<Long, String> invocationSites,
            List<DiagnosticRecord> diagnostics) {
        List<JavaStaticSemanticsExtension.DeclarationFact> declarations = new ArrayList<>();
        Map<Long, String> declarationIds = new HashMap<>();
        baseEntities.forEach((token, entity) -> declarationIds.put(token, entity.id()));
        for (var candidate : extraction.javaStaticSemantics().declarations()) {
            String baseId = candidate.baseDeclarationToken() == null ? null
                    : requireEntity(candidate.baseDeclarationToken(), baseEntities,
                    "Java extension base declaration").id();
            String ownerId = candidate.ownerDeclarationToken() == null ? null
                    : declarationIds.get(candidate.ownerDeclarationToken());
            if (candidate.ownerDeclarationToken() != null && ownerId == null)
                throw new IllegalArgumentException("Java extension owner token is unobserved: "
                        + candidate.ownerDeclarationToken());
            IdentityKind identityKind = switch (candidate.kind()) {
                case "PARAMETER" -> IdentityKind.PARAMETER;
                case "INITIALIZER" -> IdentityKind.INITIALIZER;
                case "RECORD_COMPONENT" -> IdentityKind.RECORD_COMPONENT;
                case "LOCAL" -> IdentityKind.LOCAL_DECLARATION;
                case "TYPE_USE" -> IdentityKind.TYPE_USE;
                case "PACKAGE" -> IdentityKind.PACKAGE;
                default -> IdentityKind.EXTENSION;
            };
            Map<String, String> ingredients = new HashMap<>();
            ingredients.put("file", fileSemanticKey);
            ingredients.put("kind", candidate.kind());
            ingredients.put("name", candidate.name());
            ingredients.put("owner", ownerId == null ? "<file>" : ownerId);
            ingredients.put("ordinal", Integer.toString(candidate.sourceOrderOrdinal()));
            ingredients.put("span", candidate.declarationSpan() == null ? "<implicit>"
                    : candidate.declarationSpan().startUtf8Byte() + ":" + candidate.declarationSpan().endUtf8Byte());
            SemanticKey key = SemanticKey.of(identityKind, ingredients);
            String id = identities.register(key, candidate.kind() + "|" + candidate.name()).value();
            if (candidate.baseDeclarationToken() == null) declarationIds.put(candidate.token(), id);
            String lexicalRole = switch (candidate.kind()) {
                case "TYPE_DETAIL" -> "TYPE";
                case "EXECUTABLE_DETAIL", "INITIALIZER" -> "METHOD";
                case "FIELD_DETAIL", "RECORD_COMPONENT" -> "FIELD";
                case "PARAMETER" -> "PARAMETER";
                case "LOCAL" -> "LOCAL";
                default -> null;
            };
            declarations.add(new JavaStaticSemanticsExtension.DeclarationFact(id, key.canonicalString(),
                    candidate.kind(), baseId, ownerId, candidate.name(), candidate.declaredTypeSyntax(),
                    candidate.returnTypeSyntax(), candidate.visibility(), candidate.modifiers(),
                    candidate.declarationSpan(), candidate.nameSpan(), candidate.returnTypeSpan(),
                    candidate.declarationSpan() == null
                    ? null : source.slice(candidate.declarationSpan()), candidate.nameSpan() == null
                    ? null : source.slice(candidate.nameSpan()), candidate.implicit(),
                    candidate.sourceOrderOrdinal(), lexicalRole,
                    List.of("JPR-ENT-002", "JPR-ENT-003", "JPR-LEX-001", "JPR-LEX-002"), candidate.typeParameterErasure()));
        }

        List<JavaStaticSemanticsExtension.StructuralRelationFact> relations = new ArrayList<>();
        List<String> expectedUnmaterializedTargets = new ArrayList<>();
        for (var candidate : extraction.javaStaticSemantics().structuralRelations()) {
            String sourceId = declarationIds.get(candidate.sourceDeclarationToken());
            if (sourceId == null) throw new IllegalArgumentException(
                    "Java structural relation source token is unobserved: " + candidate.sourceDeclarationToken());
            var extensionStatus = extensionResolutionStatus(candidate.targetResolution());
            String terminal = extensionTerminal(extensionStatus);
            SemanticKey key = SemanticKey.of(IdentityKind.RELATION, Map.of(
                    "extension", JavaStaticSemanticsExtension.SCHEMA_VERSION,
                    "kind", candidate.kind(), "requested", candidate.requestedTarget(),
                    "source", sourceId, "span", candidate.span().startUtf8Byte() + ":"
                            + candidate.span().endUtf8Byte()));
            String id = identities.register(key, terminal).value();
            List<String> relationDiagnosticIds = new ArrayList<>(
                    candidate.targetResolution().diagnosticIds());
            if (input.generatedSourceProvenance().supportsUnmaterializedTarget(
                    candidate.requestedTarget())
                    && switch (candidate.targetResolution().status()) {
                        case RECOVERED_PARTIAL, UNRESOLVED, NOT_ATTEMPTED, FAILED -> true;
                        default -> false;
                    }) {
                DiagnosticRecord gap = DiagnosticFactory.create(DiagnosticCode.GENERATED_MEMBER_GAP,
                        DiagnosticSeverity.WARNING, DiagnosticStage.RESOLUTION, candidate.span(),
                        Map.of("owner_entity_id", sourceId, "member_kind", candidate.kind()),
                        List.of(sourceId), DiagnosticDisposition.MODE_DOWNGRADED);
                diagnostics.add(gap);
                relationDiagnosticIds.add(gap.diagnosticId());
                expectedUnmaterializedTargets.add(candidate.requestedTarget());
            }
            relations.add(new JavaStaticSemanticsExtension.StructuralRelationFact(id, key.canonicalString(),
                    candidate.kind(), sourceId, candidate.requestedTarget(),
                    extensionStatus.name(), resolvedTarget(candidate.targetResolution()),
                    candidate.span(), source.slice(candidate.span()), terminal,
                    relationDiagnosticIds,
                    List.of("JPR-REL-004", "JPR-RES-001", "JPR-RES-002")));
        }

        List<JavaStaticSemanticsExtension.AnnotationTargetFact> annotations = new ArrayList<>();
        Map<Long, String> annotationTargetFactIds = new HashMap<>();
        for (var candidate : extraction.javaStaticSemantics().annotations()) {
            String targetId = declarationIds.get(candidate.targetSemanticsToken());
            if (targetId == null) throw new IllegalArgumentException("Java annotation target is unobserved");
            var extensionStatus = extensionResolutionStatus(candidate.typeResolution());
            String terminal = extensionTerminal(extensionStatus);
            SemanticKey key = SemanticKey.of(IdentityKind.ANNOTATION_FACT, Map.of(
                    "extension", JavaStaticSemanticsExtension.SCHEMA_VERSION,
                    "span", candidate.span().startUtf8Byte() + ":" + candidate.span().endUtf8Byte(),
                    "target", targetId, "type", candidate.annotationType()));
            String id = identities.register(key, terminal).value();
            annotationTargetFactIds.put(candidate.token(), id);
            annotations.add(new JavaStaticSemanticsExtension.AnnotationTargetFact(id, key.canonicalString(),
                    targetId, candidate.targetKind(), candidate.annotationType(),
                    extensionStatus.name(), resolvedTarget(candidate.typeResolution()),
                    candidate.span(), source.slice(candidate.span()), terminal,
                    List.of("JPR-ANN-001", "JPR-LEX-001", "JPR-RES-001")));
        }

        List<JavaStaticSemanticsExtension.InvocationDetailFact> invocationDetails = new ArrayList<>();
        for (var candidate : extraction.javaStaticSemantics().invocations()) {
            String siteId = invocationSites.get(candidate.invocationToken());
            if (siteId == null) throw new IllegalArgumentException("Java invocation detail lacks a base site");
            SemanticKey key = SemanticKey.of(IdentityKind.EXTENSION, Map.of(
                    "base-site", siteId, "exact-kind", candidate.exactKind(),
                    "extension", JavaStaticSemanticsExtension.SCHEMA_VERSION));
            String id = identities.register(key, candidate.exactKind()).value();
            invocationDetails.add(new JavaStaticSemanticsExtension.InvocationDetailFact(id,
                    key.canonicalString(), siteId, candidate.exactKind(), candidate.constructedTypeSyntax(),
                    candidate.typeSpan(), candidate.typeSpan() == null ? null : source.slice(candidate.typeSpan()),
                    List.of("JPR-REL-002", "JPR-REL-004", "JPR-LEX-001")));
        }

        Map<String, List<String>> terminals = new HashMap<>();
        for (String kind : org.mono2micro.parser.frontend.JavaStructuralRelationCandidate.ACTIVE_KINDS)
            terminals.put("relation." + kind, new ArrayList<>());
        declarations.forEach(value -> terminals.computeIfAbsent("declaration." + value.kind(),
                ignored -> new ArrayList<>()).add("EMITTED"));
        relations.forEach(value -> terminals.get("relation." + value.kind()).add(value.terminal()));
        terminals.put("annotation.target", annotations.stream().map(
                JavaStaticSemanticsExtension.AnnotationTargetFact::terminal).toList());
        terminals.put("invocation.detail", invocationDetails.stream().map(value -> "EMITTED").toList());
        List<NativeCandidateEvidence> nativeCandidates = extraction.javaStaticSemantics()
                .nativeCandidateUniverse().stream().map(value -> new NativeCandidateEvidence(
                        value.family(), value.candidateSha256())).toList();
        expectedUnmaterializedTargets = expectedUnmaterializedTargets.stream()
                .distinct().sorted().toList();
        List<String> requirementRefs = List.of("JPR-ANN-001", "JPR-ENT-002", "JPR-ENT-003",
                "JPR-LEX-001", "JPR-LEX-002", "JPR-REL-002", "JPR-REL-004", "JPR-REP-001",
                "JPR-REP-002", "JPR-RES-001", "JPR-RES-002", "JPR-COV-001");
        var model = new JavaStaticSemanticsExtension(JavaStaticSemanticsExtension.SCHEMA_VERSION,
                JavaStaticSemanticsExtension.PROFILE_ID, analysisId, source.fileId(), declarations, relations,
                annotations, invocationDetails, nativeCandidates,
                JavaStaticSemanticsExtension.GeneratedSourceProvenanceFact.from(
                        input.generatedSourceProvenance(), expectedUnmaterializedTargets),
                JavaStaticSemanticsExtension.coverage(nativeCandidates, terminals), requirementRefs);
        SemanticKey extensionKey = SemanticKey.of(IdentityKind.EXTENSION, Map.of(
                "analysis", analysisId, "file", source.fileId(), "schema", model.schemaVersion()));
        String extensionId = identities.register(extensionKey, source.contentHash()).value();
        ExtensionRecord extension = new ExtensionRecord(extensionId, "org.mono2micro.java.staticsemantics", "1.0.0",
                JavaStaticSemanticsExtension.PROFILE_ID, true, List.of(source.fileId()),
                "ECLIPSE_JDT_AST_BINDING", List.of("JPR-REP-001", "JPR-REP-002"), model.toPayload());
        return new JavaStaticMaterialization(extension, Map.copyOf(declarationIds),
                Map.copyOf(annotationTargetFactIds));
    }

    private ExtensionRecord javaAnnotationOccurrenceExtension(
            String analysisId, SourceDocument source, ExtractionResult extraction,
            Map<Long, String> declarationIds, Map<Long, String> annotationTargetFactIds,
            List<AnnotationFactRecord> baseAnnotations) {
        List<JavaAnnotationOccurrenceExtension.ApplicationValueFact> applications = new ArrayList<>();
        for (var draft : extraction.javaAnnotationOccurrences()) {
            String targetId = requireMapped(declarationIds, draft.targetSemanticsToken(),
                    "annotation occurrence target");
            String targetFactId = requireMapped(annotationTargetFactIds, draft.token(),
                    "annotation target fact");
            SemanticKey key = SemanticKey.of(IdentityKind.EXTENSION, Map.of(
                    "annotation-target-fact", targetFactId,
                    "extension", JavaAnnotationOccurrenceExtension.SCHEMA_VERSION));
            String id = identities.register(key, draft.annotationType()).value();
            applications.add(new JavaAnnotationOccurrenceExtension.ApplicationValueFact(
                    id, key.canonicalString(), targetFactId, targetId, draft.targetKind(),
                    draft.annotationType(), draft.typeResolution(), draft.span(),
                    source.slice(draft.span()), draft.memberValues().stream()
                    .map(this::annotationValue).toList(),
                    List.of("JPR-ANN-001", "JPR-LEX-001", "JPR-RES-001")));
        }

        List<JavaAnnotationOccurrenceExtension.DefaultValueFact> defaults = new ArrayList<>();
        for (var draft : extraction.javaAnnotationDefaults()) {
            String declarationId = requireMapped(declarationIds, draft.declarationSemanticsToken(),
                    "annotation default declaration");
            SemanticKey key = SemanticKey.of(IdentityKind.EXTENSION, Map.of(
                    "declaration", declarationId,
                    "extension", JavaAnnotationOccurrenceExtension.SCHEMA_VERSION,
                    "member", draft.memberName(),
                    "span", draft.valueSpan().startUtf8Byte() + ":" + draft.valueSpan().endUtf8Byte()));
            String id = identities.register(key, draft.memberName()).value();
            defaults.add(new JavaAnnotationOccurrenceExtension.DefaultValueFact(
                    id, key.canonicalString(), declarationId, draft.memberName(),
                    draft.memberNameSpan(), source.slice(draft.memberNameSpan()), draft.valueSpan(),
                    source.slice(draft.valueSpan()), draft.declarationSpan(),
                    source.slice(draft.declarationSpan()), annotationValue(draft.value()),
                    List.of("JPR-ANN-001", "JPR-LEX-001", "JPR-RES-001")));
        }

        List<JavaAnnotationOccurrenceExtension.OccurrenceTerminalFact> terminals =
                extraction.javaStaticSemantics().annotationOccurrences().stream().map(candidate ->
                        new JavaAnnotationOccurrenceExtension.OccurrenceTerminalFact(
                                candidate.family(), candidate.exactKind(), requireMapped(declarationIds,
                                candidate.targetSemanticsToken(), "annotation occurrence declaration"),
                                candidate.ownerSuffix(), candidate.span(), candidate.span() == null
                                ? null : source.slice(candidate.span()), candidate.syntheticKind(),
                                candidate.syntheticAnchor(), "EMITTED")).toList();
        var report = extraction.independentOccurrenceAssurance();
        var assurance = new JavaAnnotationOccurrenceExtension.AssuranceSummary(
                report.contractVersion(), report.censusOccurrences(), report.terminalOccurrences(),
                report.missingOccurrences(), report.extraOccurrences(), report.duplicateTerminals(),
                report.spanMismatches(), report.ownerMismatches(), report.kindMismatches());
        List<String> requirements = List.of("JPR-ANN-001", "JPR-COV-001", "JPR-LEX-001",
                "JPR-REP-001", "JPR-REP-002", "JPR-RES-001");
        var model = new JavaAnnotationOccurrenceExtension(
                JavaAnnotationOccurrenceExtension.SCHEMA_VERSION,
                JavaAnnotationOccurrenceExtension.PROFILE_ID, analysisId, source.fileId(),
                applications, defaults, terminals, assurance, requirements,
                org.mono2micro.parser.representation.AnnotationRepresentationCoverage.prove(
                        source, baseAnnotations, applications, defaults, terminals));
        SemanticKey extensionKey = SemanticKey.of(IdentityKind.EXTENSION, Map.of(
                "analysis", analysisId, "file", source.fileId(), "schema", model.schemaVersion()));
        String extensionId = identities.register(extensionKey, source.contentHash()).value();
        return new ExtensionRecord(extensionId, JavaAnnotationOccurrenceExtension.NAMESPACE, "1.1.0",
                JavaAnnotationOccurrenceExtension.PROFILE_ID, true, List.of(source.fileId()),
                "INDEPENDENT_JDT_SOURCE_OCCURRENCE_ASSURANCE",
                List.of("JPR-REP-001", "JPR-REP-002"), model.toPayload());
    }

    private String requireMapped(Map<Long, String> values, long token, String label) {
        String value = values.get(token);
        if (value == null) throw new IllegalArgumentException(label + " token is unobserved: " + token);
        return value;
    }

    private record JavaStaticMaterialization(
            ExtensionRecord extension, Map<Long, String> declarationIds,
            Map<Long, String> annotationTargetFactIds) { }

    private String extensionTerminal(org.mono2micro.parser.contract.resolution.ResolutionStatus status) {
        return switch (status) {
            case RESOLVED_LOCAL, NOT_APPLICABLE -> "EMITTED";
            case RESOLVED_PROJECT_EXCLUDED, RESOLVED_EXTERNAL -> "EXTERNAL_TERMINAL";
            case RECOVERED_PARTIAL, UNRESOLVED -> "UNRESOLVED_TERMINAL";
            case AMBIGUOUS -> "AMBIGUOUS_TERMINAL";
            case EXCLUDED -> "SKIPPED_BY_POLICY";
            case NOT_ATTEMPTED, FAILED -> "UNSUPPORTED_TERMINAL";
        };
    }

    private String resolvedTarget(ResolutionResult<SymbolReference> resolution) {
        if (hasUnattributedExternal(resolution)) return null;
        if (resolution.target() != null) return extensionTargetDescriptor(resolution.target());
        return resolution.candidates().isEmpty() ? null : resolution.candidates().stream()
                .map(this::extensionTargetDescriptor).sorted()
                .collect(java.util.stream.Collectors.joining("|"));
    }

    private org.mono2micro.parser.contract.resolution.ResolutionStatus extensionResolutionStatus(
            ResolutionResult<SymbolReference> resolution) {
        if (hasUnattributedExternal(resolution))
            return org.mono2micro.parser.contract.resolution.ResolutionStatus.UNRESOLVED;
        // A flat extension cannot encode an ambiguous candidate set. During pre-localization,
        // carry the single exact JDT source alias in the only cardinality-valid external shape;
        // the semantic-module localizer consumes it and restores the final local/ambiguous state.
        if (resolution.status()
                == org.mono2micro.parser.contract.resolution.ResolutionStatus.AMBIGUOUS
                && resolution.target() == null && resolution.candidates().size() == 1
                && resolution.candidates().getFirst() instanceof SymbolReference.External external
                && external.origin() != null && external.origin().matches(SOURCE_BINDING_ORIGIN))
            return org.mono2micro.parser.contract.resolution.ResolutionStatus.RESOLVED_EXTERNAL;
        return resolution.status();
    }

    private boolean hasUnattributedExternal(ResolutionResult<SymbolReference> resolution) {
        if (resolution.target() != null && hasUnattributedExternal(resolution.target())) return true;
        return resolution.candidates().stream().anyMatch(this::hasUnattributedExternal);
    }

    private boolean hasUnattributedExternal(SymbolReference target) {
        return switch (target) {
            case SymbolReference.External external ->
                    !ExternalOrigin.isAttributed(external.origin());
            case SymbolReference.Candidates candidates -> candidates.values().stream()
                    .anyMatch(this::hasUnattributedExternal);
            default -> false;
        };
    }

    private AnnotationValueRecord annotationValue(AnnotationValueDraft value) {
        return new AnnotationValueRecord(value.memberName(), value.valueKind(), value.rawExpression(),
                annotationValue(value.normalizedValue()), value.origin(), value.resolution());
    }

    private AnnotationNormalizedValue annotationValue(NormalizedAnnotationValueDraft value) {
        return switch (value) {
            case NormalizedAnnotationValueDraft.Literal literal ->
                    new LiteralAnnotationValue(literal.literalKind(), literal.canonicalValue());
            case NormalizedAnnotationValueDraft.EnumConstant enumValue ->
                    new EnumAnnotationValue(enumValue.enumType(), enumValue.constantName());
            case NormalizedAnnotationValueDraft.ClassLiteral classValue ->
                    new ClassLiteralAnnotationValue(classValue.typeReference());
            case NormalizedAnnotationValueDraft.Array array ->
                    new ArrayAnnotationValue(array.elements().stream().map(this::annotationValue).toList());
            case NormalizedAnnotationValueDraft.NestedAnnotation nested ->
                    new NestedAnnotationValue(nested.annotationType(),
                            nested.memberValues().stream().map(this::annotationValue).toList());
            case NormalizedAnnotationValueDraft.Constant constant ->
                    new ConstantAnnotationValue(constant.constantReference(), annotationValue(constant.value()));
        };
    }

    private String optionalEntityId(Long token, Map<Long, EntityRecord> entities) {
        return token == null ? null : requireEntity(token, entities, "comment owner/target").id();
    }

    private EntityRecord materialize(EntityDraft draft, Map<Long, EntityDraft> drafts,
                                     Map<Long, EntityRecord> records, List<JavaTypeRecord> javaTypes,
                                     List<ExecutableRecord> executables, String fileKey, String packageName,
                                     SourceDocument source,
                                     Map<Long, List<String>> typeModifiersByToken,
                                     Set<Long> structurallyOccupiedTypes) {
        EntityRecord existing = records.get(draft.token());
        if (existing != null) return existing;
        EntityRecord owner = draft.ownerToken() == null ? null
                : materialize(requireOwner(draft.ownerToken(), drafts), drafts, records, javaTypes, executables,
                fileKey, packageName, source, typeModifiersByToken, structurallyOccupiedTypes);
        boolean executable = isExecutable(draft.kind());
        boolean field = draft.kind() == DeclarationKind.FIELD;
        SemanticKey key;
        if (executable) {
            key = IdentityKeyBuilders.executable(requireOwnerKey(owner),
                    draft.kind() == DeclarationKind.CONSTRUCTOR ? "<init>" : draft.simpleName(),
                    draft.parameterTypes(), draft.typeParameterCount(), draft.varargs());
        } else if (field) {
            key = IdentityKeyBuilders.field(requireOwnerKey(owner), draft.simpleName());
        } else if ("LOCAL".equals(draft.nestingKind()) || "ANONYMOUS".equals(draft.nestingKind())) {
            if (draft.span() == null) throw new IllegalArgumentException("Local/anonymous type requires a source span");
            key = IdentityKeyBuilders.localType(requireOwnerKey(owner), draft.kind().name(),
                    draft.span().startUtf8Byte(), draft.sourceOrderOrdinal(),
                    "ANONYMOUS".equals(draft.nestingKind()) ? null : draft.simpleName());
        } else {
            key = IdentityKeyBuilders.type(fileKey, packageName, owner == null ? "" : owner.semanticKey(),
                    draft.kind().name(), draft.simpleName());
        }
        String fingerprint = draft.kind() + "|" + draft.simpleName() + "|"
                + (draft.span() == null ? "implicit" : draft.span().startUtf8Byte());
        String id = identities.register(key, fingerprint).value();
        String slice = draft.span() == null ? null : source.slice(draft.span());
        String entityKind = executable ? "EXECUTABLE" : field ? "FIELD" : "TYPE";
        String signature = executable ? signature(draft) : null;
        String canonicalName = draft.kind() == DeclarationKind.CONSTRUCTOR ? "<init>" : draft.simpleName();
        String qualifiedName = executable || field ? null : qualifiedTypeName(packageName, owner, draft);
        List<String> requirements = executable
                ? List.of("JPR-ENT-002", "JPR-ID-001", "JPR-LEX-001", "JPR-REL-001")
                : field ? List.of("JPR-ENT-003", "JPR-ID-001", "JPR-LEX-001", "JPR-REL-001")
                : List.of("JPR-ENT-001", "JPR-ID-001", "JPR-LEX-001", "JPR-REL-001");
        EntityRecord result = new EntityRecord(id, key.canonicalString(), entityKind, canonicalName,
                qualifiedName, signature, owner == null ? null : owner.id(), source.fileId(), draft.span(), slice,
                canonicalOrigin(draft.provenance(), draft.implicit()), "INCLUDED", requirements, List.of());
        records.put(draft.token(), result);
        if (executable) {
            executables.add(new ExecutableRecord(result.id(), requireOwnerId(owner), draft.kind().name(),
                    signature, signature, draft.parameterTypes(), draft.typeParameterCount(), draft.varargs(),
                    canonicalOrigin(draft.provenance(), draft.implicit()), draft.implicit(), draft.span(),
                    draft.bodySpan(), slice, List.of("JPR-ENT-002", "JPR-ID-001", "JPR-LEX-001")));
        } else if (!field) {
            String enclosingType = owner != null && "TYPE".equals(owner.kind()) ? owner.id() : null;
            String enclosingExecutable = owner != null && "EXECUTABLE".equals(owner.kind()) ? owner.id() : null;
            List<String> modifiers = typeModifiersByToken.get(draft.token());
            if (modifiers == null && !typeModifiersByToken.isEmpty())
                throw new IllegalArgumentException("Base Java type requires exactly one TYPE_DETAIL");
            if (modifiers == null) modifiers = legacyFixtureModifiers(
                    slice, !structurallyOccupiedTypes.contains(draft.token()));
            javaTypes.add(new JavaTypeRecord(result.id(), draft.kind().name(), draft.nestingKind(),
                    enclosingType, enclosingExecutable, modifiers,
                    List.of("JPR-ENT-001", "JPR-ID-001", "JPR-REL-001")));
        }
        return result;
    }

    private SymbolReference targetReference(ResolutionResult<SymbolReference> resolution) {
        if (resolution.target() != null) return resolution.target();
        if (resolution.candidates().size() == 1) return resolution.candidates().getFirst();
        if (resolution.candidates().size() > 1)
            return new SymbolReference.Candidates(resolution.candidates(), resolution.descriptor());
        String descriptor = resolution.descriptor() == null ? resolution.status().name() : resolution.descriptor();
        return new SymbolReference.Unresolved(descriptor, "EXECUTABLE");
    }

    private String targetDescriptor(SymbolReference target) {
        return switch (target) {
            case SymbolReference.Local local -> local.stableId();
            case SymbolReference.ProjectExcluded excluded -> excluded.stableId();
            case SymbolReference.External external -> external.descriptor();
            case SymbolReference.Unresolved unresolved -> unresolved.descriptor();
            case SymbolReference.Candidates candidates -> candidates.descriptor();
        };
    }

    private String extensionTargetDescriptor(SymbolReference target) {
        return switch (target) {
            case SymbolReference.ProjectExcluded excluded ->
                    FlatResolutionTargetCodec.encodeProjectExcluded(excluded);
            case SymbolReference.External external ->
                    FlatResolutionTargetCodec.encodeExternal(external);
            default -> targetDescriptor(target);
        };
    }

    private List<String> canonicalEntries(AnalysisInput input, List<String> operational,
                                          String label) {
        if (operational.isEmpty()) return List.of();
        if (input.canonicalBinaryOrigins().isEmpty()) return List.copyOf(operational);
        return operational.stream().map(value -> {
            String canonical = input.canonicalBinaryOrigins().get(value);
            if (canonical == null)
                throw new IllegalArgumentException("Canonical " + label + " identity is absent: " + value);
            return canonical;
        }).toList();
    }

    static String declarationDescriptor(EntityRecord target) {
        if (target.qualifiedName() != null) return target.qualifiedName();
        if (target.signature() != null) return target.signature();
        return target.name();
    }

    private String qualifiedTypeName(String packageName, EntityRecord owner, EntityDraft draft) {
        if ("LOCAL".equals(draft.nestingKind()) || "ANONYMOUS".equals(draft.nestingKind())) return null;
        if (owner != null && owner.qualifiedName() != null) return owner.qualifiedName() + "." + draft.simpleName();
        return packageName.isBlank() ? draft.simpleName() : packageName + "." + draft.simpleName();
    }

    private EntityRecord requireEntity(long token, Map<Long, EntityRecord> entities, String label) {
        EntityRecord record = entities.get(token);
        if (record == null) throw new IllegalArgumentException("Missing " + label + " candidate: " + token);
        return record;
    }

    private List<String> diagnosticsForFile(List<DiagnosticRecord> diagnostics, String fileId) {
        return diagnostics.stream().filter(diagnostic -> diagnostic.location() != null
                        && diagnostic.location().fileId().equals(fileId)
                        && (diagnostic.stage() == org.mono2micro.parser.diagnostics.DiagnosticStage.SOURCE_ACQUISITION
                        || diagnostic.stage() == org.mono2micro.parser.diagnostics.DiagnosticStage.PARSE))
                .map(DiagnosticRecord::diagnosticId).distinct().sorted().toList();
    }

    private boolean pathWithin(String file, String root) {
        String normalizedFile = file.replace('\\', '/');
        String normalizedRoot = root.replace('\\', '/');
        return normalizedFile.equals(normalizedRoot) || normalizedFile.startsWith(normalizedRoot + "/");
    }

    private void requireIdentity(String actualId, SemanticKey key, String label) {
        String expected = identities.register(key, label + " provenance").value();
        if (!actualId.equals(expected)) throw new IllegalArgumentException(label + " ID does not match its semantic key");
    }

    private EntityDraft requireOwner(long token, Map<Long, EntityDraft> drafts) {
        EntityDraft owner = drafts.get(token);
        if (owner == null) throw new IllegalArgumentException("Missing owner candidate: " + token);
        return owner;
    }

    private boolean isExecutable(DeclarationKind kind) {
        return kind == DeclarationKind.METHOD || kind == DeclarationKind.CONSTRUCTOR;
    }

    private String requireOwnerId(EntityRecord owner) {
        if (owner == null) throw new IllegalArgumentException("Executable requires an owner");
        return owner.id();
    }

    private String requireOwnerKey(EntityRecord owner) {
        if (owner == null) throw new IllegalArgumentException("Declaration requires an owner");
        return owner.semanticKey();
    }

    private String signature(EntityDraft draft) {
        String name = draft.kind() == DeclarationKind.CONSTRUCTOR ? "<init>" : draft.simpleName();
        return name + "(" + String.join(",", draft.parameterTypes()) + ")";
    }

    /** Compatibility only for synthetic frontends that publish no Java typed candidate universe. */
    private List<String> legacyFixtureModifiers(String sourceSlice, boolean includeNonVisibility) {
        if (sourceSlice == null) return List.of();
        int bodyStart = sourceSlice.indexOf('{');
        String header = bodyStart < 0 ? sourceSlice : sourceSlice.substring(0, bodyStart);
        List<String> result = new ArrayList<>();
        var matcher = java.util.regex.Pattern.compile(
                "(?<![\\w-])(public|protected|private|abstract|static|final|sealed|non-sealed|strictfp)(?![\\w-])")
                .matcher(header);
        while (matcher.find()) {
            String modifier = matcher.group(1);
            if (includeNonVisibility || List.of("public", "protected", "private").contains(modifier))
                result.add(modifier);
        }
        return List.copyOf(result);
    }

    private String canonicalOrigin(String provenance, boolean implicit) {
        if (implicit) return "LANGUAGE_IMPLICIT";
        return switch (provenance) {
            case "SOURCE" -> "HANDWRITTEN";
            case "GENERATED" -> "GENERATED";
            case "TRANSFORMED" -> "TRANSFORMED";
            default -> provenance;
        };
    }

}
