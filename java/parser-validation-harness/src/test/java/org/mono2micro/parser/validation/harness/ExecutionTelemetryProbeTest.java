package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mono2micro.parser.contract.Hashing;

class ExecutionTelemetryProbeTest {

    @Test void measuresExecutionScopedCpuPeaksProcessIoAndFileIo(@TempDir Path temporary)
            throws Exception {
        Path draftRoot = Files.createDirectory(temporary.resolve("draft"));
        Path payload = draftRoot.resolve("measured-payload.txt");
        ExecutionTelemetryProbe.Snapshot measured;
        try (ExecutionTelemetryProbe telemetry = ExecutionTelemetryProbe.start()) {
            Files.writeString(payload, "measured execution telemetry\n".repeat(512));
            byte[] bytes = Files.readAllBytes(payload);
            String digest = Hashing.sha256Hex(bytes);
            assertThat(digest).hasSize(64);
            Map<String, Long> phases = FinalScientificPackageV2.REQUIRED_DERIVATION_PHASES
                    .stream().collect(Collectors.toMap(value -> value, value -> 1L));
            measured = telemetry.finishAndWrite(draftRoot, phases);
        }

        ExecutionTelemetryProbe.Snapshot replayed = ExecutionTelemetryProbe.readDraft(
                draftRoot.resolve(ExecutionTelemetryProbe.DRAFT_FILE));
        assertThat(replayed).isEqualTo(measured);
        assertThat(measured.cpuTimeNanos()).isNotNegative();
        assertThat(measured.peakHeapBytes()).isPositive();
        assertThat(measured.peakRssBytes()).isPositive();
        assertThat(measured.bytesRead()).isPositive();
        assertThat(measured.bytesWritten()).isPositive();
        assertThat(measured.filesRead()).isPositive();
        assertThat(measured.filesWritten()).isPositive();
        assertThat(measured.phaseTimingsMillis().keySet())
                .containsAll(FinalScientificPackageV2.REQUIRED_DERIVATION_PHASES);
        assertThat(measured.peakHeapMeasurement()).contains("PEAK");
        assertThat(measured.peakRssMeasurement()).doesNotContain("HEAP");
        assertThat(measured.ioMeasurement()).doesNotContain("INVENTORY", "UNAVAILABLE");
        assertThat(measured.fileIoMeasurement()).contains("JFR_JDK_FILE_READ_WRITE");
    }

    @Test void acceptsRepeatedMeasuredZeroCpuDeltasAtOsTimerResolution(
            @TempDir Path temporary) throws Exception {
        Map<String, Long> phases = FinalScientificPackageV2.REQUIRED_SEMANTIC_PHASES
                .stream().collect(Collectors.toMap(value -> value, value -> 0L));
        for (int ordinal = 1; ordinal <= 4; ordinal++) {
            var measured = new ExecutionTelemetryProbe.Snapshot(
                    "2026-08-28T00:00:00Z", "2026-08-28T00:00:00Z",
                    1L, 0L, 1L, 1L, 1L, 1L, 1L, 1L,
                    ProcessHandle.current().pid(), System.getProperty("java.vm.name"), phases,
                    "PROCESS_HANDLE_TOTAL_CPU_DURATION_OS_RESOLUTION",
                    "RESET_JMX_MEMORY_POOL_PEAK_PLUS_10MS_HEAP_SAMPLING",
                    "WINDOWS_GET_PROCESS_PEAK_WORKING_SET_64",
                    "JFR_JDK_FILE_READ_WRITE_BYTES",
                    "JFR_JDK_FILE_READ_WRITE_DISTINCT_PATHS");
            Path draft = temporary.resolve("fast-execution-" + ordinal + ".json");
            Files.write(draft, ExecutionTelemetryProbe.toBytes(measured));
            ExecutionTelemetryProbe.Snapshot replayed = ExecutionTelemetryProbe.readDraft(draft);
            assertThat(replayed.cpuTimeNanos()).isZero();
            assertThat(replayed.cpuMeasurement()).contains("OS_RESOLUTION");
        }
    }
}
