package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The published analysis descriptor summarises each repetition. Process identity and outcome come
 * from the cell result, while the observed heap and worker timings exist only in the evidence
 * sidecar, so reading them from the cell result would publish a zero that looks like a measurement.
 */
class RepetitionEvidenceTest {
    @TempDir Path temporary;

    @Test void repetitionEvidenceReadsIdentityFromTheCellResultAndCostFromTheSidecar()
            throws Exception {
        Path run = Files.createDirectories(temporary.resolve("run-1"));
        Files.writeString(run.resolve("cell-result.json"), """
                {
                  "executionId": "execution:test:repetition-1",
                  "processId": 4242,
                  "jvmInstance": "4242@host",
                  "outcome": "SUCCESS",
                  "startedEpochMillis": 1000,
                  "completedEpochMillis": 4000
                }
                """, StandardCharsets.UTF_8);
        Files.writeString(run.resolve("evidence-sidecar.json"), """
                {
                  "execution_id": "execution:test:repetition-1",
                  "memory_bytes": {"used": 1350359880},
                  "timings_millis": {"analysis": 66046, "intake": 15240, "total": 191292}
                }
                """, StandardCharsets.UTF_8);

        List<Map<String, Object>> evidence = repetitionEvidence(temporary, 1);

        assertThat(evidence).hasSize(1);
        Map<String, Object> record = evidence.getFirst();
        assertThat(record).containsEntry("repetition", 1)
                .containsEntry("process_id", 4242L)
                .containsEntry("jvm_instance", "4242@host")
                .containsEntry("execution_id", "execution:test:repetition-1")
                .containsEntry("started_epoch_millis", 1000L)
                .containsEntry("completed_epoch_millis", 4000L)
                .containsEntry("used_heap_bytes", 1350359880L);
        assertThat(record.get("worker_timings_millis"))
                .isEqualTo(Map.of("analysis", 66046L, "intake", 15240L, "total", 191292L));
    }

    @Test void repetitionEvidenceOmitsCostWhenNoSidecarWasWritten() throws Exception {
        Path run = Files.createDirectories(temporary.resolve("run-1"));
        Files.writeString(run.resolve("cell-result.json"),
                "{\"executionId\":\"e\",\"processId\":7,\"jvmInstance\":\"7@host\"}\n",
                StandardCharsets.UTF_8);

        Map<String, Object> record = repetitionEvidence(temporary, 1).getFirst();

        assertThat(record).doesNotContainKey("used_heap_bytes")
                .doesNotContainKey("worker_timings_millis");
    }

    @Test void publishedDescriptorNeverReportsAZeroHeapForACompletedRepetition() throws Exception {
        Path run = Files.createDirectories(temporary.resolve("run-1"));
        Files.writeString(run.resolve("cell-result.json"),
                "{\"executionId\":\"e\",\"processId\":7,\"jvmInstance\":\"7@host\"}\n",
                StandardCharsets.UTF_8);
        Files.writeString(run.resolve("evidence-sidecar.json"),
                "{\"memory_bytes\":{\"used\":512},\"timings_millis\":{\"total\":9}}\n",
                StandardCharsets.UTF_8);

        JsonNode published = new ObjectMapper().valueToTree(repetitionEvidence(temporary, 1));

        assertThat(published.get(0).path("used_heap_bytes").asLong()).isPositive();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> repetitionEvidence(Path output, int repetitions)
            throws Exception {
        Method method = RealProjectAnalyzer.class.getDeclaredMethod(
                "repetitionEvidence", Path.class, int.class);
        method.setAccessible(true);
        return (List<Map<String, Object>>) method.invoke(new RealProjectAnalyzer(), output, repetitions);
    }
}
