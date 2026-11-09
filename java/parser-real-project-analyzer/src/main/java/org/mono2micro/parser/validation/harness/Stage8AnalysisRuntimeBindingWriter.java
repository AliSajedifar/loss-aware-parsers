package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.intake.AuthorityBoundMavenClasspathEntry;
import org.mono2micro.parser.intake.AuthorityBoundBuildRootSliceExecution;
import org.mono2micro.parser.project.BuildUnit;
import org.mono2micro.parser.repository.BuildSystem;

/** Create-once writer for the exact Stage 8 semantic-analysis runtime binding. */
public final class Stage8AnalysisRuntimeBindingWriter {
    private static final ObjectMapper JSON = new ObjectMapper();

    private Stage8AnalysisRuntimeBindingWriter() { }

    /**
     * Writes the build-neutral runtime binding consumed by the mixed-build production route.
     * Every module retains its own classpath; the authority union is never substituted for it.
     */
    public static MixedBinding writeMixed(
            Path outputFile, Stage8SubjectAuthorityComposite subject,
            Stage8MixedBuildSemanticCoordinator.Execution execution,
            String approvalSha256) throws Exception {
        Path output = outputFile.toAbsolutePath().normalize();
        if (Files.exists(output) || output.getParent() == null
                || !Files.isDirectory(output.getParent())) {
            throw new IllegalArgumentException(
                    "Runtime binding destination is not create-once: " + output);
        }
        PreparedMixed prepared = prepareMixed(subject, execution, approvalSha256);
        byte[] bytes = JSON.writerWithDefaultPrettyPrinter()
                .writeValueAsBytes(prepared.document());
        Files.write(output, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        return prepared.binding(output, bytes);
    }

    /**
     * Reconstructs the complete expected binding from live sealed inputs and accepts an existing
     * create-once binding only when its bytes are exact. Scientific repetitions can therefore
     * share one immutable runtime without weakening any runtime, classpath, JVM, or subject seal.
     */
    public static MixedBinding verifyMixed(
            Path bindingFile, Stage8SubjectAuthorityComposite subject,
            Stage8MixedBuildSemanticCoordinator.Execution execution,
            String approvalSha256) throws Exception {
        Path binding = bindingFile.toAbsolutePath().normalize();
        if (!Files.isRegularFile(binding) || Files.isSymbolicLink(binding)) {
            throw new IllegalArgumentException("Mixed runtime binding is absent or linked: " + binding);
        }
        PreparedMixed prepared = prepareMixed(subject, execution, approvalSha256);
        byte[] expected = JSON.writerWithDefaultPrettyPrinter()
                .writeValueAsBytes(prepared.document());
        byte[] actual = Files.readAllBytes(binding);
        if (!java.util.Arrays.equals(expected, actual)) {
            throw new IllegalArgumentException("Mixed runtime binding bytes differ: " + binding);
        }
        return prepared.binding(binding, actual);
    }

    private static PreparedMixed prepareMixed(
            Stage8SubjectAuthorityComposite subject,
            Stage8MixedBuildSemanticCoordinator.Execution execution,
            String approvalSha256) throws Exception {
        if (subject == null || execution == null || approvalSha256 == null
                || approvalSha256.isBlank()) {
            throw new IllegalArgumentException("Mixed runtime-binding inputs are incomplete");
        }
        Stage8AnalysisRuntimeBindingValidator.RuntimeObservation observed =
                Stage8AnalysisRuntimeBindingValidator.RuntimeObservation.current();
        ObjectNode document = JSON.createObjectNode();
        document.put("contract", "stage-8-mixed-build-analysis-runtime-binding-v1");
        document.put("binding_version", "stage-8-analysis-runtime-binding-v2");
        ObjectNode authority = document.putObject("subject_authority");
        authority.put("subject_id", subject.subjectId());
        authority.put("authority_id", subject.authorityId());
        authority.put("authority_version", subject.authorityVersion());
        authority.put("package_index_path", subject.repositoryRoot().relativize(
                subject.packageIndex()).toString().replace('\\', '/'));
        authority.put("package_index_sha256", subject.packageIndexSha256());
        authority.put("authority_file_sha256", subject.authorityFileSha256());
        authority.put("authority_payload_sha256", subject.authorityPayloadSha256());
        authority.put("validation_file_sha256", subject.validationFileSha256());
        authority.put("approval_sha256", approvalSha256);
        authority.put("repository", subject.repositoryIdentity());
        authority.put("revision", subject.revision());
        authority.put("tree", subject.tree());

        ObjectNode runtime = document.putObject("runtime");
        runtime.put("main_class", Stage8AnalysisRuntimeBindingValidator.MAIN_CLASS);
        runtime.put("public_argument_policy",
                "VERSION_DISPATCHED_SUBJECT_PACKAGE_SHARED_PREPARATION_OPTIONAL_ANALYZE");
        runtime.put("entry_point_class_sha256", observed.entryPointClassSha256());
        runtime.put("semantic_core_class_sha256", observed.semanticCoreClassSha256());
        runtime.put("jdt_descriptor_hash", observed.jdtDescriptorHash());
        runtime.put("schema_resource_sha256", observed.schemaResourceSha256());
        ObjectNode analyzerJava = runtime.putObject("java");
        analyzerJava.put("distribution", javaDistribution(observed.javaReleaseFile()));
        analyzerJava.put("version", observed.javaVersion());
        putFile(analyzerJava.putObject("executable"), observed.javaExecutable(), null);
        putFile(analyzerJava.putObject("release_file"), observed.javaReleaseFile(), null);
        ArrayNode runtimeArtifacts = runtime.putArray("artifacts");
        for (Path artifact : observed.runtimeArtifacts()) {
            Path normalized = artifact.toAbsolutePath().normalize();
            String relative = normalized.startsWith(subject.repositoryRoot())
                    ? subject.repositoryRoot().relativize(normalized).toString().replace('\\', '/')
                    : null;
            putRuntimeArtifact(runtimeArtifacts.addObject(), normalized, relative);
        }
        runtime.put("artifact_count", runtimeArtifacts.size());

        ObjectNode intake = document.putObject("intake");
        intake.put("build_system", execution.intake().buildMetadata().buildSystem().name());
        intake.put("root_count", execution.rootExecutions().size());
        intake.put("maven_root_count", execution.mavenRootCount());
        intake.put("gradle_root_count", execution.gradleRootCount());
        intake.put("declared_cross_build_dependency_count",
                execution.declaredCrossBuildDependencyCount());
        ArrayNode roots = intake.putArray("build_roots");
        Map<String, String> moduleUnits = new TreeMap<>();
        for (AuthorityBoundBuildRootSliceExecution slice : execution.rootExecutions()) {
            BuildUnit unit = slice.intake().projectModel().buildUnits().getFirst();
            ObjectNode root = roots.addObject();
            root.put("path", slice.buildRoot());
            root.put("build_unit_id", unit.id());
            root.put("build_system", unit.buildSystem().name());
            root.put("language_level", unit.languageLevel());
            root.put("semantic_key", slice.semanticKey());
            ArrayNode sourceRoots = root.putArray("source_roots");
            unit.sourceRoots().forEach(value -> sourceRoots.add(value.path()));
            ArrayNode rootModules = root.putArray("authority_modules");
            slice.authorityToCanonicalModuleIds().entrySet().stream()
                    .sorted(Map.Entry.comparingByKey()).forEach(value -> {
                        ObjectNode module = rootModules.addObject();
                        module.put("authority_module_id", value.getKey());
                        module.put("canonical_module_id", value.getValue());
                        moduleUnits.put(value.getValue(), unit.id());
                    });
        }
        ArrayNode modules = intake.putArray("modules");
        for (Map.Entry<String, String> ownership : new TreeMap<>(
                execution.intake().buildMetadata().moduleOwnership()).entrySet()) {
            String moduleId = ownership.getKey();
            ObjectNode module = modules.addObject();
            module.put("canonical_module_id", moduleId);
            module.put("service_id", ownership.getValue());
            module.put("build_unit_id", required(moduleUnits.get(moduleId),
                    "Module has no BuildUnit: " + moduleId));
            ArrayNode dependencies = module.putArray("declared_dependencies");
            execution.intake().buildMetadata().moduleDependencies()
                    .getOrDefault(moduleId, List.of()).forEach(dependencies::add);
            ArrayNode classpath = module.putArray("classpath");
            for (String entry : execution.intake().buildMetadata().moduleClasspaths()
                    .getOrDefault(moduleId, List.of())) {
                Path file = Path.of(entry).toAbsolutePath().normalize();
                ObjectNode sealed = classpath.addObject();
                sealed.put("absolute_path", file.toString());
                sealed.put("bytes", Files.size(file));
                sealed.put("sha256", Hashing.sha256HexOfFile(file));
            }
            module.put("classpath_count", classpath.size());
        }
        intake.put("module_count", modules.size());
        intake.put("source_count", execution.intake().sources().size());
        intake.put("classpath_union_count",
                execution.intake().buildMetadata().orderedClasspath().size());

        ObjectNode configuration = document.putObject("configuration");
        configuration.put("schema_version", "2.1");
        configuration.put("analysis_mode", "FULL");
        configuration.put("source_encoding", Stage8DetachedAuthorityAdapter.ENCODING);
        configuration.put("repetitions", 2);
        configuration.put("serial_execution", true);
        configuration.put("repository_wide_classpath_injection", false);
        configuration.put("analysis_network_access", false);
        configuration.put("application_startup", false);
        configuration.put("service_dependency", "NOT_RUN");

        return new PreparedMixed(document, modules.size(), roots.size(),
                javaDistribution(observed.javaReleaseFile()), observed.javaVersion());
    }

    private static String required(String value, String message) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(message);
        return value;
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 9) {
            throw new IllegalArgumentException("Expected <repository-root> <authority.yaml> "
                    + "<detached-approval.json> <output.json> <maven-executable> "
                    + "<maven-distribution.zip> <subject-java-home> <compile-classpath-list> "
                    + "<module-classpaths.json>");
        }
        Path root = Path.of(args[0]).toAbsolutePath().normalize();
        Path output = Path.of(args[3]).toAbsolutePath().normalize();
        if (Files.exists(output) || output.getParent() == null
                || !Files.isDirectory(output.getParent())) {
            throw new IllegalArgumentException("Runtime binding destination is not create-once: " + output);
        }
        Stage8DetachedAuthorityAdapter authority = Stage8DetachedAuthorityAdapter.load(
                root, Path.of(args[1]), Path.of(args[2]));
        if (authority.buildSystem() != BuildSystem.MAVEN) {
            throw new IllegalArgumentException("Runtime binding writer requires a Maven authority");
        }
        Path maven = Path.of(args[4]).toAbsolutePath().normalize();
        Path distribution = Path.of(args[5]).toAbsolutePath().normalize();
        Path subjectJavaHome = Path.of(args[6]).toAbsolutePath().normalize();
        List<AuthorityBoundMavenClasspathEntry> compileClasspath = compileClasspath(
                authority.dependencyCachePath(), Path.of(args[7]));
        List<ModuleInput> modules = moduleInputs(authority, authority.dependencyCachePath(),
                compileClasspath, Path.of(args[8]));
        String compileManifest = AuthorityBoundMavenClasspathEntry.manifestSha256(compileClasspath);
        Stage8AnalysisRuntimeBindingValidator.RuntimeObservation observed =
                Stage8AnalysisRuntimeBindingValidator.RuntimeObservation.current();

        ObjectNode document = JSON.createObjectNode();
        document.put("binding_version", Stage8AnalysisRuntimeBindingValidator.VERSION);
        ObjectNode subject = document.putObject("authority");
        subject.put("authority_id", authority.authorityId());
        subject.put("file_sha256", authority.fileSha256());
        subject.put("payload_sha256", authority.payloadSha256());
        subject.put("approval_sha256", authority.approvalFileSha256());

        ObjectNode runtime = document.putObject("runtime");
        runtime.put("main_class", Stage8AnalysisRuntimeBindingValidator.MAIN_CLASS);
        runtime.put("public_argument_policy",
                "REPOSITORY_ROOT_AUTHORITY_DETACHED_APPROVAL_RUNTIME_BINDING_BUILD_SUPPORT_"
                        + "OPTIONAL_ANALYZE_CREATE_ONCE_OUTPUT_EXECUTION_ID");
        runtime.put("entry_point_class_sha256", observed.entryPointClassSha256());
        runtime.put("semantic_core_class_sha256", observed.semanticCoreClassSha256());
        runtime.put("jdt_descriptor_hash", observed.jdtDescriptorHash());
        runtime.put("schema_resource_sha256", observed.schemaResourceSha256());
        ObjectNode analyzerJava = runtime.putObject("java");
        analyzerJava.put("distribution", javaDistribution(observed.javaReleaseFile()));
        analyzerJava.put("version", observed.javaVersion());
        putFile(analyzerJava.putObject("executable"), observed.javaExecutable(), null);
        putFile(analyzerJava.putObject("release_file"), observed.javaReleaseFile(), null);
        runtime.put("artifact_count", observed.runtimeArtifacts().size());
        ArrayNode runtimeArtifacts = runtime.putArray("artifacts");
        for (Path artifact : observed.runtimeArtifacts()) {
            Path normalized = artifact.toAbsolutePath().normalize();
            if (!normalized.startsWith(root)) {
                throw new IllegalArgumentException("Runtime artifact escapes repository: " + normalized);
            }
            String relative = root.relativize(normalized).toString().replace('\\', '/');
            putFile(runtimeArtifacts.addObject(), normalized, relative);
        }

        ObjectNode intake = document.putObject("intake");
        intake.put("build_system", "MAVEN");
        ObjectNode intakeMaven = intake.putObject("maven");
        intakeMaven.put("version", authority.mavenVersion());
        putFile(intakeMaven.putObject("executable"), maven, null);
        putFile(intakeMaven.putObject("distribution_zip"), distribution, null);
        ObjectNode intakeJava = intake.putObject("java");
        intakeJava.put("home", subjectJavaHome.toString());
        putFile(intakeJava.putObject("executable"), subjectJavaHome.resolve("bin/java.exe"), null);
        putFile(intakeJava.putObject("compiler"), subjectJavaHome.resolve("bin/javac.exe"), null);
        putFile(intakeJava.putObject("release_file"), subjectJavaHome.resolve("release"), null);
        ObjectNode cache = intake.putObject("dependency_cache");
        cache.put("absolute_path", authority.dependencyCachePath().toString());
        ObjectNode classpath = intake.putObject("compile_classpath");
        classpath.put("derivation",
                "Maven " + authority.mavenVersion()
                        + " offline reactor compiler compilePath union in canonical authority-module "
                        + "order; target/classes excluded");
        classpath.put("artifact_count", compileClasspath.size());
        classpath.put("manifest_sha256", compileManifest);
        ArrayNode classpathArtifacts = classpath.putArray("artifacts");
        for (AuthorityBoundMavenClasspathEntry entry : compileClasspath) {
            ObjectNode artifact = classpathArtifacts.addObject();
            artifact.put("ordinal", entry.ordinal());
            artifact.put("cache_relative_path", entry.cacheRelativePath());
            Path actual = authority.dependencyCachePath().resolve(
                    entry.cacheRelativePath().replace('/', java.io.File.separatorChar)).normalize();
            putFile(artifact, actual, null);
        }
        ArrayNode runtimeModules = intake.putArray("modules");
        for (ModuleInput module : modules) {
            ObjectNode value = runtimeModules.addObject();
            value.put("authority_module_id", module.authorityModuleId());
            value.put("repository_path", module.repositoryPath());
            ArrayNode dependencies = value.putArray("reactor_dependencies");
            module.reactorDependencies().forEach(dependencies::add);
            ObjectNode moduleClasspath = value.putObject("compile_classpath");
            moduleClasspath.put("artifact_count", module.compileClasspath().size());
            moduleClasspath.put("manifest_sha256",
                    AuthorityBoundMavenClasspathEntry.manifestSha256(module.compileClasspath()));
            ArrayNode artifacts = moduleClasspath.putArray("artifacts");
            for (AuthorityBoundMavenClasspathEntry entry : module.compileClasspath()) {
                ObjectNode artifact = artifacts.addObject();
                artifact.put("ordinal", entry.ordinal());
                artifact.put("cache_relative_path", entry.cacheRelativePath());
                Path actual = authority.dependencyCachePath().resolve(
                        entry.cacheRelativePath().replace('/', java.io.File.separatorChar)).normalize();
                putFile(artifact, actual, null);
            }
        }

        ObjectNode configuration = document.putObject("configuration");
        configuration.put("schema_version", "2.1");
        configuration.put("analysis_mode", "FULL");
        configuration.put("resolution_profile", authority.requestedResolutionProfile());
        configuration.put("source_encoding", Stage8DetachedAuthorityAdapter.ENCODING);
        configuration.put("repetitions", 2);
        configuration.put("serial_execution", true);
        configuration.put("analysis_network_access", false);
        configuration.put("application_startup", false);
        configuration.put("service_dependency", "NOT_RUN");
        configuration.put("adapters", "NOT_RUN");
        configuration.put("decomposition", "NOT_RUN");

        byte[] bytes = JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(document);
        Files.write(output, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        System.out.println("STAGE8_ANALYSIS_RUNTIME_BINDING_CREATED");
        System.out.println("RUNTIME_BINDING_SHA256 " + Hashing.sha256Hex(bytes));
        System.out.println("MAVEN_COMPILE_CLASSPATH_ARTIFACTS " + compileClasspath.size());
        System.out.println("MAVEN_COMPILE_CLASSPATH_SHA256 " + compileManifest);
        System.out.println("MAVEN_MODULES " + modules.size());
    }

    private static List<AuthorityBoundMavenClasspathEntry> compileClasspath(Path cache, Path listFile)
            throws Exception {
        List<String> lines = Files.readAllLines(listFile, StandardCharsets.UTF_8);
        List<AuthorityBoundMavenClasspathEntry> entries = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String raw : lines) {
            String relative = raw.strip().replace('\\', '/');
            if (relative.isBlank() || relative.startsWith("/") || relative.contains("../")
                    || !relative.toLowerCase(Locale.ROOT).endsWith(".jar") || !seen.add(relative)) {
                throw new IllegalArgumentException("Invalid compile classpath list entry: " + raw);
            }
            Path actual = cache.resolve(relative.replace('/', java.io.File.separatorChar)).normalize();
            if (!actual.startsWith(cache) || !Files.isRegularFile(actual)) {
                throw new IllegalArgumentException("Compile classpath artifact is absent: " + relative);
            }
            entries.add(new AuthorityBoundMavenClasspathEntry(entries.size(), relative,
                    Files.size(actual), Hashing.sha256HexOfFile(actual)));
        }
        if (entries.isEmpty()) throw new IllegalArgumentException("Compile classpath list is empty");
        return List.copyOf(entries);
    }

    private static List<ModuleInput> moduleInputs(Stage8DetachedAuthorityAdapter authority,
                                                   Path cache,
                                                   List<AuthorityBoundMavenClasspathEntry> union,
                                                   Path inputFile) throws Exception {
        JsonNode document = JSON.readTree(Files.readAllBytes(inputFile));
        JsonNode values = document.path("modules");
        Map<String, String> expected = authority.mavenModuleRepositoryPaths();
        if (!values.isArray() || values.size() != expected.size()) {
            throw new IllegalArgumentException("Module classpath input is incomplete");
        }
        Map<String, AuthorityBoundMavenClasspathEntry> unionByPath = new TreeMap<>();
        union.forEach(entry -> unionByPath.put(entry.cacheRelativePath(), entry));
        Set<String> combined = new HashSet<>();
        Map<String, ModuleInput> result = new TreeMap<>();
        for (JsonNode value : values) {
            String moduleId = requiredText(value, "authority_module_id");
            String repositoryPath = requiredText(value, "repository_path");
            if (!repositoryPath.equals(expected.get(moduleId)) || result.containsKey(moduleId)) {
                throw new IllegalArgumentException("Module classpath input identity differs: " + moduleId);
            }
            JsonNode dependenciesNode = value.path("reactor_dependencies");
            if (!dependenciesNode.isArray()) {
                throw new IllegalArgumentException("Module reactor dependencies are absent: " + moduleId);
            }
            List<String> dependencies = new ArrayList<>();
            for (JsonNode dependency : dependenciesNode) {
                if (!dependency.isTextual() || dependency.textValue().isBlank()
                        || dependency.textValue().equals(moduleId)
                        || !expected.containsKey(dependency.textValue())) {
                    throw new IllegalArgumentException("Invalid module reactor dependency: " + moduleId);
                }
                dependencies.add(dependency.textValue());
            }
            dependencies = dependencies.stream().distinct().sorted().toList();
            if (dependencies.size() != dependenciesNode.size()) {
                throw new IllegalArgumentException("Module reactor dependencies are not canonical: " + moduleId);
            }
            JsonNode classpathNode = value.path("compile_classpath");
            if (!classpathNode.isArray()) {
                throw new IllegalArgumentException("Module compile classpath is absent: " + moduleId);
            }
            List<AuthorityBoundMavenClasspathEntry> classpath = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (JsonNode pathNode : classpathNode) {
                if (!pathNode.isTextual() || !seen.add(pathNode.textValue())) {
                    throw new IllegalArgumentException("Invalid module compile classpath: " + moduleId);
                }
                AuthorityBoundMavenClasspathEntry sealed = unionByPath.get(pathNode.textValue());
                if (sealed == null) {
                    throw new IllegalArgumentException(
                            "Module classpath entry is outside the union: " + pathNode.textValue());
                }
                Path actual = cache.resolve(
                        pathNode.textValue().replace('/', java.io.File.separatorChar)).normalize();
                if (!actual.startsWith(cache) || !Files.isRegularFile(actual)
                        || Files.size(actual) != sealed.bytes()
                        || !Hashing.sha256HexOfFile(actual).equals(sealed.sha256())) {
                    throw new IllegalArgumentException(
                            "Module classpath artifact differs: " + pathNode.textValue());
                }
                classpath.add(new AuthorityBoundMavenClasspathEntry(classpath.size(),
                        sealed.cacheRelativePath(), sealed.bytes(), sealed.sha256()));
                combined.add(sealed.cacheRelativePath());
            }
            result.put(moduleId, new ModuleInput(moduleId, repositoryPath,
                    List.copyOf(dependencies), List.copyOf(classpath)));
        }
        if (!result.keySet().equals(expected.keySet())
                || !combined.equals(unionByPath.keySet())) {
            throw new IllegalArgumentException(
                    "Module classpath input or combined union differs from authority runtime");
        }
        return List.copyOf(result.values());
    }

    private static String requiredText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.textValue().isBlank()) {
            throw new IllegalArgumentException("Missing module classpath text: " + field);
        }
        return value.textValue();
    }

    private static String javaDistribution(Path releaseFile) throws Exception {
        String implementor = null;
        String implementation = null;
        for (String line : Files.readAllLines(releaseFile, StandardCharsets.UTF_8)) {
            if (line.startsWith("IMPLEMENTOR=\"")) implementor = unquote(line);
            if (line.startsWith("IMPLEMENTOR_VERSION=\"")) implementation = unquote(line);
        }
        if (implementor == null || implementation == null) {
            throw new IllegalArgumentException("Analyzer Java release identity is incomplete");
        }
        String family = implementation.contains("-")
                ? implementation.substring(0, implementation.indexOf('-')) : implementation;
        return implementor + " " + family;
    }

    private static String unquote(String line) {
        int equals = line.indexOf('=');
        String value = line.substring(equals + 1);
        return value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")
                ? value.substring(1, value.length() - 1) : value;
    }

    private static void putFile(ObjectNode node, Path file, String relative) throws Exception {
        Path normalized = file.toAbsolutePath().normalize();
        if (!Files.isRegularFile(normalized)) {
            throw new IllegalArgumentException("Runtime-bound file is absent: " + normalized);
        }
        if (relative != null) node.put("path", relative);
        node.put("absolute_path", normalized.toString());
        node.put("bytes", Files.size(normalized));
        node.put("sha256", Hashing.sha256HexOfFile(normalized));
    }

    private static void putRuntimeArtifact(ObjectNode node, Path artifact, String relative)
            throws Exception {
        Path normalized = artifact.toAbsolutePath().normalize();
        if (Files.isRegularFile(normalized)) {
            node.put("artifact_type", "REGULAR_FILE");
            putFile(node, normalized, relative);
            return;
        }
        if (!Files.isDirectory(normalized) || Files.isSymbolicLink(normalized)) {
            throw new IllegalArgumentException("Runtime artifact is absent or linked: " + normalized);
        }
        StringBuilder ledger = new StringBuilder();
        int count = 0;
        try (var walk = Files.walk(normalized)) {
            for (Path value : walk.filter(path -> !path.equals(normalized)).sorted().toList()) {
                if (Files.isSymbolicLink(value)) {
                    throw new IllegalArgumentException(
                            "Runtime directory contains a linked member: " + value);
                }
                if (!Files.isRegularFile(value)) continue;
                String member = normalized.relativize(value).toString().replace('\\', '/');
                ledger.append(member).append('\t').append(Files.size(value)).append('\t')
                        .append(Hashing.sha256HexOfFile(value)).append('\n');
                count++;
            }
        }
        if (relative != null) node.put("path", relative);
        node.put("absolute_path", normalized.toString());
        node.put("artifact_type", "SEALED_DIRECTORY_TREE");
        node.put("member_count", count);
        node.put("tree_canonicalization", "UTF8_LF_PATH_TAB_BYTES_TAB_SHA256");
        node.put("tree_sha256", Hashing.sha256Hex(ledger.toString()));
    }

    private record ModuleInput(String authorityModuleId, String repositoryPath,
                               List<String> reactorDependencies,
                               List<AuthorityBoundMavenClasspathEntry> compileClasspath) { }

    private record PreparedMixed(ObjectNode document, int moduleCount, int buildRootCount,
                                 String javaDistribution, String javaVersion) {
        MixedBinding binding(Path file, byte[] bytes) {
            return new MixedBinding(file, Hashing.sha256Hex(bytes), moduleCount, buildRootCount,
                    javaDistribution, javaVersion, "PASS");
        }
    }

    public record MixedBinding(Path file, String sha256, int moduleCount, int buildRootCount,
                               String javaDistribution, String javaVersion, String status) { }
}
