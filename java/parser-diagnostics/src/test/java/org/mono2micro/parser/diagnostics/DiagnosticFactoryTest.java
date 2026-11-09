package org.mono2micro.parser.diagnostics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.source.SourcePosition;
import org.mono2micro.parser.source.SourceSpan;

class DiagnosticFactoryTest {
    @Test
    void identifiersIgnoreMapAndFactEnumerationOrder() {
        var first = DiagnosticFactory.create(DiagnosticCode.SYMBOL_UNRESOLVED, DiagnosticSeverity.ERROR,
                DiagnosticStage.RESOLUTION, null,
                new LinkedHashMap<>(Map.of("expected_kind", "METHOD", "descriptor", "a.b()")),
                List.of("z", "a"),
                DiagnosticDisposition.FILE_PARTIAL);
        var reversed = new LinkedHashMap<String, String>();
        reversed.put("descriptor", "a.b()");
        reversed.put("expected_kind", "METHOD");
        var second = DiagnosticFactory.create(DiagnosticCode.SYMBOL_UNRESOLVED, DiagnosticSeverity.ERROR,
                DiagnosticStage.RESOLUTION, null, reversed, List.of("a", "z"),
                DiagnosticDisposition.FILE_PARTIAL);
        assertThat(first.diagnosticId()).isEqualTo(second.diagnosticId());
        assertThat(first.code().stableCode()).isEqualTo("M2M-SYMBOL-UNRESOLVED");
    }

    @Test
    void identifiersAreStableAndDifferentEvidenceLocationsDoNotCollide() {
        SourceSpan firstLocation = new SourceSpan("file:neutral", 10, 14, 10, 14,
                new SourcePosition(2, 3), new SourcePosition(2, 7));
        SourceSpan secondLocation = new SourceSpan("file:neutral", 20, 24, 20, 24,
                new SourcePosition(3, 3), new SourcePosition(3, 7));
        Map<String, String> parameters = Map.of("expected_kind", "SYMBOL", "descriptor", "value");

        var first = DiagnosticFactory.create(DiagnosticCode.SYMBOL_UNRESOLVED, DiagnosticSeverity.WARNING,
                DiagnosticStage.RESOLUTION, firstLocation, parameters, List.of(), DiagnosticDisposition.CONTINUED);
        var repeated = DiagnosticFactory.create(DiagnosticCode.SYMBOL_UNRESOLVED, DiagnosticSeverity.WARNING,
                DiagnosticStage.RESOLUTION, firstLocation, parameters, List.of(), DiagnosticDisposition.CONTINUED);
        var second = DiagnosticFactory.create(DiagnosticCode.SYMBOL_UNRESOLVED, DiagnosticSeverity.WARNING,
                DiagnosticStage.RESOLUTION, secondLocation, parameters, List.of(), DiagnosticDisposition.CONTINUED);

        assertThat(repeated.diagnosticId()).isEqualTo(first.diagnosticId());
        assertThat(second.diagnosticId()).isNotEqualTo(first.diagnosticId());
    }

    @Test
    void identifiersAreExactlyRecomputableFromSerializedIngredients() {
        SourceSpan location = new SourceSpan("file:neutral", 10, 15, 10, 15,
                new SourcePosition(2, 3), new SourcePosition(2, 8));
        Map<String, String> parameters = Map.of("expected_kind", "SYMBOL", "descriptor", "value");
        var warning = DiagnosticFactory.create(DiagnosticCode.SYMBOL_UNRESOLVED, DiagnosticSeverity.WARNING,
                DiagnosticStage.RESOLUTION, location, parameters, List.of(), DiagnosticDisposition.CONTINUED);
        var error = DiagnosticFactory.create(DiagnosticCode.SYMBOL_UNRESOLVED, DiagnosticSeverity.ERROR,
                DiagnosticStage.RESOLUTION, location, parameters, List.of(), DiagnosticDisposition.FILE_PARTIAL);
        assertThat(warning.diagnosticId()).as("synthetic legacy collision").isEqualTo(error.diagnosticId());
        assertThat(DiagnosticFactory.recomputeId(warning.code(), warning.stage(), warning.location(),
                warning.parameters(), warning.relatedFactIds())).isEqualTo(warning.diagnosticId());
    }

    @Test void stageAndClosedParameterVocabulariesMatchAdr0005() {
        assertThat(DiagnosticStage.valueOf("BUILD_EXECUTION")).isEqualTo(DiagnosticStage.BUILD_EXECUTION);
        Map<DiagnosticCode, Map<String, String>> valid = Map.of(
                DiagnosticCode.BUILD_MODEL_INCOMPLETE,
                Map.of("build_unit_id", "unit:1", "completeness_status", "INCOMPLETE"),
                DiagnosticCode.BUILD_EXECUTION_FAILED,
                Map.of("build_unit_id", "unit:1", "failure_locus", "plugin:compile"),
                DiagnosticCode.SCOPE_EXCLUSION_APPLIED,
                Map.of("build_unit_id", "unit:1", "inclusion_state", "EXCLUDED"),
                DiagnosticCode.SYMBOL_UNRESOLVED,
                Map.of("descriptor", "missing.Type", "expected_kind", "TYPE"),
                DiagnosticCode.MODE_DOWNGRADED,
                Map.of("requested_mode", "FULL", "achieved_mode", "DEGRADED", "cause", "BUILD_EXECUTION_FAILED"),
                DiagnosticCode.GENERATED_MEMBER_GAP,
                Map.of("owner_entity_id", "type:1", "member_kind", "CONSTRUCTOR"));

        valid.forEach((code, parameters) -> {
            assertThat(DiagnosticFactory.create(code, DiagnosticSeverity.WARNING,
                    code == DiagnosticCode.BUILD_EXECUTION_FAILED ? DiagnosticStage.BUILD_EXECUTION
                            : DiagnosticStage.EXTRACTION,
                    null, parameters, List.of(), DiagnosticDisposition.CONTINUED).parameters())
                    .containsExactlyInAnyOrderEntriesOf(parameters);
            var extra = new LinkedHashMap<>(parameters);
            extra.put("frontend_detail", "forbidden");
            assertThatThrownBy(() -> DiagnosticFactory.create(code, DiagnosticSeverity.WARNING,
                    DiagnosticStage.EXTRACTION, null, extra, List.of(), DiagnosticDisposition.CONTINUED))
                    .isInstanceOf(IllegalArgumentException.class);
            var missing = new LinkedHashMap<>(parameters);
            missing.remove(missing.keySet().iterator().next());
            assertThatThrownBy(() -> DiagnosticFactory.create(code, DiagnosticSeverity.WARNING,
                    DiagnosticStage.EXTRACTION, null, missing, List.of(), DiagnosticDisposition.CONTINUED))
                    .isInstanceOf(IllegalArgumentException.class);
        });
    }
}
