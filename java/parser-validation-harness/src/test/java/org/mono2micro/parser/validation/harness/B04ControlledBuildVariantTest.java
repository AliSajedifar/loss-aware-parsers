package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.AnalysisMode;
import org.mono2micro.parser.diagnostics.DiagnosticCode;
import org.mono2micro.parser.diagnostics.DiagnosticStage;

class B04ControlledBuildVariantTest {
    private final Path fixture = Path.of("..", "fixtures", "B04-broken-build")
            .toAbsolutePath().normalize();

    @Test void normalConfigurationExecutesSuccessfully() throws Exception {
        var result = new ControlledBuildVariantRunner().run(fixture, "normal");

        assertThat(result.discoveryComplete()).isTrue();
        assertThat(result.buildModelComplete()).isTrue();
        assertThat(result.buildExecutionAttempted()).isTrue();
        assertThat(result.buildExecutionSucceeded()).isTrue();
        assertThat(result.semanticFallbackAvailable()).isTrue();
    }

    @Test void invalidCompilerReleaseFailsWhileTheSameSourceRemainsDiscoverable() throws Exception {
        byte[] before = Files.readAllBytes(fixture.resolve("project/src/main/java/b04/StillParsable.java"));

        var result = new ControlledBuildVariantRunner().run(fixture, "broken-non-source-build");

        assertThat(result.discoveryComplete()).isTrue();
        assertThat(result.buildModelComplete()).isTrue();
        assertThat(result.buildExecutionAttempted()).isTrue();
        assertThat(result.buildExecutionSucceeded()).isFalse();
        assertThat(result.semanticFallbackAvailable()).isTrue();
        assertThat(result.evidenceCodes()).isNotEmpty();
        assertThat(Files.readAllBytes(fixture.resolve("project/src/main/java/b04/StillParsable.java")))
                .containsExactly(before);
    }

    @Test void manualModelDoesNotPretendThatABuildWasExecuted() throws Exception {
        var result = new ControlledBuildVariantRunner().run(fixture, "manual-model");

        assertThat(result.discoveryComplete()).isTrue();
        assertThat(result.buildModelComplete()).isTrue();
        assertThat(result.buildExecutionAttempted()).isFalse();
        assertThat(result.buildExecutionSucceeded()).isFalse();
        assertThat(result.semanticFallbackAvailable()).isTrue();
        assertThat(result.evidenceCodes()).containsExactly("MANUAL_MODEL_APPLIED");
    }

    @Test void allVariantsProduceBundlesAndOnlyTheBrokenExecutionDegrades() throws Exception {
        var loader = new SyntheticFixtureLoader();
        var executor = new SyntheticFixtureExecutor();
        var normal = executor.execute(loader.loadVariant(fixture, "normal")).bundle();
        var broken = executor.execute(loader.loadVariant(fixture, "broken-non-source-build")).bundle();
        var manual = executor.execute(loader.loadVariant(fixture, "manual-model")).bundle();

        assertThat(normal.analysis().achievedMode()).isEqualTo(AnalysisMode.FULL);
        assertThat(normal.buildUnits()).singleElement()
                .satisfies(unit -> assertThat(unit.completenessStatus()).isEqualTo("COMPLETE"));
        assertThat(manual.analysis().achievedMode()).isEqualTo(AnalysisMode.FULL);
        assertThat(manual.buildUnits()).singleElement()
                .satisfies(unit -> assertThat(unit.completenessStatus()).isEqualTo("COMPLETE"));
        assertThat(broken.analysis().achievedMode()).isEqualTo(AnalysisMode.DEGRADED);
        assertThat(broken.buildUnits()).singleElement()
                .satisfies(unit -> assertThat(unit.completenessStatus()).isEqualTo("INCOMPLETE"));
        assertThat(broken.diagnostics()).extracting(value -> value.code())
                .contains(DiagnosticCode.BUILD_EXECUTION_FAILED, DiagnosticCode.MODE_DOWNGRADED)
                .doesNotContain(DiagnosticCode.BUILD_MODEL_INCOMPLETE);
        assertThat(broken.diagnostics()).filteredOn(value -> value.code() == DiagnosticCode.BUILD_EXECUTION_FAILED)
                .singleElement().satisfies(value -> {
                    assertThat(value.stage()).isEqualTo(DiagnosticStage.BUILD_EXECUTION);
                    assertThat(value.parameters().get("failure_locus"))
                            .isEqualTo("COMPILER_CONFIGURATION_NOT_SOURCE");
                });
        for (var bundle : java.util.List.of(normal, broken, manual)) {
            assertThat(bundle.sourceFiles()).hasSize(1);
            assertThat(bundle.entities()).hasSize(3);
            assertThat(bundle.relations()).hasSize(3);
            assertThat(bundle.coverage().denominatorDefinitions()).doesNotContainKey("build_execution");
        }
        assertThat(broken.entities()).isEqualTo(normal.entities()).isEqualTo(manual.entities());
        assertThat(broken.relations()).isEqualTo(normal.relations()).isEqualTo(manual.relations());
    }
}
