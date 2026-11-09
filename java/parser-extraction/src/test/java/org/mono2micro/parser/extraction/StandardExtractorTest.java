package org.mono2micro.parser.extraction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.coverage.CoverageInvariantException;
import org.mono2micro.parser.coverage.CoverageLedger;
import org.mono2micro.parser.coverage.TerminalState;
import org.mono2micro.parser.frontend.NormalizationDrop;
import org.mono2micro.parser.frontend.ParseStatus;
import org.mono2micro.parser.frontend.ParsedUnit;

class StandardExtractorTest {
    @Test void rejectsUnexplainedNativeCandidateLoss() {
        var unit = new ParsedUnit("file:test", ParseStatus.PARSED_FULL, List.of(), List.of(), List.of(),
                Map.of("declaration", 1L, "invocation", 0L));
        assertThatThrownBy(() -> new StandardExtractor().extract(unit,
                query -> ResolutionResult.notAttempted("TEST"), new CoverageLedger()))
                .isInstanceOf(CoverageInvariantException.class).hasMessageContaining("SILENT_LOSS");
    }

    @Test void keepsAnnotationObservationDropsInTheAnnotationCoverageDimension() {
        var unit = new ParsedUnit("file:test", ParseStatus.PARSED_FULL, List.of(), List.of(), List.of(),
                Map.of("declaration", 0L, "invocation", 0L, "annotation", 1L, "comment", 0L),
                List.of(new NormalizationDrop("annotation", "file:test|annotation|7:18", "TEST_DROP")));
        var coverage = new CoverageLedger();

        new StandardExtractor().extract(unit, query -> ResolutionResult.notAttempted("TEST"), coverage);

        assertThat(coverage.freeze().events()).singleElement().satisfies(event -> {
            assertThat(event.candidate().dimension().name()).isEqualTo("ANNOTATION");
            assertThat(event.candidate().kind()).isEqualTo("annotation.record");
            assertThat(event.terminalState()).isEqualTo(TerminalState.DROPPED_EXPLICIT);
            assertThat(event.causeCode()).isEqualTo("TEST_DROP");
        });
    }

    @Test void rejectsUnknownNormalizationObservationFamilies() {
        var unit = new ParsedUnit("file:test", ParseStatus.PARSED_FULL, List.of(), List.of(), List.of(),
                Map.of("declaration", 0L, "invocation", 0L, "annotation", 0L, "comment", 0L),
                List.of(new NormalizationDrop("annotation-unknown", "file:test|unknown|7:18", "TEST_DROP")));

        assertThatThrownBy(() -> new StandardExtractor().extract(unit,
                query -> ResolutionResult.notAttempted("TEST"), new CoverageLedger()))
                .isInstanceOf(CoverageInvariantException.class)
                .hasMessageContaining("Unknown normalization coverage observation family: annotation-unknown");
    }
}
