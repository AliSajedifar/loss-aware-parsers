package org.mono2micro.parser.orchestration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mono2micro.parser.contract.AnalysisMode;
import org.mono2micro.parser.contract.resolution.*;
import org.mono2micro.parser.coverage.*;
import org.mono2micro.parser.diagnostics.*;
import org.mono2micro.parser.representation.*;
import org.mono2micro.parser.source.SourceDocument;

/** Public localizer behavior on controlled admitted aliases; real JDT/validator cases live in integration. */
class RunLevelFieldStructuralDiagnosticTest {
    private static final String FILE = "file:" + "1".repeat(64);
    private static final String FIELD = "field:" + "2".repeat(64);
    private static final String OWNER = "type:" + "3".repeat(64);
    private static final String PARAMETER = "parameter:" + "4".repeat(64);
    private static final String ALIAS = "external:" + "5".repeat(64);
    private static final String DESCRIPTOR = "p.Bound";
    private static final SymbolReference.External SOURCE = new SymbolReference.External(ALIAS, DESCRIPTOR,
            "jdt-source-binding@sha256:" + "6".repeat(64));
    private static final SourceDocument DOCUMENT = SourceDocument.decode(FILE,
            "D field; D method(D value) { D copy = value; return copy; }".getBytes(StandardCharsets.UTF_8), "UTF-8");

    @ParameterizedTest @EnumSource(AnalysisMode.class)
    void absentAliasCompletesFieldAndBothStructuralAnchorsWithoutChangingSelections(AnalysisMode mode) {
        var fixture = fixture(resolved(SOURCE), List.of(relation(0, "FIELD_TYPE", FIELD, 0, SOURCE),
                relation(1, "PARAMETER_TYPE", PARAMETER, 18, SOURCE)), mode, List.of(), List.of());
        var result = localize(fixture, Map.of());
        var field = result.fields().getFirst();
        assertThat(field).usingRecursiveComparison().ignoringFields("declaredType")
                .isEqualTo(fixture.fields().getFirst());
        assertThat(field.declaredType().status()).isEqualTo(ResolutionStatus.UNRESOLVED);
        assertThat(field.declaredType().causeCode()).isEqualTo("EXACT_SOURCE_ALIAS_NOT_VISIBLE");
        assertThat(field.declaredType().target()).isNull();
        assertThat(field.declaredType().candidates()).isEmpty();
        assertThat(field.declaredType().nativeEvidenceReference()).isEqualTo("native-evidence:field-fixture");
        assertThat(field.declaredType().descriptor()).isEqualTo(DESCRIPTOR);
        assertDiagnostic(result, field.declaredType().diagnosticIds(), FIELD, "TYPE", DESCRIPTOR);
        var relations = structural(result);
        assertThat(relations).hasSize(2).allSatisfy(r -> {
            assertThat(r.resolutionStatus()).isEqualTo("UNRESOLVED");
            assertThat(r.resolvedTarget()).isNull();
            assertThat(r.terminal()).isEqualTo("UNRESOLVED_TERMINAL");
            assertDiagnostic(result, r.diagnosticIds(), r.sourceDeclarationId().equals(FIELD) ? FIELD : FILE,
                    "TYPE", DESCRIPTOR);
        });
        for (var before : structural(fixture)) {
            assertThat(relations).filteredOn(r -> r.id().equals(before.id())).singleElement()
                    .usingRecursiveComparison().ignoringFields("resolutionStatus", "resolvedTarget", "terminal", "diagnosticIds")
                    .isEqualTo(before);
        }
        assertThat(result.diagnostics()).filteredOn(d -> d.code() == DiagnosticCode.SYMBOL_UNRESOLVED).hasSize(3);
        assertCoverage(fixture, result);
        assertThat(result.analysis().achievedMode()).isEqualTo(AnalysisMode.DEGRADED);
        var modeDiagnostics = result.diagnostics().stream().filter(d -> d.code() == DiagnosticCode.MODE_DOWNGRADED).toList();
        if (mode == AnalysisMode.FULL) {
            assertThat(modeDiagnostics).singleElement().satisfies(d -> {
                assertThat(d.relatedFactIds()).containsExactlyElementsOf(List.of(FIELD, FILE).stream().sorted().toList());
                assertThat(d.parameters()).isEqualTo(Map.of("requested_mode", "FULL", "achieved_mode", "DEGRADED",
                        "cause", "INCOMPLETE_SEMANTIC_EVIDENCE"));
            });
        } else {
            assertThat(modeDiagnostics).isEmpty();
            assertThat(result.analysis()).isSameAs(fixture.analysis());
        }
    }

    @ParameterizedTest @ValueSource(strings = {"FIELD_TYPE", "PARAMETER_TYPE", "RETURN_TYPE", "GENERAL_TYPE_REFERENCE", "REFERENCES_EXECUTABLE"})
    void eachAuthorizedStructuralKindHasItsExactExpectedKind(String kind) {
        var result = localize(fixture(resolved(SOURCE), List.of(relation(0, kind, PARAMETER, 9, SOURCE)),
                AnalysisMode.DEGRADED, List.of(), List.of()), Map.of());
        assertDiagnostic(result, structural(result).getFirst().diagnosticIds(), FILE,
                kind.equals("REFERENCES_EXECUTABLE") ? "EXECUTABLE" : "TYPE", DESCRIPTOR);
    }

    @Test void multipleVisibleTypesKeepFieldCandidatesAndFlatAmbiguity() {
        var first = entity("type:" + "a".repeat(64), "TYPE");
        var second = entity("type:" + "b".repeat(64), "TYPE");
        var fixture = fixture(resolved(SOURCE), List.of(relation(0, "RETURN_TYPE", PARAMETER, 9, SOURCE)),
                AnalysisMode.FULL, List.of(second, first), List.of());
        var result = localize(fixture, Map.of(ALIAS, List.of(second.id(), first.id())));
        var field = result.fields().getFirst().declaredType();
        assertThat(field.status()).isEqualTo(ResolutionStatus.AMBIGUOUS);
        assertThat(field.causeCode()).isEqualTo("EXACT_VISIBLE_SOURCE_ALIAS_AMBIGUOUS");
        assertThat(field.candidates()).containsExactly(new SymbolReference.Local(first.id(), DESCRIPTOR),
                new SymbolReference.Local(second.id(), DESCRIPTOR));
        assertThat(structural(result)).singleElement().satisfies(r -> {
            assertThat(r.resolutionStatus()).isEqualTo("AMBIGUOUS");
            assertThat(r.resolvedTarget()).isNull();
            assertThat(r.terminal()).isEqualTo("AMBIGUOUS_TERMINAL");
        });
        assertThat(result.diagnostics()).filteredOn(d -> d.code() == DiagnosticCode.SYMBOL_AMBIGUOUS)
                .hasSize(2).allSatisfy(d -> assertThat(d.parameters()).isEqualTo(Map.of("status", "AMBIGUOUS",
                        "cause", "EXACT_VISIBLE_SOURCE_ALIAS_AMBIGUOUS", "candidate", "D")));
        assertCoverage(fixture, result);
    }

    @Test void executableStructuralAmbiguityRetainsItsFlatProjection() {
        var first = entity("exec:" + "a".repeat(64), "EXECUTABLE");
        var second = entity("exec:" + "b".repeat(64), "EXECUTABLE");
        var result = localize(fixture(resolved(SOURCE), List.of(relation(0, "REFERENCES_EXECUTABLE", PARAMETER, 9, SOURCE)),
                AnalysisMode.DEGRADED, List.of(first, second), List.of()), Map.of(ALIAS, List.of(first.id(), second.id())));
        var relation = structural(result).getFirst();
        assertThat(relation.resolutionStatus()).isEqualTo("AMBIGUOUS");
        assertThat(relation.terminal()).isEqualTo("AMBIGUOUS_TERMINAL");
        assertThat(result.diagnostics()).filteredOn(d -> relation.diagnosticIds().contains(d.diagnosticId()))
                .singleElement().satisfies(d -> assertThat(d.code()).isEqualTo(DiagnosticCode.SYMBOL_AMBIGUOUS));
    }

    @Test void diagnosedIncompleteFactsAndModeEvidenceAreIdempotent() {
        var first = localize(fixture(resolved(SOURCE), List.of(relation(0, "FIELD_TYPE", FIELD, 0, SOURCE)),
                AnalysisMode.FULL, List.of(), List.of()), Map.of());
        assertThat(localize(first, Map.of())).isEqualTo(first);
    }

    @Test void successfulLocalAndBinaryReferencesStaySuccessful() {
        var target = entity("type:" + "a".repeat(64), "TYPE");
        var fixture = fixture(resolved(SOURCE), List.of(relation(0, "RETURN_TYPE", PARAMETER, 9, SOURCE)),
                AnalysisMode.FULL, List.of(target), List.of());
        var local = localize(fixture, Map.of(ALIAS, List.of(target.id())));
        assertThat(local.fields().getFirst().declaredType().status()).isEqualTo(ResolutionStatus.RESOLVED_LOCAL);
        assertThat(structural(local).getFirst().resolutionStatus()).isEqualTo("RESOLVED_LOCAL");
        assertThat(local.diagnostics()).isEmpty();
        var external = new SymbolReference.External("external:" + "f".repeat(64), DESCRIPTOR,
                "fixture.jar@sha256:" + "7".repeat(64));
        var binary = fixture(resolved(external), List.of(relation(0, "RETURN_TYPE", PARAMETER, 9, external)),
                AnalysisMode.FULL, List.of(), List.of());
        assertThat(localize(binary, Map.of())).isEqualTo(binary);
    }

    @Test void equalValuesAtDistinctSpansDoNotCollapseAndIdenticalDiagnosticIdentityDeduplicates() {
        var relations = List.of(relation(0, "FIELD_TYPE", FIELD, 0, SOURCE),
                relation(1, "GENERAL_TYPE_REFERENCE", FIELD, 0, SOURCE),
                relation(2, "PARAMETER_TYPE", FIELD, 18, SOURCE));
        var result = localize(fixture(resolved(SOURCE), relations, AnalysisMode.DEGRADED, List.of(), List.of()), Map.of());
        var actual = structural(result);
        assertThat(actual.get(0).diagnosticIds()).isEqualTo(actual.get(1).diagnosticIds());
        assertThat(actual.get(2).diagnosticIds()).isNotEqualTo(actual.get(0).diagnosticIds());
        assertThat(result.diagnostics()).hasSize(3);
    }

    @Test void conflictingRecordAtTheSameDiagnosticIdentityIsRejected() {
        var collision = DiagnosticFactory.create(DiagnosticCode.SYMBOL_UNRESOLVED, DiagnosticSeverity.ERROR,
                DiagnosticStage.RESOLUTION, DOCUMENT.coordinates().spanFromUtf16(FILE, 0, 8),
                Map.of("descriptor", DESCRIPTOR, "expected_kind", "TYPE"), List.of(FIELD), DiagnosticDisposition.MODE_DOWNGRADED);
        var fixture = fixture(resolved(SOURCE), List.of(), AnalysisMode.DEGRADED, List.of(), List.of(collision));
        assertThatThrownBy(() -> localize(fixture, Map.of())).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("identity collides");
    }

    @Test void alreadyMalformedIncompleteInputIsNotRepairedWithoutALateTransition() {
        var malformed = new ResolutionResult<SymbolReference>(true, true, ResolutionStatus.UNRESOLVED,
                null, List.of(), DESCRIPTOR, "MALFORMED_INPUT", List.of(), null, null, null);
        var fixture = fixture(malformed, List.of(), AnalysisMode.DEGRADED, List.of(), List.of());
        assertThat(localize(fixture, Map.of())).isEqualTo(fixture);
    }

    @ParameterizedTest
    @EnumSource(value = ResolutionStatus.class, names = {"NOT_ATTEMPTED", "NOT_APPLICABLE", "EXCLUDED", "RECOVERED_PARTIAL", "FAILED"})
    void otherStatusesAndTheirExistingEvidenceAreUnchanged(ResolutionStatus status) {
        var diagnostic = DiagnosticFactory.create(DiagnosticCode.SYMBOL_UNRESOLVED, DiagnosticSeverity.WARNING,
                DiagnosticStage.RESOLUTION, DOCUMENT.coordinates().spanFromUtf16(FILE, 0, 8),
                Map.of("descriptor", DESCRIPTOR, "expected_kind", "TYPE"), List.of(FIELD), DiagnosticDisposition.MODE_DOWNGRADED);
        var target = new ResolutionResult<SymbolReference>(true, status != ResolutionStatus.NOT_ATTEMPTED,
                status, null, List.of(), DESCRIPTOR, "UNCHANGED_INPUT", List.of(diagnostic.diagnosticId()), null, null, "native-evidence:unchanged");
        var fixture = fixture(target, List.of(), AnalysisMode.DEGRADED, List.of(), List.of(diagnostic));
        assertThat(localize(fixture, Map.of())).isEqualTo(fixture);
    }

    @Test void projectExcludedReferenceRetainsItsIdentityAndScopeEvidence() {
        var excluded = new SymbolReference.ProjectExcluded("type:" + "a".repeat(64), DESCRIPTOR, "root:" + "b".repeat(64));
        var target = ResolutionResult.<SymbolReference>resolved(ResolutionStatus.RESOLVED_PROJECT_EXCLUDED, excluded, DESCRIPTOR);
        var fixture = fixture(target, List.of(), AnalysisMode.FULL, List.of(), List.of());
        assertThat(localize(fixture, Map.of())).isEqualTo(fixture);
    }

    @Test void missingFieldDisplayDescriptorFallsBackToItsSourceTypeSpelling() {
        var target = ResolutionResult.<SymbolReference>resolved(ResolutionStatus.RESOLVED_EXTERNAL, SOURCE, null);
        var result = localize(fixture(target, List.of(), AnalysisMode.DEGRADED, List.of(), List.of()), Map.of());
        assertDiagnostic(result, result.fields().getFirst().declaredType().diagnosticIds(), FIELD, "TYPE", "D");
        assertThat(result.fields().getFirst().declaredType().descriptor()).isNull();
    }

    @Test void sourceFactAndAliasTraversalOrdersDoNotChangeTheResult() {
        var first = entity("type:" + "a".repeat(64), "TYPE");
        var second = entity("type:" + "b".repeat(64), "TYPE");
        var a = relation(0, "FIELD_TYPE", FIELD, 0, SOURCE);
        var b = relation(1, "RETURN_TYPE", PARAMETER, 9, SOURCE);
        var left = localize(fixture(resolved(SOURCE), List.of(a, b), AnalysisMode.FULL,
                List.of(first, second), List.of()), Map.of(ALIAS, List.of(first.id(), second.id())));
        var right = localize(fixture(resolved(SOURCE), List.of(b, a), AnalysisMode.FULL,
                List.of(second, first), List.of()), Map.of(ALIAS, List.of(second.id(), first.id())));
        assertThat(right).isEqualTo(left);
    }

    private void assertDiagnostic(RepresentationBundle result, List<String> ids, String anchor, String expectedKind, String descriptor) {
        assertThat(ids).hasSize(1);
        assertThat(result.diagnostics()).filteredOn(d -> ids.contains(d.diagnosticId())).singleElement().satisfies(d -> {
            assertThat(d.code()).isEqualTo(DiagnosticCode.SYMBOL_UNRESOLVED);
            assertThat(d.parameters()).isEqualTo(Map.of("descriptor", descriptor, "expected_kind", expectedKind));
            assertThat(d.relatedFactIds()).containsExactly(anchor);
            assertThat(d.stage()).isEqualTo(DiagnosticStage.RESOLUTION);
            assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARNING);
            assertThat(d.disposition()).isEqualTo(DiagnosticDisposition.MODE_DOWNGRADED);
            assertThat(d.diagnosticId()).isEqualTo(DiagnosticFactory.recomputeId(d.code(), d.stage(), d.location(), d.parameters(), d.relatedFactIds()));
        });
    }
    private void assertCoverage(RepresentationBundle before, RepresentationBundle after) {
        assertThat(after.coverage().observedCandidates()).isEqualTo(3);
        assertThat(after.coverage().terminalCandidates()).isEqualTo(3);
        assertThat(after.coverage().denominatorDefinitions()).isEqualTo(before.coverage().denominatorDefinitions());
        assertThat(after.coverage().events()).filteredOn(e -> e.candidate().sourceKey().equals(FIELD + "#declaredType"))
                .singleElement().satisfies(e -> {
                    assertThat(e.terminalState()).isEqualTo(TerminalState.EMITTED_UNRESOLVED);
                    assertThat(e.diagnosticIds()).isEqualTo(after.fields().getFirst().declaredType().diagnosticIds());
                    assertThat(e.causeCode()).isEqualTo(after.fields().getFirst().declaredType().causeCode());
                });
        assertThat(after.coverage().events()).filteredOn(e -> e.candidate().dimension() != CoverageDimension.RESOLUTION)
                .containsExactlyElementsOf(before.coverage().events().stream().filter(e -> e.candidate().dimension() != CoverageDimension.RESOLUTION).toList());
        assertThat(CoverageSummary.deriveCanonical(after.coverage().events(), after.coverage().denominatorDefinitions()).conserved()).isTrue();
        assertThat(after.extensions().getFirst().payload().get("native_candidate_universe"))
                .isEqualTo(before.extensions().getFirst().payload().get("native_candidate_universe"));
        assertThat((List<JavaStaticSemanticsExtension.FamilyCoverage>) after.extensions().getFirst().payload().get("coverage_families"))
                .allSatisfy(c -> { assertThat(c.observedNative()).isEqualTo(c.terminalCount()); assertThat(c.silentLoss()).isZero(); });
    }
    private ResolutionResult<SymbolReference> resolved(SymbolReference target) {
        return ResolutionResult.<SymbolReference>resolved(ResolutionStatus.RESOLVED_EXTERNAL, target, DESCRIPTOR)
                .withTypeEvidence(null, null, "native-evidence:field-fixture");
    }
    private EntityRecord entity(String id, String kind) {
        return new EntityRecord(id, "fixture-key-" + id, kind, "Bound", DESCRIPTOR, "Bound", null, FILE,
                null, null, "DECLARED_SOURCE", "INCLUDED", List.of(), List.of());
    }
    private JavaStaticSemanticsExtension.StructuralRelationFact relation(int index, String kind, String source, int offset, SymbolReference.External target) {
        return new JavaStaticSemanticsExtension.StructuralRelationFact("relation:" + String.format("%064x", index + 1),
                "fixture-relation-" + index, kind, source, "D", "RESOLVED_EXTERNAL", FlatResolutionTargetCodec.encodeExternal(target),
                DOCUMENT.coordinates().spanFromUtf16(FILE, offset, offset + 1), DOCUMENT.text().substring(offset, offset + 1),
                "EXTERNAL_TERMINAL", List.of(), List.of("JPR-REL-004", "JPR-RES-001"));
    }
    private RepresentationBundle fixture(ResolutionResult<SymbolReference> target,
            List<JavaStaticSemanticsExtension.StructuralRelationFact> relations, AnalysisMode mode,
            List<EntityRecord> targets, List<DiagnosticRecord> diagnostics) {
        var field = new FieldRecord(FIELD, OWNER, 0, "D", target, DOCUMENT.coordinates().spanFromUtf16(FILE, 0, 8),
                "D field;", "HANDWRITTEN", List.of("JPR-ENT-003", "JPR-RES-001"));
        List<CoverageEvent> events = List.of(new CoverageEvent(new CandidateKey(CoverageDimension.RESOLUTION,
                "resolution.candidate", FIELD + "#declaredType"), TerminalState.EMITTED, null),
                new CoverageEvent(new CandidateKey(CoverageDimension.ENTITY, "declaration", FIELD), TerminalState.EMITTED, null),
                new CoverageEvent(new CandidateKey(CoverageDimension.LEXICAL, "lexical", FIELD), TerminalState.EMITTED, null));
        Map<String, String> definitions = Map.of("resolution.candidate", "count=1", "declaration", "count=1", "lexical", "count=1");
        var coverage = new CoverageSummary("1", 3, 3, CoverageSummary.terminalBucketsFor(events), 0, true, events, definitions,
                Map.of("resolution.candidate", true, "declaration", true, "lexical", true), 0, CoverageInvariantStatus.SATISFIED, List.of("JPR-COV-001"));
        Map<String, List<String>> terminals = new LinkedHashMap<>();
        relations.forEach(r -> terminals.computeIfAbsent("relation." + r.kind(), k -> new ArrayList<>()).add(r.terminal()));
        var extension = new JavaStaticSemanticsExtension(JavaStaticSemanticsExtension.SCHEMA_VERSION,
                JavaStaticSemanticsExtension.PROFILE_ID, "analysis:fixture", FILE, List.of(), relations, List.of(), List.of(),
                JavaStaticSemanticsExtension.coverage(terminals), List.of("JPR-REL-004"));
        var record = new ExtensionRecord("extension:fixture", "org.mono2micro.java.staticsemantics", "1",
                JavaStaticSemanticsExtension.PROFILE_ID, true, List.of(FILE), "fixture", List.of("JPR-REL-004"), extension.toPayload());
        var analysis = new AnalysisManifest("analysis:fixture", "2.1", "m2m-id-v1", mode, mode, "science", "implementation", "scope",
                new SemanticEnvironmentRecord("environment", "jdk", "21", "manual", List.of(), List.of(), List.of(), List.of(), List.of()), List.of(), List.of());
        var entities = new ArrayList<>(targets); entities.add(entity(FIELD, "FIELD")); entities.add(entity(OWNER, "TYPE"));
        return new RepresentationBundle(analysis, List.of(), List.of(), List.of(), List.of(), List.of(), entities,
                List.of(), List.of(), List.of(field), List.of(), List.of(), List.of(), List.of(), List.of(), diagnostics, coverage, List.of(record));
    }
    @SuppressWarnings("unchecked")
    private List<JavaStaticSemanticsExtension.StructuralRelationFact> structural(RepresentationBundle bundle) {
        return (List<JavaStaticSemanticsExtension.StructuralRelationFact>) bundle.extensions().getFirst().payload().get("structural_relations");
    }
    private RepresentationBundle localize(RepresentationBundle bundle, Map<String, List<String>> aliases) {
        return new RunLevelReferenceLocalizer().localize(new AggregatedPreLocalizationBundle(bundle,
                Map.of("module:main", aliases), Map.of(FILE, "module:main"), Map.of("module:main", List.of())));
    }
}
