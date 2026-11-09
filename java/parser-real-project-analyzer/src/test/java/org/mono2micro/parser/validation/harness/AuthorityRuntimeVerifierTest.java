package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AuthorityRuntimeVerifierTest {
    @TempDir Path temporary;

    private SealedAuthorityFixture fixture;

    @BeforeEach void prepare() {
        fixture = new SealedAuthorityFixture(temporary);
    }

    @Test void correctSealedRuntimePassesEveryPreLaunchCheck() throws Exception {
        SubjectAuthority authority = SubjectAuthority.load(fixture.sealedAuthority(false));

        AuthorityRuntimeVerifier.Verification result =
                new AuthorityRuntimeVerifier(fixture.runtimeObservation()).verify(authority);

        assertThat(result.passed()).isTrue();
        assertThat(result.checks()).allSatisfy(check -> assertThat(check.status()).isEqualTo("PASS"));
        assertThat(result.checks()).extracting(AuthorityRuntimeVerifier.Check::name)
                .contains("parent_analyzer_jar_sha256", "executed_runtime_classpath",
                        "worker_implementation_class_sha256", "jdt_descriptor_sha256",
                        "jvm_version", "executed_schema_resource_sha256",
                        "authority_payload_sha256", "authority_classification", "authority_purpose");
        assertThat(result.verifiedRuntimeClasspath()).hasSize(2);
    }

    @Test void modifiedAnalyzerJarFailsClosed() throws Exception {
        SubjectAuthority authority = SubjectAuthority.load(fixture.sealedAuthority(false));
        AuthorityRuntimeVerifier.RuntimeObservation observation = fixture.runtimeObservation();
        Files.writeString(fixture.analyzerJar(), "tampered", StandardOpenOption.APPEND);

        assertRejectedBeforeLaunch(authority, observation, "parent_analyzer_jar_sha256");
    }

    @Test void modifiedDependencyJarFailsClosed() throws Exception {
        SubjectAuthority authority = SubjectAuthority.load(fixture.sealedAuthority(false));
        AuthorityRuntimeVerifier.RuntimeObservation observation = fixture.runtimeObservation();
        Files.writeString(fixture.dependencyJar(), "tampered", StandardOpenOption.APPEND);

        assertRejectedBeforeLaunch(authority, observation,
                "runtime_artifact_sha256:" + fixture.dependencyJar().getFileName());
    }

    @Test void modifiedJdtDescriptorFailsClosed() throws Exception {
        SubjectAuthority authority = SubjectAuthority.load(fixture.sealedAuthority(false));
        AuthorityRuntimeVerifier.RuntimeObservation observed = fixture.runtimeObservation();
        AuthorityRuntimeVerifier.RuntimeObservation changed = observation(observed,
                "c".repeat(64), observed.schemaBytes());

        assertRejectedBeforeLaunch(authority, changed, "jdt_descriptor_sha256");
    }

    @Test void wrongExecutedSchemaFailsClosed() throws Exception {
        SubjectAuthority authority = SubjectAuthority.load(fixture.sealedAuthority(false));
        AuthorityRuntimeVerifier.RuntimeObservation observed = fixture.runtimeObservation();
        AuthorityRuntimeVerifier.RuntimeObservation changed = observation(observed,
                observed.jdtDescriptorHash(), "wrong schema bytes".getBytes(StandardCharsets.UTF_8));

        assertRejectedBeforeLaunch(authority, changed, "executed_schema_resource_sha256");
    }

    @Test void wrongAuthorityClassificationFailsClosed() throws Exception {
        SubjectAuthority authority = SubjectAuthority.load(
                fixture.sealedAuthority(false, "", "UNCLASSIFIED"));

        assertRejectedBeforeLaunch(authority, fixture.runtimeObservation(), "authority_classification");
    }

    @Test void failureOccursBeforeWorkerLaunchAndPersistsLifecycleEvidence() throws Exception {
        SubjectAuthority authority = SubjectAuthority.load(fixture.sealedAuthority(false));
        AuthorityRuntimeVerifier.RuntimeObservation observation = fixture.runtimeObservation();
        Files.writeString(fixture.dependencyJar(), "tampered", StandardOpenOption.APPEND);
        RealProjectAnalyzer analyzer = new RealProjectAnalyzer(new AuthorityRuntimeVerifier(observation));

        assertThatThrownBy(() -> analyzer.run(authority))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("before worker launch")
                .hasMessageContaining("lifecycle evidence");

        assertThat(authority.outputRoot()).doesNotExist();
        Path lifecycle = RealProjectAnalyzer.runtimeFailureEvidence(authority);
        assertThat(lifecycle).isRegularFile();
        String evidence = Files.readString(lifecycle);
        assertThat(evidence).contains("\"status\" : \"FAIL\"")
                .contains("runtime_artifact_sha256:" + fixture.dependencyJar().getFileName());
    }

    private AuthorityRuntimeVerifier.RuntimeObservation observation(
            AuthorityRuntimeVerifier.RuntimeObservation source, String descriptor, byte[] schema) {
        return new AuthorityRuntimeVerifier.RuntimeObservation(source.analyzerExecutable(),
                source.runtimeArtifacts(), source.workerCodeSource(), source.workerClassBytes(), descriptor,
                source.jvmExecutable(), source.jvmHome(), source.jvmVersion(), source.jvmReleaseFile(), schema);
    }

    private void assertFailed(AuthorityRuntimeVerifier.Verification result, String checkName) {
        assertThat(result.passed()).isFalse();
        assertThat(result.checks()).filteredOn(check -> check.name().equals(checkName))
                .singleElement().extracting(AuthorityRuntimeVerifier.Check::status).isEqualTo("FAIL");
    }

    private void assertRejectedBeforeLaunch(SubjectAuthority authority,
                                            AuthorityRuntimeVerifier.RuntimeObservation observation,
                                            String checkName) {
        AuthorityRuntimeVerifier verifier = new AuthorityRuntimeVerifier(observation);
        assertFailed(verifier.verify(authority), checkName);
        assertThatThrownBy(() -> new RealProjectAnalyzer(verifier).run(authority))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("before worker launch")
                .hasMessageContaining(checkName);
        assertThat(authority.outputRoot()).doesNotExist();
        assertThat(RealProjectAnalyzer.runtimeFailureEvidence(authority)).isRegularFile();
    }
}
