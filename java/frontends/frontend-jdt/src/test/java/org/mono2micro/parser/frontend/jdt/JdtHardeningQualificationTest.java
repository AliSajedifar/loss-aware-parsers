package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.mono2micro.parser.contract.AnalysisIds;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.serialization.BundleSerializer;
import org.mono2micro.parser.validation.harness.EvidenceKind;
import org.mono2micro.parser.validation.harness.EvidenceSidecar;
import org.mono2micro.parser.validation.harness.EvidenceSidecarReader;
import org.mono2micro.parser.validation.harness.EvidenceSidecarWriter;
import org.mono2micro.parser.validation.harness.NativeEvidenceCollector;
import org.mono2micro.parser.validation.harness.NativeEvidenceLeakageGuard;
import org.mono2micro.parser.validation.harness.SyntheticFixtureExecutor;
import org.mono2micro.parser.validation.harness.SyntheticFixtureLoader;

class JdtHardeningQualificationTest {
    @TempDir Path temporary;

    @Test void nativeProblemAndRecoveryEvidenceIsIntegrityBoundAndIdentityNeutral() throws Exception {
        Path root = repositoryRoot();
        Path fixture = root.resolve("fixtures/B01-incomplete-classpath");
        var topology = new SyntheticFixtureLoader().loadTopology(fixture, "removed-dependency");
        var provider = new JdtFrontendProvider();
        var collector = new NativeEvidenceCollector();
        var captured = new SyntheticFixtureExecutor().executeTopology(topology, provider, collector);
        var uncaptured = new SyntheticFixtureExecutor().executeTopology(topology, provider);
        BundleSerializer serializer = new BundleSerializer();
        var serialized = serializer.serialize(captured.bundle());
        var uncapturedSerialized = serializer.serialize(uncaptured.bundle());
        JsonNode canonical = serializer.readValidated(serialized.bytes());
        collector.attachCanonicalReferences(canonical);

        assertThat(captured.bundle().analysis().analysisId())
                .isEqualTo(uncaptured.bundle().analysis().analysisId());
        assertThat(serialized.bytes()).isEqualTo(uncapturedSerialized.bytes());
        assertThat(collector.nativeRecords()).isNotEmpty()
                .anySatisfy(record -> {
                    assertThat(record.kind().name()).isEqualTo("NATIVE_MESSAGE");
                    assertThat(record.attributes()).containsKeys("problemIdentifier", "severity",
                            "sourceFileId", "sourceStartUtf16", "sourceEndUtf16Exclusive");
                    assertThat(record.content()).isNotBlank();
                })
                .anySatisfy(record -> assertThat(record.kind().name())
                        .isIn("RECOVERY_TRACE", "ENVIRONMENT_CONTEXT"));

        EvidenceSidecar sidecar = EvidenceSidecar.create(captured.bundle().analysis().analysisId(),
                "execution:jdt-evidence", "JDT", provider.descriptor(), collector.evidenceRecords(),
                Map.of("cell", 1L), Map.of("used", 1L), Map.of("javaVersion", "21"));
        sidecar.validateAgainst(provider.descriptor());
        sidecar.validateReferences(canonicalFactIds(canonical));
        new NativeEvidenceLeakageGuard().validate(canonical, sidecar);
        Path path = temporary.resolve("jdt-evidence-sidecar.json");
        new EvidenceSidecarWriter().writeNew(path, sidecar);
        EvidenceSidecar readback = new EvidenceSidecarReader().readValidated(path);
        assertThat(readback).isEqualTo(sidecar);
        assertThat(readback.records()).anyMatch(record -> record.kind() == EvidenceKind.NATIVE_MESSAGE);
        assertThat(readback.integrityHash()).matches("[0-9a-f]{64}");
    }

    private static Set<String> canonicalFactIds(JsonNode canonical) {
        Set<String> result = new HashSet<>();
        collectIds(canonical, result);
        return Set.copyOf(result);
    }

    private static void collectIds(JsonNode node, Set<String> output) {
        if (node.isObject()) {
            for (String field : List.of("id", "entity_id", "diagnostic_id")) {
                JsonNode value = node.get(field);
                if (value != null && value.isTextual()) output.add(value.asText());
            }
            node.elements().forEachRemaining(value -> collectIds(value, output));
        } else if (node.isArray()) {
            node.forEach(value -> collectIds(value, output));
        }
    }

    private static Path repositoryRoot() {
        Path current = Path.of("").toAbsolutePath().normalize();
        while (current != null && !Files.isRegularFile(current.resolve("mvnw.cmd"))) current = current.getParent();
        if (current == null) throw new IllegalStateException("Unable to locate repository root");
        return current;
    }
}
