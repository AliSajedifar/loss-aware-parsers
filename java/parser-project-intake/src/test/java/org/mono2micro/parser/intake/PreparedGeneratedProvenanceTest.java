package org.mono2micro.parser.intake;

import static org.assertj.core.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.zip.CRC32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.project.BuildUnit;
import org.mono2micro.parser.project.Completeness;
import org.mono2micro.parser.project.ResolutionEnvironment;
import org.mono2micro.parser.repository.BuildSystem;

class PreparedGeneratedProvenanceTest {
    @Test void realUnitAndRepositoryManifestsMatchAndMutableJarsRemainFresh(@TempDir Path temp) throws Exception {
        Path service = jar(temp.resolve("service.jar"), "fixture.ProcessorA");
        Path plain = jar(temp.resolve("plain.jar"), null);
        List<String> cp = List.of(service.toString(), plain.toString());
        for (boolean declared : new boolean[] {true, false}) {
            var metadata = metadata(cp, declared);
            var maven = unit("unit:maven", "m", BuildSystem.MAVEN, cp);
            var gradle = unit("unit:gradle", "g", BuildSystem.GRADLE, List.of(plain.toString(), service.toString()));
            var ledger = ledger(true);
            var prepared = GeneratedSourceProvenanceDetector.prepare(metadata, ledger, List.of(maven, gradle));
            assertThat(prepared.inspectRepository()).isEqualTo(GeneratedSourceProvenanceDetector.inspect(metadata, ledger));
            for (var unit : List.of(maven, gradle)) {
                var manifest = prepared.inspect(unit);
                assertThat(manifest).isEqualTo(GeneratedSourceProvenanceDetector.inspect(metadata, ledger, unit));
                assertThat(manifest.observedGeneratedJavaPaths()).hasSize(1);
                assertThat(manifest.annotationProcessorExecution()).isFalse();
                assertThat(manifest.processorArtifacts()).hasSize(1);
            }
            assertThat(prepared.inspect(maven).generatedSourceRoots())
                    .isNotEqualTo(prepared.inspect(gradle).generatedSourceRoots());
            var before = prepared.inspect(maven);
            long length = Files.size(service);
            jar(service, declared ? "fixture.ProcessorB" : "fixture.ProcessorC");
            assertThat(Files.size(service)).isEqualTo(length);
            var after = prepared.inspect(maven);
            assertThat(after).isEqualTo(GeneratedSourceProvenanceDetector.inspect(metadata, ledger, maven));
            assertThat(after.provenanceSha256()).isNotEqualTo(before.provenanceSha256());
            assertThat(prepared.inspectRepository()).isEqualTo(GeneratedSourceProvenanceDetector.inspect(metadata, ledger));
            var reordered = unit(maven.id(), maven.path(), maven.buildSystem(), List.of(plain.toString(), service.toString()));
            assertThatThrownBy(() -> prepared.inspect(reordered))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("differs from prepared intake");
            var next = GeneratedSourceProvenanceDetector.prepare(metadata, ledger(false), List.of(maven, gradle));
            assertThat(next.inspect(maven)).isEqualTo(GeneratedSourceProvenanceDetector.inspect(metadata, ledger(false), maven));
            assertThat(next.inspect(maven).provenanceSha256()).isNotEqualTo(after.provenanceSha256());
            assertThat(maven.diagnosticIds()).isEmpty();
            assertThat(gradle.diagnosticIds()).isEmpty();
        }
    }

    @Test void onlyDependencyFreeUnitsReuseCompleteImmutableManifests() throws Exception {
        var metadata = metadata(List.of(), true);
        var unit = unit("unit:empty", "m", BuildSystem.MAVEN, List.of());
        var prepared = GeneratedSourceProvenanceDetector.prepare(metadata, ledger(true), List.of(unit));
        var first = prepared.inspect(unit);
        assertThat(prepared.inspect(unit)).isSameAs(first);
        assertThat(first).isEqualTo(GeneratedSourceProvenanceDetector.inspect(metadata, ledger(true), unit));
    }

    private static BuildUnit unit(String id, String path, BuildSystem system, List<String> cp) {
        return new BuildUnit(id, path, system, 21, List.of(),
                new ResolutionEnvironment("jdk-21", cp, List.of(), Map.of(), Completeness.COMPLETE));
    }

    private static JavaPathScopeLedger ledger(boolean mavenGenerated) {
        return JavaPathScopeLedger.of(List.of(
                new JavaPathScopeEntry("m/target/generated-sources/annotations/M.java",
                        mavenGenerated ? JavaPathScopeTerminal.EXCLUDED_GENERATED : JavaPathScopeTerminal.RESOLUTION_ONLY, "policy"),
                new JavaPathScopeEntry("g/build/generated/sources/annotationProcessor/java/main/G.java",
                        JavaPathScopeTerminal.EXCLUDED_GENERATED, "policy")));
    }

    private static SemanticBuildMetadata metadata(List<String> cp, boolean declared) throws Exception {
        Map<String, String> origins = new java.util.HashMap<>();
        if (declared) for (String path : cp) origins.put(path, "fixture:" + Path.of(path).getFileName()
                + "@sha256:" + Hashing.sha256HexOfFile(Path.of(path)));
        return new SemanticBuildMetadata(BuildSystem.MAVEN, "3.9.12", 21, cp,
                "0".repeat(64), "1".repeat(64), "2".repeat(64), cp.size(), cp.size(),
                Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), origins);
    }

    private static Path jar(Path path, String processor) throws Exception {
        byte[] content = (processor == null ? "ordinary" : processor + "\n").getBytes(StandardCharsets.UTF_8);
        CRC32 crc = new CRC32(); crc.update(content);
        JarEntry entry = new JarEntry(processor == null ? "ordinary.txt"
                : "META-INF/services/javax.annotation.processing.Processor");
        entry.setMethod(JarEntry.STORED); entry.setSize(content.length); entry.setCrc(crc.getValue()); entry.setTime(0L);
        try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(path))) {
            output.putNextEntry(entry); output.write(content); output.closeEntry();
        }
        return path;
    }
}
