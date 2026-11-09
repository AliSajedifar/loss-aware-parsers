package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.diagnostics.*;
import org.mono2micro.parser.frontend.NativeEvidenceKind;

class JdtFailureEvidenceTest {
    @Test void boundedCauseSuppressedAndNullMessageDoNotAlterCanonicalDiagnostic() {
        RuntimeException failure = new RuntimeException((String) null, new IllegalArgumentException("nested cause"));
        failure.addSuppressed(new IllegalStateException("suppressed failure"));
        AtomicReference<String> content = new AtomicReference<>();
        var diagnostic = JdtFailureEvidence.record((kind, text, ids, attributes) -> {
            assertThat(kind).isEqualTo(NativeEvidenceKind.FAILURE);
            assertThat(ids).hasSize(1);
            assertThat(attributes).containsEntry("sourceFileId", "file:neutral")
                    .containsEntry("buildUnitId", "unit:neutral").containsEntry("operation", "JDT_PARSE_MAP");
            content.set(text); return "evidence:fixture";
        }, failure, "file:neutral", "unit:neutral");
        assertThat(content.get()).contains("(no exception message)", "cause: java.lang.IllegalArgumentException",
                "nested cause", "suppressed: java.lang.IllegalStateException", "suppressed failure");
        var original = DiagnosticFactory.create(DiagnosticCode.INTERNAL_FAILURE, DiagnosticSeverity.ERROR,
                DiagnosticStage.ADAPTER, null,
                Map.of("failure_kind", failure.getClass().getSimpleName(), "operation", "JDT_PARSE_MAP"),
                List.of(), DiagnosticDisposition.FILE_PARTIAL);
        assertThat(diagnostic).isEqualTo(original);
        RuntimeException huge = new RuntimeException("😀".repeat(10_000), failure);
        for (int i = 0; i < 30; i++) huge.addSuppressed(new RuntimeException("x".repeat(10_000)));
        JdtFailureEvidence.record((kind, text, ids, attributes) -> {
            assertThat(text.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(8192);
            assertThat(text.length()).isLessThanOrEqualTo(2048);
            return "evidence:bounded";
        }, huge, "file:neutral", "unit:neutral");
    }

    @Test void evidencePersistenceFailurePropagates() {
        RuntimeException persistence = new IllegalStateException("evidence unavailable");
        assertThatThrownBy(() -> JdtFailureEvidence.record((kind, text, ids, attributes) -> {
            throw persistence;
        }, new RuntimeException("parse failed"), "file:neutral", "unit:neutral")).isSameAs(persistence);
    }
}
