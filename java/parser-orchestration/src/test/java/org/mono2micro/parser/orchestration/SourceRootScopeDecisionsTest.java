package org.mono2micro.parser.orchestration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.AnalysisMode;
import org.mono2micro.parser.coverage.CoverageLedger;
import org.mono2micro.parser.identity.IdentityKeyBuilders;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.representation.*;
import org.mono2micro.parser.scope.*;

class SourceRootScopeDecisionsTest {
    private static final ScopeManifest POLICY = new ScopeManifest("root-metadata-test", List.of(
            new ScopeRule("src/main", ScopeInclusion.INCLUDED, SourceRole.PRODUCTION, "declared production"),
            new ScopeRule("src/test", ScopeInclusion.EXCLUDED, SourceRole.TEST, "declared exclusion")));
    private static final List<SourceRootRecord> ROOTS = List.of(
            root("src/main", "PRODUCTION", "INCLUDED"), root("src/test", "TEST", "EXCLUDED"),
            root("unresolved", "UNKNOWN", "UNRESOLVED"));
    private static final Map<String,String> ROLES = ROOTS.stream().collect(
            java.util.stream.Collectors.toMap(SourceRootRecord::id, root -> "APPLICATION"));

    @Test void declaredPolicyCompletesIncludedExcludedAndUnresolvedRootsWithoutEmittedFiles() {
        var completed = SourceRootScopeDecisions.complete(bundle(List.of()), POLICY, ROLES);
        assertThat(completed.sourceFiles()).isEmpty();
        assertThat(completed.scopeDecisions()).extracting(ScopeDecisionRecord::inclusionState)
                .containsExactlyInAnyOrder("INCLUDED", "EXCLUDED", "UNRESOLVED");
        assertThat(completed.scopeDecisions()).filteredOn(d -> d.inclusionState().equals("UNRESOLVED"))
                .singleElement().satisfies(d -> assertThat(d.reason()).isEqualTo("NO_MATCHING_SCOPE_RULE"));
        assertThat(SourceRootScopeDecisions.complete(completed, POLICY, ROLES)).isEqualTo(completed);
    }

    @Test void incompleteOrContradictoryMetadataIsRejectedWithoutRepairingIt() {
        assertThatThrownBy(() -> SourceRootScopeDecisions.complete(bundle(List.of()), POLICY, Map.of()))
                .hasMessageContaining("exact root inventory");
        var completed = SourceRootScopeDecisions.complete(bundle(List.of()), POLICY, ROLES);
        var d = completed.scopeDecisions().getFirst();
        assertThatThrownBy(() -> SourceRootScopeDecisions.complete(bundle(List.of(d,d)), POLICY, ROLES))
                .hasMessageContaining("multiple run-level scope decisions");
        var contradictory = new ScopeDecisionRecord(d.id(), d.semanticKey(), d.subjectId(), d.subjectKind(),
                d.path(), "INCLUDED".equals(d.inclusionState()) ? "EXCLUDED" : "INCLUDED", d.sourceSetRole(),
                d.origin(), d.componentRole(), d.reason(), d.evidenceRefs(), d.requirementRefs());
        assertThatThrownBy(() -> SourceRootScopeDecisions.complete(bundle(List.of(contradictory)), POLICY, ROLES))
                .hasMessageContaining("conflicts with declared policy");
        var unrelated = new ScopeManifest("different", List.of(
                new ScopeRule("src", ScopeInclusion.INCLUDED, SourceRole.PRODUCTION, "different")));
        assertThatThrownBy(() -> SourceRootScopeDecisions.complete(completed, unrelated, ROLES))
                .hasMessageContaining("differs from the analysis manifest");
    }

    private static SourceRootRecord root(String path, String role, String inclusion) {
        var key=IdentityKeyBuilders.sourceRoot("unit:declared", path, role, "MANIFEST");
        return new SourceRootRecord(new IdentityService().idFor(key).value(), key.canonicalString(),
                "unit:declared", path, role, "MANIFEST", inclusion, List.of("JPR-SCOPE-001"));
    }
    private static RepresentationBundle bundle(List<ScopeDecisionRecord> decisions) {
        var environment=new SemanticEnvironmentRecord("hash", "neutral", "21", "manual", List.of(),
                List.of(), List.of(), List.of(), List.of());
        var manifest=new AnalysisManifest("analysis:neutral", "2.1", "m2m-id-v1", AnalysisMode.FULL,
                AnalysisMode.FULL, "scientific", "implementation", POLICY.checksum(), environment,
                List.of("JPR-SCOPE-001"), List.of());
        // A metadata-only unit test, deliberately not presented as a serialized complete analysis.
        return new RepresentationBundle(manifest, List.of(), List.of(), ROOTS, decisions,
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), new CoverageLedger().freeze(), List.of());
    }
}
