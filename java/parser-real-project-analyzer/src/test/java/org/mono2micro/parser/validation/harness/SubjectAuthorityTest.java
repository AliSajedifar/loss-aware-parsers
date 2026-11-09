package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mono2micro.parser.scope.SourceRole;

class SubjectAuthorityTest {
    @TempDir Path temporary;

    private SealedAuthorityFixture fixture;

    @BeforeEach
    void prepare() {
        fixture = new SealedAuthorityFixture(temporary);
    }

    private Path sealedAuthority(boolean applicationStartup) throws Exception {
        return fixture.sealedAuthority(applicationStartup, "");
    }

    private Path sealedAuthority(boolean applicationStartup, String checkpoints) throws Exception {
        return fixture.sealedAuthority(applicationStartup, checkpoints);
    }

    @Test
    void derivesRepositoryScopeAndPathsOnlyFromSealedAuthority() throws Exception {
        Path authorityFile = sealedAuthority(false);

        SubjectAuthority authority = SubjectAuthority.load(authorityFile);

        assertThat(authority.subjectName()).isEqualTo("Neutral Subject");
        assertThat(authority.subjectCommit()).isEqualTo("1".repeat(40));
        assertThat(authority.outputRoot()).isEqualTo(temporary.resolve("result").toAbsolutePath().normalize());
        assertThat(authority.includedRoots()).containsExactly(
                new org.mono2micro.parser.intake.SourceRootSpec("code/production", SourceRole.PRODUCTION));
        assertThat(authority.excludedPaths()).containsExactly("code/verification", "generated-output");
        assertThat(authority.scopeManifest().rules()).extracting("pathPrefix")
                .containsExactlyInAnyOrder("code/production", "code/verification", "generated-output");
        assertThat(authority.scopeManifest().version()).isEqualTo("neutral-scope-v1");
    }

    @Test
    void rejectsAuthorityThatPermitsRuntimeMutationBeforeCreatingOutput() throws Exception {
        Path authorityFile = sealedAuthority(true);

        assertThatThrownBy(() -> SubjectAuthority.load(authorityFile))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("application_startup must be false");
        assertThat(temporary.resolve("result")).doesNotExist();
    }

    @Test
    void publicExecutableAcceptsOneAuthorityAndAtMostOneCheckpointName() {
        assertThatThrownBy(() -> RealProjectAnalyzer.main(new String[0]))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("optional checkpoint name");
        assertThatThrownBy(() -> RealProjectAnalyzer.main(new String[] {"one", "two", "three"}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("optional checkpoint name");
    }

    @Test
    void rejectsUnknownCheckpointNames() {
        assertThatThrownBy(() -> Stage7Checkpoint.parse("NOT_A_CHECKPOINT"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unknown checkpoint");
    }

    @Test
    void resolvesIndependentCreateOnceRootForEveryDeclaredCheckpoint() throws Exception {
        SubjectAuthority authority = SubjectAuthority.load(sealedAuthority(false, SealedAuthorityFixture.CHECKPOINTS));

        assertThat(authority.declaresCheckpointRoots()).isTrue();
        assertThat(authority.checkpointRoot(Stage7Checkpoint.VALIDATED_ANALYSIS_PACKAGE))
                .isEqualTo(authority.outputRoot());
        assertThat(List.of(Stage7Checkpoint.values()).stream()
                .map(authority::checkpointRoot).distinct().count())
                .isEqualTo(Stage7Checkpoint.values().length);
    }

    @Test
    void treatsAnAuthorityWithoutCheckpointsAsASingleOutputRootWorkflow() throws Exception {
        SubjectAuthority authority = SubjectAuthority.load(sealedAuthority(false));

        assertThat(authority.declaresCheckpointRoots()).isFalse();
        assertThat(authority.checkpointRoot(Stage7Checkpoint.VALIDATED_ANALYSIS_PACKAGE))
                .isEqualTo(authority.outputRoot());
        assertThatThrownBy(() -> authority.checkpointRoot(Stage7Checkpoint.DECOMPOSITION_PACKAGE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("requires a checkpoints section");
    }

    @Test
    void rejectsCheckpointRootsThatAreNotCreateOnce() {
        assertThatThrownBy(() -> SubjectAuthority.load(
                sealedAuthority(false, SealedAuthorityFixture.CHECKPOINTS.replace("overwrite_allowed: false",
                        "overwrite_allowed: true"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("create-once and non-overwriting");
    }

    @Test
    void rejectsCheckpointsThatWouldPublishIntoTheSameRoot() {
        assertThatThrownBy(() -> SubjectAuthority.load(
                sealedAuthority(false, SealedAuthorityFixture.CHECKPOINTS.replace("checkpoint-decomposition",
                        "checkpoint-projection"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must be distinct");
    }

    @Test
    void rejectsAnalysisCheckpointRootThatIsNotTheAuthorityOutputRoot() {
        assertThatThrownBy(() -> SubjectAuthority.load(
                sealedAuthority(false, SealedAuthorityFixture.CHECKPOINTS.replace(
                        "validated_analysis_package: RESULT_ROOT",
                        "validated_analysis_package: 'checkpoint-elsewhere'"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must equal output.root");
    }

    @Test
    void productionBoundaryContainsNoPilotSubjectConstantsOrSourceRootDefaults() throws Exception {
        for (Class<?> type : List.of(SubjectAuthority.class, RealProjectAnalyzer.class,
                RealProjectAnalysisWorker.class, RealProjectAnalysisFinalizer.class)) {
            String resource = "/" + type.getName().replace('.', '/') + ".class";
            byte[] bytes;
            try (var input = type.getResourceAsStream(resource)) {
                bytes = input.readAllBytes();
            }
            String constants = new String(bytes, StandardCharsets.ISO_8859_1).toLowerCase();
            assertThat(constants).doesNotContain("foodfrenzy", "92bf63a51aba3fdd7f9429f2f29ea60a67410354",
                    "src/main/java");
        }
    }
}
