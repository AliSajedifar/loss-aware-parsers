package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.frontend.jdt.JdtFrontendProvider;
import org.mono2micro.parser.intake.AuthorityBoundMavenClasspathEntry;
import org.mono2micro.parser.repository.BuildSystem;

/** Fail-closed binding of a Stage 8 authority composite to the runtime that may consume it. */
final class Stage8AnalysisRuntimeBindingValidator {
    static final String VERSION = "stage-8-analysis-entry-point-runtime-v3";
    static final String LEGACY_VERSION = "stage-8-analysis-entry-point-runtime-v2";
    static final String MAIN_CLASS =
            "org.mono2micro.parser.validation.harness.Stage8MicroserviceAnalysisEntryPoint";
    private static final String SCHEMA_RESOURCE =
            "/META-INF/mono2micro/schema/2.1/bundle.schema.json";
    private static final ObjectMapper JSON = new ObjectMapper(
            com.fasterxml.jackson.core.JsonFactory.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());
    private final ObservationSource observations;

    Stage8AnalysisRuntimeBindingValidator() { this(RuntimeObservation::current); }
    Stage8AnalysisRuntimeBindingValidator(RuntimeObservation observation) { this(() -> observation); }
    Stage8AnalysisRuntimeBindingValidator(ObservationSource observations) { this.observations = observations; }

    Verification validate(Path repositoryRoot, Path bindingFile,
                          Stage8DetachedAuthorityAdapter authority) {
        try {
            Path root = repositoryRoot.toAbsolutePath().normalize();
            Path binding = bindingFile.toAbsolutePath().normalize();
            if (!Files.isRegularFile(binding)) {
                throw new IllegalArgumentException("Stage 8 runtime binding is absent: " + binding);
            }
            JsonNode document = JSON.readTree(Files.readAllBytes(binding));
            String bindingVersion = text(document, "/binding_version");
            if (!VERSION.equals(bindingVersion)
                    && !(authority.buildSystem() == BuildSystem.GRADLE
                    && LEGACY_VERSION.equals(bindingVersion))) {
                throw new IllegalArgumentException(
                        "runtime binding version differs: " + bindingVersion);
            }
            requireEqual(authority.authorityId(), text(document, "/authority/authority_id"),
                    "runtime authority ID");
            requireEqual(authority.fileSha256(), text(document, "/authority/file_sha256"),
                    "runtime authority file hash");
            requireEqual(authority.payloadSha256(), text(document, "/authority/payload_sha256"),
                    "runtime authority payload hash");
            requireEqual(authority.approvalFileSha256(), text(document, "/authority/approval_sha256"),
                    "runtime approval hash");
            requireEqual(MAIN_CLASS, text(document, "/runtime/main_class"), "runtime main class");
            requireEqual("2.1", text(document, "/configuration/schema_version"), "runtime Schema version");
            requireEqual("FULL", text(document, "/configuration/analysis_mode"), "runtime analysis mode");
            requireEqual(authority.requestedResolutionProfile(),
                    text(document, "/configuration/resolution_profile"), "runtime resolution profile");
            requireEqual(Stage8DetachedAuthorityAdapter.ENCODING,
                    text(document, "/configuration/source_encoding"), "runtime source encoding");

            RuntimeObservation observed = observations.observe();
            requireEqual(text(document, "/runtime/entry_point_class_sha256"),
                    observed.entryPointClassSha256(), "entry-point class hash");
            requireEqual(text(document, "/runtime/semantic_core_class_sha256"),
                    observed.semanticCoreClassSha256(), "semantic-core class hash");
            requireEqual(text(document, "/runtime/jdt_descriptor_hash"),
                    observed.jdtDescriptorHash(), "JDT descriptor hash");
            requireEqual(text(document, "/runtime/schema_resource_sha256"),
                    observed.schemaResourceSha256(), "Schema 2.1 resource hash");
            requireEqual(text(document, "/runtime/java/version"), observed.javaVersion(),
                    "analyzer Java version");
            verifyFile(document.at("/runtime/java/executable"), observed.javaExecutable(),
                    "analyzer Java executable");
            verifyFile(document.at("/runtime/java/release_file"), observed.javaReleaseFile(),
                    "analyzer Java release file");
            verifyArtifacts(root, document.at("/runtime/artifacts"),
                    integer(document, "/runtime/artifact_count"), observed.runtimeArtifacts());
            String javaDistribution = text(document, "/runtime/java/distribution");
            MavenRuntime mavenRuntime = authority.buildSystem() == BuildSystem.MAVEN
                    ? verifyMavenRuntime(document, authority) : null;
            return new Verification("PASS", Hashing.sha256HexOfFile(binding),
                    observed.runtimeArtifacts().size(), javaDistribution, observed.javaVersion(),
                    mavenRuntime, observed.runtimeArtifacts(), observed.javaExecutable(),
                    observed.javaReleaseFile());
        } catch (IllegalArgumentException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalArgumentException(
                    "Stage 8 runtime binding validation failed: " + exception.getMessage(), exception);
        }
    }

    /**
     * Reads only the immutable subject-intake portion of a historical binding. The historical
     * runtime version, entry point, class hashes, Java identity, and production artifacts are not
     * accepted as the current runtime by this path.
     */
    HistoricalEvidence validateHistoricalSubjectEvidence(
            Path bindingFile, Stage8DetachedAuthorityAdapter authority) {
        try {
            Path binding = bindingFile.toAbsolutePath().normalize();
            if (!Files.isRegularFile(binding))
                throw new IllegalArgumentException(
                        "Historical Stage 8 runtime evidence is absent: " + binding);
            JsonNode document = JSON.readTree(Files.readAllBytes(binding));
            String historicalVersion = text(document, "/binding_version");
            requireEqual(authority.authorityId(), text(document, "/authority/authority_id"),
                    "historical runtime authority ID");
            requireEqual(authority.fileSha256(), text(document, "/authority/file_sha256"),
                    "historical runtime authority file hash");
            requireEqual(authority.payloadSha256(), text(document, "/authority/payload_sha256"),
                    "historical runtime authority payload hash");
            requireEqual(authority.approvalFileSha256(),
                    text(document, "/authority/approval_sha256"),
                    "historical runtime approval hash");
            requireEqual("2.1", text(document, "/configuration/schema_version"),
                    "historical runtime Schema version");
            requireEqual("FULL", text(document, "/configuration/analysis_mode"),
                    "historical runtime analysis mode");
            requireEqual(authority.requestedResolutionProfile(),
                    text(document, "/configuration/resolution_profile"),
                    "historical runtime resolution profile");
            requireEqual(Stage8DetachedAuthorityAdapter.ENCODING,
                    text(document, "/configuration/source_encoding"),
                    "historical runtime source encoding");
            MavenRuntime mavenRuntime = authority.buildSystem() == BuildSystem.MAVEN
                    ? verifyMavenRuntime(document, authority) : null;
            return new HistoricalEvidence(Hashing.sha256HexOfFile(binding), historicalVersion,
                    mavenRuntime);
        } catch (IllegalArgumentException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalArgumentException(
                    "Historical Stage 8 subject evidence validation failed: "
                            + exception.getMessage(), exception);
        }
    }

    private static MavenRuntime verifyMavenRuntime(JsonNode document,
                                                   Stage8DetachedAuthorityAdapter authority)
            throws Exception {
        requireEqual("MAVEN", text(document, "/intake/build_system"), "intake build system");
        requireEqual(authority.mavenVersion(), text(document, "/intake/maven/version"),
                "intake Maven version");
        Path mavenExecutable = Path.of(text(document, "/intake/maven/executable/absolute_path"));
        verifyFile(document.at("/intake/maven/executable"), mavenExecutable,
                "intake Maven executable");
        String mavenExecutableSha256 = text(document, "/intake/maven/executable/sha256");
        Path distributionZip = Path.of(
                text(document, "/intake/maven/distribution_zip/absolute_path"));
        verifyFile(document.at("/intake/maven/distribution_zip"), distributionZip,
                "intake Maven distribution ZIP");
        String distributionZipSha256 = text(document, "/intake/maven/distribution_zip/sha256");
        Path javaHome = Path.of(text(document, "/intake/java/home")).toAbsolutePath().normalize();
        if (!Files.isDirectory(javaHome)) {
            throw new IllegalArgumentException("Maven intake Java home is absent");
        }
        Path javaExecutable = Path.of(text(document, "/intake/java/executable/absolute_path"));
        Path javac = Path.of(text(document, "/intake/java/compiler/absolute_path"));
        Path release = Path.of(text(document, "/intake/java/release_file/absolute_path"));
        verifyFile(document.at("/intake/java/executable"), javaExecutable,
                "Maven intake Java executable");
        verifyFile(document.at("/intake/java/compiler"), javac, "Maven intake javac executable");
        verifyFile(document.at("/intake/java/release_file"), release, "Maven intake Java release file");
        String javaExecutableSha256 = text(document, "/intake/java/executable/sha256");
        String javacSha256 = text(document, "/intake/java/compiler/sha256");
        String releaseSha256 = text(document, "/intake/java/release_file/sha256");
        if (!javaExecutable.startsWith(javaHome) || !javac.startsWith(javaHome)
                || !release.startsWith(javaHome)) {
            throw new IllegalArgumentException("Maven intake Java files escape Java home");
        }

        Path cache = Path.of(text(document, "/intake/dependency_cache/absolute_path"))
                .toAbsolutePath().normalize();
        if (!cache.equals(authority.dependencyCachePath()) || !Files.isDirectory(cache)) {
            throw new IllegalArgumentException("Maven intake dependency cache differs from authority");
        }
        JsonNode declared = document.at("/intake/compile_classpath/artifacts");
        long count = integer(document, "/intake/compile_classpath/artifact_count");
        if (!declared.isArray() || declared.size() != count || count == 0) {
            throw new IllegalArgumentException("Maven compile classpath binding is incomplete");
        }
        List<AuthorityBoundMavenClasspathEntry> entries = new ArrayList<>();
        Set<String> paths = new HashSet<>();
        for (int index = 0; index < declared.size(); index++) {
            JsonNode artifact = declared.get(index);
            long ordinal = integer(artifact, "/ordinal");
            if (ordinal != index) {
                throw new IllegalArgumentException("Maven compile classpath ordinal differs");
            }
            String relative = text(artifact, "/cache_relative_path");
            if (!paths.add(relative)) {
                throw new IllegalArgumentException("Duplicate Maven compile classpath artifact: " + relative);
            }
            Path actual = cache.resolve(relative.replace('/', java.io.File.separatorChar)).normalize();
            if (!actual.startsWith(cache)) {
                throw new IllegalArgumentException("Maven compile classpath escapes dependency cache");
            }
            verifyFile(artifact, actual, "Maven compile classpath artifact");
            entries.add(new AuthorityBoundMavenClasspathEntry(index, relative,
                    integer(artifact, "/bytes"), text(artifact, "/sha256")));
        }
        String manifest = text(document, "/intake/compile_classpath/manifest_sha256");
        requireEqual(manifest, AuthorityBoundMavenClasspathEntry.manifestSha256(entries),
                "Maven compile classpath manifest");
        JsonNode declaredModules = document.at("/intake/modules");
        Map<String, String> authorityModules = authority.mavenModuleRepositoryPaths();
        if (!declaredModules.isArray() || declaredModules.size() != authorityModules.size()) {
            throw new IllegalArgumentException("Maven module runtime binding is incomplete");
        }
        Map<String, MavenModuleRuntime> modules = new TreeMap<>();
        Set<String> combined = new HashSet<>();
        for (JsonNode module : declaredModules) {
            String moduleId = text(module, "/authority_module_id");
            String repositoryPath = text(module, "/repository_path");
            if (!repositoryPath.equals(authorityModules.get(moduleId))
                    || modules.containsKey(moduleId)) {
                throw new IllegalArgumentException(
                        "Maven module runtime identity differs: " + moduleId);
            }
            List<String> reactorDependencies = new ArrayList<>();
            JsonNode dependencyValues = module.path("reactor_dependencies");
            if (!dependencyValues.isArray()) {
                throw new IllegalArgumentException(
                        "Maven reactor dependency array is absent: " + moduleId);
            }
            for (JsonNode dependency : dependencyValues) {
                if (!dependency.isTextual() || dependency.textValue().isBlank()
                        || dependency.textValue().equals(moduleId)
                        || !authorityModules.containsKey(dependency.textValue())) {
                    throw new IllegalArgumentException(
                            "Maven reactor dependency is invalid: " + moduleId);
                }
                reactorDependencies.add(dependency.textValue());
            }
            reactorDependencies = reactorDependencies.stream().distinct().sorted().toList();
            if (reactorDependencies.size() != dependencyValues.size()) {
                throw new IllegalArgumentException(
                        "Maven reactor dependency array is not canonical: " + moduleId);
            }
            JsonNode moduleArtifacts = module.at("/compile_classpath/artifacts");
            long moduleCount = integer(module, "/compile_classpath/artifact_count");
            if (!moduleArtifacts.isArray() || moduleArtifacts.size() != moduleCount) {
                throw new IllegalArgumentException(
                        "Maven module compile classpath is incomplete: " + moduleId);
            }
            List<AuthorityBoundMavenClasspathEntry> moduleEntries = new ArrayList<>();
            Set<String> modulePaths = new HashSet<>();
            for (int index = 0; index < moduleArtifacts.size(); index++) {
                JsonNode artifact = moduleArtifacts.get(index);
                if (integer(artifact, "/ordinal") != index) {
                    throw new IllegalArgumentException(
                            "Maven module classpath ordinal differs: " + moduleId);
                }
                String relative = text(artifact, "/cache_relative_path");
                if (!modulePaths.add(relative) || !paths.contains(relative)) {
                    throw new IllegalArgumentException(
                            "Maven module classpath is outside the compile union: " + relative);
                }
                Path actual = cache.resolve(relative.replace('/', java.io.File.separatorChar)).normalize();
                verifyFile(artifact, actual, "Maven module compile classpath artifact");
                AuthorityBoundMavenClasspathEntry entry = new AuthorityBoundMavenClasspathEntry(
                        index, relative, integer(artifact, "/bytes"), text(artifact, "/sha256"));
                AuthorityBoundMavenClasspathEntry unionEntry = entries.stream()
                        .filter(value -> value.cacheRelativePath().equals(relative))
                        .findFirst().orElseThrow();
                if (unionEntry.bytes() != entry.bytes()
                        || !unionEntry.sha256().equals(entry.sha256())) {
                    throw new IllegalArgumentException(
                            "Maven module classpath artifact differs from union: " + relative);
                }
                moduleEntries.add(entry);
                combined.add(relative);
            }
            String moduleManifest = text(module, "/compile_classpath/manifest_sha256");
            requireEqual(moduleManifest,
                    AuthorityBoundMavenClasspathEntry.manifestSha256(moduleEntries),
                    "Maven module compile classpath manifest");
            modules.put(moduleId, new MavenModuleRuntime(moduleId, repositoryPath,
                    reactorDependencies, moduleEntries, moduleManifest));
        }
        if (!modules.keySet().equals(authorityModules.keySet()) || !combined.equals(paths)) {
            throw new IllegalArgumentException(
                    "Maven module bindings or classpath union differ from authority runtime");
        }
        return new MavenRuntime(mavenExecutable.toAbsolutePath().normalize(),
                mavenExecutableSha256, distributionZip.toAbsolutePath().normalize(),
                distributionZipSha256, javaHome, javaExecutableSha256, javacSha256, releaseSha256,
                List.copyOf(entries), manifest, Map.copyOf(modules));
    }

    private static void verifyArtifacts(Path root, JsonNode declared, long declaredCount,
                                        List<Path> observed)
            throws Exception {
        if (!declared.isArray()) throw new IllegalArgumentException("Runtime artifact array is absent");
        if (declaredCount != declared.size()) {
            throw new IllegalArgumentException("Runtime artifact count differs from binding array");
        }
        List<Path> expectedPaths = new ArrayList<>();
        for (JsonNode artifact : declared) {
            String relative = text(artifact, "/path");
            Path path = root.resolve(relative.replace('/', java.io.File.separatorChar)).normalize();
            if (!path.startsWith(root)) throw new IllegalArgumentException("Runtime artifact escapes repository");
            verifyFile(artifact, path, "runtime artifact");
            expectedPaths.add(path.toAbsolutePath().normalize());
        }
        List<Path> expected = expectedPaths.stream().distinct().sorted().toList();
        List<Path> actual = observed.stream().map(value -> value.toAbsolutePath().normalize())
                .distinct().sorted().toList();
        if (!expected.equals(actual)) {
            throw new IllegalArgumentException("Observed runtime classpath differs from binding");
        }
    }

    private static void verifyFile(JsonNode declared, Path actual, String label) throws Exception {
        Path expected = Path.of(text(declared, "/absolute_path")).toAbsolutePath().normalize();
        Path normalized = actual.toAbsolutePath().normalize();
        if (!expected.equals(normalized) || !Files.isRegularFile(normalized)) {
            throw new IllegalArgumentException(label + " path differs or is absent");
        }
        if (Files.size(normalized) != integer(declared, "/bytes")) {
            throw new IllegalArgumentException(label + " byte count differs");
        }
        requireEqual(text(declared, "/sha256"), Hashing.sha256HexOfFile(normalized),
                label + " SHA-256");
    }

    private static String text(JsonNode document, String pointer) {
        JsonNode value = pointer.isEmpty() ? document : document.at(pointer);
        if (!value.isTextual() || value.textValue().isBlank()) {
            throw new IllegalArgumentException("Missing runtime binding text: " + pointer);
        }
        return value.textValue();
    }

    private static long integer(JsonNode document, String pointer) {
        JsonNode value = document.at(pointer);
        if (!value.isIntegralNumber() || value.longValue() < 0) {
            throw new IllegalArgumentException("Missing runtime binding integer: " + pointer);
        }
        return value.longValue();
    }

    private static void requireEqual(String expected, String actual, String label) {
        if (!expected.equals(actual)) {
            throw new IllegalArgumentException(label + " differs: expected " + expected + " but was " + actual);
        }
    }

    @FunctionalInterface
    interface ObservationSource { RuntimeObservation observe() throws Exception; }

    record RuntimeObservation(List<Path> runtimeArtifacts, String entryPointClassSha256,
                              String semanticCoreClassSha256, Path javaExecutable,
                              String javaVersion, Path javaReleaseFile,
                              String jdtDescriptorHash, String schemaResourceSha256) {
        RuntimeObservation {
            runtimeArtifacts = runtimeArtifacts.stream()
                    .map(value -> value.toAbsolutePath().normalize()).distinct().sorted().toList();
            javaExecutable = javaExecutable.toAbsolutePath().normalize();
            javaReleaseFile = javaReleaseFile.toAbsolutePath().normalize();
        }

        static RuntimeObservation current() throws Exception {
            List<Path> artifacts = RuntimeClasspath.productionEntries();
            Path javaHome = Path.of(System.getProperty("java.home"));
            Path executable = Path.of(ProcessHandle.current().info().command().orElseThrow());
            try (InputStream schema = Stage8AnalysisRuntimeBindingValidator.class
                    .getResourceAsStream(SCHEMA_RESOURCE)) {
                if (schema == null) throw new IllegalArgumentException("Schema 2.1 resource is absent");
                return new RuntimeObservation(artifacts,
                        classHash(Stage8MicroserviceAnalysisEntryPoint.class),
                        classHash(SemanticAnalysisCore.class), executable, Runtime.version().toString(),
                        javaHome.resolve("release"), new JdtFrontendProvider().descriptor().descriptorHash(),
                        Hashing.sha256Hex(schema.readAllBytes()));
            }
        }

        private static String classHash(Class<?> type) throws Exception {
            String resource = "/" + type.getName().replace('.', '/') + ".class";
            try (InputStream input = type.getResourceAsStream(resource)) {
                if (input == null) throw new IllegalArgumentException("Runtime class is absent: " + type);
                return Hashing.sha256Hex(input.readAllBytes());
            }
        }
    }

    record MavenRuntime(Path mavenExecutable, String mavenExecutableSha256,
                        Path mavenDistributionZip, String mavenDistributionSha256, Path javaHome,
                        String javaExecutableSha256, String javacExecutableSha256,
                        String javaReleaseFileSha256,
                        List<AuthorityBoundMavenClasspathEntry> compileClasspath,
                        String compileClasspathManifestSha256,
                        Map<String, MavenModuleRuntime> modules) {
        MavenRuntime {
            mavenExecutable = mavenExecutable.toAbsolutePath().normalize();
            mavenDistributionZip = mavenDistributionZip.toAbsolutePath().normalize();
            javaHome = javaHome.toAbsolutePath().normalize();
            compileClasspath = List.copyOf(compileClasspath);
            modules = Map.copyOf(modules);
        }
    }

    record MavenModuleRuntime(String authorityModuleId, String repositoryPath,
                              List<String> reactorDependencies,
                              List<AuthorityBoundMavenClasspathEntry> compileClasspath,
                              String compileClasspathManifestSha256) {
        MavenModuleRuntime {
            reactorDependencies = List.copyOf(reactorDependencies);
            compileClasspath = List.copyOf(compileClasspath);
        }
    }

    record Verification(String status, String bindingFileSha256, int runtimeArtifactCount,
                        String javaDistribution, String javaVersion, MavenRuntime mavenRuntime,
                        List<Path> verifiedRuntimeArtifacts, Path javaExecutable,
                        Path javaReleaseFile) {
        Verification {
            verifiedRuntimeArtifacts = verifiedRuntimeArtifacts.stream()
                    .map(value -> value.toAbsolutePath().normalize()).distinct().sorted().toList();
            javaExecutable = javaExecutable.toAbsolutePath().normalize();
            javaReleaseFile = javaReleaseFile.toAbsolutePath().normalize();
        }
    }

    record HistoricalEvidence(String bindingFileSha256, String historicalBindingVersion,
                              MavenRuntime mavenRuntime) { }
}
