package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.AnalysisMode;
import org.mono2micro.parser.contract.AnalysisRequest;
import org.mono2micro.parser.contract.RequirementCatalog;
import org.mono2micro.parser.contract.ScientificConfiguration;
import org.mono2micro.parser.contract.SemanticEnvironmentManifest;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.frontend.FrontendRunContext;
import org.mono2micro.parser.frontend.ParseRequest;
import org.mono2micro.parser.frontend.jdt.JdtFrontendProvider;
import org.mono2micro.parser.identity.IdentityKeyBuilders;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.orchestration.AnalysisInput;
import org.mono2micro.parser.orchestration.AnalysisResult;
import org.mono2micro.parser.orchestration.Analyzer;
import org.mono2micro.parser.orchestration.PreLocalizationAnalysisResult;
import org.mono2micro.parser.orchestration.RunLevelBundleAggregator;
import org.mono2micro.parser.orchestration.RunLevelReferenceLocalizer;
import org.mono2micro.parser.project.BuildUnit;
import org.mono2micro.parser.project.Completeness;
import org.mono2micro.parser.project.ProjectModel;
import org.mono2micro.parser.project.ResolutionEnvironment;
import org.mono2micro.parser.project.SourceRoot;
import org.mono2micro.parser.representation.EntityRecord;
import org.mono2micro.parser.representation.ExtensionRecord;
import org.mono2micro.parser.representation.JavaStaticSemanticsExtension;
import org.mono2micro.parser.representation.InvocationSiteRecord;
import org.mono2micro.parser.representation.RepositorySnapshotRecord;
import org.mono2micro.parser.representation.RelationRecord;
import org.mono2micro.parser.representation.RepresentationBundle;
import org.mono2micro.parser.representation.ScopeDecisionRecord;
import org.mono2micro.parser.representation.SourceFileRecord;
import org.mono2micro.parser.representation.SourceRootRecord;
import org.mono2micro.parser.repository.BuildSystem;
import org.mono2micro.parser.scope.ScopeInclusion;
import org.mono2micro.parser.scope.ScopeManifest;
import org.mono2micro.parser.scope.ScopeResolver;
import org.mono2micro.parser.scope.ScopeRule;
import org.mono2micro.parser.scope.SourceOrigin;
import org.mono2micro.parser.scope.SourceRole;
import org.mono2micro.parser.serialization.BundleSerializer;
import org.mono2micro.parser.source.SourceDocument;
import org.mono2micro.parser.validation.JsonSemanticInvariantValidator;
import org.mono2micro.parser.validation.SemanticInvariantValidator;

class JavaCallReferenceProjectionIntegrationTest {
    private static final String SOURCE = """
            package neutral;
            import java.util.function.Supplier;
            import static java.util.Objects.requireNonNull;
            class Base { Base() { } }
            enum Choice { ONE(make()); Choice(String value) { } static String make() { return "x"; } }
            class Sample extends Base {
                Sample() { this(1); }
                Sample(int count) { super(); }
                Sample(String value) { }
                static String make() { return "x"; }
                static void consume(String value, Supplier<String> supplier) { }
                void run() {
                    make();
                    new Sample("x");
                    Supplier<String> method = Sample::make;
                    Supplier<Sample> constructor = Sample::new;
                    Runnable lambda = () -> make();
                    consume(make(), Sample::make);
                }
            }
            """;

    @Test void referencesRemainSitesAndStructuralEvidenceButNeverDeclaredCalls() throws Exception {
        PreLocalizationAnalysisResult result = analyze();
        assertThat(result).isInstanceOf(PreLocalizationAnalysisResult.Completed.class);
        var completed = (PreLocalizationAnalysisResult.Completed) result;
        var bundle = localize(completed);
        var extension = bundle.extensions().stream().filter(value ->
                "org.mono2micro.java.staticsemantics".equals(value.namespace()))
                .findFirst().orElseThrow();
        @SuppressWarnings("unchecked")
        List<JavaStaticSemanticsExtension.InvocationDetailFact> details =
                (List<JavaStaticSemanticsExtension.InvocationDetailFact>)
                        extension.payload().get("invocation_details");
        Map<String, JavaStaticSemanticsExtension.InvocationDetailFact> bySite = details.stream()
                .collect(Collectors.toMap(
                        JavaStaticSemanticsExtension.InvocationDetailFact::baseInvocationSiteId,
                        Function.identity()));
        Set<String> referenceSites = details.stream().filter(value -> Set.of(
                        "METHOD_REFERENCE", "CONSTRUCTOR_REFERENCE").contains(value.exactKind()))
                .map(JavaStaticSemanticsExtension.InvocationDetailFact::baseInvocationSiteId)
                .collect(Collectors.toSet());
        Set<String> callSites = bundle.relations().stream()
                .filter(value -> "INVOKES_DECLARED".equals(value.kind()))
                .map(value -> value.siteId()).collect(Collectors.toSet());

        assertThat(details).hasSize(12);
        assertThat(referenceSites).hasSize(3);
        assertThat(callSites).hasSize(9).doesNotContainAnyElementsOf(referenceSites);
        assertThat(bundle.invocationSites()).hasSize(12);
        assertThat(bundle.invocationSites()).allSatisfy(site -> assertThat(bySite).containsKey(site.id()));
        assertThat(((List<?>) extension.payload().get("structural_relations"))).filteredOn(value ->
                "REFERENCES_EXECUTABLE".equals(
                        ((JavaStaticSemanticsExtension.StructuralRelationFact) value).kind())).hasSize(3);
        Map<String, org.mono2micro.parser.representation.EntityRecord> entities =
                bundle.entities().stream().collect(Collectors.toMap(
                        value -> value.id(), Function.identity()));
        @SuppressWarnings("unchecked")
        List<JavaStaticSemanticsExtension.StructuralRelationFact> structuralRelations =
                (List<JavaStaticSemanticsExtension.StructuralRelationFact>)
                        extension.payload().get("structural_relations");
        assertThat(structuralRelations).filteredOn(value ->
                "RESOLVED_LOCAL".equals(value.resolutionStatus()))
                .isNotEmpty().allSatisfy(value -> {
                    assertThat(entities).containsKey(value.resolvedTarget());
                    assertThat(entities.get(value.resolvedTarget()).kind()).isEqualTo(
                            "REFERENCES_EXECUTABLE".equals(value.kind())
                                    ? "EXECUTABLE" : "TYPE");
                });
        assertThat(new SemanticInvariantValidator().validate(bundle).errors()).isEmpty();
        assertThat(new JsonSemanticInvariantValidator().validate(
                new ObjectMapper().readTree(new BundleSerializer().serialize(bundle).bytes()))
                .errors()).isEmpty();

        String referenceSiteId = referenceSites.iterator().next();
        var referenceSite = bundle.invocationSites().stream()
                .filter(value -> referenceSiteId.equals(value.id())).findFirst().orElseThrow();
        RelationRecord call = bundle.relations().stream()
                .filter(value -> "INVOKES_DECLARED".equals(value.kind())).findFirst().orElseThrow();
        var relations = new ArrayList<>(bundle.relations());
        relations.add(new RelationRecord(call.id(), call.semanticKey(), call.kind(),
                referenceSite.callerId(), call.targetReference(), referenceSiteId, 0,
                call.evidenceChannel(), call.declaredTarget(), call.requirementRefs()));
        assertThat(new SemanticInvariantValidator().validate(copy(bundle, relations)).errors())
                .anyMatch(error -> error.contains(
                        "Executable reference call/structural projection mismatch"));

        ObjectNode jsonMutation = (ObjectNode) new ObjectMapper()
                .readTree(new BundleSerializer().serialize(bundle).bytes());
        ArrayNode jsonRelations = (ArrayNode) jsonMutation.path("relations");
        ObjectNode extra = ((ObjectNode) jsonRelations.get(0)).deepCopy();
        extra.put("kind", "INVOKES_DECLARED").put("site_id", referenceSiteId)
                .put("occurrence_index", 0);
        jsonRelations.add(extra);
        assertThat(new JsonSemanticInvariantValidator().validate(jsonMutation).errors())
                .anyMatch(error -> error.contains(
                        "Executable reference call/structural projection mismatch"));
    }

    @Test void localExtensionTargetsFailClosedAndTypedAndJsonValidatorsRejectEveryInvalidState()
            throws Exception {
        PreLocalizationAnalysisResult result = analyze();
        assertThat(result).isInstanceOf(PreLocalizationAnalysisResult.Completed.class);
        RepresentationBundle valid = localize((PreLocalizationAnalysisResult.Completed) result);
        JavaStaticSemanticsExtension.StructuralRelationFact local = firstLocalRelation(valid);
        String expectedKind = "REFERENCES_EXECUTABLE".equals(local.kind()) ? "EXECUTABLE" : "TYPE";
        EntityRecord wrongKind = valid.entities().stream()
                .filter(value -> !expectedKind.equals(value.kind())).findFirst().orElseThrow();
        EntityRecord target = valid.entities().stream()
                .filter(value -> value.id().equals(local.resolvedTarget())).findFirst().orElseThrow();

        assertTypedError(mutateStaticRelation(valid, value -> relation(value,
                        value.resolutionStatus(), expectedPrefix(expectedKind) + ":" + "0".repeat(64),
                        value.terminal())),
                "local target is absent or non-unique");
        assertTypedError(mutateStaticRelation(valid, value -> relation(value,
                        value.resolutionStatus(), wrongKind.id(), value.terminal())),
                "local target has the wrong entity kind");
        List<EntityRecord> excludedEntities = valid.entities().stream().map(value ->
                value.id().equals(target.id()) ? new EntityRecord(value.id(), value.semanticKey(),
                        value.kind(), value.name(), value.qualifiedName(), value.signature(),
                        value.ownerId(), value.fileId(), value.span(), value.exactSourceSlice(),
                        value.origin(), "EXCLUDED", value.requirementRefs(), value.extensionRefs())
                        : value).toList();
        assertTypedError(copy(valid, valid.relations(), excludedEntities, valid.extensions()),
                "local target is outside admitted scope");
        SourceFileRecord targetFile = valid.sourceFiles().stream()
                .filter(value -> value.id().equals(target.fileId())).findFirst().orElseThrow();
        List<SourceFileRecord> excludedFiles = valid.sourceFiles().stream().map(value ->
                value.id().equals(targetFile.id()) ? sourceFile(value, "EXCLUDED") : value).toList();
        assertTypedError(copyScope(valid, valid.sourceRoots(), valid.scopeDecisions(), excludedFiles),
                "local target is outside admitted scope");
        SourceRootRecord targetRoot = valid.sourceRoots().stream()
                .filter(value -> value.id().equals(targetFile.sourceRootId())).findFirst().orElseThrow();
        List<SourceRootRecord> excludedRoots = valid.sourceRoots().stream().map(value ->
                value.id().equals(targetRoot.id()) ? sourceRoot(value, "EXCLUDED") : value).toList();
        assertTypedError(copyScope(valid, excludedRoots, valid.scopeDecisions(), valid.sourceFiles()),
                "local target is outside admitted scope");
        assertTypedError(copyScope(valid, valid.sourceRoots(), valid.scopeDecisions().stream()
                        .filter(value -> !"SOURCE_ROOT".equals(value.subjectKind())).toList(), valid.sourceFiles()),
                "SourceRoot must have exactly one SOURCE_ROOT scope decision");
        List<ScopeDecisionRecord> excludedDecisions = valid.scopeDecisions().stream().map(value ->
                value.subjectId().equals(targetFile.id()) && "SOURCE_FILE".equals(value.subjectKind())
                        ? scopeDecision(value, "EXCLUDED") : value).toList();
        assertTypedError(copyScope(valid, valid.sourceRoots(), excludedDecisions, valid.sourceFiles()),
                "local target is outside admitted scope");
        assertTypedError(mutateStaticRelation(valid, value -> relation(value,
                        "UNRESOLVED", value.resolvedTarget(), "UNRESOLVED_TERMINAL")),
                "non-resolved status carries a target");

        byte[] validBytes = new BundleSerializer().serialize(valid).bytes();
        assertJsonError(validBytes, root -> firstLocalJsonRelation(root).put(
                        "resolved_target", expectedPrefix(expectedKind) + ":" + "0".repeat(64)),
                "local target is absent or non-unique");
        assertJsonError(validBytes, root -> firstLocalJsonRelation(root).put(
                        "resolved_target", wrongKind.id()),
                "local target has the wrong entity kind");
        assertJsonError(validBytes, root -> {
            for (var entity : root.withArray("entities"))
                if (target.id().equals(entity.path("id").asText()))
                    ((ObjectNode) entity).put("inclusion_state", "EXCLUDED");
        }, "local target is outside admitted scope");
        assertJsonError(validBytes, root -> {
            for (var file : root.withArray("source_files"))
                if (targetFile.id().equals(file.path("id").asText()))
                    ((ObjectNode) file).put("inclusion_state", "EXCLUDED");
        }, "local target is outside admitted scope");
        assertJsonError(validBytes, root -> {
            for (var sourceRoot : root.withArray("source_roots"))
                if (targetRoot.id().equals(sourceRoot.path("id").asText()))
                    ((ObjectNode) sourceRoot).put("inclusion_state", "EXCLUDED");
        }, "local target is outside admitted scope");
        assertJsonError(validBytes, root -> {
            for (var decision : root.withArray("scope_decisions"))
                if (targetFile.id().equals(decision.path("subject_id").asText())
                        && "SOURCE_FILE".equals(decision.path("subject_kind").asText()))
                    ((ObjectNode) decision).put("inclusion_state", "EXCLUDED");
        }, "local target is outside admitted scope");
        assertJsonError(validBytes, root -> firstLocalJsonRelation(root)
                        .put("resolution_status", "UNRESOLVED")
                        .put("terminal", "UNRESOLVED_TERMINAL"),
                "non-resolved status carries a target");

        RepresentationBundle unmatched = mutateStaticRelation(valid, value -> {
            if (!"RESOLVED_LOCAL".equals(value.resolutionStatus())) return value;
            return relation(value, value.resolutionStatus(),
                    expectedPrefix("REFERENCES_EXECUTABLE".equals(value.kind())
                            ? "EXECUTABLE" : "TYPE") + ":" + "f".repeat(64), value.terminal());
        });
        assertTypedError(unmatched, "local target is absent or non-unique");
    }

    @Test void publicAnalyzerReturnsOnlyStrictlyValidatedBytes() throws Exception {
        AnalysisResult strict = analyzeStrict();
        assertThat(strict).isInstanceOf(AnalysisResult.Completed.class);
        var completed = (AnalysisResult.Completed) strict;
        Set<String> entityIds = completed.bundle().entities().stream()
                .map(EntityRecord::id).collect(Collectors.toSet());
        List<SymbolReference.Local> localReferences = new ArrayList<>();
        completed.bundle().invocationSites().forEach(site -> {
            collectLocalReferences(site.receiverStaticTypeReference(), localReferences);
            collectLocalReferences(site.declaredTarget(), localReferences);
        });
        completed.bundle().relations().forEach(relation ->
                collectLocalReferences(relation.declaredTarget(), localReferences));
        assertThat(localReferences).isNotEmpty().allSatisfy(reference ->
                assertThat(entityIds).contains(reference.stableId()));
        @SuppressWarnings("unchecked")
        List<JavaStaticSemanticsExtension.StructuralRelationFact> structuralRelations =
                (List<JavaStaticSemanticsExtension.StructuralRelationFact>) completed.bundle()
                        .extensions().stream().filter(value ->
                                "org.mono2micro.java.staticsemantics".equals(value.namespace()))
                        .findFirst().orElseThrow().payload().get("structural_relations");
        assertThat(structuralRelations).filteredOn(value ->
                        "RESOLVED_LOCAL".equals(value.resolutionStatus()))
                .isNotEmpty().allSatisfy(value ->
                        assertThat(entityIds).contains(value.resolvedTarget()));
        assertThat(new SemanticInvariantValidator().validate(completed.bundle()).errors()).isEmpty();
        var strictJson = new BundleSerializer().readValidated(completed.serialized().bytes());
        assertThat(new JsonSemanticInvariantValidator().validate(strictJson).errors()).isEmpty();
        assertThat(analyze()).isInstanceOf(PreLocalizationAnalysisResult.Completed.class);
    }

    private void collectLocalReferences(SymbolReference reference,
                                        List<SymbolReference.Local> output) {
        if (reference instanceof SymbolReference.Local local) output.add(local);
        if (reference instanceof SymbolReference.Candidates candidates)
            candidates.values().forEach(value -> collectLocalReferences(value, output));
    }

    private void collectLocalReferences(ResolutionResult<SymbolReference> resolution,
                                        List<SymbolReference.Local> output) {
        if (resolution == null) return;
        collectLocalReferences(resolution.target(), output);
        resolution.candidates().forEach(value -> collectLocalReferences(value, output));
        collectLocalReferences(resolution.declaringTypeReference(), output);
        collectLocalReferences(resolution.receiverTypeReference(), output);
    }

    @Test void localExecutableTargetsRequireTheExactLocalDeclaringType() throws Exception {
        PreLocalizationAnalysisResult result = analyze();
        RepresentationBundle valid = localize((PreLocalizationAnalysisResult.Completed) result);
        InvocationSiteRecord local = valid.invocationSites().stream()
                .filter(value -> value.declaredTarget().target() instanceof SymbolReference.Local)
                .findFirst().orElseThrow();
        SymbolReference.External externalDeclaring = new SymbolReference.External(
                "external:" + "0".repeat(64), "java.lang.Object",
                "java.base@sha256:" + "1".repeat(64));
        var changedResolution = local.declaredTarget().withTypeEvidence(externalDeclaring,
                local.declaredTarget().receiverTypeReference(),
                local.declaredTarget().nativeEvidenceReference());
        InvocationSiteRecord changed = new InvocationSiteRecord(local.id(), local.semanticKey(),
                local.callerId(), local.fileId(), local.kind(), local.lexicalName(),
                local.lexicalDescriptor(), local.span(), local.exactSourceSlice(),
                local.receiverSourceSlice(), local.argumentCount(), local.receiverStaticTypeReference(),
                changedResolution, local.requirementRefs());
        List<InvocationSiteRecord> sites = valid.invocationSites().stream()
                .map(value -> value.id().equals(local.id()) ? changed : value).toList();
        assertThat(new SemanticInvariantValidator().validate(copySites(valid, sites)).errors())
                .anyMatch(error -> error.contains("local executable target lacks a local declaring type"));

        ObjectNode json = (ObjectNode) new ObjectMapper().readTree(
                new BundleSerializer().serialize(valid).bytes());
        for (var site : json.withArray("invocation_sites")) {
            if (!local.id().equals(site.path("id").asText())) continue;
            ObjectNode declaring = ((ObjectNode) site.path("declared_target"))
                    .putObject("declaring_type_reference");
            declaring.put("reference_kind", "EXTERNAL")
                    .put("external_id", externalDeclaring.externalId())
                    .put("descriptor", externalDeclaring.descriptor())
                    .put("origin", externalDeclaring.origin());
        }
        assertThat(new JsonSemanticInvariantValidator().validate(json).errors())
                .anyMatch(error -> error.contains("local executable target lacks a local declaring type"));
    }

    private void assertTypedError(RepresentationBundle bundle, String expected) {
        assertThat(new SemanticInvariantValidator().validate(bundle).errors())
                .anyMatch(error -> error.contains(expected));
    }

    private void assertJsonError(byte[] validBytes, java.util.function.Consumer<ObjectNode> mutation,
                                 String expected) throws Exception {
        ObjectNode root = (ObjectNode) new ObjectMapper().readTree(validBytes);
        mutation.accept(root);
        assertThat(new JsonSemanticInvariantValidator().validate(root).errors())
                .anyMatch(error -> error.contains(expected));
    }

    private ObjectNode firstLocalJsonRelation(ObjectNode root) {
        for (var extension : root.withArray("extensions")) {
            if (!"org.mono2micro.java.staticsemantics".equals(
                    extension.path("namespace").asText())) continue;
            for (var relation : extension.path("payload").path("structural_relations"))
                if ("RESOLVED_LOCAL".equals(relation.path("resolution_status").asText()))
                    return (ObjectNode) relation;
        }
        throw new AssertionError("Expected a local Java structural relation");
    }

    private JavaStaticSemanticsExtension.StructuralRelationFact firstLocalRelation(
            RepresentationBundle bundle) {
        for (ExtensionRecord extension : bundle.extensions()) {
            if (!"org.mono2micro.java.staticsemantics".equals(extension.namespace())) continue;
            @SuppressWarnings("unchecked")
            List<JavaStaticSemanticsExtension.StructuralRelationFact> relations =
                    (List<JavaStaticSemanticsExtension.StructuralRelationFact>)
                            extension.payload().get("structural_relations");
            for (var relation : relations)
                if ("RESOLVED_LOCAL".equals(relation.resolutionStatus())) return relation;
        }
        throw new AssertionError("Expected a local Java structural relation");
    }

    private RepresentationBundle mutateStaticRelation(
            RepresentationBundle bundle,
            UnaryOperator<JavaStaticSemanticsExtension.StructuralRelationFact> mutation) {
        boolean[] changed = {false};
        List<ExtensionRecord> extensions = bundle.extensions().stream().map(extension -> {
            if (!"org.mono2micro.java.staticsemantics".equals(extension.namespace()))
                return extension;
            @SuppressWarnings("unchecked")
            List<JavaStaticSemanticsExtension.StructuralRelationFact> original =
                    (List<JavaStaticSemanticsExtension.StructuralRelationFact>)
                            extension.payload().get("structural_relations");
            List<JavaStaticSemanticsExtension.StructuralRelationFact> relations = original.stream()
                    .map(value -> !changed[0] && "RESOLVED_LOCAL".equals(value.resolutionStatus())
                            ? changed(changed, mutation.apply(value)) : value).toList();
            Map<String, Object> payload = new java.util.HashMap<>(extension.payload());
            payload.put("structural_relations", relations);
            return new ExtensionRecord(extension.id(), extension.namespace(), extension.version(),
                    extension.profileId(), extension.requiredSemantics(), extension.subjects(),
                    extension.provenance(), extension.requirementRefs(), payload);
        }).toList();
        assertThat(changed[0]).isTrue();
        return copy(bundle, bundle.relations(), bundle.entities(), extensions);
    }

    private JavaStaticSemanticsExtension.StructuralRelationFact changed(
            boolean[] changed, JavaStaticSemanticsExtension.StructuralRelationFact value) {
        changed[0] = true;
        return value;
    }

    private JavaStaticSemanticsExtension.StructuralRelationFact relation(
            JavaStaticSemanticsExtension.StructuralRelationFact source, String status,
            String target, String terminal) {
        return new JavaStaticSemanticsExtension.StructuralRelationFact(
                source.id(), source.semanticKey(), source.kind(), source.sourceDeclarationId(),
                source.requestedTarget(), status, target, source.span(), source.exactSourceSlice(),
                terminal, source.diagnosticIds(), source.requirementRefs());
    }

    private String expectedPrefix(String kind) {
        return "EXECUTABLE".equals(kind) ? "exec" : "type";
    }

    private RepresentationBundle copy(RepresentationBundle source, List<RelationRecord> relations) {
        return copy(source, relations, source.entities(), source.extensions());
    }

    private RepresentationBundle copy(RepresentationBundle source, List<RelationRecord> relations,
                                      List<EntityRecord> entities, List<ExtensionRecord> extensions) {
        return new RepresentationBundle(source.analysis(), source.repositorySnapshots(),
                source.buildUnits(), source.sourceRoots(), source.scopeDecisions(), source.sourceFiles(),
                entities, source.javaTypes(), source.executables(), source.fields(),
                source.annotationFacts(), source.lexicalFacts(), source.commentFacts(),
                source.invocationSites(), relations, source.diagnostics(), source.coverage(),
                extensions);
    }

    private RepresentationBundle copyScope(RepresentationBundle source,
                                           List<SourceRootRecord> roots,
                                           List<ScopeDecisionRecord> decisions,
                                           List<SourceFileRecord> files) {
        return new RepresentationBundle(source.analysis(), source.repositorySnapshots(),
                source.buildUnits(), roots, decisions, files, source.entities(), source.javaTypes(),
                source.executables(), source.fields(), source.annotationFacts(), source.lexicalFacts(),
                source.commentFacts(), source.invocationSites(), source.relations(), source.diagnostics(),
                source.coverage(), source.extensions());
    }

    private RepresentationBundle copySites(RepresentationBundle source,
                                           List<InvocationSiteRecord> sites) {
        return new RepresentationBundle(source.analysis(), source.repositorySnapshots(),
                source.buildUnits(), source.sourceRoots(), source.scopeDecisions(), source.sourceFiles(),
                source.entities(), source.javaTypes(), source.executables(), source.fields(),
                source.annotationFacts(), source.lexicalFacts(), source.commentFacts(), sites,
                source.relations(), source.diagnostics(), source.coverage(), source.extensions());
    }

    private SourceFileRecord sourceFile(SourceFileRecord source, String state) {
        return new SourceFileRecord(source.id(), source.semanticKey(), source.sourceRootId(),
                source.path(), source.originalHash(), source.originalByteLength(), source.encoding(),
                source.originalContentBase64(), source.canonicalUtf8Length(), source.canonicalUtf8Text(),
                source.sourceSetRole(), source.origin(), source.componentRole(), state,
                source.parseStatus(), source.diagnosticIds(), source.requirementRefs());
    }

    private SourceRootRecord sourceRoot(SourceRootRecord source, String state) {
        return new SourceRootRecord(source.id(), source.semanticKey(), source.buildUnitId(), source.path(),
                source.sourceSetRole(), source.origin(), state, source.requirementRefs());
    }

    private ScopeDecisionRecord scopeDecision(ScopeDecisionRecord source, String state) {
        return new ScopeDecisionRecord(source.id(), source.semanticKey(), source.subjectId(),
                source.subjectKind(), source.path(), state, source.sourceSetRole(), source.origin(),
                source.componentRole(), source.reason(), source.evidenceRefs(), source.requirementRefs());
    }

    private static ScopeManifest declaredScope() {
        return new ScopeManifest("call-reference-scope-v1", List.of(
                new ScopeRule("src/main/java", ScopeInclusion.INCLUDED,
                        SourceRole.PRODUCTION, "NEUTRAL_PRODUCTION_ROOT")));
    }

    private PreLocalizationAnalysisResult analyze() {
        return analyzeWith(input -> new Analyzer().analyzeForRunLevelAggregation(input));
    }

    private RepresentationBundle localize(PreLocalizationAnalysisResult.Completed completed) {
        var bundle = new RunLevelReferenceLocalizer().localize(
                new RunLevelBundleAggregator().aggregate(List.of(completed.bundle())));
        return org.mono2micro.parser.orchestration.SourceRootScopeDecisions.complete(bundle, declaredScope(),
                bundle.sourceRoots().stream().collect(java.util.stream.Collectors.toMap(
                        org.mono2micro.parser.representation.SourceRootRecord::id, root -> "APPLICATION")));
    }

    private AnalysisResult analyzeStrict() {
        return analyzeWith(input -> new Analyzer().analyze(input));
    }

    private <T> T analyzeWith(Function<AnalysisInput, T> operation) {
        String path = "src/main/java/neutral/Sample.java";
        ScopeManifest scope = declaredScope();
        IdentityService identities = new IdentityService();
        var snapshotKey = IdentityKeyBuilders.snapshot("neutral", "0".repeat(40),
                "1".repeat(64), "2".repeat(64));
        String snapshotId = identities.register(snapshotKey, "neutral-snapshot").value();
        var unitKey = IdentityKeyBuilders.buildUnit(snapshotId, BuildSystem.MANUAL.name(), ".");
        String unitId = identities.register(unitKey, "neutral-unit").value();
        var rootKey = IdentityKeyBuilders.sourceRoot(unitId, "src/main/java",
                SourceRole.PRODUCTION.name(), SourceOrigin.DECLARED_BUILD.name());
        String rootId = identities.register(rootKey, "neutral-root").value();
        var fileKey = IdentityKeyBuilders.sourceFile(rootId, path);
        String fileId = identities.register(fileKey, path).value();
        SourceDocument document = SourceDocument.decode(fileId,
                SOURCE.getBytes(StandardCharsets.UTF_8), "UTF-8");
        SourceRoot root = new SourceRoot(rootId, "src/main/java", SourceRole.PRODUCTION,
                SourceOrigin.DECLARED_BUILD, ScopeInclusion.INCLUDED);
        BuildUnit unit = new BuildUnit(unitId, ".", BuildSystem.MANUAL, 21, List.of(root),
                new ResolutionEnvironment("running-jdk-21", List.of(), List.of(), Map.of(),
                        Completeness.COMPLETE));
        ParseRequest parseRequest = new ParseRequest(unit, document);
        JdtFrontendProvider provider = new JdtFrontendProvider();
        var descriptor = provider.descriptor();
        ScientificConfiguration scientific = new ScientificConfiguration(
                "2.1", "m2m-id-v1", scope.checksum(), AnalysisMode.FULL,
                "DECLARED_TARGETS", "UTF-8",
                RequirementCatalog.BASELINE_P0.stream().sorted().toList(),
                RequirementCatalog.P1.stream().sorted().toList(), List.of(),
                List.of(JavaStaticSemanticsExtension.PROFILE_ID));
        RepositorySnapshotRecord snapshot = new RepositorySnapshotRecord(snapshotId,
                snapshotKey.canonicalString(), "neutral", "0".repeat(40), "1".repeat(64),
                "2".repeat(64), List.of("JPR-SCOPE-001", "JPR-BUILD-001", "JPR-DET-001"));
        SemanticEnvironmentManifest environment = new SemanticEnvironmentManifest(
                "running-jdk", "21", "neutral", List.of(), List.of(),
                List.of(document.contentHash()), List.of(),
                descriptor.implementationConfiguration().frontendArtifacts());
        AnalysisRequest request = new AnalysisRequest(snapshot.id(), scientific,
                descriptor.implementationConfiguration(), environment);
        FrontendRunContext context = new FrontendRunContext(
                new ProjectModel(List.of(unit), java.util.Set.of()), List.of(parseRequest), request,
                Map.of("parallelism", "1", "process_isolation", "test-session"));
        try (var session = provider.open(context)) {
            return operation.apply(new AnalysisInput(request, snapshot, scope,
                    new ScopeResolver().resolve(path, scope, SourceOrigin.DECLARED_BUILD),
                    unit, document, path, fileKey.canonicalString(), session));
        }
    }
}
