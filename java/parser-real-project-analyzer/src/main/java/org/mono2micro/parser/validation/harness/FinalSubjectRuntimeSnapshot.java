package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.mono2micro.parser.contract.Hashing;

/**
 * Create-once, content-addressed runtime used by final-subject capsules. Historical Stage 7/8
 * runtime bindings are deliberately outside this contract.
 */
public final class FinalSubjectRuntimeSnapshot {
    public static final String VERSION = "final-subject-runtime-snapshot-v1";
    private static final ObjectMapper JSON = new ObjectMapper(
            com.fasterxml.jackson.core.JsonFactory.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());

    private FinalSubjectRuntimeSnapshot() { }

    public static Snapshot load(Path repositoryRoot, Path manifestFile, String subjectId,
                                String implementationCommit, String implementationTree,
                                String entryPoint) throws Exception {
        Path root = repositoryRoot.toAbsolutePath().normalize();
        Path manifest = regular(manifestFile, "runtime snapshot manifest");
        JsonNode document = JSON.readTree(Files.readAllBytes(manifest));
        equal(VERSION, text(document, "/snapshot_version"), "runtime snapshot version");
        equal(subjectId, text(document, "/subject_id"), "runtime snapshot subject");
        equal(implementationCommit, text(document, "/implementation/commit"),
                "runtime implementation commit");
        equal(implementationTree, text(document, "/implementation/tree"),
                "runtime implementation tree");
        equal(entryPoint, text(document, "/entry_point"), "runtime entry point");
        verifyImplementationObject(root, implementationCommit, implementationTree);

        JsonNode artifactsNode = document.at("/artifacts");
        int count = integer(document, "/artifact_count");
        if (!artifactsNode.isArray() || artifactsNode.size() != count || count == 0)
            throw invalid("Runtime snapshot artifact array differs");
        List<Artifact> artifacts = new ArrayList<>();
        Set<Path> unique = new HashSet<>();
        StringBuilder rows = new StringBuilder();
        for (int index = 0; index < artifactsNode.size(); index++) {
            JsonNode value = artifactsNode.get(index);
            if (integer(value, "/ordinal") != index)
                throw invalid("Runtime snapshot artifact ordinal differs");
            Path path = Path.of(text(value, "/absolute_path")).toAbsolutePath().normalize();
            if (!unique.add(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(path))
                throw invalid("Runtime snapshot artifact is absent, linked, or duplicated: " + path);
            long bytes = nonNegativeLong(value, "/bytes");
            String sha256 = sha(value, "/sha256");
            if (Files.size(path) != bytes || !sha256.equals(Hashing.sha256HexOfFile(path)))
                throw invalid("Runtime snapshot artifact bytes differ: " + path);
            String fileName = text(value, "/file_name");
            if (!path.getFileName().toString().equals(fileName))
                throw invalid("Runtime snapshot artifact file name differs");
            artifacts.add(new Artifact(index, path, bytes, sha256));
            rows.append(index).append('\t').append(fileName).append('\t').append(bytes)
                    .append('\t').append(sha256).append('\n');
        }
        String artifactSet = Hashing.sha256Hex(rows.toString().getBytes(StandardCharsets.UTF_8));
        equal(artifactSet, sha(document, "/artifact_set_sha256"),
                "runtime artifact-set hash");

        Path javaExecutable = file(document.at("/java/executable"), "runtime Java executable");
        Path javaRelease = file(document.at("/java/release_file"), "runtime Java release file");
        String javaVersion = text(document, "/java/version");
        String javaDistribution = text(document, "/java/distribution");
        return new Snapshot(manifest, Hashing.sha256HexOfFile(manifest), subjectId,
                implementationCommit, implementationTree, entryPoint, List.copyOf(artifacts),
                artifactSet, javaExecutable, javaRelease, javaVersion, javaDistribution,
                text(document, "/schema/path"), sha(document, "/schema/sha256"),
                text(document, "/java_extension/path"), sha(document, "/java_extension/sha256"));
    }

    /** Writes one subject manifest while reusing the same immutable artifact-set directory. */
    public static Snapshot write(Path repositoryRoot, String subjectId,
                                 String implementationCommit, String implementationTree,
                                 String entryPoint, Path manifestFile, Path snapshotStore,
                                 Path schemaFile, Path extensionFile) throws Exception {
        Path root = repositoryRoot.toAbsolutePath().normalize();
        verifyImplementationObject(root, implementationCommit, implementationTree);
        Path manifest = manifestFile.toAbsolutePath().normalize();
        if (Files.exists(manifest, LinkOption.NOFOLLOW_LINKS))
            throw invalid("Runtime snapshot manifest already exists: " + manifest);
        Path parent = manifest.getParent();
        if (parent == null) throw invalid("Runtime snapshot manifest parent is absent");
        Files.createDirectories(parent);
        Path store = snapshotStore.toAbsolutePath().normalize();
        Files.createDirectories(store);
        Path staging = store.resolve(".staging-" + UUID.randomUUID());
        Files.createDirectory(staging);
        List<StagedArtifact> staged = new ArrayList<>();
        try {
            List<Path> current = RuntimeClasspath.productionEntries().stream()
                    .map(value -> value.toAbsolutePath().normalize()).distinct().sorted().toList();
            for (int index = 0; index < current.size(); index++) {
                Path source = current.get(index);
                Path candidate = staging.resolve(String.format("%03d-pending.jar", index));
                if (Files.isDirectory(source)) writeDeterministicJar(source, candidate);
                else Files.copy(regular(source, "runtime classpath artifact"), candidate,
                        StandardCopyOption.COPY_ATTRIBUTES);
                String sha256 = Hashing.sha256HexOfFile(candidate);
                String fileName = String.format("%03d-%s.jar", index, sha256);
                Path named = candidate.resolveSibling(fileName);
                Files.move(candidate, named, StandardCopyOption.ATOMIC_MOVE);
                staged.add(new StagedArtifact(index, named, Files.size(named), sha256, fileName));
            }
            StringBuilder rows = new StringBuilder();
            staged.forEach(value -> rows.append(value.ordinal()).append('\t')
                    .append(value.fileName()).append('\t').append(value.bytes()).append('\t')
                    .append(value.sha256()).append('\n'));
            String artifactSet = Hashing.sha256Hex(rows.toString().getBytes(StandardCharsets.UTF_8));
            Path destination = store.resolve(artifactSet);
            if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
                verifyExistingArtifactSet(destination, staged);
                deleteCreatedTree(staging, store);
            } else {
                Files.move(staging, destination, StandardCopyOption.ATOMIC_MOVE);
                sealArtifactSet(destination, staged);
            }

            Path executable = Path.of(ProcessHandle.current().info().command().orElseThrow())
                    .toAbsolutePath().normalize();
            Path release = Path.of(System.getProperty("java.home"), "release")
                    .toAbsolutePath().normalize();
            ObjectNode document = JSON.createObjectNode();
            document.put("snapshot_version", VERSION);
            document.put("subject_id", subjectId);
            document.put("created_at", Instant.now().toString());
            ObjectNode implementation = document.putObject("implementation");
            implementation.put("commit", implementationCommit);
            implementation.put("tree", implementationTree);
            document.put("entry_point", entryPoint);
            document.put("artifact_count", staged.size());
            document.put("artifact_set_sha256", artifactSet);
            ArrayNode artifacts = document.putArray("artifacts");
            for (StagedArtifact value : staged) {
                Path installed = destination.resolve(value.fileName());
                ObjectNode artifact = artifacts.addObject();
                artifact.put("ordinal", value.ordinal());
                artifact.put("file_name", value.fileName());
                artifact.put("absolute_path", installed.toString());
                artifact.put("bytes", value.bytes());
                artifact.put("sha256", value.sha256());
            }
            ObjectNode java = document.putObject("java");
            java.put("version", Runtime.version().toString());
            java.put("distribution", javaDistribution(release));
            putFile(java.putObject("executable"), executable);
            putFile(java.putObject("release_file"), release);
            putRepositoryFile(document.putObject("schema"), root, schemaFile);
            putRepositoryFile(document.putObject("java_extension"), root, extensionFile);
            byte[] bytes = lfJsonBytes(document);
            Files.write(manifest, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            return load(root, manifest, subjectId, implementationCommit, implementationTree,
                    entryPoint);
        } catch (Throwable failure) {
            if (Files.exists(staging)) deleteCreatedTree(staging, store);
            throw failure;
        }
    }

    private static void verifyExistingArtifactSet(Path destination,
                                                  List<StagedArtifact> staged) throws Exception {
        if (!Files.isDirectory(destination, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(destination))
            throw invalid("Content-addressed runtime destination is not a directory");
        for (StagedArtifact value : staged) {
            Path installed = destination.resolve(value.fileName());
            if (!Files.isRegularFile(installed, LinkOption.NOFOLLOW_LINKS)
                    || Files.isWritable(installed)
                    || Files.size(installed) != value.bytes()
                    || !value.sha256().equals(Hashing.sha256HexOfFile(installed)))
                throw invalid("Existing content-addressed runtime differs: " + installed);
        }
        try (var members = Files.list(destination)) {
            if (members.count() != staged.size())
                throw invalid("Existing content-addressed runtime membership differs");
        }
    }

    private static void sealArtifactSet(Path destination, List<StagedArtifact> staged)
            throws Exception {
        for (StagedArtifact value : staged) {
            Path installed = destination.resolve(value.fileName());
            if (!installed.toFile().setWritable(false, false) || Files.isWritable(installed))
                throw invalid("Cannot seal runtime artifact read-only: " + installed);
        }
    }

    private static void writeDeterministicJar(Path sourceDirectory, Path output) throws Exception {
        Path root = sourceDirectory.toAbsolutePath().normalize();
        List<Path> files;
        try (var walk = Files.walk(root)) {
            files = walk.filter(Files::isRegularFile).sorted(Comparator.comparing(
                    value -> root.relativize(value).toString().replace('\\', '/'))).toList();
        }
        try (JarOutputStream jar = new JarOutputStream(new BufferedOutputStream(
                Files.newOutputStream(output, StandardOpenOption.CREATE_NEW)))) {
            byte[] buffer = new byte[65536];
            for (Path file : files) {
                String name = root.relativize(file).toString().replace('\\', '/');
                JarEntry entry = new JarEntry(name);
                entry.setTime(0L);
                jar.putNextEntry(entry);
                try (InputStream input = new BufferedInputStream(Files.newInputStream(file))) {
                    for (int read; (read = input.read(buffer)) >= 0;) {
                        if (read > 0) jar.write(buffer, 0, read);
                    }
                }
                jar.closeEntry();
            }
        }
    }

    private static void deleteCreatedTree(Path path, Path expectedParent) throws IOException {
        Path normalized = path.toAbsolutePath().normalize();
        if (!normalized.getParent().equals(expectedParent.toAbsolutePath().normalize())
                || !normalized.getFileName().toString().startsWith(".staging-"))
            throw invalid("Refusing to delete an unexpected runtime staging path");
        List<Path> paths;
        try (var walk = Files.walk(normalized)) {
            paths = walk.sorted(Comparator.reverseOrder()).toList();
        }
        for (Path member : paths) Files.deleteIfExists(member);
    }

    private static void verifyImplementationObject(Path root, String commit, String tree)
            throws Exception {
        if (!commit.matches("[0-9a-f]{40}") || !tree.matches("[0-9a-f]{40}"))
            throw invalid("Runtime implementation Git identity is malformed");
        equal(tree, git(root, "rev-parse", commit + "^{tree}"),
                "runtime implementation tree");
        BoundedProcessRunner.Result ancestry = BoundedProcessRunner.run(List.of(
                "git", "-c", "safe.directory=" + root, "-C", root.toString(),
                "merge-base", "--is-ancestor", commit, "HEAD"));
        if (!ancestry.successful())
            throw invalid("Runtime implementation commit is not an ancestor of the campaign worktree");
    }

    private static String git(Path root, String... arguments) throws Exception {
        List<String> command = new ArrayList<>(List.of(
                "git", "-c", "safe.directory=" + root, "-C", root.toString()));
        command.addAll(List.of(arguments));
        BoundedProcessRunner.Result result = BoundedProcessRunner.run(command);
        if (!result.successful()) throw invalid("Cannot resolve runtime implementation Git identity");
        return result.outputUtf8().trim();
    }

    private static Path file(JsonNode node, String label) throws Exception {
        Path path = Path.of(text(node, "/absolute_path")).toAbsolutePath().normalize();
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path)
                || Files.size(path) != nonNegativeLong(node, "/bytes")
                || !sha(node, "/sha256").equals(Hashing.sha256HexOfFile(path)))
            throw invalid(label + " differs");
        return path;
    }

    private static void putFile(ObjectNode node, Path file) throws Exception {
        Path path = regular(file, "runtime identity file");
        node.put("absolute_path", path.toString());
        node.put("bytes", Files.size(path));
        node.put("sha256", Hashing.sha256HexOfFile(path));
    }

    private static void putRepositoryFile(ObjectNode node, Path root, Path file) throws Exception {
        Path path = regular(file, "runtime representation file");
        if (!path.startsWith(root)) throw invalid("Runtime representation is outside repository");
        node.put("path", root.relativize(path).toString().replace('\\', '/'));
        node.put("sha256", Hashing.sha256HexOfFile(path));
    }

    private static byte[] lfJsonBytes(JsonNode value) throws IOException {
        String json = JSON.writerWithDefaultPrettyPrinter().writeValueAsString(value)
                .replace("\r\n", "\n");
        return json.getBytes(StandardCharsets.UTF_8);
    }

    private static String javaDistribution(Path release) throws IOException {
        String implementor = "UNKNOWN";
        String version = "UNKNOWN";
        for (String line : Files.readAllLines(release)) {
            if (line.startsWith("IMPLEMENTOR=\"")) implementor = unquote(line);
            if (line.startsWith("IMPLEMENTOR_VERSION=\"")) version = unquote(line);
        }
        return implementor + " " + version;
    }

    private static String unquote(String line) {
        String value = line.substring(line.indexOf('=') + 1);
        return value.startsWith("\"") && value.endsWith("\"")
                ? value.substring(1, value.length() - 1) : value;
    }

    private static Path regular(Path file, String label) {
        Path path = file.toAbsolutePath().normalize();
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path))
            throw invalid(label + " is absent, linked, or not regular: " + path);
        return path;
    }

    private static String text(JsonNode node, String pointer) {
        JsonNode value = node.at(pointer);
        if (!value.isTextual() || value.textValue().isBlank())
            throw invalid("Missing runtime snapshot text: " + pointer);
        return value.textValue();
    }

    private static String sha(JsonNode node, String pointer) {
        String value = text(node, pointer);
        if (!value.matches("[0-9a-f]{64}")) throw invalid("Invalid SHA-256: " + pointer);
        return value;
    }

    private static int integer(JsonNode node, String pointer) {
        JsonNode value = node.at(pointer);
        if (!value.canConvertToInt() || value.intValue() < 0)
            throw invalid("Missing runtime snapshot integer: " + pointer);
        return value.intValue();
    }

    private static long nonNegativeLong(JsonNode node, String pointer) {
        JsonNode value = node.at(pointer);
        if (!value.isIntegralNumber() || value.longValue() < 0)
            throw invalid("Missing runtime snapshot length: " + pointer);
        return value.longValue();
    }

    private static void equal(String expected, String actual, String label) {
        if (!expected.equals(actual))
            throw invalid(label + " differs: expected " + expected + " but was " + actual);
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }

    public record Artifact(int ordinal, Path path, long bytes, String sha256) { }

    private record StagedArtifact(int ordinal, Path path, long bytes, String sha256,
                                  String fileName) { }

    public record Snapshot(Path manifest, String manifestSha256, String subjectId,
                           String implementationCommit, String implementationTree,
                           String entryPoint, List<Artifact> artifacts,
                           String artifactSetSha256, Path javaExecutable,
                           Path javaReleaseFile, String javaVersion, String javaDistribution,
                           String schemaPath, String schemaSha256,
                           String extensionPath, String extensionSha256) {
        public Snapshot {
            artifacts = List.copyOf(artifacts);
        }

        public List<Path> artifactPaths() {
            return artifacts.stream().map(Artifact::path).toList();
        }

        /** Called inside each scientific worker to prove it actually executes the snapshot. */
        public void verifyCurrentProcess() throws Exception {
            SealedRuntimeClasspathLauncher.verifyCurrentProcess(this);
        }
    }
}
