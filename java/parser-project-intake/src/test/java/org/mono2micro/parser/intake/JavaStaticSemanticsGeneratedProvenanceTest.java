package org.mono2micro.parser.intake;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mono2micro.parser.contract.GeneratedSourceProvenanceManifest;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.repository.BuildSystem;

class JavaStaticSemanticsGeneratedProvenanceTest {
    @Test void processorDeclarationsProduceContentBoundFailClosedProvenance(
            @TempDir Path temporary) throws Exception {
        Path processorJar = processorJar(temporary.resolve("processor.jar"));
        String origin = "example:fixture-processor:1.0@sha256:"
                + Hashing.sha256HexOfFile(processorJar);
        SemanticBuildMetadata metadata = metadata(processorJar, origin);
        JavaPathScopeLedger scope = JavaPathScopeLedger.of(List.of(
                new JavaPathScopeEntry("src/main/java/App.java",
                        JavaPathScopeTerminal.ADMITTED_PRODUCTION, "authority-production-root"),
                new JavaPathScopeEntry("target/generated-sources/annotations/generated/MissingType.java",
                        JavaPathScopeTerminal.EXCLUDED_GENERATED, "generated-root-policy")));

        GeneratedSourceProvenanceManifest manifest =
                GeneratedSourceProvenanceDetector.inspect(metadata, scope);
        assertThat(manifest.processorArtifacts()).singleElement().satisfies(processor -> {
            assertThat(processor.artifactOrigin()).isEqualTo(origin);
            assertThat(processor.processorClasses()).containsExactly("fixture.GenerateProcessor");
        });
        assertThat(manifest.observedGeneratedJavaPaths())
                .containsExactly("target/generated-sources/annotations/generated/MissingType.java");
        assertThat(manifest.generatedSourceRoots()).containsExactly("target/generated-sources");
        assertThat(manifest.observedGeneratedJavaCount()).isEqualTo(1);
        assertThat(manifest.completenessState())
                .isEqualTo(GeneratedSourceProvenanceManifest.INCOMPLETE_UNMATERIALIZED);
        assertThat(manifest.annotationProcessorExecution()).isFalse();
        assertThat(manifest.generatedJavaAdmissionPolicy())
                .isEqualTo(GeneratedSourceProvenanceManifest.NO_GENERATED_JAVA_ADMITTED);
        assertThat(manifest.provenanceSha256()).hasSize(64);
        assertThat(manifest.hasUnmaterializedProcessorEffects()).isTrue();
        assertThat(manifest.supportsUnmaterializedTarget("generated.MissingType")).isTrue();
        assertThat(manifest.supportsUnmaterializedTarget("generated.UnrelatedMissingType")).isFalse();
        assertThat(manifest.supportsUnmaterializedTarget("ordinary.MissingType")).isFalse();
    }

    private static SemanticBuildMetadata metadata(Path jar, String origin) {
        String path = jar.toAbsolutePath().normalize().toString();
        return new SemanticBuildMetadata(BuildSystem.MAVEN, "3.9.12", 21, List.of(path),
                "0".repeat(64), "1".repeat(64), "2".repeat(64), 1, 1,
                Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(),
                Map.of(path, origin));
    }

    private static Path processorJar(Path path) throws Exception {
        try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(path))) {
            output.putNextEntry(new JarEntry(
                    "META-INF/services/javax.annotation.processing.Processor"));
            output.write("# fixture\nfixture.GenerateProcessor\n".getBytes(
                    java.nio.charset.StandardCharsets.UTF_8));
            output.closeEntry();
        }
        return path;
    }
}
