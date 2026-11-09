package org.mono2micro.parser.validation.harness;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Shared physical-identity capability boundary for scientific inputs.
 *
 * <p>A provider-supplied {@link BasicFileAttributes#fileKey()} is always preferred and requires no
 * child process. Windows falls back to one bounded native file-ID query only when that key is
 * unavailable. A failed native query is retried once in a fresh process, with stdout, stderr and
 * the process exit/failure state retained for diagnosis. Every other platform fails closed when
 * its Java file provider supplies no key.</p>
 */
public final class ScientificInputIdentityVerifier {
    public static final Duration WINDOWS_FILE_ID_TIMEOUT = Duration.ofSeconds(30);
    public static final int WINDOWS_FILE_ID_MAX_ATTEMPTS = 2;
    public static final int WINDOWS_FILE_ID_OUTPUT_LIMIT_BYTES = 64 * 1024;

    private static final Pattern WINDOWS_FILE_ID = Pattern.compile(
            "(?i)(?<![0-9a-f])0x[0-9a-f]+(?![0-9a-f])");
    private static final ScientificInputIdentityVerifier SYSTEM =
            new ScientificInputIdentityVerifier(isWindows(), Files::isSymbolicLink,
                    ScientificInputIdentityVerifier::runWindowsFileIdProbe);

    private final boolean windows;
    private final SymbolicLinkReader symbolicLinks;
    private final NativeFileIdProbe nativeProbe;

    ScientificInputIdentityVerifier(boolean windows, SymbolicLinkReader symbolicLinks,
                                    NativeFileIdProbe nativeProbe) {
        this.windows = windows;
        this.symbolicLinks = Objects.requireNonNull(symbolicLinks, "Symbolic-link reader is required");
        this.nativeProbe = Objects.requireNonNull(nativeProbe, "Native file-ID probe is required");
    }

    /**
     * Exercises the same production identity capability used by {@link ScientificInputSeal}.
     * Readiness callers can invoke this before creating or claiming any scientific execution ID.
     */
    public static IdentityObservation verify(Path input) throws IOException {
        Path path = normalize(input);
        BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        return SYSTEM.observe(path, attributes);
    }

    static IdentityObservation verify(Path input, BasicFileAttributes attributes)
            throws IOException {
        return SYSTEM.observe(input, attributes);
    }

    IdentityObservation observe(Path input, BasicFileAttributes attributes) throws IOException {
        Path path = normalize(input);
        Objects.requireNonNull(attributes, "Basic file attributes are required");
        if (symbolicLinks.isSymbolicLink(path) || attributes.isSymbolicLink()
                || attributes.isOther())
            throw failure("Scientific input identity target is a link/reparse point: " + path,
                    List.of());
        if (!attributes.isRegularFile() && !attributes.isDirectory())
            throw failure("Scientific input identity target is neither a regular file nor "
                    + "directory: " + path, List.of());

        String javaKey = stableJavaKey(attributes.fileKey());
        if (javaKey != null)
            return new IdentityObservation(IdentitySource.JAVA_FILE_KEY, javaKey, List.of());
        if (!windows)
            throw failure("Filesystem supplies no stable physical identity for: " + path,
                    List.of());

        List<ProbeAttempt> attempts = new ArrayList<>(WINDOWS_FILE_ID_MAX_ATTEMPTS);
        for (int ordinal = 1; ordinal <= WINDOWS_FILE_ID_MAX_ATTEMPTS; ordinal++) {
            NativeProbeOutcome outcome = nativeProbe.query(path, WINDOWS_FILE_ID_TIMEOUT,
                    WINDOWS_FILE_ID_OUTPUT_LIMIT_BYTES);
            ProbeAttempt attempt = new ProbeAttempt(ordinal, outcome.exitState(),
                    outcome.exitCode(), outcome.stdout(), outcome.stderr());
            attempts.add(attempt);
            if (outcome.exitState() == ExitState.EXITED
                    && Integer.valueOf(0).equals(outcome.exitCode())) {
                String nativeId = parseWindowsFileId(outcome.stdout());
                if (nativeId != null)
                    return new IdentityObservation(IdentitySource.WINDOWS_NATIVE_FILE_ID,
                            "windows:" + nativeId, attempts);
            }
            if (outcome.exitState() == ExitState.INTERRUPTED)
                throw failure("Windows file-ID query was interrupted for: " + path, attempts);
        }
        throw failure("Windows file-ID query failed after two bounded attempts for: " + path,
                attempts);
    }

    static List<String> windowsFileIdCommand(Path input) {
        return List.of("fsutil", "file", "queryfileid", windowsExtendedPath(normalize(input)));
    }

    private static NativeProbeOutcome runWindowsFileIdProbe(
            Path path, Duration timeout, int outputLimitBytes) {
        List<String> command = windowsFileIdCommand(path);
        try {
            BoundedProcessRunner.SeparatedResult result = BoundedProcessRunner.runSeparated(
                    null, Map.of(), command, timeout, outputLimitBytes);
            return new NativeProbeOutcome(ExitState.EXITED, result.exitCode(),
                    result.stdout(), result.stderr());
        } catch (BoundedProcessRunner.SeparatedProcessFailure failure) {
            return new NativeProbeOutcome(exitState(failure.reason()), null,
                    failure.stdout(), failure.stderr());
        } catch (IOException | SecurityException failure) {
            return new NativeProbeOutcome(ExitState.START_FAILED, null, new byte[0],
                    failure.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    private static ExitState exitState(BoundedProcessRunner.FailureReason reason) {
        return switch (reason) {
            case TIMEOUT -> ExitState.TIMED_OUT;
            case OUTPUT_LIMIT -> ExitState.OUTPUT_LIMIT;
            case OUTPUT_DRAIN -> ExitState.OUTPUT_DRAIN;
            case INTERRUPTED -> ExitState.INTERRUPTED;
        };
    }

    private static String stableJavaKey(Object key) {
        if (key == null) return null;
        String value = key.toString().trim();
        return value.isEmpty() ? null : value;
    }

    private static String parseWindowsFileId(byte[] stdout) {
        Matcher matcher = WINDOWS_FILE_ID.matcher(new String(stdout, StandardCharsets.UTF_8));
        String result = null;
        while (matcher.find()) {
            String candidate = matcher.group().toLowerCase(Locale.ROOT);
            if (result != null && !result.equals(candidate)) return null;
            result = candidate;
        }
        return result;
    }

    static String windowsExtendedPath(Path input) {
        String absolute = input.toAbsolutePath().normalize().toString();
        if (absolute.startsWith("\\\\?\\")) return absolute;
        if (absolute.startsWith("\\\\")) return "\\\\?\\UNC\\" + absolute.substring(2);
        return "\\\\?\\" + absolute;
    }

    private static Path normalize(Path input) {
        return Objects.requireNonNull(input, "Scientific input identity path is required")
                .toAbsolutePath().normalize();
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private static IdentityFailure failure(String message, List<ProbeAttempt> attempts) {
        return new IdentityFailure(message, attempts);
    }

    @FunctionalInterface
    interface SymbolicLinkReader {
        boolean isSymbolicLink(Path path);
    }

    @FunctionalInterface
    interface NativeFileIdProbe {
        NativeProbeOutcome query(Path path, Duration timeout, int outputLimitBytes);
    }

    record NativeProbeOutcome(ExitState exitState, Integer exitCode,
                              byte[] stdout, byte[] stderr) {
        NativeProbeOutcome {
            Objects.requireNonNull(exitState, "Native probe exit state is required");
            stdout = Objects.requireNonNull(stdout, "Native probe stdout is required").clone();
            stderr = Objects.requireNonNull(stderr, "Native probe stderr is required").clone();
            if ((exitState == ExitState.EXITED) != (exitCode != null))
                throw new IllegalArgumentException(
                        "Only an exited native probe may carry an exit code");
        }
        @Override public byte[] stdout() { return stdout.clone(); }
        @Override public byte[] stderr() { return stderr.clone(); }
    }

    public enum IdentitySource { JAVA_FILE_KEY, WINDOWS_NATIVE_FILE_ID }

    public enum ExitState {
        EXITED,
        TIMED_OUT,
        OUTPUT_LIMIT,
        OUTPUT_DRAIN,
        INTERRUPTED,
        START_FAILED
    }

    public record ProbeAttempt(int ordinal, ExitState exitState, Integer exitCode,
                               byte[] stdout, byte[] stderr) {
        public ProbeAttempt {
            if (ordinal < 1) throw new IllegalArgumentException("Probe ordinal must be positive");
            Objects.requireNonNull(exitState, "Probe exit state is required");
            stdout = Objects.requireNonNull(stdout, "Probe stdout is required").clone();
            stderr = Objects.requireNonNull(stderr, "Probe stderr is required").clone();
            if ((exitState == ExitState.EXITED) != (exitCode != null))
                throw new IllegalArgumentException("Only an exited probe may carry an exit code");
        }
        @Override public byte[] stdout() { return stdout.clone(); }
        @Override public byte[] stderr() { return stderr.clone(); }
        public String stdoutUtf8() { return new String(stdout, StandardCharsets.UTF_8); }
        public String stderrUtf8() { return new String(stderr, StandardCharsets.UTF_8); }
    }

    public record IdentityObservation(IdentitySource source, String stableIdentity,
                                      List<ProbeAttempt> attempts) {
        public IdentityObservation {
            Objects.requireNonNull(source, "Identity source is required");
            if (stableIdentity == null || stableIdentity.isBlank())
                throw new IllegalArgumentException("Stable identity is required");
            attempts = List.copyOf(attempts);
            if (source == IdentitySource.JAVA_FILE_KEY && !attempts.isEmpty())
                throw new IllegalArgumentException(
                        "Java file-key identity cannot carry native probe attempts");
        }
    }

    public static final class IdentityFailure extends IOException {
        private final List<ProbeAttempt> attempts;

        private IdentityFailure(String message, List<ProbeAttempt> attempts) {
            super(message);
            this.attempts = List.copyOf(attempts);
        }

        public List<ProbeAttempt> attempts() { return attempts; }
    }
}
