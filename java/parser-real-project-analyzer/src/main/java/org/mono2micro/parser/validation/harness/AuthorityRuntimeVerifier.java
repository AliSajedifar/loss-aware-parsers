package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.File;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.jar.JarFile;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.frontend.jdt.JdtFrontendProvider;

/** Fail-closed binding between a sealed authority and the runtime about to launch a worker. */
final class AuthorityRuntimeVerifier {
    static final String EVIDENCE_VERSION = "stage-7-authority-runtime-verification-v1";
    static final String PUBLIC_ARGUMENT_POLICY =
            "ONE_SUBJECT_AUTHORITY_PATH_AND_AN_OPTIONAL_CHECKPOINT_NAME";
    static final String SCHEMA_RESOURCE = "/META-INF/mono2micro/schema/2.1/bundle.schema.json";
    private static final Set<String> CLASSIFICATIONS = Set.of(
            "SCIENTIFIC", "ENGINEERING_ONLY_NOT_SCIENTIFIC");

    @FunctionalInterface
    interface ObservationSource {
        RuntimeObservation observe() throws Exception;
    }

    private final ObservationSource observations;
    private final ObjectMapper json = new ObjectMapper()
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    AuthorityRuntimeVerifier() {
        this(RuntimeObservation::current);
    }

    AuthorityRuntimeVerifier(RuntimeObservation observation) {
        this(() -> observation);
    }

    AuthorityRuntimeVerifier(ObservationSource observations) {
        this.observations = observations;
    }

    Verification verify(SubjectAuthority authority) {
        List<Check> checks = new ArrayList<>();
        List<Path> verifiedClasspath = List.of();
        String workerHash = "UNAVAILABLE";
        try {
            RuntimeObservation observed = observations.observe();
            check(checks, "authority_payload_sha256", authority.payloadSha256(),
                    authority.text("/authority_seal/payload_sha256"));
            checkOneOf(checks, "authority_classification", CLASSIFICATIONS,
                    authority.authorityClassification());
            check(checks, "authority_purpose", "NON_BLANK_SEALED_PURPOSE",
                    "<MISSING>".equals(authority.authorityPurpose())
                            ? "MISSING_OR_BLANK" : "NON_BLANK_SEALED_PURPOSE");

            Path declaredAnalyzer = authority.genericAnalyzerExecutable();
            checkPath(checks, "parent_analyzer_code_source", declaredAnalyzer,
                    observed.analyzerExecutable());
            checkFileHash(checks, "parent_analyzer_jar_sha256",
                    authority.text("/generic_analyzer/executable_sha256"), declaredAnalyzer);

            Path runtimeManifest = authority.runtimeManifestFile();
            checkFileHash(checks, "runtime_manifest_file_sha256",
                    authority.text("/generic_analyzer/runtime_manifest_file_sha256"), runtimeManifest);
            JsonNode manifest = json.readTree(Files.readAllBytes(runtimeManifest));
            check(checks, "runtime_manifest_main_class", RealProjectAnalyzer.class.getName(),
                    requiredText(manifest, "main_class"));
            check(checks, "authority_main_class", RealProjectAnalyzer.class.getName(),
                    authority.text("/generic_analyzer/main_class"));
            check(checks, "runtime_manifest_argument_policy", PUBLIC_ARGUMENT_POLICY,
                    requiredText(manifest, "public_argument_policy"));
            check(checks, "authority_argument_policy", PUBLIC_ARGUMENT_POLICY,
                    authority.text("/generic_analyzer/public_argument_policy"));
            check(checks, "generic_analyzer_readiness", "READY",
                    authority.text("/generic_analyzer/readiness"));
            checkPath(checks, "runtime_manifest_analyzer_path", declaredAnalyzer,
                    authority.resolveAuthorityPath(requiredText(manifest, "jar_path")));
            check(checks, "runtime_manifest_analyzer_sha256",
                    authority.text("/generic_analyzer/executable_sha256"),
                    requiredSha256(manifest, "jar_sha256"));
            check(checks, "runtime_manifest_analyzer_bytes",
                    Long.toString(Files.size(declaredAnalyzer)),
                    Long.toString(requiredLong(manifest, "jar_bytes")));

            List<ManifestArtifact> artifacts = manifestArtifacts(manifest);
            check(checks, "runtime_manifest_artifact_count",
                    Integer.toString(authority.integer("/generic_analyzer/runtime_classpath_artifact_count")),
                    Integer.toString(artifacts.size()));
            check(checks, "runtime_manifest_declared_entry_count", Integer.toString(artifacts.size()),
                    Integer.toString(requiredInt(manifest, "manifest_classpath_entry_count")));
            String declaredRows = String.join("\n", artifacts.stream()
                    .map(ManifestArtifact::canonicalRow).sorted().toList());
            String calculatedManifestHash = Hashing.sha256Hex(declaredRows);
            check(checks, "runtime_manifest_internal_hash", calculatedManifestHash,
                    requiredSha256(manifest, "classpath_manifest_sha256"));
            check(checks, "authority_runtime_manifest_hash", calculatedManifestHash,
                    authority.text("/generic_analyzer/runtime_classpath_manifest_hash"));

            List<Path> expectedArtifacts = artifacts.stream()
                    .map(value -> declaredAnalyzer.getParent().resolve("lib").resolve(value.name())
                            .toAbsolutePath().normalize()).toList();
            checkPathSet(checks, "executed_runtime_classpath", expectedArtifacts,
                    observed.runtimeArtifacts());
            for (int index = 0; index < artifacts.size(); index++) {
                ManifestArtifact artifact = artifacts.get(index);
                Path actual = expectedArtifacts.get(index);
                check(checks, "runtime_artifact_bytes:" + artifact.name(),
                        Long.toString(artifact.bytes()), fileSize(actual));
                checkFileHash(checks, "runtime_artifact_sha256:" + artifact.name(),
                        artifact.sha256(), actual);
            }
            verifiedClasspath = new ArrayList<>();
            verifiedClasspath.add(declaredAnalyzer);
            verifiedClasspath.addAll(expectedArtifacts);

            String workerEntry = RealProjectAnalysisWorker.class.getName().replace('.', '/') + ".class";
            byte[] sealedWorker = jarEntry(declaredAnalyzer, workerEntry);
            workerHash = Hashing.sha256Hex(sealedWorker);
            checkPath(checks, "worker_code_source", declaredAnalyzer, observed.workerCodeSource());
            check(checks, "worker_implementation_class_sha256", workerHash,
                    Hashing.sha256Hex(observed.workerClassBytes()));

            check(checks, "jdt_descriptor_sha256", authority.text("/jdt_adapter/descriptor_hash"),
                    observed.jdtDescriptorHash());
            checkFileHash(checks, "jdt_artifact_manifest_file_sha256",
                    authority.text("/jdt_adapter/artifact_manifest_file_sha256"),
                    authority.jdtArtifactManifestFile());

            checkPath(checks, "jvm_executable", authority.analyzerJavaExecutable(),
                    observed.jvmExecutable());
            checkFileHash(checks, "jvm_executable_sha256",
                    authority.text("/environment/analyzer_runtime/java_executable_sha256"),
                    observed.jvmExecutable());
            checkPath(checks, "jvm_java_home", authority.analyzerJavaHome(), observed.jvmHome());
            check(checks, "jvm_version", authority.analyzerJavaVersion(), observed.jvmVersion());
            checkPath(checks, "jvm_release_file", authority.analyzerJavaHome().resolve("release"),
                    observed.jvmReleaseFile());
            checkFileHash(checks, "jvm_release_file_sha256",
                    authority.text("/environment/analyzer_runtime/release_file_sha256"),
                    observed.jvmReleaseFile());

            check(checks, "schema_version", "2.1", authority.text("/validation/schema_version"));
            checkFileHash(checks, "authority_schema_file_sha256",
                    authority.text("/validation/schema_sha256"), authority.schemaFile());
            check(checks, "executed_schema_resource_sha256",
                    authority.text("/validation/schema_sha256"), Hashing.sha256Hex(observed.schemaBytes()));
        } catch (Exception failure) {
            checks.add(new Check("runtime_verification_completion", "PASS",
                    failure.getClass().getSimpleName() + ": " + safeMessage(failure), "FAIL"));
        }
        return Verification.create(authority, checks, verifiedClasspath, workerHash);
    }

    void writeNew(Path path, Verification verification) throws Exception {
        Path normalized = path.toAbsolutePath().normalize();
        Files.createDirectories(normalized.getParent());
        Files.write(normalized, json.writerWithDefaultPrettyPrinter().writeValueAsBytes(verification.evidence()),
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    private List<ManifestArtifact> manifestArtifacts(JsonNode manifest) {
        JsonNode values = manifest.path("artifacts");
        if (!values.isArray()) throw new IllegalArgumentException("Runtime manifest artifacts are absent");
        List<ManifestArtifact> result = new ArrayList<>();
        Set<String> names = new LinkedHashSet<>();
        for (JsonNode value : values) {
            String name = requiredText(value, "name");
            if (!name.equals(Path.of(name).getFileName().toString()) || !name.endsWith(".jar")) {
                throw new IllegalArgumentException("Unsafe runtime artifact name: " + name);
            }
            if (!names.add(name)) throw new IllegalArgumentException("Duplicate runtime artifact: " + name);
            result.add(new ManifestArtifact(name, requiredLong(value, "bytes"),
                    requiredSha256(value, "sha256")));
        }
        return result.stream().sorted(Comparator.comparing(ManifestArtifact::name)).toList();
    }

    private void checkFileHash(List<Check> checks, String name, String expected, Path file) {
        try {
            check(checks, name, expected, Files.isRegularFile(file)
                    ? Hashing.sha256HexOfFile(file) : "ABSENT_OR_NOT_REGULAR:" + file);
        } catch (Exception failure) {
            check(checks, name, expected, failure.getClass().getSimpleName() + ":" + safeMessage(failure));
        }
    }

    private void checkPath(List<Check> checks, String name, Path expected, Path actual) {
        String expectedValue = expected.toAbsolutePath().normalize().toString();
        String actualValue = actual.toAbsolutePath().normalize().toString();
        boolean same = expectedValue.equals(actualValue);
        try {
            if (Files.exists(expected) && Files.exists(actual)) same = Files.isSameFile(expected, actual);
        } catch (Exception ignored) {
            same = false;
        }
        checks.add(new Check(name, expectedValue, actualValue, same ? "PASS" : "FAIL"));
    }

    private void checkPathSet(List<Check> checks, String name, List<Path> expected, List<Path> actual) {
        List<String> expectedValues = normalizedPaths(expected);
        List<String> actualValues = normalizedPaths(actual);
        checks.add(new Check(name, String.join(File.pathSeparator, expectedValues),
                String.join(File.pathSeparator, actualValues),
                expectedValues.equals(actualValues) ? "PASS" : "FAIL"));
    }

    private List<String> normalizedPaths(List<Path> paths) {
        return paths.stream().map(value -> value.toAbsolutePath().normalize().toString()).sorted().toList();
    }

    private void check(List<Check> checks, String name, String expected, String actual) {
        checks.add(new Check(name, expected, actual, expected.equals(actual) ? "PASS" : "FAIL"));
    }

    private void checkOneOf(List<Check> checks, String name, Set<String> expected, String actual) {
        checks.add(new Check(name, String.join(",", expected.stream().sorted().toList()), actual,
                expected.contains(actual) ? "PASS" : "FAIL"));
    }

    private static String requiredText(JsonNode node, String field) {
        String value = node.path(field).asText();
        if (value.isBlank()) throw new IllegalArgumentException("Runtime manifest field is absent: " + field);
        return value;
    }

    private static String requiredSha256(JsonNode node, String field) {
        String value = requiredText(node, field);
        if (!value.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Runtime manifest hash is invalid: " + field);
        }
        return value;
    }

    private static int requiredInt(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (!value.canConvertToInt()) throw new IllegalArgumentException("Runtime integer is absent: " + field);
        return value.asInt();
    }

    private static long requiredLong(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (!value.isIntegralNumber() || value.asLong() < 0) {
            throw new IllegalArgumentException("Runtime long is absent: " + field);
        }
        return value.asLong();
    }

    private static String fileSize(Path file) {
        try {
            return Files.isRegularFile(file) ? Long.toString(Files.size(file))
                    : "ABSENT_OR_NOT_REGULAR:" + file;
        } catch (Exception failure) {
            return failure.getClass().getSimpleName() + ":" + safeMessage(failure);
        }
    }

    private static byte[] jarEntry(Path jar, String name) throws Exception {
        try (JarFile archive = new JarFile(jar.toFile())) {
            var entry = archive.getJarEntry(name);
            if (entry == null) throw new IllegalArgumentException("Analyzer JAR lacks worker class: " + name);
            try (InputStream input = archive.getInputStream(entry)) {
                return input.readAllBytes();
            }
        }
    }

    private static String safeMessage(Throwable failure) {
        String message = failure.getMessage();
        return message == null || message.isBlank() ? failure.getClass().getName() : message;
    }

    record RuntimeObservation(Path analyzerExecutable, List<Path> runtimeArtifacts, Path workerCodeSource,
                              byte[] workerClassBytes, String jdtDescriptorHash, Path jvmExecutable,
                              Path jvmHome, String jvmVersion, Path jvmReleaseFile, byte[] schemaBytes) {
        RuntimeObservation {
            analyzerExecutable = normalized(analyzerExecutable);
            runtimeArtifacts = runtimeArtifacts.stream().map(RuntimeObservation::normalized).toList();
            workerCodeSource = normalized(workerCodeSource);
            workerClassBytes = workerClassBytes.clone();
            jvmExecutable = normalized(jvmExecutable);
            jvmHome = normalized(jvmHome);
            jvmReleaseFile = normalized(jvmReleaseFile);
            schemaBytes = schemaBytes.clone();
        }

        @Override public byte[] workerClassBytes() { return workerClassBytes.clone(); }
        @Override public byte[] schemaBytes() { return schemaBytes.clone(); }

        static RuntimeObservation current() throws Exception {
            Path analyzer = RuntimeClasspath.executable();
            List<Path> artifacts = RuntimeClasspath.entries().stream()
                    .filter(value -> !value.equals(analyzer)).toList();
            Path workerSource = codeSource(RealProjectAnalysisWorker.class);
            byte[] workerBytes = classBytes(RealProjectAnalysisWorker.class);
            Path javaExecutable = Path.of(ProcessHandle.current().info().command().orElseThrow());
            Path javaHome = Path.of(System.getProperty("java.home"));
            try (InputStream input = AuthorityRuntimeVerifier.class.getResourceAsStream(SCHEMA_RESOURCE)) {
                if (input == null) throw new IllegalArgumentException("Executed Schema 2.1 resource is absent");
                return new RuntimeObservation(analyzer, artifacts, workerSource, workerBytes,
                        new JdtFrontendProvider().descriptor().descriptorHash(), javaExecutable, javaHome,
                        Runtime.version().toString(), javaHome.resolve("release"), input.readAllBytes());
            }
        }

        private static Path codeSource(Class<?> type) throws Exception {
            URI location = type.getProtectionDomain().getCodeSource().getLocation().toURI();
            return Path.of(location);
        }

        private static byte[] classBytes(Class<?> type) throws Exception {
            String resource = "/" + type.getName().replace('.', '/') + ".class";
            try (InputStream input = type.getResourceAsStream(resource)) {
                if (input == null) throw new IllegalArgumentException("Runtime class resource is absent: " + type);
                return input.readAllBytes();
            }
        }

        private static Path normalized(Path path) {
            return path.toAbsolutePath().normalize();
        }
    }

    record Check(String name, String expected, String actual, String status) implements Comparable<Check> {
        Check {
            if (name == null || name.isBlank() || expected == null || actual == null
                    || !(status.equals("PASS") || status.equals("FAIL"))) {
                throw new IllegalArgumentException("Invalid authority runtime verification check");
            }
        }

        @Override public int compareTo(Check other) { return name.compareTo(other.name); }
    }

    record Verification(String evidenceVersion, String authorityPayloadSha256,
                        String authorityClassification, String authorityPurpose,
                        String status, List<Check> checks, List<String> verifiedRuntimeClasspath,
                        String workerImplementationClassSha256, String verificationHash) {
        static Verification create(SubjectAuthority authority, List<Check> checks,
                                   List<Path> classpath, String workerHash) {
            List<Check> ordered = checks.stream().sorted().toList();
            String status = ordered.stream().allMatch(value -> value.status().equals("PASS")) ? "PASS" : "FAIL";
            List<String> paths = classpath.stream().map(value -> value.toAbsolutePath().normalize().toString())
                    .toList();
            String body = String.join("\n",
                    EVIDENCE_VERSION, authority.payloadSha256(), authority.authorityClassification(),
                    Hashing.sha256Hex(authority.authorityPurpose()), status,
                    ordered.stream().map(value -> String.join("\t", value.name(), value.expected(),
                            value.actual(), value.status())).reduce((a, b) -> a + "\n" + b).orElse(""),
                    String.join(File.pathSeparator, paths), workerHash);
            return new Verification(EVIDENCE_VERSION, authority.payloadSha256(),
                    authority.authorityClassification(), authority.authorityPurpose(), status, ordered,
                    List.copyOf(paths), workerHash, Hashing.sha256Hex(body));
        }

        boolean passed() { return status.equals("PASS"); }

        String failureSummary() {
            return checks.stream().filter(value -> value.status().equals("FAIL"))
                    .map(Check::name).sorted().reduce((a, b) -> a + "," + b).orElse("none");
        }

        Map<String, Object> evidence() {
            Map<String, Object> result = new TreeMap<>();
            result.put("authority_classification", authorityClassification);
            result.put("authority_payload_sha256", authorityPayloadSha256);
            result.put("authority_purpose", authorityPurpose);
            result.put("checks", checks);
            result.put("evidence_version", evidenceVersion);
            result.put("status", status);
            result.put("verification_hash", verificationHash);
            result.put("verified_runtime_classpath", verifiedRuntimeClasspath);
            result.put("worker_implementation_class_sha256", workerImplementationClassSha256);
            return Map.copyOf(result);
        }
    }

    private record ManifestArtifact(String name, long bytes, String sha256) {
        String canonicalRow() { return name + "\t" + bytes + "\t" + sha256; }
    }
}
