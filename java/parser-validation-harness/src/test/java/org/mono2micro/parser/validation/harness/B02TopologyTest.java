package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.diagnostics.DiagnosticCode;

/**
 * B02 technical execution. Every assertion here is about the input topology and the execution that
 * actually happened. None of them treats a technical observation as independent scientific review.
 */
class B02TopologyTest {
    private static final PublicOracleFixtures SELECTION = PublicOracleFixtures.current();
    private final Path fixture = SELECTION.packageRoot().resolve("fixtures/B02-missing-module");
    private final ObjectMapper yaml = new ObjectMapper(new YAMLFactory());

    @Test void duplicateFqnLivesInTwoDifferentBuildUnitsAndResolutionSubjectOnlyInLib() throws Exception {
        var manifest = yaml.readTree(Files.readAllBytes(fixture.resolve("fixture.yaml")));
        var contract = manifest.path("topology_contract");
        List<String> duplicateUnits = new ArrayList<>();
        contract.path("duplicate_fqn_build_units").forEach(value -> duplicateUnits.add(value.asText()));
        Path app = fixture.resolve("modules/app");
        Path lib = fixture.resolve("modules/lib");
        Path altlib = fixture.resolve("modules/altlib");

        assertThat(contract.path("resolution_subject").asText()).isEqualTo("api.Target");
        assertThat(Files.exists(app.resolve("src/main/java/api/Target.java"))).isFalse();
        assertThat(Files.readString(app.resolve("src/main/java/app/UseShared.java")))
                .contains("api.Target value");
        assertThat(Files.isRegularFile(lib.resolve("src/main/java/api/Target.java"))).isTrue();
        assertThat(Files.isRegularFile(lib.resolve("src/main/java/dup/Shared.java"))).isTrue();
        assertThat(Files.isRegularFile(altlib.resolve("src/main/java/dup/Shared.java"))).isTrue();
        assertThat(Files.readString(lib.resolve("src/main/java/dup/Shared.java"))).contains("return \"lib\"");
        assertThat(Files.readString(altlib.resolve("src/main/java/dup/Shared.java"))).contains("return \"altlib\"");
        assertThat(duplicateUnits).containsExactly("modules/lib", "modules/altlib");
    }

    /** MAJOR-6: technical configuration must not pre-author the scientific resolution outcome. */
    @Test void variantManifestsDeclareInputConditionsAndPolicyButNoExpectedResolutionState() throws Exception {
        for (String variantId : List.of("complete", "missing-module", "excluded-module")) {
            Path path = fixture.resolve("variants").resolve(variantId + ".yaml");
            var variant = yaml.readTree(Files.readAllBytes(path));

            assertThat(variant.has("resolution_state")).as(variantId + " must not declare an outcome").isFalse();
            assertThat(Files.readString(path)).as(variantId).doesNotContain("resolution_state");
            assertThat(variant.path("resolution_requested").asBoolean())
                    .as(variantId + " declares resolution as requested execution policy").isTrue();
            assertThat(variant.path("resolution_profile").asText()).isEqualTo("DECLARED_TARGETS");
        }
        try (var files = Files.walk(fixture.resolve("variants"))) {
            for (Path file : files.filter(Files::isRegularFile).toList())
                assertThat(Files.readString(file)).as(file.getFileName().toString())
                        .doesNotContain("NOT_ATTEMPTED").doesNotContain("RESOLVED_PROJECT_EXCLUDED");
        }
    }

    /** MAJOR-5: the executor iterates every applicable build unit and source root, not just the first. */
    @Test void completeVariantExecutesEveryActiveBuildUnitAndSourceRoot() throws Exception {
        var topology = new SyntheticFixtureLoader().loadTopology(fixture, "complete");
        var execution = SELECTION.executeReference(topology);

        assertThat(topology.buildUnits()).extracting(LoadedFixtureBuildUnit::path)
                .containsExactly("modules/altlib", "modules/app", "modules/lib");
        assertThat(execution.analyzedUnitPaths()).containsExactly("modules/altlib", "modules/app", "modules/lib");
        assertThat(execution.files()).extracting(FixtureTopologyExecution.FileExecution::relativePath)
                .containsExactly("modules/altlib/src/main/java/dup/Shared.java",
                        "modules/app/src/main/java/app/UseShared.java",
                        "modules/lib/src/main/java/api/Target.java",
                        "modules/lib/src/main/java/dup/Shared.java");
        assertThat(execution.unit("modules/lib").files()).hasSize(2);
        assertThat(execution.files()).extracting(FixtureTopologyExecution.FileExecution::sourceRootPath)
                .containsExactly("modules/altlib/src/main/java", "modules/app/src/main/java",
                        "modules/lib/src/main/java", "modules/lib/src/main/java");
        assertThat(execution.files()).extracting(FixtureTopologyExecution.FileExecution::buildUnitId)
                .hasSize(4).doesNotContain((String) null);
        assertThat(execution.files().stream()
                .map(FixtureTopologyExecution.FileExecution::buildUnitId).distinct().toList())
                .as("one identity per build unit, shared by that unit's files").hasSize(3);
        assertThat(execution.files()).extracting(FixtureTopologyExecution.FileExecution::fileId)
                .doesNotHaveDuplicates().hasSize(4);
    }

    /** Duplicate FQNs in different build units must stay identity-isolated. */
    @Test void duplicateFqnInTwoBuildUnitsProducesDistinctPerUnitIdentities() throws Exception {
        var execution = SELECTION.executeReference(
                new SyntheticFixtureLoader().loadTopology(fixture, "complete"));

        var libShared = fileExecution(execution, "modules/lib/src/main/java/dup/Shared.java");
        var altShared = fileExecution(execution, "modules/altlib/src/main/java/dup/Shared.java");

        assertThat(libShared.buildUnitId()).isNotEqualTo(altShared.buildUnitId());
        assertThat(libShared.sourceRootId()).isNotEqualTo(altShared.sourceRootId());
        assertThat(libShared.fileId()).isNotEqualTo(altShared.fileId());
        assertThat(qualifiedNames(execution, libShared)).contains("dup.Shared");
        assertThat(qualifiedNames(execution, altShared)).contains("dup.Shared");
        assertThat(typeIds(execution, libShared))
                .doesNotContainAnyElementsOf(typeIds(execution, altShared));
    }

    /** A missing build unit is not analyzed and its region is absent from the scope universe. */
    @Test void missingVariantExcludesTheAbsentUnitFromExecutionAndScope() throws Exception {
        var topology = new SyntheticFixtureLoader().loadTopology(fixture, "missing-module");
        var execution = SELECTION.executeReference(topology);

        assertThat(execution.analyzedUnitPaths()).containsExactly("modules/altlib", "modules/app");
        assertThat(execution.unitPathsWith(BuildUnitParticipation.MISSING)).containsExactly("modules/lib");
        assertThat(execution.unit("modules/lib").files()).isEmpty();
        assertThat(execution.files()).extracting(FixtureTopologyExecution.FileExecution::relativePath)
                .doesNotContain("modules/lib/src/main/java/api/Target.java",
                        "modules/lib/src/main/java/dup/Shared.java");

        var app = fileExecution(execution, "modules/app/src/main/java/app/UseShared.java");
        assertThat(execution.bundle().scopeDecisions()).filteredOn(decision ->
                decision.subjectId().equals(app.fileId())).singleElement();
        assertThat(execution.bundle().buildUnits()).filteredOn(unit ->
                unit.id().equals(app.buildUnitId())).singleElement().satisfies(unit ->
                        assertThat(unit.modulePath()).isEqualTo("modules/app"));
        assertThat(execution.bundle().sourceRoots()).filteredOn(root ->
                root.id().equals(app.sourceRootId())).extracting(root -> root.path())
                .containsExactly("modules/app/src/main/java");
    }

    /** An excluded build unit is known to scope but still not analyzed. */
    @Test void excludedVariantKeepsTheUnitInScopeAsExcludedWithoutAnalyzingIt() throws Exception {
        var execution = SELECTION.executeReference(
                new SyntheticFixtureLoader().loadTopology(fixture, "excluded-module"));

        assertThat(execution.analyzedUnitPaths()).containsExactly("modules/altlib", "modules/app");
        assertThat(execution.unitPathsWith(BuildUnitParticipation.EXCLUDED)).containsExactly("modules/lib");
        assertThat(execution.unit("modules/lib").files()).isEmpty();
    }

    @Test void requestedResolutionImplementsTheThreeNormativeTopologyStates() throws Exception {
        var loader = new SyntheticFixtureLoader();
        var executor = SELECTION;
        var completeRun = executor.executeReference(loader.loadTopology(fixture, "complete"));
        var missingRun = executor.executeReference(loader.loadTopology(fixture, "missing-module"));
        var excludedRun = executor.executeReference(loader.loadTopology(fixture, "excluded-module"));
        var complete = fieldResolution(completeRun);
        var missing = fieldResolution(missingRun);
        var excluded = fieldResolution(excludedRun);

        assertThat(complete.status()).isEqualTo(ResolutionStatus.RESOLVED_LOCAL);
        assertThat(complete.target()).isInstanceOf(SymbolReference.Local.class);
        assertThat(completeRun.bundle().entities()).extracting(value -> value.id())
                .contains(((SymbolReference.Local) complete.target()).stableId());
        assertThat(excluded.status()).isEqualTo(ResolutionStatus.RESOLVED_PROJECT_EXCLUDED);
        assertThat(excluded.target()).isInstanceOf(SymbolReference.ProjectExcluded.class);
        var excludedTarget = (SymbolReference.ProjectExcluded) excluded.target();
        assertThat(excludedRun.bundle().sourceRoots()).filteredOn(root -> root.id().equals(excludedTarget.scopeRootId()))
                .singleElement().satisfies(root -> assertThat(root.inclusionState()).isEqualTo("EXCLUDED"));
        assertThat(excludedRun.bundle().scopeDecisions()).filteredOn(decision ->
                        decision.subjectId().equals(excludedTarget.scopeRootId()))
                .singleElement().satisfies(decision -> assertThat(decision.inclusionState()).isEqualTo("EXCLUDED"));
        assertThat(excludedRun.bundle().diagnostics()).extracting(value -> value.code())
                .contains(DiagnosticCode.SCOPE_EXCLUSION_APPLIED);
        assertThat(missing.status()).isEqualTo(ResolutionStatus.UNRESOLVED);
        assertThat(missing.target()).isNull();
        assertThat(missing.causeCode()).isNotBlank();

        // The frozen lifecycle does not alter the independently observed topology states.
        var review = yaml.readTree(Files.readAllBytes(fixture.resolve("oracle/review.yaml")));
        assertThat(review.path("review_status").asText()).isEqualTo("FROZEN");
        assertThat(review.path("reviewer").asText()).isEqualTo(SELECTION.reviewer("B02"));
        assertThat(review.path("reviewed_expected_hashes").isObject()).isTrue();
        assertThat(review.path("reviewed_expected_hashes")).isNotEmpty();
        assertThat(review.path("reviewed_input_hashes").isObject()).isTrue();
        assertThat(review.path("reviewed_input_hashes")).isNotEmpty();
        assertThat(review.path("implementation_output_may_update_oracle").asBoolean(true)).isFalse();
        var frozen = loader.loadVariant(fixture, "complete");
        assertThat(OracleLifecycle.validate(review, frozen.expectedFactDrafts())).isEmpty();
        frozen.oracleSnapshot().assertUnchanged();
    }

    @Test void matchingNamesWithoutAliasesAndAliasesWithoutVisibilityCannotBecomeLocal() throws Exception {
        var topology = new SyntheticFixtureLoader().loadTopology(fixture, "complete");
        var executor = new ResolutionCompatibilityFixtureV1();
        var visibleTopology = executor.withDependency(topology, true);
        var hiddenTopology = executor.withDependency(visibleTopology, false);
        assertThat(visibleTopology.buildUnits()).filteredOn(unit -> unit.path().equals("modules/app"))
                .singleElement().satisfies(unit -> assertThat(unit.dependencyEdges())
                        .containsExactly("modules/app->modules/lib"));
        assertThat(hiddenTopology.buildUnits()).filteredOn(unit -> unit.path().equals("modules/app"))
                .singleElement().satisfies(unit -> assertThat(unit.dependencyEdges()).isEmpty());
        assertThat(hiddenTopology.buildUnits()).filteredOn(unit -> !unit.path().equals("modules/app"))
                .containsExactlyElementsOf(visibleTopology.buildUnits().stream()
                        .filter(unit -> !unit.path().equals("modules/app")).toList());

        // The ratified complete topology permits the exact alias only across the app -> lib edge.
        var visible = executor.executeTopology(visibleTopology, true, true);
        var local = fieldResolution(visible);
        assertThat(local.status()).isEqualTo(ResolutionStatus.RESOLVED_LOCAL);
        assertThat(local.target()).isInstanceOfSatisfying(SymbolReference.Local.class, target ->
                assertThat(typeIds(visible, fileExecution(visible,
                        "modules/lib/src/main/java/api/Target.java"))).contains(target.stableId()));
        var noAlias = executor.executeTopology(visibleTopology, false, true);
        assertThat(fieldResolution(noAlias).status()).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL);
        assertThat(fieldResolution(noAlias).target()).isInstanceOf(SymbolReference.External.class);

        // The existing late-field contract supplies evidence for visibility loss; it does not
        // require throwing after that missing diagnostic has been completed by the localizer.
        var hidden = executor.executeTopology(hiddenTopology, true, false);
        var unresolved = fieldResolution(hidden);
        assertThat(unresolved.status()).isEqualTo(ResolutionStatus.UNRESOLVED);
        assertThat(unresolved.requested()).isTrue();
        assertThat(unresolved.attempted()).isTrue();
        assertThat(unresolved.target()).isNull();
        assertThat(unresolved.candidates()).isEmpty();
        assertThat(unresolved.causeCode()).isEqualTo("EXACT_SOURCE_ALIAS_NOT_VISIBLE");
        assertThat(unresolved.diagnosticIds()).hasSize(1);
        var field = hidden.bundle().fields().stream().filter(value ->
                "api.Target".equals(value.declaredTypeSyntax())).findFirst().orElseThrow();
        assertThat(hidden.bundle().diagnostics()).filteredOn(diagnostic ->
                unresolved.diagnosticIds().contains(diagnostic.diagnosticId())).singleElement().satisfies(diagnostic -> {
                    assertThat(diagnostic.code()).isEqualTo(DiagnosticCode.SYMBOL_UNRESOLVED);
                    assertThat(diagnostic.stage()).isEqualTo(org.mono2micro.parser.diagnostics.DiagnosticStage.RESOLUTION);
                    assertThat(diagnostic.disposition()).isEqualTo(org.mono2micro.parser.diagnostics.DiagnosticDisposition.MODE_DOWNGRADED);
                    assertThat(diagnostic.parameters()).containsEntry("descriptor", "api.Target").containsEntry("expected_kind", "TYPE");
                    assertThat(diagnostic.relatedFactIds()).containsExactly(field.entityId());
                    assertThat(diagnostic.location()).isEqualTo(field.declarationSpan());
                });
        for (var execution : List.of(visible, noAlias, hidden)) {
            assertThat(execution.bundle().coverage().conserved()).isTrue();
            assertThat(execution.bundle().coverage().silentLossCount()).isZero();
        }
        assertThat(hidden.bundle().coverage().observedCandidates())
                .isEqualTo(visible.bundle().coverage().observedCandidates());
        assertThat(hidden.bundle().analysis().achievedMode())
                .isEqualTo(org.mono2micro.parser.contract.AnalysisMode.DEGRADED);
        topology.oracleSnapshot().assertUnchanged();
    }

    @Test void completeRunRejectsUnknownDependencyAndMissingExcludedRootDecision() throws Exception {
        var loader = new SyntheticFixtureLoader();
        var topology = loader.loadTopology(fixture, "complete");
        var units = topology.buildUnits().stream().map(unit -> new LoadedFixtureBuildUnit(unit.path(),
                unit.buildSystem(), unit.sourceRoots(), unit.participation(), unit.completeness(),
                unit.path().equals("modules/altlib") ? List.of("unknown-module")
                        : unit.dependencyEdges(), unit.files())).toList();
        var invalid = new LoadedFixtureTopology(topology.fixtureRoot(), topology.fixtureId(),
                topology.fixtureStatus(), topology.manifest(), topology.variantId(), topology.variant(),
                units, topology.oracleSnapshot());
        assertThatThrownBy(() -> new ResolutionCompatibilityFixtureV1().executeTopology(invalid))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("unknown");

        var serializer = new org.mono2micro.parser.serialization.BundleSerializer();
        var excluded = new ResolutionCompatibilityFixtureV1()
                .executeTopology(loader.loadTopology(fixture, "excluded-module")).bundle();
        var tree = serializer.readValidated(serializer.serialize(excluded).bytes());
        var decisions = (com.fasterxml.jackson.databind.node.ArrayNode) tree.path("scope_decisions");
        for (int index = decisions.size() - 1; index >= 0; index--)
            if ("SOURCE_ROOT".equals(decisions.get(index).path("subject_kind").asText())
                    && "EXCLUDED".equals(decisions.get(index).path("inclusion_state").asText()))
                decisions.remove(index);
        assertThatThrownBy(() -> serializer.readValidated(new ObjectMapper().writeValueAsBytes(tree)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("scope decision");
    }

    @Test void transitiveVisibilityDoesNotInventDirectDependencyEdges() throws Exception {
        var topology = new SyntheticFixtureLoader().loadTopology(fixture, "complete");
        var units = topology.buildUnits().stream().map(unit -> new LoadedFixtureBuildUnit(unit.path(),
                unit.buildSystem(), unit.sourceRoots(), unit.participation(), unit.completeness(),
                unit.path().equals("modules/altlib") ? List.of("modules/app")
                        : unit.dependencyEdges(), unit.files())).toList();
        var chained = new LoadedFixtureTopology(topology.fixtureRoot(), topology.fixtureId(),
                topology.fixtureStatus(), topology.manifest(), topology.variantId(), topology.variant(),
                units, topology.oracleSnapshot());
        var bundle = new ResolutionCompatibilityFixtureV1().executeTopology(chained).bundle();
        var app = bundle.buildUnits().stream().filter(unit -> unit.modulePath().equals("modules/app"))
                .findFirst().orElseThrow();
        var library = bundle.buildUnits().stream().filter(unit -> unit.modulePath().equals("modules/lib"))
                .findFirst().orElseThrow();
        assertThat(bundle.buildUnits()).filteredOn(unit -> unit.modulePath().equals("modules/altlib"))
                .singleElement().satisfies(unit -> assertThat(unit.dependencyEdges())
                        .doesNotContain(library.id()).contains("modules/app"));
        assertThat(app.dependencyEdges()).containsExactly("modules/app->modules/lib");
    }

    @ParameterizedTest
    @ValueSource(strings = {"path", "id", "arrow"})
    void aggregationPreservesDeclaredDirectEdgeRepresentation(String representation) throws Exception {
        var original = new SyntheticFixtureLoader().loadTopology(fixture, "complete");
        var prepared = SELECTION.prepare(original);
        var baseline = SELECTION.executeReference(original);
        String libraryId = baseline.bundle().buildUnits().stream().filter(u -> u.modulePath().equals("modules/lib"))
                .findFirst().orElseThrow().id();
        String edge = switch (representation) {
            case "id" -> libraryId;
            case "path" -> "modules/lib";
            default -> "modules/app->modules/lib";
        };
        var units = prepared.topology().buildUnits().stream().map(unit -> unit.path().equals("modules/app")
                ? new LoadedFixtureBuildUnit(unit.path(), unit.buildSystem(), unit.sourceRoots(), unit.participation(),
                        unit.completeness(), List.of(edge), unit.files()) : unit).toList();
        var control = new LoadedFixtureTopology(original.fixtureRoot(), original.fixtureId(), original.fixtureStatus(),
                original.manifest(), original.variantId(), original.variant(), units, original.oracleSnapshot());
        var execution = new SyntheticFixtureExecutor().executeTopologyWithProviderDecorator(control,
                provider -> new NeutralReferenceInputsV2().observations(provider, prepared));
        assertThat(fieldResolution(execution).status()).isEqualTo(ResolutionStatus.RESOLVED_LOCAL);
        assertThat(execution.bundle().buildUnits()).filteredOn(unit -> unit.modulePath().equals("modules/app"))
                .singleElement().satisfies(unit -> assertThat(unit.dependencyEdges()).containsExactly(edge));
        assertThat(execution.bundle().buildUnits()).filteredOn(unit -> !unit.modulePath().equals("modules/app"))
                .allSatisfy(unit -> assertThat(unit.dependencyEdges()).isEmpty());
    }

    @Test void everyVariantProducesOneRunBundleWithClosedMultiFileReferences() throws Exception {
        var loader = new SyntheticFixtureLoader();
        var executor = SELECTION;
        for (String variant : List.of("complete", "excluded-module", "missing-module")) {
            var topology = loader.loadTopology(fixture, variant);
            var execution = executor.executeReference(topology);
            var bundle = execution.bundle();
            assertThat(bundle.repositorySnapshots()).singleElement();
            assertThat(bundle.sourceFiles()).hasSize(topology.buildUnits().stream()
                    .mapToInt(unit -> unit.files().size()).sum());
            assertThat(bundle.buildUnits()).hasSize(topology.buildUnits().size());
            assertThat(bundle.sourceFiles()).extracting(value -> value.id()).doesNotHaveDuplicates();
            assertThat(bundle.entities()).extracting(value -> value.id()).doesNotHaveDuplicates();
            assertThat(bundle.fields()).allSatisfy(field -> {
                assertThat(bundle.entities()).extracting(value -> value.id()).contains(field.entityId());
                assertThat(bundle.entities()).extracting(value -> value.id()).contains(field.ownerTypeId());
            });
        }
    }

    /** Multi-source callers must explicitly use the run-level topology API. */
    @Test void singleFileCompatibilityEntryPointRefusesAMultiSourceTopology() {
        assertThatThrownBy(() -> new SyntheticFixtureLoader().load(fixture))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("declares 4 source files")
                .hasMessageContaining("loadTopology/executeTopology");
    }

    private org.mono2micro.parser.contract.resolution.ResolutionResult<
            org.mono2micro.parser.contract.resolution.SymbolReference> fieldResolution(
            FixtureTopologyExecution execution) {
        return execution.bundle().fields().stream()
                .filter(field -> "api.Target".equals(field.declaredTypeSyntax())).findFirst().orElseThrow()
                .declaredType();
    }

    private FixtureTopologyExecution.FileExecution fileExecution(FixtureTopologyExecution execution, String path) {
        return execution.files().stream().filter(file -> file.relativePath().equals(path)).findFirst()
                .orElseThrow(() -> new AssertionError("Not executed: " + path));
    }

    private List<String> qualifiedNames(FixtureTopologyExecution execution,
                                        FixtureTopologyExecution.FileExecution file) {
        return execution.bundle().entities().stream()
                .filter(entity -> file.fileId().equals(entity.fileId()))
                .map(entity -> entity.qualifiedName()).toList();
    }

    private List<String> typeIds(FixtureTopologyExecution execution,
                                 FixtureTopologyExecution.FileExecution file) {
        var entityIds = execution.bundle().entities().stream()
                .filter(entity -> file.fileId().equals(entity.fileId()))
                .map(entity -> entity.id()).collect(java.util.stream.Collectors.toSet());
        return execution.bundle().javaTypes().stream().map(type -> type.entityId())
                .filter(entityIds::contains).toList();
    }
}
