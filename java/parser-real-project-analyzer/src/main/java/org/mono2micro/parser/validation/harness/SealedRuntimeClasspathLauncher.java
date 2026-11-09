package org.mono2micro.parser.validation.harness;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarFile;
import org.mono2micro.parser.contract.Hashing;

/**
 * Launches final-campaign child JVMs solely from an ordered, current runtime snapshot. JAR
 * manifests, the parent classpath, ambient {@code CLASSPATH}, build directories, and wildcard
 * discovery are never runtime authorities here.
 */
public final class SealedRuntimeClasspathLauncher {
    public static final String CONTRACT = "sealed-runtime-classpath-launch-v1";
    public static final String READINESS_MODE = "RUNTIME_CLASSLOAD_READINESS";
    private static final int OUTPUT_LIMIT_BYTES = 4 * 1024 * 1024;
    private static final int WINDOWS_ARGUMENT_FILE_THRESHOLD_BYTES = 24_000;
    private static final String ARGUMENT_FILE_NAME = "sealed-java-launch.args";

    private SealedRuntimeClasspathLauncher() { }

    public static LaunchResult launch(
            FinalSubjectRuntimeSnapshot.Snapshot snapshot, String expectedMainClass,
            List<String> jvmOptions, List<String> workerArguments, Path lifecycleScratchRoot,
            Path stdoutFile, Path stderrFile, Duration timeout) throws Exception {
        if (snapshot == null) throw invalid("Runtime snapshot is required");
        String mainClass = requireMainClass(expectedMainClass);
        if (!mainClass.equals(snapshot.entryPoint()))
            throw invalid("Explicit main class differs from the bound runtime snapshot");
        List<String> options = requireArguments(jvmOptions, "JVM options");
        List<String> arguments = requireArguments(workerArguments, "Worker arguments");
        if (timeout == null || timeout.isZero() || timeout.isNegative())
            throw invalid("Child-JVM timeout must be positive");
        Path scratch = requireDirectory(lifecycleScratchRoot, "lifecycle scratch root");
        Path stdout = requireNewEvidencePath(scratch, stdoutFile, "stdout");
        Path stderr = requireNewEvidencePath(scratch, stderrFile, "stderr");

        Verification pre = verifySealed(snapshot, mainClass);
        List<String> launcherArguments = new ArrayList<>();
        launcherArguments.addAll(options);
        launcherArguments.add("-cp");
        launcherArguments.add(pre.classpath());
        launcherArguments.add(mainClass);
        launcherArguments.addAll(arguments);

        List<String> command = new ArrayList<>();
        command.add(snapshot.javaExecutable().toString());
        Path argumentFile = null;
        String argumentFileSha256 = null;
        byte[] argumentFileBytes = argumentFileBytes(launcherArguments);
        if (commandBytes(snapshot.javaExecutable().toString(), launcherArguments)
                > WINDOWS_ARGUMENT_FILE_THRESHOLD_BYTES) {
            argumentFile = scratch.resolve(ARGUMENT_FILE_NAME).toAbsolutePath().normalize();
            if (Files.exists(argumentFile, LinkOption.NOFOLLOW_LINKS))
                throw invalid("Java argument file already exists: " + argumentFile);
            Files.write(argumentFile, argumentFileBytes,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            argumentFileSha256 = Hashing.sha256Hex(argumentFileBytes);
            // The child working directory is the launcher scratch root. Keep the process command
            // independent of Windows MAX_PATH while retaining the absolute evidence path below.
            command.add("@" + argumentFile.getFileName());
        } else {
            command.addAll(launcherArguments);
        }

        BoundedProcessRunner.SeparatedResult process;
        try {
            process = BoundedProcessRunner.runSeparated(scratch, Map.of("CLASSPATH", ""),
                    command, timeout, OUTPUT_LIMIT_BYTES);
        } catch (BoundedProcessRunner.SeparatedProcessFailure failure) {
            writeEvidence(stdout, failure.stdout());
            writeEvidence(stderr, failure.stderr());
            verifySealed(snapshot, mainClass);
            throw new IllegalStateException("Sealed child JVM did not complete: "
                    + failure.reason(), failure);
        } catch (IOException failure) {
            writeEvidenceIfAbsent(stdout, new byte[0]);
            writeEvidenceIfAbsent(stderr,
                    (failure.toString() + System.lineSeparator()).getBytes(StandardCharsets.UTF_8));
            verifySealed(snapshot, mainClass);
            throw failure;
        }
        writeEvidence(stdout, process.stdout());
        writeEvidence(stderr, process.stderr());
        Verification post = verifySealed(snapshot, mainClass);
        if (!pre.equals(post))
            throw invalid("Runtime snapshot verification changed across child execution");
        if (!process.successful())
            throw new IllegalStateException("Sealed child JVM failed with exit "
                    + process.exitCode() + ": " + process.processId());
        return new LaunchResult(process.processId(), process.exitCode(), List.copyOf(command),
                pre.classpathSha256(), argumentFile, argumentFileSha256,
                stdout, Hashing.sha256HexOfFile(stdout), stderr,
                Hashing.sha256HexOfFile(stderr), process.elapsed());
    }

    /** Verifies the complete ordered snapshot immediately before and after a launch. */
    public static Verification verifySealed(
            FinalSubjectRuntimeSnapshot.Snapshot snapshot, String expectedMainClass)
            throws Exception {
        if (snapshot == null || snapshot.artifacts().isEmpty())
            throw invalid("Sealed runtime classpath is empty");
        String mainClass = requireMainClass(expectedMainClass);
        List<Path> ordered = new ArrayList<>();
        Set<Path> unique = new HashSet<>();
        Path artifactRoot = null;
        StringBuilder rows = new StringBuilder();
        int mainClassOwners = 0;
        String mainEntry = mainClass.replace('.', '/') + ".class";
        for (int index = 0; index < snapshot.artifacts().size(); index++) {
            FinalSubjectRuntimeSnapshot.Artifact artifact = snapshot.artifacts().get(index);
            if (artifact.ordinal() != index)
                throw invalid("Runtime snapshot artifact order differs at ordinal " + index);
            Path path = artifact.path().toAbsolutePath().normalize();
            if (!unique.add(path))
                throw invalid("Duplicate normalized runtime path: " + path);
            BasicFileAttributes attributes = Files.readAttributes(path,
                    BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile() || attributes.isSymbolicLink()
                    || attributes.isOther() || Files.isSymbolicLink(path))
                throw invalid("Runtime artifact is missing, linked, or reparse-backed: " + path);
            if (Files.isWritable(path))
                throw invalid("Runtime artifact remains writable: " + path);
            Path parent = path.getParent();
            if (parent == null) throw invalid("Runtime artifact root is absent: " + path);
            if (artifactRoot == null) {
                artifactRoot = parent;
                BasicFileAttributes rootAttributes = Files.readAttributes(artifactRoot,
                        BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!rootAttributes.isDirectory() || rootAttributes.isSymbolicLink()
                        || rootAttributes.isOther() || Files.isSymbolicLink(artifactRoot))
                    throw invalid("Runtime artifact root is linked or reparse-backed");
            } else if (!artifactRoot.equals(parent)) {
                throw invalid("Runtime artifact escapes the sealed artifact root: " + path);
            }
            if (Files.size(path) != artifact.bytes()
                    || !artifact.sha256().equals(Hashing.sha256HexOfFile(path)))
                throw invalid("Runtime artifact bytes differ: " + path);
            if (!path.getFileName().toString().equals(
                    String.format("%03d-%s.jar", index, artifact.sha256())))
                throw invalid("Runtime artifact file identity differs: " + path);
            rows.append(index).append('\t').append(path.getFileName()).append('\t')
                    .append(artifact.bytes()).append('\t').append(artifact.sha256()).append('\n');
            try (JarFile jar = new JarFile(path.toFile())) {
                if (jar.getJarEntry(mainEntry) != null) mainClassOwners++;
            }
            ordered.add(path);
        }
        if (artifactRoot == null) throw invalid("Sealed runtime artifact root is absent");
        Set<Path> members;
        try (var files = Files.list(artifactRoot)) {
            members = Set.copyOf(files.map(value -> value.toAbsolutePath().normalize()).toList());
        }
        if (!members.equals(unique))
            throw invalid("Sealed runtime artifact membership has missing or extra entries");
        String artifactSet = Hashing.sha256Hex(rows.toString().getBytes(StandardCharsets.UTF_8));
        if (!artifactSet.equals(snapshot.artifactSetSha256()))
            throw invalid("Sealed runtime artifact-set digest differs");
        if (mainClassOwners != 1)
            throw invalid("Expected main class must belong to exactly one bound runtime artifact: "
                    + mainClass);
        String classpath = String.join(File.pathSeparator,
                ordered.stream().map(Path::toString).toList());
        if (classpath.isBlank()) throw invalid("Sealed runtime classpath is empty");
        return new Verification(List.copyOf(ordered), artifactRoot, classpath,
                Hashing.sha256Hex(classpath.getBytes(StandardCharsets.UTF_8)),
                artifactSet, mainClass);
    }

    /** Child-side proof that the JVM is using exactly the snapshot order, not ambient state. */
    public static void verifyCurrentProcess(FinalSubjectRuntimeSnapshot.Snapshot snapshot)
            throws Exception {
        Verification sealed = verifySealed(snapshot, snapshot.entryPoint());
        String configured = System.getProperty("java.class.path", "");
        if (configured.isBlank()) throw invalid("Current process runtime classpath is empty");
        List<Path> actual = new ArrayList<>();
        Set<Path> unique = new HashSet<>();
        for (String value : configured.split(java.util.regex.Pattern.quote(File.pathSeparator), -1)) {
            if (value.isBlank()) throw invalid("Current process runtime contains a blank path");
            Path path = Path.of(value).toAbsolutePath().normalize();
            if (!unique.add(path)) throw invalid("Current process runtime contains a duplicate path");
            actual.add(path);
        }
        if (!actual.equals(sealed.orderedArtifacts()))
            throw invalid("Current process runtime differs from the ordered snapshot");
        Path command = Path.of(ProcessHandle.current().info().command().orElseThrow())
                .toAbsolutePath().normalize();
        if (!command.equals(snapshot.javaExecutable())
                || !Runtime.version().toString().equals(snapshot.javaVersion()))
            throw invalid("Current process Java identity differs from snapshot");
    }

    /** Deterministic UTF-8-without-BOM Java argument-file representation. */
    public static byte[] argumentFileBytes(List<String> arguments) {
        List<String> values = requireArguments(arguments, "Argument-file values");
        StringBuilder result = new StringBuilder();
        for (String value : values) {
            if (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0)
                throw invalid("Java argument-file value contains a line break");
            result.append('"');
            for (int index = 0; index < value.length(); index++) {
                char character = value.charAt(index);
                if (character == '\\' || character == '"') result.append('\\');
                result.append(character);
            }
            result.append('"').append('\n');
        }
        return result.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static int commandBytes(String javaExecutable, List<String> arguments) {
        long bytes = javaExecutable.getBytes(StandardCharsets.UTF_8).length;
        for (String value : arguments)
            bytes += 1L + value.getBytes(StandardCharsets.UTF_8).length;
        return bytes > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) bytes;
    }

    private static List<String> requireArguments(List<String> values, String label) {
        if (values == null) throw invalid(label + " are required");
        List<String> result = List.copyOf(values);
        for (String value : result)
            if (value == null || value.isBlank()) throw invalid(label + " contain a blank value");
        return result;
    }

    private static String requireMainClass(String value) {
        if (value == null || !value.matches(
                "[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+"))
            throw invalid("Explicit expected main class is absent or malformed");
        return value;
    }

    private static Path requireDirectory(Path value, String label) throws IOException {
        if (value == null) throw invalid(label + " is required");
        Path path = value.toAbsolutePath().normalize();
        BasicFileAttributes attributes = Files.readAttributes(path,
                BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isDirectory() || attributes.isSymbolicLink()
                || attributes.isOther() || Files.isSymbolicLink(path))
            throw invalid(label + " is absent, linked, or reparse-backed: " + path);
        return path;
    }

    private static Path requireNewEvidencePath(Path scratch, Path value, String label) {
        if (value == null) throw invalid(label + " evidence path is required");
        Path path = value.toAbsolutePath().normalize();
        if (!path.startsWith(scratch) || path.equals(scratch)
                || Files.exists(path, LinkOption.NOFOLLOW_LINKS))
            throw invalid(label + " evidence path is existing or outside lifecycle scratch: " + path);
        Path parent = path.getParent();
        if (parent == null || !Files.isDirectory(parent))
            throw invalid(label + " evidence parent is absent: " + path);
        return path;
    }

    private static void writeEvidence(Path path, byte[] bytes) throws IOException {
        Files.write(path, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    private static void writeEvidenceIfAbsent(Path path, byte[] bytes) throws IOException {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) writeEvidence(path, bytes);
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }

    public record Verification(List<Path> orderedArtifacts, Path artifactRoot,
                               String classpath, String classpathSha256,
                               String artifactSetSha256, String mainClass) {
        public Verification { orderedArtifacts = List.copyOf(orderedArtifacts); }
    }

    public record LaunchResult(long processId, int exitCode, List<String> command,
                               String classpathSha256, Path argumentFile,
                               String argumentFileSha256, Path stdout,
                               String stdoutSha256, Path stderr, String stderrSha256,
                               Duration elapsed) {
        public LaunchResult { command = List.copyOf(command); }
    }
}
