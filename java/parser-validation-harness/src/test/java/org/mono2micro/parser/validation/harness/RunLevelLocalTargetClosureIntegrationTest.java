package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.representation.AnnotationFactRecord;
import org.mono2micro.parser.representation.AnnotationValueRecord;
import org.mono2micro.parser.representation.ClassLiteralAnnotationValue;
import org.mono2micro.parser.representation.FieldRecord;
import org.mono2micro.parser.representation.RepresentationBundle;
import org.mono2micro.parser.serialization.BundleSerializer;
import org.mono2micro.parser.validation.JsonSemanticInvariantValidator;
import org.mono2micro.parser.validation.SemanticInvariantValidator;

/** Final-bundle invariants after localization became an opaque orchestration boundary. */
class RunLevelLocalTargetClosureIntegrationTest {
    private static final Path REPOSITORY = Path.of("..").toAbsolutePath().normalize();
    private static RepresentationBundle valid;
    private static RepresentationBundle annotations;

    @BeforeAll static void executeNeutralFixtures() throws Exception {
        valid = new SyntheticFixtureExecutor().execute(new SyntheticFixtureLoader().loadVariant(
                REPOSITORY.resolve("fixtures/B01-incomplete-classpath"), "baseline")).bundle();
        annotations = new SyntheticFixtureExecutor().execute(new SyntheticFixtureLoader().loadVariant(
                REPOSITORY.resolve("fixtures/B05-annotations"), "semantically-resolved")).bundle();
    }

    @Test void finalizedBundlesRetainTypedJsonAndCoverageParity() throws Exception {
        assertValidInBothRepresentations(valid);
        assertValidInBothRepresentations(annotations);
        assertThat(valid.coverage().observedCandidates()).isEqualTo(valid.coverage().terminalCandidates());
        assertThat(annotations.coverage().observedCandidates())
                .isEqualTo(annotations.coverage().terminalCandidates());
    }

    @Test void typedAndJsonValidatorsRejectBaseResolutionTargetDescriptorDisagreement()
            throws Exception {
        FieldRecord original = localField();
        ResolutionResult<SymbolReference> resolution = original.declaredType();
        SymbolReference.Local canonical = (SymbolReference.Local) resolution.target();
        SymbolReference.Local conflictingTarget = new SymbolReference.Local(
                canonical.stableId(), "mutated.Type");
        ResolutionResult<SymbolReference> conflicting = new ResolutionResult<>(
                resolution.requested(), resolution.attempted(), resolution.status(),
                conflictingTarget, resolution.candidates(), resolution.descriptor(),
                resolution.causeCode(), resolution.diagnosticIds(),
                resolution.declaringTypeReference(), resolution.receiverTypeReference(),
                resolution.nativeEvidenceReference());
        RepresentationBundle invalidTyped = replaceField(
                annotations, original, fieldWithResolution(original, conflicting));

        assertThat(new SemanticInvariantValidator().validate(invalidTyped).errors())
                .anyMatch(error -> error.contains(
                        "resolution descriptor disagrees with its target descriptor"));

        var invalidJson = new BundleSerializer().readValidated(
                new BundleSerializer().serialize(annotations).bytes()).deepCopy();
        for (var field : invalidJson.path("fields")) {
            if (!original.entityId().equals(field.path("entity_id").asText())) continue;
            ((com.fasterxml.jackson.databind.node.ObjectNode) field.path("declared_type").path("target"))
                    .put("descriptor", "mutated.Type");
        }
        assertThat(new JsonSemanticInvariantValidator().validate(invalidJson).errors())
                .anyMatch(error -> error.contains(
                        "resolution descriptor disagrees with its target descriptor"));
    }

    @Test void typedAndJsonValidatorsRetainDescriptorStrictnessForTypedAnnotationValues()
            throws Exception {
        AnnotationFactRecord fact = annotations.annotationFacts().stream()
                .filter(value -> value.memberValues().stream()
                        .anyMatch(member -> member.normalizedValue()
                                instanceof ClassLiteralAnnotationValue))
                .findFirst().orElseThrow();
        AnnotationValueRecord original = fact.memberValues().stream()
                .filter(value -> value.normalizedValue() instanceof ClassLiteralAnnotationValue)
                .findFirst().orElseThrow();
        SymbolReference.External canonical = (SymbolReference.External) original.resolution().target();
        SymbolReference.External conflicting = new SymbolReference.External(
                canonical.externalId(), "mutated.Type", canonical.origin());
        ResolutionResult<SymbolReference> resolution = original.resolution();
        ResolutionResult<SymbolReference> conflictingResolution = new ResolutionResult<>(
                resolution.requested(), resolution.attempted(), resolution.status(),
                conflicting, resolution.candidates(), resolution.descriptor(),
                resolution.causeCode(), resolution.diagnosticIds(),
                resolution.declaringTypeReference(), resolution.receiverTypeReference(),
                resolution.nativeEvidenceReference());
        AnnotationValueRecord replacement = new AnnotationValueRecord(
                original.memberName(), original.valueKind(), original.rawExpression(),
                new ClassLiteralAnnotationValue(conflicting), original.origin(), conflictingResolution);
        RepresentationBundle invalidTyped = replaceAnnotationValue(
                annotations, fact, original, replacement);

        assertThat(new SemanticInvariantValidator().validate(invalidTyped).errors())
                .anyMatch(error -> error.contains(
                        "resolution descriptor disagrees with its target descriptor"))
                .noneMatch(error -> error.contains(
                        "normalized value disagrees with its resolution target"));

        var invalidJson = new BundleSerializer().readValidated(
                new BundleSerializer().serialize(annotations).bytes()).deepCopy();
        for (var annotation : invalidJson.path("annotation_facts")) {
            if (!fact.id().equals(annotation.path("id").asText())) continue;
            for (var member : annotation.path("member_values")) {
                if (!original.memberName().equals(member.path("member_name").asText())) continue;
                ((com.fasterxml.jackson.databind.node.ObjectNode) member.path("resolution").path("target"))
                        .put("descriptor", "mutated.Type");
                ((com.fasterxml.jackson.databind.node.ObjectNode) member.path("normalized_value")
                        .path("type_reference")).put("descriptor", "mutated.Type");
            }
        }
        assertThat(new JsonSemanticInvariantValidator().validate(invalidJson).errors())
                .anyMatch(error -> error.contains(
                        "resolution descriptor disagrees with its target descriptor"))
                .noneMatch(error -> error.contains(
                        "normalized value disagrees with its resolution target"));
    }

    private void assertValidInBothRepresentations(RepresentationBundle bundle) throws Exception {
        assertThat(new SemanticInvariantValidator().validate(bundle).valid()).isTrue();
        var json = new BundleSerializer().readValidated(
                new BundleSerializer().serialize(bundle).bytes());
        assertThat(new JsonSemanticInvariantValidator().validate(json).valid()).isTrue();
    }

    /**
     * One admitted field whose declared type is an exactly registered local target.
     *
     * <p>B05 pins its local declared types by canonical stable identity, so the control operates on
     * evidence that is exact by construction. B01 deliberately carries an external declared type
     * and, since descriptor-spelled local promotion was withdrawn, has no local field at all; it is
     * therefore not a source of local-target evidence for this control.
     */
    private FieldRecord localField() {
        return annotations.fields().stream()
                .filter(value -> value.declaredType().target() instanceof SymbolReference.Local)
                .findFirst().orElseThrow();
    }

    private FieldRecord fieldWithResolution(
            FieldRecord original, ResolutionResult<SymbolReference> resolution) {
        return new FieldRecord(original.entityId(), original.ownerTypeId(),
                original.sourceOrderOrdinal(), original.declaredTypeSyntax(), resolution,
                original.declarationSpan(), original.exactSourceSlice(), original.origin(),
                original.requirementRefs());
    }

    private RepresentationBundle replaceAnnotationValue(
            RepresentationBundle bundle, AnnotationFactRecord originalFact,
            AnnotationValueRecord originalValue, AnnotationValueRecord replacement) {
        List<AnnotationValueRecord> values = new ArrayList<>(originalFact.memberValues());
        values.set(values.indexOf(originalValue), replacement);
        AnnotationFactRecord replacementFact = new AnnotationFactRecord(
                originalFact.id(), originalFact.semanticKey(), originalFact.targetId(),
                originalFact.fileId(), originalFact.span(), originalFact.exactSourceSlice(),
                originalFact.annotationType(), values, originalFact.requirementRefs());
        List<AnnotationFactRecord> facts = new ArrayList<>(bundle.annotationFacts());
        facts.set(facts.indexOf(originalFact), replacementFact);
        return new RepresentationBundle(bundle.analysis(), bundle.repositorySnapshots(), bundle.buildUnits(),
                bundle.sourceRoots(), bundle.scopeDecisions(), bundle.sourceFiles(), bundle.entities(),
                bundle.javaTypes(), bundle.executables(), bundle.fields(), facts,
                bundle.lexicalFacts(), bundle.commentFacts(), bundle.invocationSites(), bundle.relations(),
                bundle.diagnostics(), bundle.coverage(), bundle.extensions());
    }

    private RepresentationBundle replaceField(
            RepresentationBundle bundle, FieldRecord original, FieldRecord replacement) {
        List<FieldRecord> fields = new ArrayList<>(bundle.fields());
        fields.set(fields.indexOf(original), replacement);
        return new RepresentationBundle(bundle.analysis(), bundle.repositorySnapshots(), bundle.buildUnits(),
                bundle.sourceRoots(), bundle.scopeDecisions(), bundle.sourceFiles(), bundle.entities(),
                bundle.javaTypes(), bundle.executables(), fields, bundle.annotationFacts(),
                bundle.lexicalFacts(), bundle.commentFacts(), bundle.invocationSites(), bundle.relations(),
                bundle.diagnostics(), bundle.coverage(), bundle.extensions());
    }
}
