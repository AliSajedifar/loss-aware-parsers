package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.representation.FieldRecord;
import org.mono2micro.parser.representation.RepresentationBundle;
import org.mono2micro.parser.serialization.BundleSerializer;
import org.mono2micro.parser.validation.JsonSemanticInvariantValidator;
import org.mono2micro.parser.validation.SemanticInvariantValidator;

/**
 * Negative control 13: an included caller referencing a constructor whose declaration lives in a
 * project-excluded region.
 *
 * <p>The caller is admitted; the constructor declaration is not. The reference must keep the active
 * project-excluded terminal together with exact ownership and exact exclusion evidence, and must
 * never be promoted into the included local namespace.
 */
class ProjectExcludedConstructorControlTest {
    /**
     * The canonical declaration identity of the implicit constructor of {@code api.Target}, declared
     * in the excluded build unit {@code modules/lib} of the B02 topology. It is an exact identity,
     * never a spelling: nothing in this control selects a target by descriptor, name or arity.
     */
    private static final String EXCLUDED_CONSTRUCTOR =
            "exec:27629ca2591009d4ba8560ad86eb1e2bad382c405ed34a2ffcde3d3b6833f967";
    private static final String INCLUDED_LOCAL_TYPE_DESCRIPTOR = "api.Target";

    private static RepresentationBundle emitted;
    private static String excludedRoot;
    private static String includedRoot;

    @BeforeAll static void executeExcludedTopology() throws Exception {
        Path b02 = Path.of("..", "fixtures", "B02-missing-module").toAbsolutePath().normalize();
        emitted = new SyntheticFixtureExecutor().executeTopology(
                new SyntheticFixtureLoader().loadTopology(b02, "excluded-module")).bundle();
        excludedRoot = emitted.sourceRoots().stream()
                .filter(root -> "EXCLUDED".equals(root.inclusionState()))
                .map(root -> root.id()).findFirst().orElseThrow();
        includedRoot = emitted.sourceRoots().stream()
                .filter(root -> "INCLUDED".equals(root.inclusionState()))
                .map(root -> root.id()).findFirst().orElseThrow();
    }

    @Test void theExcludedRegionIsRepresentedWithExactExclusionEvidence() {
        assertThat(excludedRoot).isNotBlank().isNotEqualTo(includedRoot);
        assertThat(emitted.scopeDecisions())
                .filteredOn(decision -> excludedRoot.equals(decision.subjectId()))
                .isNotEmpty()
                .allSatisfy(decision -> assertThat(decision.inclusionState()).isEqualTo("EXCLUDED"));
    }

    @Test void anIncludedCallerNeverPromotesAnExcludedConstructorIntoTheLocalNamespace() {
        FieldRecord referencing = referencingRecord();
        assertThat(referencing.declaredType().target())
                .as("the producer must not emit an included local target for an excluded declaration")
                .satisfiesAnyOf(target -> assertThat(target).isNull(),
                        target -> assertThat(target).isNotInstanceOf(SymbolReference.Local.class));
        assertThat(referencing.declaredType().status())
                .isIn(ResolutionStatus.EXCLUDED, ResolutionStatus.RESOLVED_PROJECT_EXCLUDED);
        assertThat(emitted.entities()).noneSatisfy(entity ->
                assertThat(entity.id()).isEqualTo(EXCLUDED_CONSTRUCTOR));
    }

    @Test void theExactProjectExcludedConstructorTargetIsAcceptedByBothValidators()
            throws Exception {
        RepresentationBundle exact = withProjectExcludedConstructor(excludedRoot);
        FieldRecord field = referencingRecord(exact);

        assertThat(field.declaredType().status())
                .isEqualTo(ResolutionStatus.RESOLVED_PROJECT_EXCLUDED);
        assertThat(field.declaredType().target()).isInstanceOf(SymbolReference.ProjectExcluded.class)
                .isNotInstanceOf(SymbolReference.Local.class);
        var target = (SymbolReference.ProjectExcluded) field.declaredType().target();
        assertThat(target.stableId()).isEqualTo(EXCLUDED_CONSTRUCTOR);
        assertThat(target.scopeRootId()).isEqualTo(excludedRoot);

        assertThat(new SemanticInvariantValidator().validate(exact).valid()).isTrue();
        assertThat(new JsonSemanticInvariantValidator().validate(
                new BundleSerializer().readValidated(
                        new BundleSerializer().serialize(exact).bytes())).valid()).isTrue();
    }

    @Test void anExcludedConstructorAttributedToAnIncludedRootIsRejected() throws Exception {
        RepresentationBundle wrongOwner = withProjectExcludedConstructor(includedRoot);

        assertThat(new SemanticInvariantValidator().validate(wrongOwner).errors())
                .anyMatch(error -> error.contains("PROJECT_EXCLUDED root is not EXCLUDED"));

        var exactJson = new BundleSerializer().readValidated(new BundleSerializer()
                .serialize(withProjectExcludedConstructor(excludedRoot)).bytes()).deepCopy();
        for (var field : exactJson.path("fields")) {
            var target = field.path("declared_type").path("target");
            if (!target.path("scope_root_id").asText().equals(excludedRoot)) continue;
            ((com.fasterxml.jackson.databind.node.ObjectNode) target)
                    .put("scope_root_id", includedRoot);
        }
        assertThat(new JsonSemanticInvariantValidator().validate(exactJson).errors())
                .anyMatch(error -> error.contains("PROJECT_EXCLUDED root is not EXCLUDED"));
    }

    @Test void anExcludedConstructorPromotedToAnIncludedLocalTargetIsRejected() {
        FieldRecord emittedField = referencingRecord();
        var promoted = new SymbolReference.Local(
                EXCLUDED_CONSTRUCTOR, INCLUDED_LOCAL_TYPE_DESCRIPTOR);
        RepresentationBundle invalid = replaceField(emitted, emittedField, new FieldRecord(
                emittedField.entityId(), emittedField.ownerTypeId(),
                emittedField.sourceOrderOrdinal(), emittedField.declaredTypeSyntax(),
                ResolutionResult.<SymbolReference>resolved(ResolutionStatus.RESOLVED_LOCAL,
                        promoted, INCLUDED_LOCAL_TYPE_DESCRIPTOR),
                emittedField.declarationSpan(), emittedField.exactSourceSlice(),
                emittedField.origin(), emittedField.requirementRefs()));

        assertThat(new SemanticInvariantValidator().validate(invalid).valid())
                .as("an excluded declaration must never become an included local target")
                .isFalse();
    }

    private RepresentationBundle withProjectExcludedConstructor(String scopeRootId) {
        FieldRecord field = referencingRecord();
        var target = new SymbolReference.ProjectExcluded(
                EXCLUDED_CONSTRUCTOR, scopeRootId, INCLUDED_LOCAL_TYPE_DESCRIPTOR);
        var original = field.declaredType();
        return replaceField(emitted, field, new FieldRecord(field.entityId(), field.ownerTypeId(),
                field.sourceOrderOrdinal(), field.declaredTypeSyntax(),
                ResolutionResult.<SymbolReference>resolved(
                                ResolutionStatus.RESOLVED_PROJECT_EXCLUDED, target,
                                INCLUDED_LOCAL_TYPE_DESCRIPTOR)
                        .withTypeEvidence(original.declaringTypeReference(),
                                original.receiverTypeReference(),
                                original.nativeEvidenceReference()),
                field.declarationSpan(), field.exactSourceSlice(), field.origin(),
                field.requirementRefs()));
    }

    private FieldRecord referencingRecord() {
        return referencingRecord(emitted);
    }

    private FieldRecord referencingRecord(RepresentationBundle bundle) {
        return bundle.fields().stream()
                .filter(field -> INCLUDED_LOCAL_TYPE_DESCRIPTOR.equals(field.declaredTypeSyntax()))
                .findFirst().orElseThrow();
    }

    private RepresentationBundle replaceField(
            RepresentationBundle bundle, FieldRecord original, FieldRecord replacement) {
        List<FieldRecord> fields = new ArrayList<>(bundle.fields());
        fields.set(fields.indexOf(original), replacement);
        return new RepresentationBundle(bundle.analysis(), bundle.repositorySnapshots(),
                bundle.buildUnits(), bundle.sourceRoots(), bundle.scopeDecisions(),
                bundle.sourceFiles(), bundle.entities(), bundle.javaTypes(), bundle.executables(),
                fields, bundle.annotationFacts(), bundle.lexicalFacts(), bundle.commentFacts(),
                bundle.invocationSites(), bundle.relations(), bundle.diagnostics(),
                bundle.coverage(), bundle.extensions());
    }
}
