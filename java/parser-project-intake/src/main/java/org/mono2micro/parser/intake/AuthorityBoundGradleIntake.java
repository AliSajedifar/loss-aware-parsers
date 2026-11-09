package org.mono2micro.parser.intake;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.identity.CanonicalProjectIdentities;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.project.BuildUnit;
import org.mono2micro.parser.project.Completeness;
import org.mono2micro.parser.project.ProjectModel;
import org.mono2micro.parser.project.ResolutionEnvironment;
import org.mono2micro.parser.project.SourceRoot;
import org.mono2micro.parser.repository.BuildSystem;
import org.mono2micro.parser.scope.ScopeInclusion;
import org.mono2micro.parser.scope.SourceOrigin;

/**
 * Non-executing, authority-bound Gradle intake for the Stage 8 subject contract.
 * It consumes only sealed manifests and an already materialized Gradle cache.
 */
public final class AuthorityBoundGradleIntake {
    private static final String GENERATED_POLICY =
            "No generated source or generated descriptor is admitted for subject analysis or communication evidence in authority v1.";
    private static final ObjectMapper JSON = new ObjectMapper(
            com.fasterxml.jackson.core.JsonFactory.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());
    private static final Pattern GRADLE_PROJECT_DEPENDENCY = Pattern.compile(
            "project\\s*\\(\\s*(?:path\\s*:\\s*)?(['\"])(:[^'\"]*)\\1\\s*\\)");

    /** Production v6 path: inspect one exact independently sealed Gradle root. */
    public AuthorityBoundBuildRootSliceExecution inspect(
            AuthorityBoundBuildRootSliceRequest request) throws IOException {
        return new AuthorityBoundBuildRootSliceIntake().inspect(request, BuildSystem.GRADLE);
    }

    public Execution inspect(AuthorityBoundGradleIntakeRequest request) throws IOException {
        requireEqual(GENERATED_POLICY, request.generatedSourcePolicy(), "generated-source policy");
        verifyHash(request.sourceInventoryFile(), request.sourceInventoryFileSha256(), "source inventory");
        verifyHash(request.serviceInventoryFile(), request.serviceInventoryFileSha256(), "service inventory");
        verifyHash(request.directDependenciesFile(), request.directDependenciesFileSha256(),
                "direct dependencies");
        verifyHash(request.transitiveDependenciesFile(), request.transitiveDependenciesFileSha256(),
                "transitive dependencies");
        verifyHash(request.toolchainManifestFile(), request.toolchainManifestFileSha256(),
                "toolchain manifest");

        RepositorySnapshotManifest snapshot = new GitRepositoryInspector().inspect(
                request.repositoryPath(), request.repositoryKey(), request.expectedCommit(),
                Duration.ofMillis(request.timeoutMillis()));
        requireEqual(request.expectedGitTree(), snapshot.gitTree(), "subject Git tree");
        verifyDescriptors(request);

        JsonNode serviceInventory = readObject(request.serviceInventoryFile(), "service inventory");
        JsonNode sourceInventory = readObject(request.sourceInventoryFile(), "source inventory");
        JsonNode direct = readObject(request.directDependenciesFile(), "direct dependencies");
        JsonNode transitive = readObject(request.transitiveDependenciesFile(),
                "transitive dependencies");
        JsonNode toolchain = readObject(request.toolchainManifestFile(), "toolchain manifest");
        validateCommonIdentity(request, serviceInventory, "service inventory");
        validateCommonIdentity(request, sourceInventory, "source inventory");
        validateCommonIdentity(request, direct, "direct dependencies");
        validateCommonIdentity(request, transitive, "transitive dependencies");
        requireEqual(request.expectedCommit(), text(toolchain, "/subject_revision"),
                "toolchain revision");
        String authorityBuildUnitId = authorityBuildUnitId(serviceInventory);
        requireEqual(authorityBuildUnitId, text(direct, "/build_unit_id"),
                "direct-dependency build unit");
        requireEqual(authorityBuildUnitId, text(transitive, "/build_unit_id"),
                "transitive-dependency build unit");

        var identities = new CanonicalProjectIdentities(new IdentityService());
        String buildRoot = request.buildRoot();
        String unitId = identities.buildUnitId(
                snapshot.snapshotId(), BuildSystem.GRADLE.name(), buildRoot);
        ModuleClosure modules = moduleClosure(serviceInventory, request, identities, unitId);
        Map<String, List<String>> moduleDependencies = moduleDependencies(direct, modules);
        Map<String, SealedSource> sealedSources = sealedSources(sourceInventory, modules, request);
        List<String> classpath = verifyDependencyClosure(transitive, request);
        verifyWrapper(toolchain, request);

        Map<String, String> rootIds = new LinkedHashMap<>();
        List<SourceRoot> roots = new ArrayList<>();
        for (SourceRootSpec spec : request.sourceScope().includedRoots()) {
            String rootId = identities.sourceRootId(unitId, spec.path(), spec.role().name(),
                    SourceOrigin.DECLARED_BUILD.name());
            rootIds.put(spec.path(), rootId);
            roots.add(new SourceRoot(rootId, spec.path(), spec.role(), SourceOrigin.DECLARED_BUILD,
                    ScopeInclusion.INCLUDED));
        }
        SourceInventoryBuilder.Result sources = new SourceInventoryBuilder().build(
                request.repositoryPath(), snapshot, request.sourceScope(), unitId, rootIds);
        validateJavaClosure(sources, sealedSources);
        Map<String, String> sourceOwnership = sourceOwnership(sources, sealedSources);

        String javaDistribution = text(toolchain, "/build_toolchain/java_distribution");
        String javaVersion = text(toolchain, "/build_toolchain/java_version");
        ResolutionEnvironment environment = new ResolutionEnvironment(
                javaDistribution + ":" + javaVersion, classpath, List.of(),
                Map.of("release", Integer.toString(request.languageLevel()),
                        "file.encoding", request.sourceScope().encoding()), Completeness.COMPLETE);
        BuildUnit unit = new BuildUnit(unitId, buildRoot, BuildSystem.GRADLE,
                request.languageLevel(), roots, environment);
        ProjectModel projectModel = new ProjectModel(List.of(unit), Set.of());

        String buildModelHash = Hashing.sha256Hex(String.join("\n",
                request.serviceInventoryFileSha256(), request.directDependenciesFileSha256(),
                request.toolchainManifestFileSha256(), request.gradleVersion(),
                Integer.toString(request.languageLevel())));
        String classpathHash = text(transitive, "/canonical_row_sha256");
        Map<String, List<String>> moduleClasspaths = modules.semanticOwnership().keySet().stream()
                .collect(java.util.stream.Collectors.toMap(value -> value, ignored -> classpath));
        Map<String, String> modulePaths = new TreeMap<>();
        modules.repositoryPathToCanonical().forEach((path, module) -> modulePaths.put(module, path));
        Map<String, List<String>> moduleSourceRoots = new TreeMap<>();
        modules.semanticOwnership().keySet().forEach(module -> moduleSourceRoots.put(module,
                sources.manifest().entries().stream()
                        .filter(entry -> module.equals(sourceOwnership.get(entry.sourceId())))
                        .map(SourceInventoryEntry::sourceRootPath).distinct().sorted().toList()));
        SemanticBuildMetadata metadata = new SemanticBuildMetadata(BuildSystem.GRADLE,
                request.gradleVersion(), request.languageLevel(), classpath, buildModelHash,
                classpathHash, request.transitiveDependenciesFileSha256(), classpath.size(),
                classpath.size(), modules.semanticOwnership(), sourceOwnership,
                Map.of("direct", unitId, "transitive", unitId), moduleDependencies,
                moduleClasspaths,
                modules.semanticOwnership().keySet().stream().collect(java.util.stream.Collectors.toMap(
                        value -> value, ignored -> request.languageLevel())),
                gradleClasspathOrigins(transitive, classpath), modulePaths,
                modules.semanticOwnership().keySet().stream().collect(
                        java.util.stream.Collectors.toMap(value -> value, ignored -> unitId)),
                moduleSourceRoots,
                modules.semanticOwnership().keySet().stream().collect(
                        java.util.stream.Collectors.toMap(value -> value, ignored -> List.of())));
        SemanticProjectIntake intake = new SemanticProjectIntake(snapshot, sources.manifest(),
                sources.scopeLedger(), metadata,
                projectModel, sources.sources());
        Evidence evidence = new Evidence(request.sourceInventoryFileSha256(),
                request.serviceInventoryFileSha256(), request.directDependenciesFileSha256(),
                request.transitiveDependenciesFileSha256(), request.toolchainManifestFileSha256(),
                Math.toIntExact(integer(sourceInventory, "/admitted_file_count")),
                sources.sources().size(), classpath.size(), modules.semanticOwnership().size());
        return new Execution(intake, evidence);
    }

    private static Map<String, String> gradleClasspathOrigins(JsonNode transitive, List<String> classpath) {
        Map<String, String> result = new TreeMap<>();
        int index = 0;
        for (JsonNode artifact : array(transitive, "/artifacts")) {
            String coordinate = artifact.path("coordinate").asText();
            if (coordinate.isBlank()) coordinate = text(artifact, "/cache_relative_path");
            result.put(classpath.get(index++), coordinate + "@sha256:" + text(artifact, "/sha256"));
        }
        return Map.copyOf(result);
    }

    private static void verifyDescriptors(AuthorityBoundGradleIntakeRequest request) {
        for (String relative : request.descriptorPaths()) {
            Path descriptor = resolveInside(request.repositoryPath(), relative, "Gradle descriptor");
            if (!Files.isRegularFile(descriptor)) {
                throw new IllegalArgumentException("Authority-bound Gradle descriptor is absent: " + relative);
            }
        }
    }

    private static void verifyWrapper(JsonNode toolchain, AuthorityBoundGradleIntakeRequest request)
            throws IOException {
        requireEqual(request.gradleVersion(),
                text(toolchain, "/build_toolchain/gradle_wrapper/version"), "Gradle wrapper version");
        Path jar = resolveInside(request.repositoryPath(),
                text(toolchain, "/build_toolchain/gradle_wrapper/wrapper_jar/path"), "wrapper JAR");
        Path properties = resolveInside(request.repositoryPath(),
                text(toolchain, "/build_toolchain/gradle_wrapper/wrapper_properties/path"),
                "wrapper properties");
        verifyHash(jar, text(toolchain,
                "/build_toolchain/gradle_wrapper/wrapper_jar/sha256"), "Gradle wrapper JAR");
        verifyHash(properties, text(toolchain,
                "/build_toolchain/gradle_wrapper/wrapper_properties/sha256"),
                "Gradle wrapper properties");
        String propertiesText = Files.readString(properties, StandardCharsets.ISO_8859_1)
                .replace("\\:", ":");
        String expectedUrl = text(toolchain,
                "/build_toolchain/gradle_wrapper/distribution_url").replace("\\", "");
        if (!propertiesText.contains("distributionUrl=" + expectedUrl)) {
            throw new IllegalArgumentException("Gradle wrapper distribution URL differs from toolchain manifest");
        }
    }

    private static String authorityBuildUnitId(JsonNode serviceInventory) {
        JsonNode buildUnits = array(serviceInventory, "/build_units");
        if (buildUnits.size() != 1) {
            throw new IllegalArgumentException("Service inventory must declare one Gradle build unit");
        }
        return text(buildUnits.get(0), "/build_unit_id");
    }

    private static ModuleClosure moduleClosure(JsonNode serviceInventory,
                                               AuthorityBoundGradleIntakeRequest request,
                                               CanonicalProjectIdentities identities,
                                               String buildUnitId) {
        JsonNode modules = array(serviceInventory, "/modules");
        Map<String, String> authorityToCanonical = new TreeMap<>();
        Map<String, String> semanticOwnership = new TreeMap<>();
        Map<String, String> repositoryPathToCanonical = new TreeMap<>();
        Map<String, String> descriptorToCanonical = new TreeMap<>();
        for (JsonNode module : modules) {
            String authorityModuleId = text(module, "/module_id");
            String serviceId = text(module, "/service_id");
            String modulePath = text(module, "/repository_path");
            String moduleId = identities.buildModuleId(buildUnitId, modulePath);
            if (authorityToCanonical.put(authorityModuleId, moduleId) != null) {
                throw new IllegalArgumentException("Duplicate authority module: " + authorityModuleId);
            }
            if (semanticOwnership.put(moduleId, serviceId) != null) {
                throw new IllegalArgumentException("Duplicate canonical module path: " + modulePath);
            }
            if (repositoryPathToCanonical.put(modulePath, moduleId) != null) {
                throw new IllegalArgumentException("Duplicate module repository path: " + modulePath);
            }
            String descriptorPath = ".".equals(modulePath) ? "build.gradle" : modulePath + "/build.gradle";
            if (descriptorToCanonical.put(descriptorPath, moduleId) != null) {
                throw new IllegalArgumentException("Duplicate module build descriptor: " + descriptorPath);
            }
            Path descriptor = resolveInside(request.repositoryPath(), modulePath + "/build.gradle",
                    "module build descriptor");
            if (!Files.isRegularFile(descriptor)) {
                throw new IllegalArgumentException("Module build.gradle is absent: " + modulePath);
            }
        }
        if (semanticOwnership.isEmpty()) throw new IllegalArgumentException("Service inventory has no modules");
        return new ModuleClosure(Map.copyOf(authorityToCanonical), Map.copyOf(semanticOwnership),
                Map.copyOf(repositoryPathToCanonical), Map.copyOf(descriptorToCanonical));
    }

    private static Map<String, List<String>> moduleDependencies(JsonNode direct,
                                                                 ModuleClosure modules) {
        JsonNode declarations = array(direct, "/declarations");
        requireEqual(Long.toString(declarations.size()),
                Long.toString(integer(direct, "/declaration_count")),
                "direct-dependency declaration count");
        Map<String, Set<String>> dependencies = new TreeMap<>();
        modules.semanticOwnership().keySet().forEach(module ->
                dependencies.put(module, new java.util.TreeSet<>()));
        long projectCount = 0;
        long externalCount = 0;
        for (JsonNode declaration : declarations) {
            String kind = text(declaration, "/dependency_kind");
            if ("EXTERNAL".equals(kind)) {
                externalCount++;
                continue;
            }
            if (!"PROJECT".equals(kind)) {
                throw new IllegalArgumentException("Unsupported Gradle dependency kind: " + kind);
            }
            projectCount++;
            String descriptor = text(declaration, "/file");
            String owner = modules.descriptorToCanonical().get(descriptor);
            if (owner == null) {
                throw new IllegalArgumentException(
                        "Project dependency declaration has no admitted owning module: " + descriptor);
            }
            String targetPath = projectRepositoryPath(text(declaration, "/declaration"));
            String target = modules.repositoryPathToCanonical().get(targetPath);
            if (target == null) {
                throw new IllegalArgumentException(
                        "Project dependency targets a module outside the admitted inventory: " + targetPath);
            }
            if (owner.equals(target)) {
                throw new IllegalArgumentException("Gradle module declares a dependency on itself: " + targetPath);
            }
            dependencies.get(owner).add(target);
        }
        requireEqual(Long.toString(projectCount),
                Long.toString(integer(direct, "/project_declaration_count")),
                "project-dependency declaration count");
        requireEqual(Long.toString(externalCount),
                Long.toString(integer(direct, "/external_declaration_count")),
                "external-dependency declaration count");
        Map<String, List<String>> canonical = new TreeMap<>();
        dependencies.forEach((module, values) -> canonical.put(module, List.copyOf(values)));
        return Map.copyOf(canonical);
    }

    private static String projectRepositoryPath(String declaration) {
        Matcher matcher = GRADLE_PROJECT_DEPENDENCY.matcher(declaration);
        if (!matcher.find()) {
            throw new IllegalArgumentException(
                    "Unsupported or ambiguous Gradle project dependency declaration: " + declaration);
        }
        String gradlePath = matcher.group(2);
        if (matcher.find()) {
            throw new IllegalArgumentException(
                    "Unsupported or ambiguous Gradle project dependency declaration: " + declaration);
        }
        if (gradlePath == null || !gradlePath.startsWith(":")) {
            throw new IllegalArgumentException("Invalid Gradle project dependency path: " + declaration);
        }
        String repositoryPath = gradlePath.substring(1).replace(':', '/');
        return repositoryPath.isBlank() ? "." : repositoryPath;
    }

    private static Map<String, SealedSource> sealedSources(JsonNode sourceInventory,
                                                            ModuleClosure modules,
                                                            AuthorityBoundGradleIntakeRequest request)
            throws IOException {
        JsonNode files = array(sourceInventory, "/files");
        requireEqual(Long.toString(files.size()),
                Long.toString(integer(sourceInventory, "/admitted_file_count")),
                "admitted source count");
        Map<String, SealedSource> sealed = new TreeMap<>();
        int javaCount = 0;
        for (JsonNode file : files) {
            String path = text(file, "/path");
            String authorityModule = text(file, "/module_id");
            String service = text(file, "/service_id");
            String module = modules.authorityToCanonical().get(authorityModule);
            if (module == null) {
                throw new IllegalArgumentException("Unknown source module for " + path + ": "
                        + authorityModule);
            }
            requireEqual(service, modules.semanticOwnership().get(module),
                    "source module ownership for " + path);
            Path actual = resolveInside(request.repositoryPath(), path, "sealed source");
            if (!Files.isRegularFile(actual)) {
                throw new IllegalArgumentException("Sealed source is absent: " + path);
            }
            long bytes = integer(file, "/bytes");
            String hash = text(file, "/sha256");
            if (Files.size(actual) != bytes || !Hashing.sha256HexOfFile(actual).equals(hash)) {
                throw new IllegalArgumentException("Sealed source bytes differ: " + path);
            }
            String kind = text(file, "/source_kind");
            if ("JAVA".equals(kind)) {
                javaCount++;
                sealed.put(path, new SealedSource(bytes, hash, module));
            } else if (!"RESOURCE".equals(kind)) {
                throw new IllegalArgumentException("Unsupported sealed source kind: " + kind);
            }
        }
        requireEqual(Long.toString(javaCount),
                Long.toString(integer(sourceInventory, "/admitted_java_file_count")),
                "admitted Java source count");
        return Map.copyOf(sealed);
    }

    private static List<String> verifyDependencyClosure(JsonNode transitive,
                                                         AuthorityBoundGradleIntakeRequest request)
            throws IOException {
        JsonNode artifacts = array(transitive, "/artifacts");
        requireEqual(Long.toString(artifacts.size()),
                Long.toString(integer(transitive, "/artifact_count")), "Gradle dependency count");
        Path cacheRoot = request.gradleUserHome().resolve("caches/modules-2/files-2.1").normalize();
        if (!Files.isDirectory(cacheRoot)) {
            throw new IllegalArgumentException("Gradle artifact cache is absent: " + cacheRoot);
        }
        List<String> classpath = new ArrayList<>();
        Set<String> paths = new HashSet<>();
        for (JsonNode artifact : artifacts) {
            String relative = text(artifact, "/cache_relative_path");
            if (!paths.add(relative)) throw new IllegalArgumentException("Duplicate Gradle artifact: " + relative);
            Path file = resolveInside(cacheRoot, relative, "Gradle dependency artifact");
            if (!Files.isRegularFile(file)
                    || Files.size(file) != integer(artifact, "/bytes")
                    || !Hashing.sha256HexOfFile(file).equals(text(artifact, "/sha256"))) {
                throw new IllegalArgumentException("Gradle dependency artifact differs: " + relative);
            }
            classpath.add(file.toAbsolutePath().normalize().toString());
        }
        return List.copyOf(classpath);
    }

    private static void validateJavaClosure(SourceInventoryBuilder.Result actual,
                                             Map<String, SealedSource> sealed) {
        if (actual.sources().size() != sealed.size()) {
            throw new IllegalArgumentException("Semantic Java source count differs from sealed inventory");
        }
        for (IntakeSource source : actual.sources()) {
            SealedSource expected = sealed.get(source.repositoryRelativePath());
            if (expected == null
                    || expected.bytes() != source.document().originalBytes().length
                    || !expected.sha256().equals(source.document().contentHash())) {
                throw new IllegalArgumentException(
                        "Semantic Java source differs from sealed inventory: "
                                + source.repositoryRelativePath());
            }
        }
    }

    private static Map<String, String> sourceOwnership(SourceInventoryBuilder.Result actual,
                                                        Map<String, SealedSource> sealed) {
        Map<String, String> ownership = new TreeMap<>();
        for (IntakeSource source : actual.sources()) {
            String moduleId = sealed.get(source.repositoryRelativePath()).moduleId();
            if (ownership.put(source.document().fileId(), moduleId) != null) {
                throw new IllegalArgumentException(
                        "Duplicate canonical source ownership: " + source.repositoryRelativePath());
            }
        }
        return Map.copyOf(ownership);
    }

    private static void validateCommonIdentity(AuthorityBoundGradleIntakeRequest request,
                                               JsonNode document, String label) {
        requireEqual(request.expectedCommit(), text(document, "/revision"), label + " revision");
    }

    private static JsonNode readObject(Path file, String label) throws IOException {
        JsonNode value = JSON.readTree(Files.readAllBytes(file));
        if (value == null || !value.isObject()) throw new IllegalArgumentException(label + " must be an object");
        return value;
    }

    private static JsonNode array(JsonNode document, String pointer) {
        JsonNode value = document.at(pointer);
        if (!value.isArray()) throw new IllegalArgumentException("Missing array: " + pointer);
        return value;
    }

    private static String text(JsonNode document, String pointer) {
        JsonNode value = document.at(pointer);
        if (!value.isTextual() || value.textValue().isBlank()) {
            throw new IllegalArgumentException("Missing text: " + pointer);
        }
        return value.textValue();
    }

    private static long integer(JsonNode document, String pointer) {
        JsonNode value = document.at(pointer);
        if (!value.isIntegralNumber() || value.longValue() < 0) {
            throw new IllegalArgumentException("Missing non-negative integer: " + pointer);
        }
        return value.longValue();
    }

    private static Path resolveInside(Path root, String relative, String label) {
        String safe = IntakePaths.requireRelative(relative, label);
        Path resolved = root.resolve(safe.replace('/', java.io.File.separatorChar)).normalize();
        if (!resolved.startsWith(root)) throw new IllegalArgumentException(label + " escapes its root");
        return resolved;
    }

    private static void verifyHash(Path file, String expected, String label) throws IOException {
        if (!Files.isRegularFile(file)) throw new IllegalArgumentException(label + " is absent: " + file);
        requireEqual(expected, Hashing.sha256HexOfFile(file), label + " SHA-256");
    }

    private static void requireEqual(String expected, String actual, String label) {
        if (actual == null || !expected.equals(actual)) {
            throw new IllegalArgumentException(label + " differs: expected " + expected + " but was " + actual);
        }
    }

    private record ModuleClosure(Map<String, String> authorityToCanonical,
                                 Map<String, String> semanticOwnership,
                                 Map<String, String> repositoryPathToCanonical,
                                 Map<String, String> descriptorToCanonical) { }

    private record SealedSource(long bytes, String sha256, String moduleId) { }

    public record Evidence(String sourceInventoryFileSha256, String serviceInventoryFileSha256,
                           String directDependenciesFileSha256,
                           String transitiveDependenciesFileSha256,
                           String toolchainManifestFileSha256, int admittedFileCount,
                           int admittedJavaFileCount, int dependencyArtifactCount,
                           int ownedModuleCount) { }

    public record Execution(SemanticProjectIntake intake, Evidence evidence) {
        public Execution {
            if (intake == null || evidence == null) throw new IllegalArgumentException("Gradle execution is required");
        }
    }
}
