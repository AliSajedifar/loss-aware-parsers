package org.mono2micro.parser.orchestration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mono2micro.parser.contract.AnalysisMode;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.coverage.*;
import org.mono2micro.parser.diagnostics.*;
import org.mono2micro.parser.identity.*;
import org.mono2micro.parser.representation.*;
import org.mono2micro.parser.source.SourceDocument;

/** Controlled aliases isolate late transitions from unrelated frontend evidence. */
class RunLevelMissingDiagnosticTest {
    private static final String ALIAS = "external:" + "a".repeat(64);
    private static final String DESCRIPTOR = "p.Choice.values()";
    private static final String FILE = "file:" + "b".repeat(64);
    private static final String SITE = "site:" + "c".repeat(64);
    private static final String CALLER = "exec:" + "d".repeat(64);
    private static final SymbolReference.External TARGET = new SymbolReference.External(
            ALIAS, DESCRIPTOR, "jdt-source-binding@sha256:" + "e".repeat(64));

    @ParameterizedTest @EnumSource(AnalysisMode.class)
    void lateMissingAliasCompletesEvidenceAndOnlyDowngradesFull(AnalysisMode mode) {
        Fixture fixture = fixture(resolved(TARGET), mode, Map.of(), List.of());
        RepresentationBundle output = localize(fixture);
        var target = output.invocationSites().getFirst().declaredTarget();
        assertThat(target.status()).isEqualTo(ResolutionStatus.UNRESOLVED);
        assertThat(target.causeCode()).isEqualTo("EXACT_SOURCE_ALIAS_NOT_VISIBLE");
        assertThat(target.target()).isNull();
        assertThat(target.candidates()).isEmpty();
        assertThat(target.nativeEvidenceReference()).isEqualTo("native-evidence:fixture");
        assertEvidenceAndCoverage(fixture, output);
        assertThat(output.analysis().achievedMode()).isEqualTo(AnalysisMode.DEGRADED);
        assertThat(output.analysis()).usingRecursiveComparison().ignoringFields("achievedMode")
                .isEqualTo(fixture.bundle().analysis());
        if (mode == AnalysisMode.FULL) {
            assertThat(output.diagnostics()).filteredOn(d -> d.code() == DiagnosticCode.MODE_DOWNGRADED)
                    .singleElement().satisfies(d -> {
                        assertThat(d.category()).isEqualTo(DiagnosticCategory.SCOPE_CONFIGURATION);
                        assertThat(d.stage()).isEqualTo(DiagnosticStage.REQUEST);
                        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARNING);
                        assertThat(d.disposition()).isEqualTo(DiagnosticDisposition.MODE_DOWNGRADED);
                        assertThat(d.parameters()).isEqualTo(Map.of("requested_mode", "FULL",
                                "achieved_mode", "DEGRADED", "cause", "INCOMPLETE_SEMANTIC_EVIDENCE"));
                        assertThat(d.relatedFactIds()).containsExactly(SITE);
                    });
        } else assertThat(output.diagnostics()).filteredOn(d ->
                d.code() == DiagnosticCode.MODE_DOWNGRADED).isEmpty();
    }

    @Test void lateAmbiguityPreservesExactCandidatesAndSharedDiagnostic() {
        var first = entity("exec:" + "1".repeat(64));
        var second = entity("exec:" + "2".repeat(64));
        Fixture fixture = fixture(resolved(TARGET), AnalysisMode.FULL,
                Map.of(ALIAS, List.of(second.id(), first.id())), List.of(first, second));
        RepresentationBundle output = localize(fixture);
        var target = output.invocationSites().getFirst().declaredTarget();
        assertThat(target.status()).isEqualTo(ResolutionStatus.AMBIGUOUS);
        assertThat(target.target()).isNull();
        assertThat(target.causeCode()).isEqualTo("EXACT_VISIBLE_SOURCE_ALIAS_AMBIGUOUS");
        assertThat(target.candidates()).containsExactly(new SymbolReference.Local(first.id(), DESCRIPTOR),
                new SymbolReference.Local(second.id(), DESCRIPTOR));
        assertEvidenceAndCoverage(fixture, output);
        assertThat(output.diagnostics()).filteredOn(d -> d.code() == DiagnosticCode.SYMBOL_AMBIGUOUS)
                .singleElement().satisfies(d -> assertThat(d.parameters()).isEqualTo(Map.of(
                        "status", "AMBIGUOUS", "cause", "EXACT_VISIBLE_SOURCE_ALIAS_AMBIGUOUS",
                        "candidate", "Choice.values()")));
    }

    @Test void alreadyDiagnosedInvocationAndPriorDowngradeEvidenceRemainUnchanged() {
        Fixture original = fixture(resolved(TARGET), AnalysisMode.FULL, Map.of(), List.of());
        RepresentationBundle diagnosed = localize(original);
        Fixture repeated = new Fixture(diagnosed, Map.of());
        RepresentationBundle output = localize(repeated);
        assertThat(output).isEqualTo(diagnosed);
        assertThat(output.diagnostics()).containsExactlyElementsOf(diagnosed.diagnostics());
    }

    @Test void visibleAndGenuineExternalSuccessRemainResolvedAndUndiagnosed() {
        var declaration = entity("exec:" + "1".repeat(64));
        RepresentationBundle visible = localize(fixture(resolved(TARGET), AnalysisMode.FULL,
                Map.of(ALIAS, List.of(declaration.id())), List.of(declaration)));
        assertThat(visible.invocationSites().getFirst().declaredTarget().status())
                .isEqualTo(ResolutionStatus.RESOLVED_LOCAL);
        assertThat(visible.diagnostics()).isEmpty();
        assertThat(visible.analysis().achievedMode()).isEqualTo(AnalysisMode.FULL);
        var external = new SymbolReference.External("external:" + "f".repeat(64), DESCRIPTOR, "jdk:21");
        Fixture fixture = fixture(resolved(external), AnalysisMode.FULL, Map.of(), List.of());
        assertThat(localize(fixture)).isEqualTo(fixture.bundle());
    }

    private void assertEvidenceAndCoverage(Fixture fixture, RepresentationBundle output) {
        var site = output.invocationSites().getFirst();
        var target = site.declaredTarget();
        assertThat(site).usingRecursiveComparison().ignoringFields("declaredTarget")
                .isEqualTo(fixture.bundle().invocationSites().getFirst());
        assertThat(target.requested()).isTrue();
        assertThat(target.attempted()).isTrue();
        assertThat(target.descriptor()).isEqualTo(DESCRIPTOR);
        assertThat(target.diagnosticIds()).hasSize(1);
        var diagnostic = output.diagnostics().stream().filter(d ->
                target.diagnosticIds().contains(d.diagnosticId())).findFirst().orElseThrow();
        assertThat(diagnostic.location()).isEqualTo(site.span());
        assertThat(diagnostic.relatedFactIds()).containsExactly(site.id());
        assertThat(diagnostic.diagnosticId()).isEqualTo(DiagnosticFactory.recomputeId(diagnostic.code(),
                diagnostic.stage(), diagnostic.location(), diagnostic.parameters(), diagnostic.relatedFactIds()));
        var relation = output.relations().getFirst();
        assertThat(relation.declaredTarget()).isSameAs(target);
        assertThat(relation.id()).isEqualTo(fixture.bundle().relations().getFirst().id());
        assertThat(relation.siteId()).isEqualTo(site.id());
        assertThat(relation.sourceId()).isEqualTo(site.callerId());
        assertThat(relation.occurrenceIndex()).isZero();
        assertThat(output.coverage().events()).hasSize(3);
        assertThat(output.coverage().events()).filteredOn(e -> e.candidate().dimension() != CoverageDimension.LEXICAL)
                .allSatisfy(e -> {
                    assertThat(e.terminalState()).isEqualTo(TerminalState.EMITTED_UNRESOLVED);
                    assertThat(e.causeCode()).isEqualTo(target.causeCode());
                    assertThat(e.diagnosticIds()).isEqualTo(target.diagnosticIds());
                });
        assertThat(output.coverage().events()).filteredOn(e -> e.candidate().dimension() == CoverageDimension.LEXICAL)
                .singleElement().satisfies(e -> assertThat(e.terminalState()).isEqualTo(TerminalState.EMITTED));
        assertThat(output.coverage().observedCandidates()).isEqualTo(3);
        assertThat(output.coverage().terminalCandidates()).isEqualTo(3);
        assertThat(output.coverage().silentLossCount()).isZero();
        assertThat(output.coverage().denominatorDefinitions()).isEqualTo(fixture.bundle().coverage().denominatorDefinitions());
        assertThat(CoverageSummary.deriveCanonical(output.coverage().events(), output.coverage().denominatorDefinitions()).conserved()).isTrue();
    }

    private ResolutionResult<SymbolReference> resolved(SymbolReference target) {
        return ResolutionResult.<SymbolReference>resolved(ResolutionStatus.RESOLVED_EXTERNAL, target, DESCRIPTOR)
                .withTypeEvidence(null, null, "native-evidence:fixture");
    }

    private EntityRecord entity(String id) {
        return new EntityRecord(id, "fixture-key-" + id, "EXECUTABLE", "values", DESCRIPTOR,
                "values()", null, FILE, null, null, "DECLARED_SOURCE", "INCLUDED", List.of(), List.of());
    }

    private Fixture fixture(ResolutionResult<SymbolReference> target, AnalysisMode mode,
            Map<String, List<String>> aliases, List<EntityRecord> entities) {
        var document = SourceDocument.decode(FILE, "Choice.values()".getBytes(java.nio.charset.StandardCharsets.UTF_8), "UTF-8");
        var site = new InvocationSiteRecord(SITE, "site-key", CALLER, FILE, "METHOD_CALL", "values",
                "Choice.values()", document.coordinates().spanFromUtf16(FILE, 0, 15), "Choice.values()", "Choice", 0,
                null, target, List.of("JPR-REL-002", "JPR-RES-001"));
        var key = SemanticKey.of(IdentityKind.RELATION, Map.of("kind", "INVOKES_DECLARED",
                "source", CALLER, "site", SITE, "target", DESCRIPTOR));
        String relationId = new IdentityService().idFor(key).value();
        var relation = new RelationRecord(relationId, key.canonicalString(), "INVOKES_DECLARED",
                CALLER, target.target(), SITE, 0, "DECLARED_TARGET", target, List.of("JPR-REL-002"));
        List<CoverageEvent> events = List.of(
                new CoverageEvent(new CandidateKey(CoverageDimension.RESOLUTION, "resolution.candidate", SITE + "#declaredTarget"), TerminalState.EMITTED, null),
                new CoverageEvent(new CandidateKey(CoverageDimension.RELATION, "relation.invocation", relationId), TerminalState.EMITTED, null),
                new CoverageEvent(new CandidateKey(CoverageDimension.LEXICAL, "extension.invocation-detail", SITE), TerminalState.EMITTED, null));
        Map<String, String> denominators = Map.of("resolution.candidate", "count=1", "relation.invocation", "count=1", "extension.invocation-detail", "count=1");
        var coverage = new CoverageSummary("1", 3, 3, CoverageSummary.terminalBucketsFor(events), 0, true,
                events, denominators, Map.of("resolution.candidate", true, "relation.invocation", true, "extension.invocation-detail", true),
                0, CoverageInvariantStatus.SATISFIED, List.of("JPR-COV-001"));
        var analysis = new AnalysisManifest("analysis:fixture", "2.1", "m2m-id-v1", mode, mode,
                "science", "implementation", "scope", new SemanticEnvironmentRecord("environment", "jdk", "21", "manual",
                List.of(), List.of(), List.of(), List.of(), List.of()), List.of(), List.of());
        return new Fixture(new RepresentationBundle(analysis, List.of(), List.of(), List.of(), List.of(),
                List.of(), entities, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(site), List.of(relation), List.of(), coverage, List.of()), aliases);
    }

    private RepresentationBundle localize(Fixture fixture) {
        return new RunLevelReferenceLocalizer().localize(new AggregatedPreLocalizationBundle(
                fixture.bundle(), Map.of("module:main", fixture.aliases()), Map.of(FILE, "module:main"),
                Map.of("module:main", List.of())));
    }

    private record Fixture(RepresentationBundle bundle, Map<String, List<String>> aliases) { }
}
