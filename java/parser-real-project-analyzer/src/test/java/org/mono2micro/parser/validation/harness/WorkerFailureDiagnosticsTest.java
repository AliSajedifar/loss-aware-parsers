package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.frontend.NativeEvidenceKind;

class WorkerFailureDiagnosticsTest {
    @Test void underlyingNativeCauseSurvivesFailureWithoutCanonicalPublication() {
        var evidence = new NativeEvidenceCollector();
        evidence.record(NativeEvidenceKind.FAILURE, "cause: temporary directory denied", Map.of());
        evidence.record(NativeEvidenceKind.ENVIRONMENT_CONTEXT, "unrelated environment details", Map.of());
        var bytes = new ByteArrayOutputStream();
        try (var out = new PrintStream(bytes)) {
            RealProjectAnalysisWorker.printNativeFailures(evidence, out);
        }
        assertThat(bytes.toString()).contains("NATIVE_FAILURE cause: temporary directory denied")
                .doesNotContain("unrelated environment details");
        assertThat(evidence.evidenceRecords()).hasSize(2);
    }
}
