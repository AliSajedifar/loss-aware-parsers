package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryType;
import java.lang.management.MemoryPoolMXBean;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

/** Measures process resources without relabelling current heap as peak heap or RSS. */
public final class ExecutionTelemetryProbe implements AutoCloseable {
    public static final String DRAFT_FILE = ".execution-telemetry-draft.json";
    public static final String VERSION = "final-execution-telemetry-draft-v1";
    private static final ObjectMapper JSON = new ObjectMapper(
            com.fasterxml.jackson.core.JsonFactory.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());
    private static final Set<String> FIELDS = Set.of(
            "telemetry_version", "started_at", "completed_at", "wall_time_nanos",
            "cpu_time_nanos", "peak_heap_bytes", "peak_rss_bytes", "bytes_read",
            "bytes_written", "process_id", "jvm_identity", "phase_timings_millis",
            "cpu_measurement", "peak_heap_measurement", "peak_rss_measurement",
            "io_measurement", "files_read", "files_written", "file_io_measurement");

    private final long startedNanos;
    private final String startedAt;
    private final long pid;
    private final long startingCpuNanos;
    private final String cpuMeasurement;
    private final IoCounters startingIo;
    private final AtomicLong sampledPeakHeap;
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final Recording fileIoRecording;
    private final Thread sampler;
    private volatile Snapshot completed;

    private ExecutionTelemetryProbe() {
        ensureAccessibleJfrBase();
        pid = ProcessHandle.current().pid();
        boolean windows = System.getProperty("os.name", "").toLowerCase(
                java.util.Locale.ROOT).contains("windows");
        startingIo = windows ? new IoCounters(0L, 0L) : osCounters(pid).io();
        fileIoRecording = new Recording();
        fileIoRecording.enable("jdk.FileRead").withThreshold(Duration.ZERO);
        fileIoRecording.enable("jdk.FileWrite").withThreshold(Duration.ZERO);
        fileIoRecording.start();
        resetHeapPoolPeaks();
        sampledPeakHeap = new AtomicLong(heapUsed());
        startedNanos = System.nanoTime();
        startedAt = Instant.now().toString();
        CpuCounter startingCpu = processCpuCounter();
        startingCpuNanos = startingCpu.nanos();
        cpuMeasurement = startingCpu.measurement();
        sampler = Thread.ofPlatform().daemon(true)
                .name("final-campaign-heap-telemetry-" + pid)
                .start(() -> {
                    while (running.get()) {
                        sampledPeakHeap.accumulateAndGet(heapUsed(), Math::max);
                        try { Thread.sleep(10L); }
                        catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt(); return;
                        }
                    }
                });
    }

    public static ExecutionTelemetryProbe start() { return new ExecutionTelemetryProbe(); }

    private static synchronized void ensureAccessibleJfrBase() {
        String configured = System.getProperty("java.io.tmpdir");
        if (configured != null) {
            try {
                Path path = Path.of(configured);
                if (Files.isDirectory(path) && Files.isWritable(path)) {
                    path.toRealPath();
                    return;
                }
            } catch (Exception ignored) { }
        }
        try {
            Path processDirectory = Path.of(System.getProperty("user.dir"))
                    .toAbsolutePath().normalize().toRealPath();
            if (!Files.isDirectory(processDirectory) || !Files.isWritable(processDirectory))
                throw new IllegalStateException("Process directory is not writable");
            System.setProperty("java.io.tmpdir", processDirectory.toString());
        } catch (Exception failure) {
            throw new IllegalStateException("No accessible JFR repository base is available", failure);
        }
    }

    public Snapshot finish(Map<String, Long> phaseTimingsMillis) {
        if (completed != null) return completed;
        running.set(false);
        try { sampler.join(1000L); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        sampledPeakHeap.accumulateAndGet(heapUsed(), Math::max);
        long memoryPoolPeak = 0L;
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() == MemoryType.HEAP && pool.getPeakUsage() != null)
                memoryPoolPeak = saturatedAdd(memoryPoolPeak, pool.getPeakUsage().getUsed());
        }
        sampledPeakHeap.accumulateAndGet(memoryPoolPeak, Math::max);
        FileIo fileIo = finishFileIoRecording();
        OsCounters counters = osCounters(pid);
        CpuCounter completedCpu = processCpuCounter();
        if (!cpuMeasurement.equals(completedCpu.measurement()))
            throw new IllegalStateException("Process CPU measurement source changed during execution");
        long cpu = completedCpu.nanos() - startingCpuNanos;
        boolean windows = System.getProperty("os.name", "").toLowerCase(
                java.util.Locale.ROOT).contains("windows");
        long read = windows ? fileIo.bytesRead()
                : delta(counters.io().readBytes(), startingIo.readBytes());
        long written = windows ? fileIo.bytesWritten()
                : delta(counters.io().writtenBytes(), startingIo.writtenBytes());
        if (cpu < 0L) throw new IllegalStateException("Measured process CPU time regressed");
        completed = new Snapshot(startedAt, Instant.now().toString(),
                Math.max(1L, System.nanoTime() - startedNanos), cpu,
                Math.max(1L, sampledPeakHeap.get()), counters.peakRssBytes(),
                read, written, fileIo.filesRead(), fileIo.filesWritten(), pid,
                ManagementFactory.getRuntimeMXBean().getVmName() + " "
                        + ManagementFactory.getRuntimeMXBean().getVmVersion(),
                Map.copyOf(new TreeMap<>(phaseTimingsMillis)),
                cpuMeasurement, "RESET_JMX_MEMORY_POOL_PEAK_PLUS_10MS_HEAP_SAMPLING",
                counters.rssMeasurement(), counters.ioMeasurement(), fileIo.measurement());
        return completed;
    }

    public Snapshot finishAndWrite(Path packageRoot, Map<String, Long> phaseTimingsMillis)
            throws Exception {
        Snapshot snapshot = finish(phaseTimingsMillis);
        Path path = packageRoot.resolve(DRAFT_FILE);
        Files.write(path, toBytes(snapshot), StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE);
        return snapshot;
    }

    @Override public void close() {
        if (completed != null) return;
        running.set(false);
        sampler.interrupt();
        try { sampler.join(1000L); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        try {
            if (fileIoRecording.getState() == jdk.jfr.RecordingState.RUNNING)
                fileIoRecording.stop();
        } catch (RuntimeException ignored) {
            // A failed scientific execution has no telemetry artifact to publish. Preserve its
            // original failure; availability is enforced only by an explicit successful finish.
        } finally {
            fileIoRecording.close();
        }
    }

    public static byte[] toBytes(Snapshot value) throws Exception {
        ObjectNode root = JSON.createObjectNode();
        root.put("telemetry_version", VERSION);
        root.put("started_at", value.startedAt());
        root.put("completed_at", value.completedAt());
        root.put("wall_time_nanos", value.wallTimeNanos());
        root.put("cpu_time_nanos", value.cpuTimeNanos());
        root.put("peak_heap_bytes", value.peakHeapBytes());
        root.put("peak_rss_bytes", value.peakRssBytes());
        root.put("bytes_read", value.bytesRead());
        root.put("bytes_written", value.bytesWritten());
        root.put("files_read", value.filesRead());
        root.put("files_written", value.filesWritten());
        root.put("process_id", value.processId());
        root.put("jvm_identity", value.jvmIdentity());
        ObjectNode phases = root.putObject("phase_timings_millis");
        value.phaseTimingsMillis().forEach(phases::put);
        root.put("cpu_measurement", value.cpuMeasurement());
        root.put("peak_heap_measurement", value.peakHeapMeasurement());
        root.put("peak_rss_measurement", value.peakRssMeasurement());
        root.put("io_measurement", value.ioMeasurement());
        root.put("file_io_measurement", value.fileIoMeasurement());
        return JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(root);
    }

    public static Snapshot readDraft(Path path) throws Exception {
        Path file = path.toAbsolutePath().normalize();
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(file))
            throw new IllegalArgumentException("Execution telemetry draft is absent or linked");
        JsonNode root = JSON.readTree(Files.readAllBytes(file));
        Set<String> actual = new HashSet<>();
        root.fieldNames().forEachRemaining(actual::add);
        if (!actual.equals(FIELDS)) throw new IllegalArgumentException(
                "Execution telemetry draft fields differ: " + actual);
        if (!VERSION.equals(text(root, "telemetry_version")))
            throw new IllegalArgumentException("Execution telemetry draft version differs");
        Map<String, Long> phases = new TreeMap<>();
        root.path("phase_timings_millis").fields().forEachRemaining(entry -> {
            if (!entry.getValue().canConvertToLong() || entry.getValue().longValue() < 0)
                throw new IllegalArgumentException("Invalid execution phase timing");
            phases.put(entry.getKey(), entry.getValue().longValue());
        });
        Snapshot result = new Snapshot(text(root, "started_at"), text(root, "completed_at"),
                positive(root, "wall_time_nanos"), nonnegative(root, "cpu_time_nanos"),
                positive(root, "peak_heap_bytes"), positive(root, "peak_rss_bytes"),
                nonnegative(root, "bytes_read"), nonnegative(root, "bytes_written"),
                positive(root, "files_read"), positive(root, "files_written"),
                positive(root, "process_id"), text(root, "jvm_identity"), Map.copyOf(phases),
                text(root, "cpu_measurement"), text(root, "peak_heap_measurement"),
                text(root, "peak_rss_measurement"), text(root, "io_measurement"),
                text(root, "file_io_measurement"));
        if (result.peakHeapMeasurement().contains("CURRENT_HEAP")
                || result.peakRssMeasurement().contains("HEAP"))
            throw new IllegalArgumentException("Current heap cannot substitute for peak heap or RSS");
        return result;
    }

    private static long heapUsed() {
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }

    private static void resetHeapPoolPeaks() {
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() == MemoryType.HEAP) pool.resetPeakUsage();
        }
    }

    private FileIo finishFileIoRecording() {
        Path recordingFile = null;
        try {
            fileIoRecording.stop();
            recordingFile = Files.createTempFile(Path.of(System.getProperty("java.io.tmpdir")),
                    "final-campaign-file-io-", ".jfr");
            fileIoRecording.dump(recordingFile);
            Set<String> reads = new HashSet<>();
            Set<String> writes = new HashSet<>();
            long bytesRead = 0L;
            long bytesWritten = 0L;
            try (RecordingFile events = new RecordingFile(recordingFile)) {
                while (events.hasMoreEvents()) {
                    RecordedEvent event = events.readEvent();
                    String name = event.getEventType().getName();
                    String path = event.getString("path");
                    if (path == null || path.isBlank()) continue;
                    if (name.equals("jdk.FileRead") && event.getLong("bytesRead") > 0L) {
                        reads.add(path);
                        bytesRead = saturatedAdd(bytesRead, event.getLong("bytesRead"));
                    }
                    if (name.equals("jdk.FileWrite") && event.getLong("bytesWritten") > 0L) {
                        writes.add(path);
                        bytesWritten = saturatedAdd(bytesWritten, event.getLong("bytesWritten"));
                    }
                }
            }
            if (reads.isEmpty() || writes.isEmpty())
                throw new IllegalStateException("JFR did not observe execution file reads and writes");
            return new FileIo(reads.size(), writes.size(), bytesRead, bytesWritten,
                    "JFR_JDK_FILE_READ_WRITE_DISTINCT_PATHS");
        } catch (Exception failure) {
            throw new IllegalStateException("Required execution file-I/O telemetry is unavailable", failure);
        } finally {
            fileIoRecording.close();
            if (recordingFile != null) try { Files.deleteIfExists(recordingFile); }
            catch (Exception ignored) { }
        }
    }

    private static CpuCounter processCpuCounter() {
        try {
            var duration = ProcessHandle.current().info().totalCpuDuration();
            if (duration.isPresent() && !duration.get().isNegative())
                return new CpuCounter(duration.get().toNanos(),
                        "PROCESS_HANDLE_TOTAL_CPU_DURATION_OS_RESOLUTION");
        } catch (RuntimeException ignored) {
            // Continue to the JVM management counter, which is also an OS process CPU measure.
        }
        var bean = ManagementFactory.getOperatingSystemMXBean();
        if (bean instanceof com.sun.management.OperatingSystemMXBean extended) {
            long value = extended.getProcessCpuTime();
            if (value >= 0L)
                return new CpuCounter(value, "JMX_PROCESS_CPU_TIME_OS_RESOLUTION");
        }
        throw new IllegalStateException("Measured process CPU time is unavailable");
    }

    private static OsCounters osCounters(long pid) {
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        try {
            if (os.contains("windows")) return windowsCounters(pid);
            if (os.contains("linux")) return linuxCounters();
        } catch (Exception failure) {
            throw new IllegalStateException("Required process telemetry is unavailable", failure);
        }
        throw new IllegalStateException("Peak RSS and process I/O telemetry are unsupported on " + os);
    }

    private static OsCounters windowsCounters(long pid) throws Exception {
        Exception lastFailure = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                return queryWindowsPeakWorkingSet(pid);
            } catch (Exception failure) {
                lastFailure = failure;
                if (attempt < 3) Thread.sleep(100L * attempt);
            }
        }
        throw new IllegalStateException("Windows peak working set remained unavailable after retries",
                lastFailure);
    }

    private static OsCounters queryWindowsPeakWorkingSet(long pid) throws Exception {
        // Get-Process obtains the kernel-maintained peak working-set value without WMI/CIM or
        // language-localized performance-counter names. File byte counts come from JFR events.
        String command = "$p=Get-Process -Id " + pid
                + " -ErrorAction Stop;Write-Output $p.PeakWorkingSet64";
        BoundedProcessRunner.Result result = BoundedProcessRunner.run(List.of(
                "powershell", "-NoProfile", "-Command", command),
                Duration.ofSeconds(20), 65_536);
        String line = null;
        StringBuilder diagnostic = new StringBuilder();
        for (String candidate : result.outputUtf8().lines().toList()) {
            if (!diagnostic.isEmpty()) diagnostic.append(" | ");
            diagnostic.append(candidate);
            if (candidate.matches("[0-9]+")) line = candidate;
        }
        if (!result.successful() || line == null)
            throw new IllegalStateException("Windows peak working set is unavailable: exit="
                    + result.exitCode() + ", output=" + diagnostic);
        long peakRss = Long.parseLong(line);
        if (peakRss < 1) throw new IllegalStateException("Windows peak working set is unavailable");
        return new OsCounters(peakRss, new IoCounters(0L, 0L),
                "WINDOWS_GET_PROCESS_PEAK_WORKING_SET_64",
                "JFR_JDK_FILE_READ_WRITE_BYTES");
    }

    private static OsCounters linuxCounters() throws Exception {
        long peakRss = 0L;
        for (String line : Files.readAllLines(Path.of("/proc/self/status"))) {
            if (line.startsWith("VmHWM:"))
                peakRss = Long.parseLong(line.replaceAll("[^0-9]", "")) * 1024L;
        }
        long read = 0L;
        long written = 0L;
        for (String line : Files.readAllLines(Path.of("/proc/self/io"))) {
            if (line.startsWith("read_bytes:")) read = parseCounter(line);
            if (line.startsWith("write_bytes:")) written = parseCounter(line);
        }
        if (peakRss < 1) throw new IllegalStateException("Linux VmHWM is unavailable");
        return new OsCounters(peakRss, new IoCounters(read, written),
                "LINUX_PROC_VMHWM", "LINUX_PROC_IO");
    }

    private static long parseCounter(String line) {
        return Long.parseLong(line.substring(line.indexOf(':') + 1).trim());
    }

    private static long delta(long after, long before) {
        if (after < before) throw new IllegalStateException("Process I/O counters regressed");
        return after - before;
    }

    private static long saturatedAdd(long left, long right) {
        if (right < 0L || Long.MAX_VALUE - left < right) return Long.MAX_VALUE;
        return left + right;
    }

    private static String text(JsonNode value, String field) {
        JsonNode child = value.get(field);
        if (child == null || !child.isTextual() || child.textValue().isBlank())
            throw new IllegalArgumentException("Missing telemetry field: " + field);
        return child.textValue();
    }

    private static long positive(JsonNode value, String field) {
        long result = nonnegative(value, field);
        if (result < 1) throw new IllegalArgumentException(field + " must be positive");
        return result;
    }

    private static long nonnegative(JsonNode value, String field) {
        JsonNode child = value.get(field);
        if (child == null || !child.canConvertToLong() || child.longValue() < 0)
            throw new IllegalArgumentException(field + " must be a nonnegative integer");
        return child.longValue();
    }

    private record IoCounters(long readBytes, long writtenBytes) { }
    private record CpuCounter(long nanos, String measurement) { }
    private record OsCounters(long peakRssBytes, IoCounters io,
                              String rssMeasurement, String ioMeasurement) { }
    private record FileIo(long filesRead, long filesWritten,
                          long bytesRead, long bytesWritten, String measurement) { }

    public record Snapshot(String startedAt, String completedAt, long wallTimeNanos,
                           long cpuTimeNanos, long peakHeapBytes, long peakRssBytes,
                           long bytesRead, long bytesWritten, long filesRead, long filesWritten,
                           long processId,
                           String jvmIdentity, Map<String, Long> phaseTimingsMillis,
                           String cpuMeasurement, String peakHeapMeasurement,
                           String peakRssMeasurement, String ioMeasurement,
                           String fileIoMeasurement) {
        public Snapshot { phaseTimingsMillis = Map.copyOf(phaseTimingsMillis); }
    }
}
