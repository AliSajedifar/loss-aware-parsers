package org.mono2micro.parser.validation.harness;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Runs a subprocess with finite lifetime and bounded captured output.
 *
 * <p>The merged stdout/stderr stream is drained concurrently so a child cannot deadlock on a
 * full pipe. Crossing the byte limit or deadline terminates the complete child tree, first
 * gracefully and then forcibly. Interrupts perform the same cleanup and restore the caller's
 * interrupt status before returning control.</p>
 */
public final class BoundedProcessRunner {
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);
    public static final int DEFAULT_OUTPUT_LIMIT_BYTES = 1_048_576;
    private static final Duration TERMINATION_GRACE = Duration.ofSeconds(2);
    private static final long POLL_MILLIS = 10L;

    private BoundedProcessRunner() { }

    public static Result run(List<String> command) throws IOException {
        return run(null, Map.of(), command, DEFAULT_TIMEOUT, DEFAULT_OUTPUT_LIMIT_BYTES);
    }

    public static Result run(List<String> command, Duration timeout, int outputLimitBytes)
            throws IOException {
        return run(null, Map.of(), command, timeout, outputLimitBytes);
    }

    public static Result run(Path directory, List<String> command, Duration timeout,
                             int outputLimitBytes) throws IOException {
        return run(directory, Map.of(), command, timeout, outputLimitBytes);
    }

    public static Result run(Path directory, Map<String, String> environment,
                             List<String> command, Duration timeout, int outputLimitBytes)
            throws IOException {
        List<String> normalizedCommand = requireCommand(command);
        Duration normalizedTimeout = requirePositive(timeout, "Process timeout");
        if (outputLimitBytes < 1)
            throw new IllegalArgumentException("Process output limit must be positive");
        Path workingDirectory = directory == null ? null : directory.toAbsolutePath().normalize();
        if (workingDirectory != null && !Files.isDirectory(workingDirectory))
            throw new IllegalArgumentException("Process working directory is absent: "
                    + workingDirectory);
        Map<String, String> normalizedEnvironment = Map.copyOf(
                Objects.requireNonNull(environment, "Process environment is required"));

        ProcessBuilder builder = new ProcessBuilder(normalizedCommand).redirectErrorStream(true);
        if (workingDirectory != null) builder.directory(workingDirectory.toFile());
        builder.environment().putAll(normalizedEnvironment);
        long startedNanos = System.nanoTime();
        Process process = builder.start();
        OutputCollector collector = new OutputCollector(outputLimitBytes);
        Thread drain = Thread.ofVirtual().name("bounded-process-output-" + process.pid())
                .start(() -> collector.drain(process.getInputStream()));
        long deadline = deadline(startedNanos, normalizedTimeout);

        try {
            while (process.isAlive() && !collector.limitExceeded()) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0L) {
                    cleanup(process, drain);
                    throw failure(FailureReason.TIMEOUT, normalizedCommand, collector,
                            "Process timed out after " + normalizedTimeout);
                }
                process.waitFor(Math.min(POLL_MILLIS,
                        Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remaining))),
                        TimeUnit.MILLISECONDS);
            }
            if (collector.limitExceeded()) {
                cleanup(process, drain);
                throw failure(FailureReason.OUTPUT_LIMIT, normalizedCommand, collector,
                        "Process output exceeded " + outputLimitBytes + " bytes");
            }
            JoinOutcome joined = joinUninterruptibly(drain, TERMINATION_GRACE);
            if (joined.interrupted()) {
                cleanup(process, drain);
                Thread.currentThread().interrupt();
                throw new ProcessFailure(FailureReason.INTERRUPTED,
                        "Process execution was interrupted: "
                                + commandLabel(normalizedCommand),
                        null, collector.snapshot());
            }
            if (!joined.completed()) {
                cleanup(process, drain);
                throw failure(FailureReason.OUTPUT_DRAIN, normalizedCommand, collector,
                        "Process output drain did not complete");
            }
            IOException drainFailure = collector.failure();
            if (drainFailure != null)
                throw new ProcessFailure(FailureReason.OUTPUT_DRAIN,
                        "Process output drain failed: " + commandLabel(normalizedCommand),
                        drainFailure, collector.snapshot());
            if (collector.limitExceeded())
                throw failure(FailureReason.OUTPUT_LIMIT, normalizedCommand, collector,
                        "Process output exceeded " + outputLimitBytes + " bytes");
            return new Result(process.exitValue(), collector.snapshot(),
                    collector.observedBytes(), elapsed(startedNanos), normalizedCommand);
        } catch (InterruptedException interrupted) {
            cleanup(process, drain);
            Thread.currentThread().interrupt();
            throw new ProcessFailure(FailureReason.INTERRUPTED,
                    "Process execution was interrupted: " + commandLabel(normalizedCommand),
                    interrupted, collector.snapshot());
        } catch (IOException | RuntimeException | Error failure) {
            if (process.isAlive()) cleanup(process, drain);
            throw failure;
        }
    }

    /**
     * Runs a subprocess with the same lifetime and byte bounds while retaining stdout and stderr
     * separately. This is used by sealed child-JVM launchers whose forensic contract requires both
     * streams to remain distinguishable.
     */
    public static SeparatedResult runSeparated(
            Path directory, Map<String, String> environment, List<String> command,
            Duration timeout, int outputLimitBytes) throws IOException {
        List<String> normalizedCommand = requireCommand(command);
        Duration normalizedTimeout = requirePositive(timeout, "Process timeout");
        if (outputLimitBytes < 1)
            throw new IllegalArgumentException("Process output limit must be positive");
        Path workingDirectory = directory == null ? null : directory.toAbsolutePath().normalize();
        if (workingDirectory != null && !Files.isDirectory(workingDirectory))
            throw new IllegalArgumentException("Process working directory is absent: "
                    + workingDirectory);
        Map<String, String> normalizedEnvironment = Map.copyOf(
                Objects.requireNonNull(environment, "Process environment is required"));

        ProcessBuilder builder = new ProcessBuilder(normalizedCommand);
        if (workingDirectory != null) builder.directory(workingDirectory.toFile());
        builder.environment().putAll(normalizedEnvironment);
        long startedNanos = System.nanoTime();
        Process process = builder.start();
        long pid = process.pid();
        OutputCollector stdout = new OutputCollector(outputLimitBytes);
        OutputCollector stderr = new OutputCollector(outputLimitBytes);
        Thread stdoutDrain = Thread.ofVirtual().name("bounded-process-stdout-" + pid)
                .start(() -> stdout.drain(process.getInputStream()));
        Thread stderrDrain = Thread.ofVirtual().name("bounded-process-stderr-" + pid)
                .start(() -> stderr.drain(process.getErrorStream()));
        long deadline = deadline(startedNanos, normalizedTimeout);

        try {
            while (process.isAlive() && !stdout.limitExceeded() && !stderr.limitExceeded()) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0L) {
                    cleanupSeparated(process, stdoutDrain, stderrDrain);
                    throw separatedFailure(FailureReason.TIMEOUT, normalizedCommand,
                            stdout, stderr, "Process timed out after " + normalizedTimeout);
                }
                process.waitFor(Math.min(POLL_MILLIS,
                        Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remaining))),
                        TimeUnit.MILLISECONDS);
            }
            if (stdout.limitExceeded() || stderr.limitExceeded()) {
                cleanupSeparated(process, stdoutDrain, stderrDrain);
                throw separatedFailure(FailureReason.OUTPUT_LIMIT, normalizedCommand,
                        stdout, stderr, "Process output exceeded " + outputLimitBytes
                                + " bytes on one stream");
            }
            JoinOutcome stdoutJoined = joinUninterruptibly(stdoutDrain, TERMINATION_GRACE);
            JoinOutcome stderrJoined = joinUninterruptibly(stderrDrain, TERMINATION_GRACE);
            if (stdoutJoined.interrupted() || stderrJoined.interrupted()) {
                cleanupSeparated(process, stdoutDrain, stderrDrain);
                Thread.currentThread().interrupt();
                throw new SeparatedProcessFailure(FailureReason.INTERRUPTED,
                        "Process execution was interrupted: " + commandLabel(normalizedCommand),
                        null, stdout.snapshot(), stderr.snapshot());
            }
            if (!stdoutJoined.completed() || !stderrJoined.completed()) {
                cleanupSeparated(process, stdoutDrain, stderrDrain);
                throw separatedFailure(FailureReason.OUTPUT_DRAIN, normalizedCommand,
                        stdout, stderr, "Process output drain did not complete");
            }
            IOException drainFailure = stdout.failure() != null
                    ? stdout.failure() : stderr.failure();
            if (drainFailure != null)
                throw new SeparatedProcessFailure(FailureReason.OUTPUT_DRAIN,
                        "Process output drain failed: " + commandLabel(normalizedCommand),
                        drainFailure, stdout.snapshot(), stderr.snapshot());
            if (stdout.limitExceeded() || stderr.limitExceeded())
                throw separatedFailure(FailureReason.OUTPUT_LIMIT, normalizedCommand,
                        stdout, stderr, "Process output exceeded " + outputLimitBytes
                                + " bytes on one stream");
            return new SeparatedResult(process.exitValue(), pid, stdout.snapshot(),
                    stderr.snapshot(), stdout.observedBytes(), stderr.observedBytes(),
                    elapsed(startedNanos), normalizedCommand);
        } catch (InterruptedException interrupted) {
            cleanupSeparated(process, stdoutDrain, stderrDrain);
            Thread.currentThread().interrupt();
            throw new SeparatedProcessFailure(FailureReason.INTERRUPTED,
                    "Process execution was interrupted: " + commandLabel(normalizedCommand),
                    interrupted, stdout.snapshot(), stderr.snapshot());
        } catch (IOException | RuntimeException | Error failure) {
            if (process.isAlive()) cleanupSeparated(process, stdoutDrain, stderrDrain);
            throw failure;
        }
    }

    private static SeparatedProcessFailure separatedFailure(
            FailureReason reason, List<String> command, OutputCollector stdout,
            OutputCollector stderr, String message) {
        return new SeparatedProcessFailure(reason,
                message + ": " + commandLabel(command), null,
                stdout.snapshot(), stderr.snapshot());
    }

    private static void cleanupSeparated(Process process, Thread stdoutDrain, Thread stderrDrain) {
        boolean interrupted = terminate(process);
        try { process.getInputStream().close(); }
        catch (IOException ignored) { }
        try { process.getErrorStream().close(); }
        catch (IOException ignored) { }
        JoinOutcome stdoutJoined = joinUninterruptibly(stdoutDrain, TERMINATION_GRACE);
        JoinOutcome stderrJoined = joinUninterruptibly(stderrDrain, TERMINATION_GRACE);
        interrupted |= stdoutJoined.interrupted() || stderrJoined.interrupted();
        if (stdoutDrain.isAlive()) stdoutDrain.interrupt();
        if (stderrDrain.isAlive()) stderrDrain.interrupt();
        if (interrupted) Thread.currentThread().interrupt();
    }

    private static ProcessFailure failure(FailureReason reason, List<String> command,
                                          OutputCollector collector, String message) {
        return new ProcessFailure(reason, message + ": " + commandLabel(command), null,
                collector.snapshot());
    }

    private static void cleanup(Process process, Thread drain) {
        boolean interrupted = terminate(process);
        try { process.getInputStream().close(); }
        catch (IOException ignored) { }
        JoinOutcome joined = joinUninterruptibly(drain, TERMINATION_GRACE);
        interrupted |= joined.interrupted();
        if (drain.isAlive()) drain.interrupt();
        if (interrupted) Thread.currentThread().interrupt();
    }

    private static boolean terminate(Process process) {
        boolean interrupted = false;
        List<ProcessHandle> descendants = new ArrayList<>(process.descendants().toList());
        destroy(descendants, false);
        process.destroy();
        WaitOutcome graceful = waitUninterruptibly(process, descendants, TERMINATION_GRACE);
        interrupted |= graceful.interrupted();
        // A parent can exit promptly while an inherited child ignores graceful termination.
        // Force every still-live captured descendant independently of the parent's state.
        destroy(descendants, true);
        if (process.isAlive()) process.destroyForcibly();
        WaitOutcome forced = waitUninterruptibly(process, descendants, TERMINATION_GRACE);
        interrupted |= forced.interrupted();
        return interrupted;
    }

    private static void destroy(List<ProcessHandle> descendants, boolean force) {
        for (int index = descendants.size() - 1; index >= 0; index--) {
            ProcessHandle child = descendants.get(index);
            if (!child.isAlive()) continue;
            if (force) child.destroyForcibly();
            else child.destroy();
        }
    }

    private static WaitOutcome waitUninterruptibly(Process process, List<ProcessHandle> descendants,
                                                   Duration duration) {
        long end = deadline(System.nanoTime(), duration);
        boolean interrupted = false;
        while (process.isAlive() || anyAlive(descendants)) {
            long remaining = end - System.nanoTime();
            if (remaining <= 0L) break;
            try {
                Thread.sleep(Math.min(POLL_MILLIS,
                        Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remaining))));
            } catch (InterruptedException ignored) {
                interrupted = true;
            }
        }
        return new WaitOutcome(!process.isAlive() && !anyAlive(descendants), interrupted);
    }

    private static boolean anyAlive(List<ProcessHandle> handles) {
        for (ProcessHandle handle : handles)
            if (handle.isAlive()) return true;
        return false;
    }

    private static JoinOutcome joinUninterruptibly(Thread thread, Duration duration) {
        long end = deadline(System.nanoTime(), duration);
        boolean interrupted = false;
        while (thread.isAlive()) {
            long remaining = end - System.nanoTime();
            if (remaining <= 0L) break;
            try {
                thread.join(Math.min(POLL_MILLIS,
                        Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remaining))));
            } catch (InterruptedException ignored) {
                interrupted = true;
            }
        }
        return new JoinOutcome(!thread.isAlive(), interrupted);
    }

    private static long deadline(long startedNanos, Duration duration) {
        try { return Math.addExact(startedNanos, duration.toNanos()); }
        catch (ArithmeticException overflow) { return Long.MAX_VALUE; }
    }

    private static Duration elapsed(long startedNanos) {
        return Duration.ofNanos(Math.max(0L, System.nanoTime() - startedNanos));
    }

    private static Duration requirePositive(Duration value, String label) {
        Objects.requireNonNull(value, label + " is required");
        if (value.isZero() || value.isNegative())
            throw new IllegalArgumentException(label + " must be positive");
        return value;
    }

    private static List<String> requireCommand(List<String> command) {
        Objects.requireNonNull(command, "Process command is required");
        if (command.isEmpty()) throw new IllegalArgumentException("Process command is empty");
        List<String> result = List.copyOf(command);
        for (String value : result)
            if (value == null || value.isBlank())
                throw new IllegalArgumentException("Process command contains a blank argument");
        return result;
    }

    private static String commandLabel(List<String> command) {
        return String.join(" ", command);
    }

    private static final class OutputCollector {
        private final int limit;
        private final ByteArrayOutputStream captured;
        private final AtomicLong observed = new AtomicLong();
        private final AtomicBoolean exceeded = new AtomicBoolean();
        private final AtomicReference<IOException> failure = new AtomicReference<>();

        private OutputCollector(int limit) {
            this.limit = limit;
            captured = new ByteArrayOutputStream(Math.min(limit, 8192));
        }

        private void drain(InputStream input) {
            try (input) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    int currentRead = read;
                    long total = observed.updateAndGet(previous -> saturatedAdd(previous, currentRead));
                    int remaining = limit - captured.size();
                    if (remaining > 0) captured.write(buffer, 0, Math.min(remaining, read));
                    if (total > limit) exceeded.set(true);
                }
            } catch (IOException ioFailure) {
                failure.compareAndSet(null, ioFailure);
            }
        }

        private synchronized byte[] snapshot() { return captured.toByteArray(); }
        private boolean limitExceeded() { return exceeded.get(); }
        private long observedBytes() { return observed.get(); }
        private IOException failure() { return failure.get(); }
    }

    private static long saturatedAdd(long left, int right) {
        return Long.MAX_VALUE - left < right ? Long.MAX_VALUE : left + right;
    }

    private record WaitOutcome(boolean exited, boolean interrupted) { }
    private record JoinOutcome(boolean completed, boolean interrupted) { }

    public enum FailureReason { TIMEOUT, OUTPUT_LIMIT, OUTPUT_DRAIN, INTERRUPTED }

    public static final class ProcessFailure extends IOException {
        private final FailureReason reason;
        private final byte[] capturedOutput;

        private ProcessFailure(FailureReason reason, String message, Throwable cause,
                               byte[] capturedOutput) {
            super(message, cause);
            this.reason = reason;
            this.capturedOutput = capturedOutput.clone();
        }

        public FailureReason reason() { return reason; }
        public byte[] capturedOutput() { return capturedOutput.clone(); }
        public String capturedOutputUtf8() {
            return new String(capturedOutput, StandardCharsets.UTF_8);
        }
    }

    public static final class SeparatedProcessFailure extends IOException {
        private final FailureReason reason;
        private final byte[] stdout;
        private final byte[] stderr;

        private SeparatedProcessFailure(FailureReason reason, String message, Throwable cause,
                                        byte[] stdout, byte[] stderr) {
            super(message, cause);
            this.reason = reason;
            this.stdout = stdout.clone();
            this.stderr = stderr.clone();
        }

        public FailureReason reason() { return reason; }
        public byte[] stdout() { return stdout.clone(); }
        public byte[] stderr() { return stderr.clone(); }
        public String stdoutUtf8() { return new String(stdout, StandardCharsets.UTF_8); }
        public String stderrUtf8() { return new String(stderr, StandardCharsets.UTF_8); }
    }

    public record Result(int exitCode, byte[] output, long observedOutputBytes,
                         Duration elapsed, List<String> command) {
        public Result {
            output = output.clone();
            command = List.copyOf(command);
        }
        @Override public byte[] output() { return output.clone(); }
        public String outputUtf8() { return new String(output, StandardCharsets.UTF_8); }
        public boolean successful() { return exitCode == 0; }
    }

    public record SeparatedResult(int exitCode, long processId, byte[] stdout, byte[] stderr,
                                  long observedStdoutBytes, long observedStderrBytes,
                                  Duration elapsed, List<String> command) {
        public SeparatedResult {
            stdout = stdout.clone();
            stderr = stderr.clone();
            command = List.copyOf(command);
        }
        @Override public byte[] stdout() { return stdout.clone(); }
        @Override public byte[] stderr() { return stderr.clone(); }
        public String stdoutUtf8() { return new String(stdout, StandardCharsets.UTF_8); }
        public String stderrUtf8() { return new String(stderr, StandardCharsets.UTF_8); }
        public boolean successful() { return exitCode == 0; }
    }
}
