package org.mono2micro.parser.orchestration;

import static org.assertj.core.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.*;
import org.mono2micro.parser.coverage.*;
import org.mono2micro.parser.identity.*;
import org.mono2micro.parser.representation.*;

class RunLevelBuildUnitClosureTest {
    private static final RepositorySnapshotRecord SNAPSHOT = snapshot();
    private static final BuildUnitRecord SOURCE = unit("source", "INCOMPLETE", List.of("diagnostic:generated-gap"));
    private static final BuildUnitRecord TARGET = unit("resolution", "COMPLETE", List.of());
    private static final BuildUnitRecord SIBLING = unit("sibling", "COMPLETE", List.of());
    private static final Map<String, String> OWNERS = Map.of("module:source", SOURCE.id(),
            "module:resolution", TARGET.id(), "module:sibling", SIBLING.id());
    private static final Map<String, List<String>> EDGES = Map.of("module:source", List.of("module:resolution"),
            "module:resolution", List.of(), "module:sibling", List.of());

    @Test void supplementaryOwnersPreserveFineGraphAndProjectOnlyDeclaredCanonicalEdges() {
        var result = aggregate(List.of(TARGET, SIBLING), OWNERS);
        assertThat(result.moduleDependenciesForLocalization()).isEqualTo(EDGES);
        var output = result.unwrapForLocalization();
        assertThat(output.buildUnits()).hasSize(3);
        var source = output.buildUnits().stream().filter(u -> u.id().equals(SOURCE.id())).findFirst().orElseThrow();
        assertThat(source.dependencyEdges()).containsExactly(TARGET.id()).doesNotContain(SIBLING.id());
        assertThat(source).usingRecursiveComparison().ignoringFields("dependencyEdges").isEqualTo(SOURCE);
        assertThat(output.buildUnits()).contains(TARGET, SIBLING);
        assertThat(output.sourceFiles()).isEqualTo(input().unwrap().sourceFiles());
        assertThat(output.sourceRoots()).isEqualTo(input().unwrap().sourceRoots());
        assertThat(output.coverage().observedCandidates()).isZero();
        assertThat(result.localReferenceAliasesForLocalization()).isEmpty();
    }

    @Test void duplicateSupplementaryOwnerFailsEvenWhenBytesAgree() {
        assertThatThrownBy(() -> aggregate(List.of(TARGET, TARGET, SIBLING), OWNERS)).hasMessageContaining("Duplicate");
    }
    @Test void sourceDerivedMetadataCannotBeReplacedBySupplementaryCompleteRecord() {
        var complete = unit("source", "COMPLETE", List.of());
        assertThatThrownBy(() -> aggregate(List.of(complete, TARGET, SIBLING), OWNERS)).hasMessageContaining("conflicting");
    }
    @Test void missingPreparedOwnerFailsClosed() {
        assertThatThrownBy(() -> aggregate(List.of(TARGET), OWNERS)).hasMessageContaining("exact BuildUnit universe");
    }
    @Test void extraUnknownSupplementaryOwnerFailsClosed() {
        assertThatThrownBy(() -> aggregate(List.of(TARGET, SIBLING, unit("unknown", "COMPLETE", List.of())), OWNERS))
                .hasMessageContaining("unknown supplementary");
    }
    @Test void sourceOwnershipSubstitutionFailsEvenWhenOwnerUniverseMatches() {
        var swapped = new TreeMap<>(OWNERS);
        swapped.put("module:source", TARGET.id()); swapped.put("module:resolution", SOURCE.id());
        assertThatThrownBy(() -> aggregate(List.of(TARGET, SIBLING), swapped)).hasMessageContaining("multiple canonical BuildUnits");
    }
    @Test void unknownModuleAndMissingModuleMapEntriesFailClosed() {
        var changed = new TreeMap<>(OWNERS); changed.remove("module:sibling");
        assertThatThrownBy(() -> aggregate(List.of(TARGET, SIBLING), changed)).isInstanceOf(IllegalArgumentException.class);
        changed.put("module:unknown", SIBLING.id());
        assertThatThrownBy(() -> aggregate(List.of(TARGET, SIBLING), changed)).hasMessageContaining("exact BuildUnit universe");
    }
    @Test void staleSupplementaryIdentityFailsClosed() {
        var stale = new BuildUnitRecord(TARGET.id(), TARGET.semanticKey(), TARGET.repositorySnapshotId(), TARGET.buildSystem(),
                "different", TARGET.compilerLevel(), TARGET.compilerOptions(), TARGET.orderedClasspath(), TARGET.orderedModulePath(),
                TARGET.dependencyEdges(), TARGET.environmentHash(), TARGET.completenessStatus(), TARGET.diagnosticIds(), TARGET.requirementRefs());
        assertThatThrownBy(() -> aggregate(List.of(stale, SIBLING), OWNERS)).hasMessageContaining("conflicting");
    }
    @Test void existingOverloadsRetainTheSourceOnlyContract() {
        var result = new RunLevelBundleAggregator().aggregate(List.of(input()));
        assertThat(result.unwrapForLocalization().buildUnits()).containsExactly(SOURCE);
        assertThat(new RunLevelBundleAggregator().aggregate(List.of(input()), Map.of("file:source", "module:source"),
                Map.of("module:source", List.of())).unwrapForLocalization()).isEqualTo(result.unwrapForLocalization());
    }
    private AggregatedPreLocalizationBundle aggregate(List<BuildUnitRecord> supplementary, Map<String, String> owners) {
        return new RunLevelBundleAggregator().aggregate(List.of(input()), Map.of("file:source", "module:source"), EDGES, supplementary, owners);
    }
    private PreLocalizationBundle input() {
        var analysis = new AnalysisManifest("analysis:neutral", "2.1", "m2m-id-v1", AnalysisMode.DEGRADED, AnalysisMode.DEGRADED,
                "science", "implementation", "scope", new SemanticEnvironmentRecord("environment", "jdk", "21", "fixture",
                List.of(), List.of(), List.of(), List.of(), List.of()), List.of(), List.of());
        var root = new SourceRootRecord("root:source", "root-key", SOURCE.id(), "source/src", "PRODUCTION", "DECLARED_BUILD", "INCLUDED", List.of());
        var file = new SourceFileRecord("file:source", "file-key", root.id(), "source/src/A.java", Hashing.sha256Hex(new byte[0]), 0,
                "UTF-8", "", 0, "", "PRODUCTION", "DECLARED_BUILD", "APPLICATION", "INCLUDED", SourceParseStatus.PARSED_FULL, List.of(), List.of());
        var coverage = new CoverageSummary("2.0.0", 0, 0, CoverageSummary.terminalBucketsFor(List.of()), 0, true, List.of(),
                Map.of("lexical.candidate", "count=0"), Map.of("lexical.candidate", true), 0, CoverageInvariantStatus.SATISFIED, List.of("JPR-COV-001"));
        var bundle = new RepresentationBundle(analysis, List.of(SNAPSHOT), List.of(SOURCE), List.of(root), List.of(), List.of(file),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), coverage, List.of());
        return new PreLocalizationBundle(bundle, Map.of());
    }
    private static RepositorySnapshotRecord snapshot() {
        var key = IdentityKeyBuilders.snapshot("neutral-owner-closure", "0".repeat(40), "1".repeat(64), "2".repeat(64));
        return new RepositorySnapshotRecord(new IdentityService().idFor(key).value(), key.canonicalString(), "neutral-owner-closure",
                "0".repeat(40), "1".repeat(64), "2".repeat(64), List.of());
    }
    private static BuildUnitRecord unit(String path, String status, List<String> diagnostics) {
        var key = IdentityKeyBuilders.buildUnit(SNAPSHOT.id(), "MAVEN", path);
        return new BuildUnitRecord(new IdentityService().idFor(key).value(), key.canonicalString(), SNAPSHOT.id(), "MAVEN", path, 17,
                Map.of("release", "17"), List.of(), List.of(), List.of(), "a".repeat(64), status, diagnostics, List.of());
    }
}
