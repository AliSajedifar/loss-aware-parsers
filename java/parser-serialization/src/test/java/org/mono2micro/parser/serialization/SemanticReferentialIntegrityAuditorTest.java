package org.mono2micro.parser.serialization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.resolution.FlatResolutionTargetCodec;
import org.mono2micro.parser.contract.resolution.SymbolReference;

class SemanticReferentialIntegrityAuditorTest {
    private static final String ANALYSIS = "analysis:" + "a".repeat(64);
    private static final String SNAPSHOT = "snapshot:" + "b".repeat(64);
    private static final String UNIT = "unit:" + "c".repeat(64);
    private static final String ROOT = "root:" + "d".repeat(64);
    private static final String SCOPE = "scope:" + "e".repeat(64);
    private static final String ROOT_SCOPE = "scope:" + "a".repeat(64);
    private static final String FILE = "file:" + "f".repeat(64);
    private static final String TYPE = "type:" + "1".repeat(64);
    private static final String NESTED_TYPE = "type:" + "2".repeat(64);
    private static final String OTHER_TYPE = "type:" + "3".repeat(64);
    private static final String EXECUTABLE = "executable:" + "4".repeat(64);
    private static final String CALLEE = "executable:" + "5".repeat(64);
    private static final String FIELD = "field:" + "6".repeat(64);
    private static final String ENUM_CONSTANT = "field:" + "7".repeat(64);
    private static final String ANNOTATION = "annotation:" + "8".repeat(64);
    private static final String LEXICAL = "lexical:" + "9".repeat(64);
    private static final String SITE = "site:" + "a".repeat(64);
    private static final String FILE_TWO = "file:" + "0".repeat(64);
    private static final String SCOPE_TWO = "scope:" + "0".repeat(64);
    private static final String EXTENSION = "extension:" + "2".repeat(64);
    private static final String DECLARATION = "extension:" + "3".repeat(64);
    private static final String RELATION = "extension:" + "4".repeat(64);
    private static final String EXCLUDED_ROOT = "root:" + "5".repeat(64);
    private static final String EXCLUDED_SCOPE = "scope:" + "6".repeat(64);
    private static final String EXCLUDED_TARGET = "type:" + "8".repeat(64);
    private static final String EXTERNAL_TARGET = "external:" + "8".repeat(64);
    private static final String EXTERNAL_ORIGIN =
            "maven:sample:library:1@sha256:" + "7".repeat(64);
    private static final String SIBLING_ORIGIN =
            "maven:sample:sibling:1@sha256:" + "6".repeat(64);

    private final ObjectMapper json = new ObjectMapper();
    private final CanonicalJsonWriter canonical = new CanonicalJsonWriter();
    private final SemanticReferentialIntegrityAuditor auditor =
            new SemanticReferentialIntegrityAuditor();

    private Path temporary;

    @BeforeEach void createScopedTestDirectory() throws Exception {
        Path working = Path.of("").toAbsolutePath().normalize();
        Path module = Files.isDirectory(working.resolve("parser-serialization"))
                ? working.resolve("parser-serialization") : working;
        temporary = Files.createDirectories(module.resolve(
                "target/referential-integrity-test/fixture-" + System.nanoTime()));
    }

    @AfterEach void removeScopedTestDirectory() throws Exception {
        if (temporary == null || !Files.exists(temporary)) return;
        try (var paths = Files.walk(temporary)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                path.toFile().setWritable(true);
                Files.deleteIfExists(path);
            }
        }
    }

    @Test void declarationNamesAreRequiredEvenWhenOtherLinksAreValid() throws Exception {
        assertThat(audit(root -> { }, "valid-name").passed()).isTrue();
        assertThatThrownBy(() -> audit(root -> declaration(root).remove("name"), "missing-name"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("name is required");
        assertThatThrownBy(() -> audit(root -> declaration(root).put("name", "   "), "blank-name"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("name is required");
    }

    @Test void distinguishesRawValidAndUsableLocalEvidence() throws Exception {
        Fixture fixture = fixture(root -> { });

        SemanticReferentialIntegrityReport report = auditor.audit(
                fixture.canonical(), fixture.projection(), "semantic-execution-1");

        assertThat(report.passed()).as(report.failureCounts().toString()).isTrue();
        assertThat(report.rawResolutionStatusCounts().get("RESOLVED_LOCAL")).isEqualTo(1);
        assertThat(report.rawResolvedLocalOccurrences()).isEqualTo(1);
        assertThat(report.referentiallyValidLocalOccurrences()).isEqualTo(1);
        assertThat(report.usableLocalOccurrences()).isEqualTo(1);
        assertThat(report.invalidLocalOccurrences()).isZero();
        assertThat(report.rawResolutionStatusCountsByFamily()
                .get("extension.static.structural_relation").get("RESOLVED_LOCAL"))
                .isEqualTo(1);
        assertThat(report.validGovernedReferenceOccurrences())
                .isEqualTo(report.governedReferenceOccurrences());
    }

    @Test void structuralRelationMayUseItsCanonicalBaseDeclarationIdentity() throws Exception {
        SemanticReferentialIntegrityReport report = audit(root ->
                structural(root).put("source_declaration_id", TYPE),
                "base-declaration-source");

        assertThat(report.failureCounts().get("missing_target")).isZero();
        assertThat(report.passed()).as(report.failureCounts().toString()).isTrue();
    }

    @Test void danglingResolvedLocalTargetPreservesRawCountButFailsClosed() throws Exception {
        String missing = "type:" + "9".repeat(64);
        Fixture fixture = fixture(root -> structural(root).put("resolved_target", missing));

        SemanticReferentialIntegrityReport report = auditor.audit(
                fixture.canonical(), fixture.projection(), "semantic-execution-2");

        assertThat(report.passed()).isFalse();
        assertThat(report.rawResolvedLocalOccurrences()).isEqualTo(1);
        assertThat(report.referentiallyValidLocalOccurrences()).isZero();
        assertThat(report.usableLocalOccurrences()).isZero();
        assertThat(report.invalidLocalOccurrences()).isEqualTo(1);
        assertThat(report.invalidLocalDistinctTargetCount()).isEqualTo(1);
        assertThat(report.failureCounts().get("missing_target")).isPositive();
    }

    @Test void wrongKindWrongScopeAndDuplicateIdentityMutationsFailClosed() throws Exception {
        SemanticReferentialIntegrityReport wrongKind = audit(root ->
                entity(root).put("kind", "FIELD"), "wrong-kind");
        assertThat(wrongKind.failureCounts().get("wrong_target_kind")).isPositive();
        assertThat(wrongKind.usableLocalOccurrences()).isZero();

        SemanticReferentialIntegrityReport wrongScope = audit(root ->
                entity(root).put("inclusion_state", "EXCLUDED"), "wrong-scope");
        assertThat(wrongScope.failureCounts().get("wrong_scope")).isPositive();
        assertThat(wrongScope.usableLocalOccurrences()).isZero();

        SemanticReferentialIntegrityReport duplicate = audit(root ->
                ((ArrayNode) root.path("entities")).add(entity(root).deepCopy()), "duplicate");
        assertThat(duplicate.failureCounts().get("duplicate_identity")).isPositive();
        assertThat(duplicate.failureCounts().get("nonunique_target")).isPositive();
        assertThat(duplicate.referentiallyValidLocalOccurrences()).isZero();
    }

    @Test void statusTargetCardinalityMutationFailsClosed() throws Exception {
        SemanticReferentialIntegrityReport report = audit(root ->
                structural(root).remove("resolved_target"), "cardinality");

        assertThat(report.rawResolvedLocalOccurrences()).isEqualTo(1);
        assertThat(report.failureCounts().get("status_target_cardinality")).isPositive();
        assertThat(report.referentiallyValidLocalOccurrences()).isZero();
        assertThat(report.usableLocalOccurrences()).isZero();
    }

    @Test void flatIncompleteStatusesEnforceSingularTargetSemantics() throws Exception {
        SemanticReferentialIntegrityReport partialWithoutTarget = audit(root -> {
            ObjectNode relation = structural(root);
            relation.put("resolution_status", "RECOVERED_PARTIAL");
            relation.remove("resolved_target");
            relation.put("terminal", "UNRESOLVED_TERMINAL");
        }, "partial-without-target");
        assertThat(partialWithoutTarget.passed()).isTrue();

        SemanticReferentialIntegrityReport partialWithVerifiedTarget = audit(root -> {
            addExcludedRootEvidence(root, "EXCLUDED", "EXCLUDED");
            ObjectNode relation = structural(root);
            relation.put("resolution_status", "RECOVERED_PARTIAL");
            relation.put("resolved_target", FlatResolutionTargetCodec.encodeProjectExcluded(
                    new SymbolReference.ProjectExcluded(
                            EXCLUDED_TARGET, EXCLUDED_ROOT, "excluded.api.Target")));
            relation.put("terminal", "UNRESOLVED_TERMINAL");
        }, "partial-with-verified-target");
        assertThat(partialWithVerifiedTarget.passed()).isTrue();

        SemanticReferentialIntegrityReport partialWithUnverifiedScope = audit(root -> {
            addExcludedRootEvidence(root, "INCLUDED", "EXCLUDED");
            ObjectNode relation = structural(root);
            relation.put("resolution_status", "RECOVERED_PARTIAL");
            relation.put("resolved_target", FlatResolutionTargetCodec.encodeProjectExcluded(
                    new SymbolReference.ProjectExcluded(
                            EXCLUDED_TARGET, EXCLUDED_ROOT, "excluded.api.Target")));
            relation.put("terminal", "UNRESOLVED_TERMINAL");
        }, "partial-with-unverified-scope");
        assertThat(partialWithUnverifiedScope.failureCounts().get("wrong_scope")).isPositive();
        assertThat(partialWithUnverifiedScope.passed()).isFalse();

        SemanticReferentialIntegrityReport partialWithWrongKind = audit(root -> {
            addExcludedRootEvidence(root, "EXCLUDED", "EXCLUDED");
            ObjectNode relation = structural(root);
            relation.put("resolution_status", "RECOVERED_PARTIAL");
            relation.put("resolved_target", FlatResolutionTargetCodec.encodeProjectExcluded(
                    new SymbolReference.ProjectExcluded(
                            "field:" + "9".repeat(64), EXCLUDED_ROOT,
                            "excluded.api.Target")));
            relation.put("terminal", "UNRESOLVED_TERMINAL");
        }, "partial-with-wrong-kind");
        assertThat(partialWithWrongKind.failureCounts().get("wrong_target_kind"))
                .isPositive();
        assertThat(partialWithWrongKind.passed()).isFalse();

        SemanticReferentialIntegrityReport malformedPartial = audit(root -> {
            ObjectNode relation = structural(root);
            relation.put("resolution_status", "RECOVERED_PARTIAL");
            relation.put("resolved_target", "not-a-canonical-target");
            relation.put("terminal", "UNRESOLVED_TERMINAL");
        }, "partial-malformed-target");
        assertThat(malformedPartial.failureCounts().get("reference_tag_status_mismatch"))
                .isPositive();
        assertThat(malformedPartial.passed()).isFalse();

        SemanticReferentialIntegrityReport ambiguousWithTarget = audit(root -> {
            ObjectNode relation = structural(root);
            relation.put("resolution_status", "AMBIGUOUS");
            relation.put("terminal", "AMBIGUOUS_TERMINAL");
        }, "ambiguous-with-target");
        assertThat(ambiguousWithTarget.failureCounts().get("status_target_cardinality"))
                .isPositive();
        assertThat(ambiguousWithTarget.passed()).isFalse();

        SemanticReferentialIntegrityReport ambiguousWithoutTarget = audit(root -> {
            ObjectNode relation = structural(root);
            relation.put("resolution_status", "AMBIGUOUS");
            relation.remove("resolved_target");
            relation.put("terminal", "AMBIGUOUS_TERMINAL");
        }, "ambiguous-without-target");
        assertThat(ambiguousWithoutTarget.passed()).isTrue();
    }

    @Test void extensionDeclarationDetailsCloseToExpectedBaseKindAndOwner()
            throws Exception {
        SemanticReferentialIntegrityReport valid = audit(root -> {
            ObjectNode declaration = declaration(root);
            declaration.put("kind", "TYPE_DETAIL");
            declaration.put("base_entity_id", TYPE);
            declaration.remove("owner_id");
        }, "declaration-base-valid");
        assertThat(valid.passed()).isTrue();

        SemanticReferentialIntegrityReport missingBase = audit(root -> {
            ObjectNode declaration = declaration(root);
            declaration.put("kind", "TYPE_DETAIL");
            declaration.remove("base_entity_id");
            declaration.remove("owner_id");
        }, "declaration-base-missing");
        assertThat(missingBase.failureCounts().get("missing_target")).isPositive();
        assertThat(missingBase.passed()).isFalse();

        SemanticReferentialIntegrityReport wrongKind = audit(root -> {
            ObjectNode declaration = declaration(root);
            declaration.put("kind", "FIELD_DETAIL");
            declaration.put("base_entity_id", TYPE);
            declaration.remove("owner_id");
        }, "declaration-base-wrong-kind");
        assertThat(wrongKind.failureCounts().get("wrong_target_kind")).isPositive();
        assertThat(wrongKind.passed()).isFalse();

        SemanticReferentialIntegrityReport wrongOwner = audit(root -> {
            ObjectNode declaration = declaration(root);
            declaration.put("kind", "TYPE_DETAIL");
            declaration.put("base_entity_id", TYPE);
            declaration.put("owner_id", TYPE);
        }, "declaration-base-wrong-owner");
        assertThat(wrongOwner.failureCounts().get("wrong_owner")).isPositive();
        assertThat(wrongOwner.passed()).isFalse();
    }

    @Test void flatProjectExcludedRequiresEncodedExcludedRootAndExactScopeDecision()
            throws Exception {
        SemanticReferentialIntegrityReport valid = audit(root -> {
            addExcludedRootEvidence(root, "EXCLUDED", "EXCLUDED");
            ObjectNode relation = structural(root);
            relation.put("resolution_status", "RESOLVED_PROJECT_EXCLUDED");
            relation.put("resolved_target", FlatResolutionTargetCodec.encodeProjectExcluded(
                    new SymbolReference.ProjectExcluded(
                            EXCLUDED_TARGET, EXCLUDED_ROOT, "excluded.api.Target")));
            relation.put("terminal", "EXTERNAL_TERMINAL");
        }, "flat-project-excluded-valid");

        assertThat(valid.rawResolutionStatusCounts().get("RESOLVED_PROJECT_EXCLUDED"))
                .isEqualTo(1);
        assertThat(valid.passed()).isTrue();

        SemanticReferentialIntegrityReport legacyBare = audit(root -> {
            addExcludedRootEvidence(root, "EXCLUDED", "EXCLUDED");
            ObjectNode relation = structural(root);
            relation.put("resolution_status", "RESOLVED_PROJECT_EXCLUDED");
            relation.put("resolved_target", EXCLUDED_TARGET);
            relation.put("terminal", "EXTERNAL_TERMINAL");
        }, "flat-project-excluded-legacy-bare");
        assertThat(legacyBare.failureCounts().get("wrong_scope")).isPositive();
        assertThat(legacyBare.passed()).isFalse();

        SemanticReferentialIntegrityReport includedRoot = audit(root -> {
            addExcludedRootEvidence(root, "INCLUDED", "EXCLUDED");
            ObjectNode relation = structural(root);
            relation.put("resolution_status", "RESOLVED_PROJECT_EXCLUDED");
            relation.put("resolved_target", FlatResolutionTargetCodec.encodeProjectExcluded(
                    new SymbolReference.ProjectExcluded(
                            EXCLUDED_TARGET, EXCLUDED_ROOT, "excluded.api.Target")));
            relation.put("terminal", "EXTERNAL_TERMINAL");
        }, "flat-project-excluded-included-root");
        assertThat(includedRoot.failureCounts().get("wrong_scope")).isPositive();
        assertThat(includedRoot.passed()).isFalse();

        SemanticReferentialIntegrityReport nonExcludedDecision = audit(root -> {
            addExcludedRootEvidence(root, "EXCLUDED", "INCLUDED");
            ObjectNode relation = structural(root);
            relation.put("resolution_status", "RESOLVED_PROJECT_EXCLUDED");
            relation.put("resolved_target", FlatResolutionTargetCodec.encodeProjectExcluded(
                    new SymbolReference.ProjectExcluded(
                            EXCLUDED_TARGET, EXCLUDED_ROOT, "excluded.api.Target")));
            relation.put("terminal", "EXTERNAL_TERMINAL");
        }, "flat-project-excluded-included-decision");
        assertThat(nonExcludedDecision.failureCounts().get("wrong_scope")).isPositive();
        assertThat(nonExcludedDecision.passed()).isFalse();

        SemanticReferentialIntegrityReport wrongKind = audit(root -> {
            addExcludedRootEvidence(root, "EXCLUDED", "EXCLUDED");
            ObjectNode relation = structural(root);
            relation.put("resolution_status", "RESOLVED_PROJECT_EXCLUDED");
            relation.put("resolved_target", FlatResolutionTargetCodec.encodeProjectExcluded(
                    new SymbolReference.ProjectExcluded(
                            "field:" + "9".repeat(64), EXCLUDED_ROOT,
                            "excluded.api.Target")));
            relation.put("terminal", "EXTERNAL_TERMINAL");
        }, "flat-project-excluded-wrong-kind");
        assertThat(wrongKind.failureCounts().get("wrong_target_kind")).isPositive();
        assertThat(wrongKind.passed()).isFalse();
    }

    @Test void flatExternalRequiresCanonicalIdentityDescriptorAndAttributedOrigin()
            throws Exception {
        SemanticReferentialIntegrityReport valid = audit(root -> {
            ObjectNode relation = structural(root);
            relation.put("resolution_status", "RESOLVED_EXTERNAL");
            relation.put("resolved_target", FlatResolutionTargetCodec.encodeExternal(
                    new SymbolReference.External(
                            EXTERNAL_TARGET, "sample.Library", EXTERNAL_ORIGIN)));
            relation.put("terminal", "EXTERNAL_TERMINAL");
        }, "flat-external-valid");
        assertThat(valid.passed()).isTrue();

        SemanticReferentialIntegrityReport unattributed = audit(root -> {
            ObjectNode relation = structural(root);
            relation.put("resolution_status", "RESOLVED_EXTERNAL");
            relation.put("resolved_target",
                    EXTERNAL_TARGET + "|sample.Library|origin=classpath");
            relation.put("terminal", "EXTERNAL_TERMINAL");
        }, "flat-external-unattributed");
        assertThat(unattributed.failureCounts().get("wrong_scope")).isPositive();
        assertThat(unattributed.passed()).isFalse();

        SemanticReferentialIntegrityReport localCollision = audit(root -> {
            addEntity(root, EXTERNAL_TARGET, "TYPE", null, FILE, "INCLUDED");
            ObjectNode relation = structural(root);
            relation.put("resolution_status", "RESOLVED_EXTERNAL");
            relation.put("resolved_target", FlatResolutionTargetCodec.encodeExternal(
                    new SymbolReference.External(
                            EXTERNAL_TARGET, "sample.Library", EXTERNAL_ORIGIN)));
            relation.put("terminal", "EXTERNAL_TERMINAL");
        }, "flat-external-local-collision");
        assertThat(localCollision.failureCounts().get("wrong_scope")).isPositive();
        assertThat(localCollision.passed()).isFalse();
    }

    @Test void structuredProjectExcludedRequiresExcludedRootAndExactScopeDecision()
            throws Exception {
        SemanticReferentialIntegrityReport valid = audit(root ->
                addStructuredProjectExcluded(root, "EXCLUDED", "EXCLUDED"),
                "structured-project-excluded-valid");
        assertThat(valid.passed()).isTrue();

        SemanticReferentialIntegrityReport unresolvedRoot = audit(root ->
                addStructuredProjectExcluded(root, "UNRESOLVED", "EXCLUDED"),
                "structured-project-excluded-unresolved-root");
        assertThat(unresolvedRoot.failureCounts().get("wrong_scope")).isPositive();
        assertThat(unresolvedRoot.passed()).isFalse();

        SemanticReferentialIntegrityReport unresolvedDecision = audit(root ->
                addStructuredProjectExcluded(root, "EXCLUDED", "UNRESOLVED"),
                "structured-project-excluded-unresolved-decision");
        assertThat(unresolvedDecision.failureCounts().get("wrong_scope")).isPositive();
        assertThat(unresolvedDecision.passed()).isFalse();
    }

    @Test void projectionMismatchZerosUsableCountWithoutRewritingRawFacts() throws Exception {
        Fixture fixture = fixture(root -> { });
        ObjectNode projection = (ObjectNode) json.readTree(fixture.projection().toFile());
        ObjectNode projectedRelation = (ObjectNode) projection.path("extensions").get(0)
                .path("payload").path("structural_relations").get(0);
        projectedRelation.put("requested_target", "changed-only-in-projection");
        Files.write(fixture.projection(), canonical.write(projection));

        SemanticReferentialIntegrityReport report = auditor.audit(
                fixture.canonical(), fixture.projection(), "projection-mismatch");

        assertThat(report.rawResolvedLocalOccurrences()).isEqualTo(1);
        assertThat(report.referentiallyValidLocalOccurrences()).isEqualTo(1);
        assertThat(report.usableLocalOccurrences()).isZero();
        assertThat(report.failureCounts().get("projection_mismatch")).isEqualTo(1);
        assertThat(report.validatorResults().get("canonical_referential_integrity"))
                .isEqualTo("PASS");
        assertThat(report.validatorResults().get("extension_projection_equivalence"))
                .isEqualTo("FAIL");
    }

    @Test void deterministicCodecRejectsNonCanonicalOrSubstitutedEvidence() throws Exception {
        Fixture fixture = fixture(root -> { });
        SemanticReferentialIntegrityReport report = auditor.audit(
                fixture.canonical(), fixture.projection(), "codec-replay");
        SemanticReferentialIntegrityReportCodec codec =
                new SemanticReferentialIntegrityReportCodec();
        byte[] first = codec.encode(report);
        byte[] second = codec.encode(report);

        assertThat(second).isEqualTo(first);
        assertThat(codec.readValidated(first)).isEqualTo(report);
        byte[] nonCanonical = (" " + new String(first, StandardCharsets.UTF_8))
                .getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> codec.readValidated(nonCanonical))
                .hasMessageContaining("canonical byte form");

        Path reportFile = temporary.resolve("referential-integrity.json");
        codec.writeNew(reportFile, report);
        assertThat(auditor.replay(fixture.canonical(), fixture.projection(), reportFile))
                .isEqualTo(report);

        ObjectNode changed = (ObjectNode) json.readTree(first);
        changed.put("canonical_bundle_sha256", "0".repeat(64));
        Files.write(reportFile, canonical.write(changed));
        assertThatThrownBy(() -> auditor.replay(
                fixture.canonical(), fixture.projection(), reportFile))
                .hasMessageContaining("independent replay");
    }

    @Test void malformedProjectionEnvelopeFailsClosed() throws Exception {
        Fixture fixture = fixture(root -> { });
        Files.writeString(fixture.projection(),
                Files.readString(fixture.projection()) + "{}", StandardCharsets.UTF_8);

        assertThatThrownBy(() -> auditor.audit(
                fixture.canonical(), fixture.projection(), "trailing-projection"))
                .hasMessageContaining("trailing JSON content");
    }

    @Test void enumResolutionAcceptsCanonicalTypeOrItsOwnedConstant() throws Exception {
        SemanticReferentialIntegrityReport typeTarget = audit(root ->
                addEnumAnnotation(root, false, "FAST"), "enum-type-target");
        assertThat(typeTarget.passed()).isTrue();

        SemanticReferentialIntegrityReport constantTarget = audit(root ->
                addEnumAnnotation(root, true, "FAST"), "enum-constant-target");
        assertThat(constantTarget.passed()).isTrue();
    }

    @Test void enumResolutionRejectsFieldThatDoesNotMatchNormalizedConstant() throws Exception {
        SemanticReferentialIntegrityReport report = audit(root ->
                addEnumAnnotation(root, true, "SLOW"), "enum-wrong-constant");

        assertThat(report.passed()).isFalse();
        assertThat(report.failureCounts().get("wrong_owner")).isPositive();
        assertThat(report.rawResolutionStatusCounts().get("RESOLVED_LOCAL")).isPositive();
        assertThat(report.usableLocalOccurrences()).isZero();
    }

    @Test void enumResolutionAcceptsExactExternalConstantOfItsExternalType() throws Exception {
        SemanticReferentialIntegrityReport report = audit(
                this::addExternalEnumAnnotation, "external-enum-constant");

        assertThat(report.failureCounts().get("wrong_owner")).isZero();
        assertThat(report.passed()).as(report.failureCounts().toString()).isTrue();
    }

    @Test void annotationDefaultMayReferenceItsCanonicalBaseExecutable() throws Exception {
        SemanticReferentialIntegrityReport report = audit(
                this::addBaseExecutableAnnotationDefault, "base-executable-default");

        assertThat(report.failureCounts().get("canonical_extension_linkage")).isZero();
        assertThat(report.passed()).as(report.failureCounts().toString()).isTrue();
    }

    @Test void declarationRelationsEnforceTargetKindOwnerAndFile() throws Exception {
        SemanticReferentialIntegrityReport valid = audit(root -> {
            addEntity(root, NESTED_TYPE, "TYPE", TYPE, FILE, "INCLUDED");
            addEntity(root, EXECUTABLE, "EXECUTABLE", TYPE, FILE, "INCLUDED");
            addEntity(root, FIELD, "FIELD", TYPE, FILE, "INCLUDED");
            addDeclarationRelation(root, "1", "DECLARES_TYPE", FILE, TYPE);
            addDeclarationRelation(root, "2", "DECLARES_TYPE", TYPE, NESTED_TYPE);
            addDeclarationRelation(root, "3", "DECLARES_EXECUTABLE", TYPE, EXECUTABLE);
            addDeclarationRelation(root, "4", "DECLARES_FIELD", TYPE, FIELD);
        }, "declaration-owner-valid");
        assertThat(valid.passed()).isTrue();

        SemanticReferentialIntegrityReport wrongKind = audit(root -> {
            addEntity(root, EXECUTABLE, "EXECUTABLE", TYPE, FILE, "INCLUDED");
            addDeclarationRelation(root, "5", "DECLARES_FIELD", TYPE, EXECUTABLE);
        }, "declaration-wrong-kind");
        assertThat(wrongKind.failureCounts().get("wrong_target_kind")).isPositive();

        SemanticReferentialIntegrityReport wrongOwner = audit(root -> {
            addEntity(root, NESTED_TYPE, "TYPE", TYPE, FILE, "INCLUDED");
            addEntity(root, FIELD, "FIELD", NESTED_TYPE, FILE, "INCLUDED");
            addDeclarationRelation(root, "6", "DECLARES_FIELD", TYPE, FIELD);
        }, "declaration-wrong-owner");
        assertThat(wrongOwner.failureCounts().get("wrong_owner")).isPositive();

        SemanticReferentialIntegrityReport crossFileOwner = audit(root -> {
            addSecondFile(root);
            addEntity(root, OTHER_TYPE, "TYPE", null, FILE_TWO, "INCLUDED");
            addEntity(root, FIELD, "FIELD", OTHER_TYPE, FILE, "INCLUDED");
            addDeclarationRelation(root, "7", "DECLARES_FIELD", OTHER_TYPE, FIELD);
        }, "declaration-cross-file-owner");
        assertThat(crossFileOwner.failureCounts().get("wrong_owner")).isPositive();

        SemanticReferentialIntegrityReport topLevelFileMismatch = audit(root -> {
            addSecondFile(root);
            addEntity(root, OTHER_TYPE, "TYPE", null, FILE_TWO, "INCLUDED");
            addDeclarationRelation(root, "8", "DECLARES_TYPE", FILE, OTHER_TYPE);
        }, "declaration-top-level-file-mismatch");
        assertThat(topLevelFileMismatch.failureCounts().get("wrong_owner")).isPositive();
    }

    @Test void invocationCallerMustBeUniqueAdmittedExecutableInSiteFile() throws Exception {
        SemanticReferentialIntegrityReport valid = audit(root ->
                addInvocationSite(root, "EXECUTABLE", FILE, "INCLUDED", false),
                "invocation-caller-valid");
        assertThat(valid.passed()).isTrue();

        SemanticReferentialIntegrityReport wrongKind = audit(root ->
                addInvocationSite(root, "FIELD", FILE, "INCLUDED", false),
                "invocation-caller-kind");
        assertThat(wrongKind.failureCounts().get("wrong_target_kind")).isPositive();

        SemanticReferentialIntegrityReport wrongFile = audit(root -> {
            addSecondFile(root);
            addEntity(root, OTHER_TYPE, "TYPE", null, FILE_TWO, "INCLUDED");
            addInvocationSite(root, "EXECUTABLE", FILE_TWO, "INCLUDED", false);
        }, "invocation-caller-file");
        assertThat(wrongFile.failureCounts().get("wrong_owner")).isPositive();

        SemanticReferentialIntegrityReport excluded = audit(root ->
                addInvocationSite(root, "EXECUTABLE", FILE, "EXCLUDED", false),
                "invocation-caller-excluded");
        assertThat(excluded.failureCounts().get("wrong_scope")).isPositive();

        SemanticReferentialIntegrityReport duplicate = audit(root ->
                addInvocationSite(root, "EXECUTABLE", FILE, "INCLUDED", true),
                "invocation-caller-duplicate");
        assertThat(duplicate.failureCounts().get("nonunique_target")).isPositive();
    }

    @Test void annotationAndLexicalTargetsMustBeRoleCompatibleEntitiesInSameFile()
            throws Exception {
        SemanticReferentialIntegrityReport valid = audit(root -> {
            addEntity(root, EXECUTABLE, "EXECUTABLE", TYPE, FILE, "INCLUDED");
            addSimpleAnnotation(root, EXECUTABLE, FILE);
            addLexical(root, EXECUTABLE, FILE, "METHOD");
        }, "fact-target-valid");
        assertThat(valid.passed()).isTrue();

        SemanticReferentialIntegrityReport annotationNonEntity = audit(root ->
                addSimpleAnnotation(root, FILE, FILE), "annotation-target-nonentity");
        assertThat(annotationNonEntity.failureCounts().get("missing_target")).isPositive();

        SemanticReferentialIntegrityReport annotationWrongFile = audit(root -> {
            addSecondFile(root);
            addEntity(root, OTHER_TYPE, "TYPE", null, FILE_TWO, "INCLUDED");
            addSimpleAnnotation(root, OTHER_TYPE, FILE);
        }, "annotation-target-file");
        assertThat(annotationWrongFile.failureCounts().get("wrong_owner")).isPositive();

        SemanticReferentialIntegrityReport annotationDuplicate = audit(root -> {
            addEntity(root, EXECUTABLE, "EXECUTABLE", TYPE, FILE, "INCLUDED");
            addEntity(root, EXECUTABLE, "EXECUTABLE", TYPE, FILE, "INCLUDED");
            addSimpleAnnotation(root, EXECUTABLE, FILE);
        }, "annotation-target-duplicate");
        assertThat(annotationDuplicate.failureCounts().get("nonunique_target")).isPositive();

        SemanticReferentialIntegrityReport lexicalWrongRole = audit(root ->
                addLexical(root, TYPE, FILE, "METHOD"), "lexical-target-role");
        assertThat(lexicalWrongRole.failureCounts().get("wrong_target_kind")).isPositive();

        SemanticReferentialIntegrityReport lexicalWrongFile = audit(root -> {
            addSecondFile(root);
            addEntity(root, OTHER_TYPE, "TYPE", null, FILE_TWO, "INCLUDED");
            addLexical(root, OTHER_TYPE, FILE, "TYPE");
        }, "lexical-target-file");
        assertThat(lexicalWrongFile.failureCounts().get("wrong_owner")).isPositive();

        SemanticReferentialIntegrityReport lexicalDuplicate = audit(root -> {
            addEntity(root, FIELD, "FIELD", TYPE, FILE, "INCLUDED");
            addEntity(root, FIELD, "FIELD", TYPE, FILE, "INCLUDED");
            addLexical(root, FIELD, FILE, "FIELD");
        }, "lexical-target-duplicate");
        assertThat(lexicalDuplicate.failureCounts().get("nonunique_target")).isPositive();

        SemanticReferentialIntegrityReport ambiguousRole = audit(root ->
                addLexical(root, TYPE, FILE, "PACKAGE"), "lexical-target-ambiguous-role");
        assertThat(ambiguousRole.failureCounts().get("wrong_target_kind")).isPositive();
    }

    private SemanticReferentialIntegrityReport audit(
            Consumer<ObjectNode> mutation, String execution) throws Exception {
        Fixture fixture = fixture(mutation);
        return auditor.audit(fixture.canonical(), fixture.projection(), execution);
    }

    private Fixture fixture(Consumer<ObjectNode> mutation) throws Exception {
        ObjectNode root = bundle();
        mutation.accept(root);
        Path canonicalFile = temporary.resolve("canonical-" + System.nanoTime() + ".json");
        Files.write(canonicalFile, canonical.write(root));
        ObjectNode projection = json.createObjectNode();
        projection.put("extension_version", "java-static-semantics-extension-v1");
        projection.put("base_canonical_sha256", sha256(Files.readAllBytes(canonicalFile)));
        projection.set("extensions", root.path("extensions").deepCopy());
        Path projectionFile = temporary.resolve("projection-" + System.nanoTime() + ".json");
        Files.write(projectionFile, canonical.write(projection));
        return new Fixture(canonicalFile, projectionFile);
    }

    @Test void externalOriginMustBeOnTheCallerModuleSealedClasspath() throws Exception {
        SemanticReferentialIntegrityReport sealed = audit(root ->
                addExternalFieldTarget(root, EXTERNAL_ORIGIN), "external-visible");
        assertThat(sealed.failureCounts().get("external_origin_visibility")).isZero();
        assertThat(sealed.passed()).as(sealed.failureCounts().toString()).isTrue();

        SemanticReferentialIntegrityReport siblingOnly = audit(root -> {
            addSiblingModule(root, SIBLING_ORIGIN);
            addExternalFieldTarget(root, SIBLING_ORIGIN);
        }, "external-sibling-only");
        assertThat(siblingOnly.failureCounts().get("external_origin_visibility")).isPositive();
        assertThat(siblingOnly.passed()).isFalse();

        SemanticReferentialIntegrityReport unsealed = audit(root ->
                addExternalFieldTarget(root, SIBLING_ORIGIN), "external-unsealed");
        assertThat(unsealed.failureCounts().get("external_origin_visibility")).isPositive();

        SemanticReferentialIntegrityReport emptyClasspath = audit(root -> {
            ((ArrayNode) buildUnit(root).path("ordered_classpath")).removeAll();
            addExternalFieldTarget(root, EXTERNAL_ORIGIN);
        }, "external-empty-classpath");
        assertThat(emptyClasspath.failureCounts().get("external_origin_visibility")).isPositive();

        SemanticReferentialIntegrityReport platform = audit(root -> {
            ((ArrayNode) buildUnit(root).path("ordered_classpath")).removeAll();
            addExternalFieldTarget(root, "java.base");
        }, "external-platform");
        assertThat(platform.failureCounts().get("external_origin_visibility")).isZero();
        assertThat(platform.passed()).as(platform.failureCounts().toString()).isTrue();

        SemanticReferentialIntegrityReport releasePlatform = audit(root -> {
            ((ArrayNode) buildUnit(root).path("ordered_classpath")).removeAll();
            addExternalFieldTarget(root, "java-se-api:21@sha256:" + "e".repeat(64));
        }, "external-release-platform");
        assertThat(releasePlatform.failureCounts().get("external_origin_visibility")).isZero();
        assertThat(releasePlatform.passed()).as(releasePlatform.failureCounts().toString()).isTrue();
    }

    @Test void scopeRootDecisionClosureMutationsFailClosed() throws Exception {
        SemanticReferentialIntegrityReport missingRoot = audit(root -> {
            ArrayNode decisions = (ArrayNode) root.path("scope_decisions");
            for (int index = 0; index < decisions.size(); index++) {
                if (ROOT_SCOPE.equals(decisions.get(index).path("id").asText())) {
                    decisions.remove(index);
                    break;
                }
            }
        }, "missing-root-decision");
        assertThat(missingRoot.failureCounts().get("scope_root_closure")).isPositive();
        assertThat(missingRoot.passed()).isFalse();

        SemanticReferentialIntegrityReport duplicateRoot = audit(root -> {
            ObjectNode duplicate = rootDecision(root).deepCopy();
            duplicate.put("id", "scope:" + "d".repeat(64));
            ((ArrayNode) root.path("scope_decisions")).add(duplicate);
        }, "duplicate-root-decision");
        assertThat(duplicateRoot.failureCounts().get("scope_root_closure")).isPositive();
        assertThat(duplicateRoot.passed()).isFalse();

        SemanticReferentialIntegrityReport wrongKind = audit(root ->
                rootDecision(root).put("subject_kind", "SOURCE_FILE"), "root-decision-wrong-kind");
        assertThat(wrongKind.failureCounts().get("scope_root_closure")).isPositive();
        assertThat(wrongKind.failureCounts().get("wrong_target_kind")).isPositive();

        SemanticReferentialIntegrityReport wrongRootIdentity = audit(root ->
                rootDecision(root).put("subject_id", "root:" + "9".repeat(64)),
                "root-decision-wrong-identity");
        assertThat(wrongRootIdentity.failureCounts().get("scope_root_closure")).isPositive();
        assertThat(wrongRootIdentity.failureCounts().get("wrong_target_kind")).isPositive();

        // A root owned by a build unit that the package never persisted is not a soft failure:
        // no visibility graph can be replayed at all, so indexing itself refuses the package.
        assertThatThrownBy(() -> audit(root -> ((ObjectNode) root.path("source_roots").get(0))
                .put("build_unit_id", "unit:" + "9".repeat(64)), "root-wrong-owner"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private ObjectNode buildUnit(ObjectNode root) {
        return (ObjectNode) root.path("build_units").get(0);
    }

    private ObjectNode rootDecision(ObjectNode root) {
        for (com.fasterxml.jackson.databind.JsonNode value : root.path("scope_decisions"))
            if (ROOT_SCOPE.equals(value.path("id").asText())) return (ObjectNode) value;
        throw new IllegalStateException("Neutral fixture has no SOURCE_ROOT decision");
    }

    /** A second build unit that alone carries the artifact, reachable but not the caller. */
    private void addSiblingModule(ObjectNode root, String origin) {
        String sibling = "unit:" + "9".repeat(64);
        ObjectNode unit = ((ArrayNode) root.path("build_units")).addObject();
        unit.put("id", sibling);
        unit.put("repository_snapshot_id", SNAPSHOT);
        unit.put("module_path", "module-b");
        unit.putArray("ordered_classpath").add(origin);
        unit.putArray("dependency_edges");
        unit.putArray("requirement_refs");
        ((ArrayNode) buildUnit(root).path("dependency_edges")).add(sibling);
    }

    private void addExternalFieldTarget(ObjectNode root, String origin) {
        addEntity(root, FIELD, "FIELD", TYPE, FILE, "INCLUDED");
        ObjectNode field = ((ArrayNode) root.path("fields")).addObject();
        field.put("entity_id", FIELD);
        field.put("owner_type_id", TYPE);
        ObjectNode resolution = field.putObject("declared_type");
        resolution.put("status", "RESOLVED_EXTERNAL");
        resolution.put("requested", true);
        resolution.put("attempted", true);
        ObjectNode target = resolution.putObject("target");
        target.put("reference_kind", "EXTERNAL");
        target.put("external_id", EXTERNAL_TARGET);
        target.put("descriptor", "sample.Library");
        target.put("origin", origin);
        resolution.putArray("candidates");
        resolution.putArray("diagnostic_ids");
        field.set("declaration_span", span());
        field.putArray("requirement_refs");
    }

    private ObjectNode bundle() {
        ObjectNode root = json.createObjectNode();
        ObjectNode analysis = root.putObject("analysis");
        analysis.put("analysis_id", ANALYSIS);
        analysis.putArray("active_requirements").add("REQ");

        ObjectNode snapshot = root.putArray("repository_snapshots").addObject();
        snapshot.put("id", SNAPSHOT);
        snapshot.putArray("requirement_refs");

        ObjectNode unit = root.putArray("build_units").addObject();
        unit.put("id", UNIT);
        unit.put("repository_snapshot_id", SNAPSHOT);
        unit.put("module_path", "module-a");
        unit.putArray("ordered_classpath").add(EXTERNAL_ORIGIN);
        unit.putArray("dependency_edges");
        unit.putArray("requirement_refs");

        ObjectNode sourceRoot = root.putArray("source_roots").addObject();
        sourceRoot.put("id", ROOT);
        sourceRoot.put("build_unit_id", UNIT);
        sourceRoot.put("path", "src/main/java");
        sourceRoot.put("source_set_role", "MAIN");
        sourceRoot.put("origin", "SOURCE");
        sourceRoot.put("inclusion_state", "INCLUDED");
        sourceRoot.putArray("requirement_refs");

        ObjectNode rootScope = root.putArray("scope_decisions").addObject();
        rootScope.put("id", ROOT_SCOPE);
        rootScope.put("subject_id", ROOT);
        rootScope.put("subject_kind", "SOURCE_ROOT");
        rootScope.put("path", "src/main/java");
        rootScope.put("inclusion_state", "INCLUDED");
        rootScope.put("source_set_role", "MAIN");
        rootScope.put("origin", "SOURCE");
        rootScope.put("component_role", "APPLICATION");
        rootScope.putArray("requirement_refs");

        ObjectNode scope = ((ArrayNode) root.path("scope_decisions")).addObject();
        scope.put("id", SCOPE);
        scope.put("subject_id", FILE);
        scope.put("subject_kind", "SOURCE_FILE");
        scope.put("path", "src/main/java/Mode.java");
        scope.put("inclusion_state", "INCLUDED");
        scope.put("source_set_role", "MAIN");
        scope.put("origin", "SOURCE");
        scope.put("component_role", "APPLICATION");
        scope.putArray("requirement_refs");

        ObjectNode file = root.putArray("source_files").addObject();
        file.put("id", FILE);
        file.put("source_root_id", ROOT);
        file.put("path", "src/main/java/Mode.java");
        file.put("source_set_role", "MAIN");
        file.put("origin", "SOURCE");
        file.put("component_role", "APPLICATION");
        file.put("inclusion_state", "INCLUDED");
        file.put("parse_status", "SUCCESS");
        file.put("canonical_utf8_length", 1);
        file.put("original_byte_length", 1);
        file.put("canonical_utf8_text", "T");
        file.put("original_content_base64", "VA==");
        file.putArray("diagnostic_ids");
        file.putArray("requirement_refs");

        ObjectNode entity = root.putArray("entities").addObject();
        entity.put("id", TYPE);
        entity.put("kind", "TYPE");
        entity.put("name", "Mode");
        entity.put("file_id", FILE);
        entity.put("inclusion_state", "INCLUDED");
        entity.set("span", span());
        entity.putArray("extension_refs").add(EXTENSION);
        entity.putArray("requirement_refs");

        ObjectNode javaType = root.putArray("java_types").addObject();
        javaType.put("entity_id", TYPE);
        javaType.putArray("requirement_refs");

        root.putArray("executables");
        root.putArray("fields");
        root.putArray("annotation_facts");
        root.putArray("lexical_facts");
        root.putArray("comment_facts");
        root.putArray("invocation_sites");
        root.putArray("relations");
        root.putArray("diagnostics");
        root.putObject("coverage");

        ObjectNode wrapper = root.putArray("extensions").addObject();
        wrapper.put("id", EXTENSION);
        wrapper.put("namespace", "org.mono2micro.java.staticsemantics");
        wrapper.put("profile_id", "JAVA_TEN_SUBJECT_VALIDATED_PROFILE_V1");
        wrapper.put("provenance", "ECLIPSE_JDT_AST_BINDING");
        wrapper.put("required_semantics", true);
        wrapper.putArray("requirement_refs");
        wrapper.putArray("subjects").add(FILE);
        wrapper.put("version", "1.0.0");
        ObjectNode payload = wrapper.putObject("payload");
        payload.put("base_analysis_id", ANALYSIS);
        payload.put("source_file_id", FILE);
        payload.put("schema_version", "java-static-semantics-extension-v1");
        payload.put("profile_id", "JAVA_TEN_SUBJECT_VALIDATED_PROFILE_V1");
        payload.putArray("requirement_refs");
        ObjectNode declaration = payload.putArray("declarations").addObject();
        declaration.put("id", DECLARATION);
        // A top-level type detail: it closes to exactly one canonical Java type and, having no
        // enclosing declaration, carries no owner. A LOCAL declaration would require an
        // EXECUTABLE owner, which the neutral fixture does not declare.
        declaration.put("kind", "TYPE_DETAIL");
        declaration.put("name", "Mode");
        declaration.put("base_entity_id", TYPE);
        declaration.set("declaration_span", span());
        declaration.putArray("requirement_refs");
        ObjectNode relation = payload.putArray("structural_relations").addObject();
        relation.put("id", RELATION);
        relation.put("kind", "GENERAL_TYPE_REFERENCE");
        relation.put("source_declaration_id", DECLARATION);
        relation.put("requested_target", "T");
        relation.put("resolution_status", "RESOLVED_LOCAL");
        relation.put("resolved_target", TYPE);
        relation.put("terminal", "EMITTED");
        relation.set("span", span());
        relation.putArray("diagnostic_ids");
        relation.putArray("requirement_refs");
        payload.putArray("annotation_targets");
        payload.putArray("invocation_details");
        return root;
    }

    private ObjectNode span() {
        return span(FILE);
    }

    private ObjectNode span(String fileId) {
        ObjectNode span = json.createObjectNode();
        span.put("file_id", fileId);
        span.put("start_utf8_byte", 0);
        span.put("end_utf8_byte", 1);
        span.put("start_original_byte", 0);
        span.put("end_original_byte", 1);
        return span;
    }

    private ObjectNode structural(ObjectNode root) {
        return (ObjectNode) root.path("extensions").get(0).path("payload")
                .path("structural_relations").get(0);
    }

    private ObjectNode declaration(ObjectNode root) {
        return (ObjectNode) root.path("extensions").get(0).path("payload")
                .path("declarations").get(0);
    }

    private ObjectNode entity(ObjectNode root) {
        return (ObjectNode) root.path("entities").get(0);
    }

    private void addEntity(ObjectNode root, String id, String kind, String owner,
                           String file, String inclusion) {
        ObjectNode entity = ((ArrayNode) root.path("entities")).addObject();
        entity.put("id", id);
        entity.put("kind", kind);
        entity.put("name", id.substring(0, id.indexOf(':')));
        entity.put("file_id", file);
        if (owner != null) entity.put("owner_id", owner);
        entity.put("inclusion_state", inclusion);
        entity.putArray("extension_refs");
        entity.putArray("requirement_refs");
    }

    private void addDeclarationRelation(ObjectNode root, String suffix, String kind,
                                        String source, String target) {
        ObjectNode relation = ((ArrayNode) root.path("relations")).addObject();
        relation.put("id", "relation:" + suffix.repeat(64));
        relation.put("kind", kind);
        relation.put("source_id", source);
        relation.set("target_reference", localReference(target));
        relation.putArray("requirement_refs");
    }

    private void addSecondFile(ObjectNode root) {
        ObjectNode scope = ((ArrayNode) root.path("scope_decisions")).addObject();
        scope.put("id", SCOPE_TWO);
        scope.put("subject_id", FILE_TWO);
        scope.put("subject_kind", "SOURCE_FILE");
        scope.put("path", "src/main/java/Other.java");
        scope.put("inclusion_state", "INCLUDED");
        scope.put("source_set_role", "MAIN");
        scope.put("origin", "SOURCE");
        scope.put("component_role", "APPLICATION");
        scope.putArray("requirement_refs");

        ObjectNode file = ((ArrayNode) root.path("source_files")).addObject();
        file.put("id", FILE_TWO);
        file.put("source_root_id", ROOT);
        file.put("path", "src/main/java/Other.java");
        file.put("source_set_role", "MAIN");
        file.put("origin", "SOURCE");
        file.put("component_role", "APPLICATION");
        file.put("inclusion_state", "INCLUDED");
        file.put("parse_status", "SUCCESS");
        file.put("canonical_utf8_length", 1);
        file.put("original_byte_length", 1);
        file.put("canonical_utf8_text", "U");
        file.put("original_content_base64", "VQ==");
        file.putArray("diagnostic_ids");
        file.putArray("requirement_refs");
    }

    private void addInvocationSite(ObjectNode root, String callerKind, String callerFile,
                                   String callerInclusion, boolean duplicateCaller) {
        String callerOwner = FILE.equals(callerFile) ? TYPE : OTHER_TYPE;
        addEntity(root, EXECUTABLE, callerKind, callerOwner, callerFile, callerInclusion);
        if (duplicateCaller)
            addEntity(root, EXECUTABLE, callerKind, callerOwner, callerFile, callerInclusion);
        addEntity(root, CALLEE, "EXECUTABLE", TYPE, FILE, "INCLUDED");
        ObjectNode site = ((ArrayNode) root.path("invocation_sites")).addObject();
        site.put("id", SITE);
        site.put("caller_id", EXECUTABLE);
        site.put("file_id", FILE);
        site.set("span", span());
        site.set("declared_target", localResolution(CALLEE));
        site.putArray("requirement_refs");
    }

    private void addSimpleAnnotation(ObjectNode root, String target, String file) {
        ObjectNode fact = ((ArrayNode) root.path("annotation_facts")).addObject();
        fact.put("id", ANNOTATION);
        fact.put("target_id", target);
        fact.put("file_id", file);
        fact.set("span", span(file));
        fact.set("annotation_type", localResolution(TYPE));
        fact.putArray("member_values");
        fact.putArray("requirement_refs");
    }

    private void addLexical(ObjectNode root, String target, String file, String role) {
        ObjectNode fact = ((ArrayNode) root.path("lexical_facts")).addObject();
        fact.put("id", LEXICAL);
        fact.put("target_id", target);
        fact.put("file_id", file);
        fact.put("identifier_role", role);
        fact.set("span", span(file));
        fact.putArray("requirement_refs");
    }

    private void addStructuredProjectExcluded(ObjectNode root, String rootState,
                                               String decisionState) {
        addExcludedRootEvidence(root, rootState, decisionState);
        addEntity(root, FIELD, "FIELD", TYPE, FILE, "INCLUDED");
        ObjectNode field = ((ArrayNode) root.path("fields")).addObject();
        field.put("entity_id", FIELD);
        field.put("owner_type_id", TYPE);
        ObjectNode resolution = field.putObject("declared_type");
        resolution.put("status", "RESOLVED_PROJECT_EXCLUDED");
        resolution.put("requested", true);
        resolution.put("attempted", true);
        ObjectNode target = resolution.putObject("target");
        target.put("reference_kind", "PROJECT_EXCLUDED");
        target.put("stable_id", EXCLUDED_TARGET);
        target.put("scope_root_id", EXCLUDED_ROOT);
        resolution.putArray("candidates");
        resolution.putArray("diagnostic_ids");
        field.set("declaration_span", span());
        field.putArray("requirement_refs");
    }

    private void addExcludedRootEvidence(ObjectNode root, String rootState,
                                         String decisionState) {
        ObjectNode excludedRoot = ((ArrayNode) root.path("source_roots")).addObject();
        excludedRoot.put("id", EXCLUDED_ROOT);
        excludedRoot.put("build_unit_id", UNIT);
        excludedRoot.put("path", "excluded/src/main/java");
        excludedRoot.put("source_set_role", "MAIN");
        excludedRoot.put("origin", "SOURCE");
        excludedRoot.put("inclusion_state", rootState);
        excludedRoot.putArray("requirement_refs");

        ObjectNode decision = ((ArrayNode) root.path("scope_decisions")).addObject();
        decision.put("id", EXCLUDED_SCOPE);
        decision.put("subject_id", EXCLUDED_ROOT);
        decision.put("subject_kind", "SOURCE_ROOT");
        decision.put("path", "excluded/src/main/java");
        decision.put("inclusion_state", decisionState);
        decision.put("source_set_role", "MAIN");
        decision.put("origin", "SOURCE");
        decision.put("component_role", "APPLICATION");
        decision.putArray("requirement_refs");
    }

    private void addEnumAnnotation(ObjectNode root, boolean resolveToConstant,
                                   String constantEntityName) {
        ObjectNode constant = ((ArrayNode) root.path("entities")).addObject();
        constant.put("id", ENUM_CONSTANT);
        constant.put("kind", "FIELD");
        constant.put("name", constantEntityName);
        constant.put("file_id", FILE);
        constant.put("owner_id", TYPE);
        constant.put("inclusion_state", "INCLUDED");
        constant.set("span", span());
        constant.putArray("extension_refs");
        constant.putArray("requirement_refs");

        ObjectNode fact = ((ArrayNode) root.path("annotation_facts")).addObject();
        fact.put("id", ANNOTATION);
        fact.put("target_id", TYPE);
        fact.put("file_id", FILE);
        fact.set("span", span());
        fact.putArray("requirement_refs");
        fact.set("annotation_type", localResolution(TYPE));
        ObjectNode value = fact.putArray("member_values").addObject();
        value.put("member_name", "mode");
        ObjectNode normalized = value.putObject("normalized_value");
        normalized.put("kind", "ENUM_CONSTANT");
        normalized.set("enum_type", localReference(TYPE));
        normalized.put("constant_name", "FAST");
        value.set("resolution", localResolution(resolveToConstant ? ENUM_CONSTANT : TYPE));
    }

    private void addExternalEnumAnnotation(ObjectNode root) {
        ObjectNode fact = ((ArrayNode) root.path("annotation_facts")).addObject();
        fact.put("id", ANNOTATION);
        fact.put("target_id", TYPE);
        fact.put("file_id", FILE);
        fact.set("span", span());
        fact.putArray("requirement_refs");
        fact.set("annotation_type", localResolution(TYPE));
        ObjectNode value = fact.putArray("member_values").addObject();
        value.put("member_name", "mode");
        ObjectNode normalized = value.putObject("normalized_value");
        normalized.put("kind", "ENUM_CONSTANT");
        normalized.set("enum_type", externalReference(
                "external:" + "b".repeat(64), "sample.Mode"));
        normalized.put("constant_name", "FAST");
        ObjectNode resolution = value.putObject("resolution");
        resolution.put("status", "RESOLVED_EXTERNAL");
        resolution.put("requested", true);
        resolution.put("attempted", true);
        resolution.set("target", externalReference(
                "external:" + "c".repeat(64), "sample.Mode.FAST"));
        resolution.putArray("candidates");
        resolution.putArray("diagnostic_ids");
    }

    private void addBaseExecutableAnnotationDefault(ObjectNode root) {
        addEntity(root, EXECUTABLE, "EXECUTABLE", TYPE, FILE, "INCLUDED");
        ObjectNode executable = ((ArrayNode) root.path("executables")).addObject();
        executable.put("entity_id", EXECUTABLE);
        executable.put("owner_type_id", TYPE);
        executable.set("declaration_span", span());
        executable.putArray("requirement_refs");

        ObjectNode wrapper = ((ArrayNode) root.path("extensions")).addObject();
        wrapper.put("id", "extension:" + "9".repeat(64));
        wrapper.put("namespace", "org.mono2micro.java.annotationoccurrences");
        wrapper.putArray("requirement_refs");
        wrapper.putArray("subjects").add(FILE);
        ObjectNode payload = wrapper.putObject("payload");
        payload.put("base_analysis_id", ANALYSIS);
        payload.put("source_file_id", FILE);
        ObjectNode fact = payload.putArray("default_values").addObject();
        fact.put("id", "extension:" + "a".repeat(64));
        fact.put("declaration_id", EXECUTABLE);
        ObjectNode value = fact.putObject("value");
        value.put("member_name", "value");
        value.putObject("normalized_value").put("kind", "LITERAL");
        ObjectNode resolution = value.putObject("resolution");
        resolution.put("status", "NOT_APPLICABLE");
        resolution.put("requested", false);
        resolution.put("attempted", false);
        resolution.put("cause_code", "LITERAL_VALUE");
        resolution.putArray("candidates");
        resolution.putArray("diagnostic_ids");
    }

    private ObjectNode externalReference(String id, String descriptor) {
        ObjectNode reference = json.createObjectNode();
        reference.put("reference_kind", "EXTERNAL");
        reference.put("external_id", id);
        reference.put("descriptor", descriptor);
        reference.put("origin", EXTERNAL_ORIGIN);
        return reference;
    }

    private ObjectNode localResolution(String stableId) {
        ObjectNode resolution = json.createObjectNode();
        resolution.put("status", "RESOLVED_LOCAL");
        resolution.put("requested", true);
        resolution.put("attempted", true);
        resolution.set("target", localReference(stableId));
        resolution.putArray("candidates");
        resolution.putArray("diagnostic_ids");
        return resolution;
    }

    private ObjectNode localReference(String stableId) {
        ObjectNode reference = json.createObjectNode();
        reference.put("reference_kind", "LOCAL");
        reference.put("stable_id", stableId);
        return reference;
    }

    private String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private record Fixture(Path canonical, Path projection) { }
}
