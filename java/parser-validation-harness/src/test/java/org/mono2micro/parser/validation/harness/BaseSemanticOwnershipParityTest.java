package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.representation.AnnotationFactRecord;
import org.mono2micro.parser.representation.CommentFactRecord;
import org.mono2micro.parser.representation.EntityRecord;
import org.mono2micro.parser.representation.FieldRecord;
import org.mono2micro.parser.representation.InvocationSiteRecord;
import org.mono2micro.parser.representation.LexicalFactRecord;
import org.mono2micro.parser.representation.RelationRecord;
import org.mono2micro.parser.representation.RepresentationBundle;
import org.mono2micro.parser.representation.ScopeDecisionRecord;
import org.mono2micro.parser.serialization.BundleSerializer;
import org.mono2micro.parser.validation.JsonSemanticInvariantValidator;
import org.mono2micro.parser.validation.SemanticInvariantValidator;

class BaseSemanticOwnershipParityTest {
    private static final Path B01 = Path.of("..", "fixtures", "B01-incomplete-classpath")
            .toAbsolutePath().normalize();
    private static final Path B06 = Path.of("..", "fixtures", "B06-neutral-export")
            .toAbsolutePath().normalize();

    @Test void relationTargetKindsAndDeclarationOwnersFailClosedInBothValidators() throws Exception {
        Fixture fixture = fixture(B06);
        RepresentationBundle valid = fixture.bundle();

        RelationRecord declaresType = valid.relations().stream()
                .filter(relation -> "DECLARES_TYPE".equals(relation.kind()))
                .findFirst().orElseThrow();
        EntityRecord field = valid.entities().stream()
                .filter(entity -> "FIELD".equals(entity.kind()))
                .findFirst().orElseThrow();
        RelationRecord wrongKind = relation(declaresType, declaresType.sourceId(),
                new SymbolReference.Local(field.id(), field.qualifiedName()));
        JsonNode wrongKindJson = fixture.json().deepCopy();
        ((ObjectNode) jsonRecord(wrongKindJson.path("relations"), declaresType.id())
                .path("target_reference")).put("stable_id", field.id());
        assertRejects(copyRelations(valid, replace(valid.relations(), declaresType, wrongKind)),
                wrongKindJson, "wrong entity kind");

        RelationRecord nested = valid.relations().stream()
                .filter(relation -> !"INVOKES_DECLARED".equals(relation.kind()))
                .filter(relation -> localTarget(valid, relation).ownerId() != null)
                .findFirst().orElseThrow();
        RelationRecord wrongOwner = relation(nested, valid.sourceFiles().getFirst().id(),
                nested.targetReference());
        JsonNode wrongOwnerJson = fixture.json().deepCopy();
        jsonRecord(wrongOwnerJson.path("relations"), nested.id())
                .put("source_id", valid.sourceFiles().getFirst().id());
        assertRejects(copyRelations(valid, replace(valid.relations(), nested, wrongOwner)),
                wrongOwnerJson, "source must be the target owner");

        RelationRecord topLevel = valid.relations().stream()
                .filter(relation -> "DECLARES_TYPE".equals(relation.kind()))
                .filter(relation -> localTarget(valid, relation).ownerId() == null)
                .findFirst().orElseThrow();
        RelationRecord wrongFileSource = relation(topLevel, valid.entities().getFirst().id(),
                topLevel.targetReference());
        JsonNode wrongFileSourceJson = fixture.json().deepCopy();
        jsonRecord(wrongFileSourceJson.path("relations"), topLevel.id())
                .put("source_id", valid.entities().getFirst().id());
        assertRejects(copyRelations(valid, replace(valid.relations(), topLevel, wrongFileSource)),
                wrongFileSourceJson, "source must be the target source file");
    }

    @Test void invocationCallersMustBeUniqueAdmittedExecutablesInTheirOwnFile() throws Exception {
        Fixture b06 = fixture(B06);
        InvocationSiteRecord site = b06.bundle().invocationSites().getFirst();
        EntityRecord wrongKind = b06.bundle().entities().stream()
                .filter(entity -> "TYPE".equals(entity.kind()))
                .findFirst().orElseThrow();
        InvocationSiteRecord typeCaller = site(site, wrongKind.id(), site.fileId());
        JsonNode typeCallerJson = b06.json().deepCopy();
        jsonRecord(typeCallerJson.path("invocation_sites"), site.id())
                .put("caller_id", wrongKind.id());
        assertRejects(copySites(b06.bundle(), replace(b06.bundle().invocationSites(), site, typeCaller)),
                typeCallerJson, "incompatible entity kind");

        EntityRecord caller = entity(b06.bundle(), site.callerId());
        List<EntityRecord> duplicateEntities = new ArrayList<>(b06.bundle().entities());
        duplicateEntities.add(caller);
        JsonNode duplicateCallerJson = b06.json().deepCopy();
        ((ArrayNode) duplicateCallerJson.path("entities"))
                .add(jsonRecord(duplicateCallerJson.path("entities"), caller.id()).deepCopy());
        assertRejects(copyEntities(b06.bundle(), duplicateEntities), duplicateCallerJson,
                "Invocation caller " + site.id() + " is not a unique admitted entity");

        Fixture b01 = topologyFixture(B01, "baseline");
        InvocationSiteRecord crossFileSite = b01.bundle().invocationSites().getFirst();
        EntityRecord remoteExecutable = b01.bundle().entities().stream()
                .filter(entity -> "EXECUTABLE".equals(entity.kind()))
                .filter(entity -> !entity.fileId().equals(crossFileSite.fileId()))
                .findFirst().orElseThrow();
        InvocationSiteRecord remoteCaller = site(crossFileSite, remoteExecutable.id(),
                crossFileSite.fileId());
        JsonNode remoteCallerJson = b01.json().deepCopy();
        jsonRecord(remoteCallerJson.path("invocation_sites"), crossFileSite.id())
                .put("caller_id", remoteExecutable.id());
        assertRejects(copySites(b01.bundle(),
                        replace(b01.bundle().invocationSites(), crossFileSite, remoteCaller)),
                remoteCallerJson, "is not in the fact's source file");
    }

    @Test void annotationAndLexicalTargetsMustBeUniqueAdmittedRoleCompatibleEntities() throws Exception {
        Fixture fixture = fixture(B06);
        RepresentationBundle valid = fixture.bundle();

        AnnotationFactRecord annotation = valid.annotationFacts().getFirst();
        EntityRecord annotationTarget = entity(valid, annotation.targetId());
        EntityRecord incompatibleAnnotationTarget = entity(annotationTarget, "PARAMETER");
        JsonNode incompatibleAnnotationJson = fixture.json().deepCopy();
        jsonRecord(incompatibleAnnotationJson.path("entities"), annotationTarget.id())
                .put("kind", "PARAMETER");
        assertRejects(copyEntities(valid, replace(valid.entities(), annotationTarget,
                        incompatibleAnnotationTarget)), incompatibleAnnotationJson,
                "Annotation target " + annotation.id() + " has an incompatible entity kind");

        List<EntityRecord> duplicateAnnotationEntities = new ArrayList<>(valid.entities());
        duplicateAnnotationEntities.add(annotationTarget);
        JsonNode duplicateAnnotationJson = fixture.json().deepCopy();
        ((ArrayNode) duplicateAnnotationJson.path("entities"))
                .add(jsonRecord(duplicateAnnotationJson.path("entities"), annotationTarget.id()).deepCopy());
        assertRejects(copyEntities(valid, duplicateAnnotationEntities), duplicateAnnotationJson,
                "Annotation target " + annotation.id() + " is not a unique admitted entity");

        LexicalFactRecord lexical = valid.lexicalFacts().stream()
                .filter(fact -> "FIELD".equals(fact.identifierRole()))
                .findFirst().orElseThrow();
        EntityRecord type = valid.entities().stream()
                .filter(entity -> "TYPE".equals(entity.kind()))
                .findFirst().orElseThrow();
        LexicalFactRecord incompatibleLexical = lexical(lexical, type.id(), lexical.fileId());
        JsonNode incompatibleLexicalJson = fixture.json().deepCopy();
        jsonRecord(incompatibleLexicalJson.path("lexical_facts"), lexical.id())
                .put("target_id", type.id());
        assertRejects(copyLexical(valid, replace(valid.lexicalFacts(), lexical, incompatibleLexical)),
                incompatibleLexicalJson,
                "LexicalFact target " + lexical.id() + " has an incompatible entity kind");

        EntityRecord lexicalTarget = entity(valid, lexical.targetId());
        List<EntityRecord> duplicateLexicalEntities = new ArrayList<>(valid.entities());
        duplicateLexicalEntities.add(lexicalTarget);
        JsonNode duplicateLexicalJson = fixture.json().deepCopy();
        ((ArrayNode) duplicateLexicalJson.path("entities"))
                .add(jsonRecord(duplicateLexicalJson.path("entities"), lexicalTarget.id()).deepCopy());
        assertRejects(copyEntities(valid, duplicateLexicalEntities), duplicateLexicalJson,
                "LexicalFact target " + lexical.id() + " is not a unique admitted entity");
    }

    @Test void annotationAndLexicalTargetsMustRemainInTheFactSourceFile() throws Exception {
        Fixture fixture = fixture(B06);
        RepresentationBundle valid = fixture.bundle();
        String otherFile = "file:" + "0".repeat(64);

        AnnotationFactRecord annotation = valid.annotationFacts().getFirst();
        AnnotationFactRecord remoteAnnotation = new AnnotationFactRecord(
                annotation.id(), annotation.semanticKey(), annotation.targetId(), otherFile,
                annotation.span(), annotation.exactSourceSlice(), annotation.annotationType(),
                annotation.memberValues(), annotation.requirementRefs());
        JsonNode remoteAnnotationJson = fixture.json().deepCopy();
        jsonRecord(remoteAnnotationJson.path("annotation_facts"), annotation.id())
                .put("file_id", otherFile);
        assertRejects(copyAnnotations(valid,
                        replace(valid.annotationFacts(), annotation, remoteAnnotation)),
                remoteAnnotationJson, "is not in the fact's source file");

        LexicalFactRecord lexical = valid.lexicalFacts().getFirst();
        LexicalFactRecord remoteLexical = lexical(lexical, lexical.targetId(), otherFile);
        JsonNode remoteLexicalJson = fixture.json().deepCopy();
        jsonRecord(remoteLexicalJson.path("lexical_facts"), lexical.id())
                .put("file_id", otherFile);
        assertRejects(copyLexical(valid, replace(valid.lexicalFacts(), lexical, remoteLexical)),
                remoteLexicalJson, "is not in the fact's source file");
    }

    @Test void externalReferencesRequireAttributedOriginsButRetainJavaBaseCompatibility() throws Exception {
        Fixture fixture = fixture(B06);
        assertThat(new SemanticInvariantValidator().validate(fixture.bundle()).valid()).isTrue();
        assertThat(new JsonSemanticInvariantValidator().validate(fixture.json()).valid()).isTrue();

        FieldRecord field = fixture.bundle().fields().stream()
                .filter(candidate -> candidate.declaredType().target() instanceof SymbolReference.External)
                .findFirst().orElseThrow();
        var external = (SymbolReference.External) field.declaredType().target();
        var unattributed = new SymbolReference.External(
                external.externalId(), external.descriptor(), "library");
        FieldRecord invalidField = new FieldRecord(
                field.entityId(), field.ownerTypeId(), field.sourceOrderOrdinal(),
                field.declaredTypeSyntax(), resolution(field.declaredType(), unattributed),
                field.declarationSpan(), field.exactSourceSlice(), field.origin(),
                field.requirementRefs());
        JsonNode invalidJson = fixture.json().deepCopy();
        ((ObjectNode) jsonRecord(invalidJson.path("fields"), "entity_id", field.entityId())
                .path("declared_type").path("target")).put("origin", "library");

        assertRejects(copyFields(fixture.bundle(),
                        replace(fixture.bundle().fields(), field, invalidField)),
                invalidJson, "external origin is malformed or unattributed");

        var transientTarget = new SymbolReference.External(
                external.externalId(), external.descriptor(),
                "jdt-source-binding@sha256:" + "9".repeat(64));
        FieldRecord transientField = new FieldRecord(
                field.entityId(), field.ownerTypeId(), field.sourceOrderOrdinal(),
                field.declaredTypeSyntax(), resolution(field.declaredType(), transientTarget),
                field.declarationSpan(), field.exactSourceSlice(), field.origin(),
                field.requirementRefs());
        RepresentationBundle transientBundle = copyFields(fixture.bundle(),
                replace(fixture.bundle().fields(), field, transientField));
        JsonNode transientJson = fixture.json().deepCopy();
        ((ObjectNode) jsonRecord(transientJson.path("fields"), "entity_id", field.entityId())
                .path("declared_type").path("target")).put("origin",
                transientTarget.origin());
        assertThat(SemanticInvariantValidator.beforeRunLevelLocalization()
                .validate(transientBundle).valid()).isTrue();
        assertRejects(transientBundle, transientJson,
                "external origin is malformed or unattributed");
    }

    @Test void finalScopeRequiresExactlyOneRootDecisionWhilePreLocalizationMayDeferIt()
            throws Exception {
        Fixture fixture = fixture(B06);
        ScopeDecisionRecord decision = fixture.bundle().scopeDecisions().stream()
                .filter(value -> "SOURCE_ROOT".equals(value.subjectKind()))
                .findFirst().orElseThrow();

        List<ScopeDecisionRecord> absent = fixture.bundle().scopeDecisions().stream()
                .filter(value -> value != decision).toList();
        RepresentationBundle absentBundle = copyScopeDecisions(fixture.bundle(), absent);
        JsonNode absentJson = fixture.json().deepCopy();
        removeJsonRecord(absentJson.path("scope_decisions"), decision.id());
        assertThat(SemanticInvariantValidator.beforeRunLevelLocalization()
                .validate(absentBundle).valid()).isTrue();
        assertRejects(absentBundle, absentJson,
                "SourceRoot must have exactly one SOURCE_ROOT scope decision");

        ScopeDecisionRecord duplicate = duplicateDecision(decision);
        List<ScopeDecisionRecord> duplicated = new ArrayList<>(fixture.bundle().scopeDecisions());
        duplicated.add(duplicate);
        JsonNode duplicatedJson = fixture.json().deepCopy();
        ObjectNode duplicateJson = jsonRecord(duplicatedJson.path("scope_decisions"),
                decision.id()).deepCopy();
        duplicateJson.put("id", duplicate.id());
        duplicateJson.put("semantic_key", duplicate.semanticKey());
        ((ArrayNode) duplicatedJson.path("scope_decisions")).add(duplicateJson);
        assertRejects(copyScopeDecisions(fixture.bundle(), duplicated), duplicatedJson,
                "SourceRoot must have exactly one SOURCE_ROOT scope decision");
    }

    @Test void commentAssociationStatusFileAndOwnerCoherenceAreFailClosed() throws Exception {
        Fixture fixture = fixture(B06);
        CommentFactRecord fileOwned = fixture.bundle().commentFacts().stream()
                .filter(value -> "FILE_OWNED".equals(value.associationStatus()))
                .findFirst().orElseThrow();
        CommentFactRecord invalidShape = comment(fileOwned, fileOwned.fileId(), null, null,
                List.of(), "OWNED");
        JsonNode invalidShapeJson = fixture.json().deepCopy();
        jsonRecord(invalidShapeJson.path("comment_facts"), fileOwned.id())
                .put("association_status", "OWNED");
        assertRejects(copyComments(fixture.bundle(), replace(
                        fixture.bundle().commentFacts(), fileOwned, invalidShape)),
                invalidShapeJson, "Comment association status/cardinality is invalid");

        CommentFactRecord documented = fixture.bundle().commentFacts().stream()
                .filter(value -> value.docTargetId() != null).findFirst().orElseThrow();
        String otherFile = "file:" + "0".repeat(64);
        CommentFactRecord crossFile = comment(documented, otherFile,
                documented.containmentOwnerId(), documented.docTargetId(),
                documented.adjacencyTargetIds(), documented.associationStatus());
        JsonNode crossFileJson = fixture.json().deepCopy();
        jsonRecord(crossFileJson.path("comment_facts"), documented.id())
                .put("file_id", otherFile);
        assertRejects(copyComments(fixture.bundle(), replace(
                        fixture.bundle().commentFacts(), documented, crossFile)),
                crossFileJson, "Comment association target is outside the comment source file");

        CommentFactRecord ambiguous = fixture.bundle().commentFacts().stream()
                .filter(value -> "AMBIGUOUS".equals(value.associationStatus()))
                .findFirst().orElseThrow();
        CommentFactRecord wrongOwner = comment(ambiguous, ambiguous.fileId(),
                ambiguous.containmentOwnerId(), null,
                List.of(ambiguous.containmentOwnerId()), "AMBIGUOUS");
        JsonNode wrongOwnerJson = fixture.json().deepCopy();
        ArrayNode adjacency = jsonRecord(wrongOwnerJson.path("comment_facts"), ambiguous.id())
                .putArray("adjacency_target_ids");
        adjacency.add(ambiguous.containmentOwnerId());
        assertRejects(copyComments(fixture.bundle(), replace(
                        fixture.bundle().commentFacts(), ambiguous, wrongOwner)),
                wrongOwnerJson,
                "Comment adjacency target is not directly owned by its containment owner");
    }

    private Fixture fixture(Path path) throws Exception {
        var completed = new SyntheticFixtureExecutor().execute(new SyntheticFixtureLoader().load(path));
        return new Fixture(completed.bundle(),
                new BundleSerializer().readValidated(completed.serialized().bytes()));
    }

    private Fixture topologyFixture(Path path, String variant) throws Exception {
        var completed = new SyntheticFixtureExecutor().executeTopology(
                new SyntheticFixtureLoader().loadTopology(path, variant));
        BundleSerializer serializer = new BundleSerializer();
        return new Fixture(completed.bundle(),
                serializer.readValidated(serializer.serialize(completed.bundle()).bytes()));
    }

    private void assertRejects(RepresentationBundle typed, JsonNode json, String errorFragment) {
        assertThat(new SemanticInvariantValidator().validate(typed).errors())
                .anyMatch(error -> error.contains(errorFragment));
        assertThat(new JsonSemanticInvariantValidator().validate(json).errors())
                .anyMatch(error -> error.contains(errorFragment));
    }

    private EntityRecord entity(RepresentationBundle bundle, String id) {
        return bundle.entities().stream().filter(candidate -> candidate.id().equals(id))
                .findFirst().orElseThrow();
    }

    private EntityRecord entity(EntityRecord original, String kind) {
        return new EntityRecord(original.id(), original.semanticKey(), kind, original.name(),
                original.qualifiedName(), original.signature(), original.ownerId(), original.fileId(),
                original.span(), original.exactSourceSlice(), original.origin(), original.inclusionState(),
                original.requirementRefs(), original.extensionRefs());
    }

    private EntityRecord localTarget(RepresentationBundle bundle, RelationRecord relation) {
        return entity(bundle, ((SymbolReference.Local) relation.targetReference()).stableId());
    }

    private RelationRecord relation(
            RelationRecord original, String sourceId, SymbolReference target) {
        return new RelationRecord(original.id(), original.semanticKey(), original.kind(), sourceId,
                target, original.siteId(), original.occurrenceIndex(), original.evidenceChannel(),
                original.declaredTarget(), original.requirementRefs());
    }

    private InvocationSiteRecord site(InvocationSiteRecord original, String callerId, String fileId) {
        return new InvocationSiteRecord(original.id(), original.semanticKey(), callerId, fileId,
                original.kind(), original.lexicalName(), original.lexicalDescriptor(), original.span(),
                original.exactSourceSlice(), original.receiverSourceSlice(), original.argumentCount(),
                original.receiverStaticTypeReference(), original.declaredTarget(), original.requirementRefs());
    }

    private LexicalFactRecord lexical(LexicalFactRecord original, String targetId, String fileId) {
        return new LexicalFactRecord(original.id(), original.semanticKey(), targetId, fileId,
                original.span(), original.exactSourceSlice(), original.identifierRole(),
                original.rawText(), original.requirementRefs());
    }

    private ResolutionResult<SymbolReference> resolution(
            ResolutionResult<SymbolReference> original, SymbolReference target) {
        return new ResolutionResult<>(original.requested(), original.attempted(), original.status(),
                target, original.candidates(), original.descriptor(), original.causeCode(),
                original.diagnosticIds(), original.declaringTypeReference(),
                original.receiverTypeReference(), original.nativeEvidenceReference());
    }

    private CommentFactRecord comment(
            CommentFactRecord original, String fileId, String containmentOwnerId,
            String docTargetId, List<String> adjacencyTargetIds, String associationStatus) {
        return new CommentFactRecord(original.id(), original.semanticKey(), fileId,
                original.span(), original.exactSourceSlice(), original.rawText(),
                original.commentKind(), containmentOwnerId, docTargetId, adjacencyTargetIds,
                associationStatus, original.requirementRefs());
    }

    private ScopeDecisionRecord duplicateDecision(ScopeDecisionRecord original) {
        String semanticKey = original.semanticKey() + "|duplicate=4:true";
        String scheme = semanticKey.substring(0, semanticKey.indexOf('|'));
        String prefix = original.id().substring(0, original.id().indexOf(':'));
        String id = prefix + ":" + Hashing.sha256Hex(
                "identity-scheme=" + scheme + "\n" + semanticKey);
        return new ScopeDecisionRecord(id, semanticKey, original.subjectId(),
                original.subjectKind(), original.path(), original.inclusionState(),
                original.sourceSetRole(), original.origin(), original.componentRole(),
                original.reason(), original.evidenceRefs(), original.requirementRefs());
    }

    private void removeJsonRecord(JsonNode records, String id) {
        ArrayNode array = (ArrayNode) records;
        for (int index = 0; index < array.size(); index++) {
            if (id.equals(array.get(index).path("id").asText())) {
                array.remove(index);
                return;
            }
        }
        throw new AssertionError("Missing JSON record id=" + id);
    }

    private ObjectNode jsonRecord(JsonNode records, String id) {
        return jsonRecord(records, "id", id);
    }

    private ObjectNode jsonRecord(JsonNode records, String field, String value) {
        for (JsonNode record : records)
            if (value.equals(record.path(field).asText())) return (ObjectNode) record;
        throw new AssertionError("Missing JSON record " + field + "=" + value);
    }

    private <T> List<T> replace(List<T> records, T original, T replacement) {
        List<T> result = new ArrayList<>(records);
        result.set(result.indexOf(original), replacement);
        return result;
    }

    private RepresentationBundle copyEntities(
            RepresentationBundle bundle, List<EntityRecord> entities) {
        return new RepresentationBundle(bundle.analysis(), bundle.repositorySnapshots(), bundle.buildUnits(),
                bundle.sourceRoots(), bundle.scopeDecisions(), bundle.sourceFiles(), entities,
                bundle.javaTypes(), bundle.executables(), bundle.fields(), bundle.annotationFacts(),
                bundle.lexicalFacts(), bundle.commentFacts(), bundle.invocationSites(), bundle.relations(),
                bundle.diagnostics(), bundle.coverage(), bundle.extensions());
    }

    private RepresentationBundle copyAnnotations(
            RepresentationBundle bundle, List<AnnotationFactRecord> annotations) {
        return new RepresentationBundle(bundle.analysis(), bundle.repositorySnapshots(), bundle.buildUnits(),
                bundle.sourceRoots(), bundle.scopeDecisions(), bundle.sourceFiles(), bundle.entities(),
                bundle.javaTypes(), bundle.executables(), bundle.fields(), annotations,
                bundle.lexicalFacts(), bundle.commentFacts(), bundle.invocationSites(), bundle.relations(),
                bundle.diagnostics(), bundle.coverage(), bundle.extensions());
    }

    private RepresentationBundle copyLexical(
            RepresentationBundle bundle, List<LexicalFactRecord> lexicalFacts) {
        return new RepresentationBundle(bundle.analysis(), bundle.repositorySnapshots(), bundle.buildUnits(),
                bundle.sourceRoots(), bundle.scopeDecisions(), bundle.sourceFiles(), bundle.entities(),
                bundle.javaTypes(), bundle.executables(), bundle.fields(), bundle.annotationFacts(),
                lexicalFacts, bundle.commentFacts(), bundle.invocationSites(), bundle.relations(),
                bundle.diagnostics(), bundle.coverage(), bundle.extensions());
    }

    private RepresentationBundle copySites(
            RepresentationBundle bundle, List<InvocationSiteRecord> sites) {
        return new RepresentationBundle(bundle.analysis(), bundle.repositorySnapshots(), bundle.buildUnits(),
                bundle.sourceRoots(), bundle.scopeDecisions(), bundle.sourceFiles(), bundle.entities(),
                bundle.javaTypes(), bundle.executables(), bundle.fields(), bundle.annotationFacts(),
                bundle.lexicalFacts(), bundle.commentFacts(), sites, bundle.relations(),
                bundle.diagnostics(), bundle.coverage(), bundle.extensions());
    }

    private RepresentationBundle copyRelations(
            RepresentationBundle bundle, List<RelationRecord> relations) {
        return new RepresentationBundle(bundle.analysis(), bundle.repositorySnapshots(), bundle.buildUnits(),
                bundle.sourceRoots(), bundle.scopeDecisions(), bundle.sourceFiles(), bundle.entities(),
                bundle.javaTypes(), bundle.executables(), bundle.fields(), bundle.annotationFacts(),
                bundle.lexicalFacts(), bundle.commentFacts(), bundle.invocationSites(), relations,
                bundle.diagnostics(), bundle.coverage(), bundle.extensions());
    }

    private RepresentationBundle copyFields(
            RepresentationBundle bundle, List<FieldRecord> fields) {
        return new RepresentationBundle(bundle.analysis(), bundle.repositorySnapshots(), bundle.buildUnits(),
                bundle.sourceRoots(), bundle.scopeDecisions(), bundle.sourceFiles(), bundle.entities(),
                bundle.javaTypes(), bundle.executables(), fields, bundle.annotationFacts(),
                bundle.lexicalFacts(), bundle.commentFacts(), bundle.invocationSites(), bundle.relations(),
                bundle.diagnostics(), bundle.coverage(), bundle.extensions());
    }

    private RepresentationBundle copyScopeDecisions(
            RepresentationBundle bundle, List<ScopeDecisionRecord> decisions) {
        return new RepresentationBundle(bundle.analysis(), bundle.repositorySnapshots(), bundle.buildUnits(),
                bundle.sourceRoots(), decisions, bundle.sourceFiles(), bundle.entities(),
                bundle.javaTypes(), bundle.executables(), bundle.fields(), bundle.annotationFacts(),
                bundle.lexicalFacts(), bundle.commentFacts(), bundle.invocationSites(), bundle.relations(),
                bundle.diagnostics(), bundle.coverage(), bundle.extensions());
    }

    private RepresentationBundle copyComments(
            RepresentationBundle bundle, List<CommentFactRecord> comments) {
        return new RepresentationBundle(bundle.analysis(), bundle.repositorySnapshots(), bundle.buildUnits(),
                bundle.sourceRoots(), bundle.scopeDecisions(), bundle.sourceFiles(), bundle.entities(),
                bundle.javaTypes(), bundle.executables(), bundle.fields(), bundle.annotationFacts(),
                bundle.lexicalFacts(), comments, bundle.invocationSites(), bundle.relations(),
                bundle.diagnostics(), bundle.coverage(), bundle.extensions());
    }

    private record Fixture(RepresentationBundle bundle, JsonNode json) { }
}
