package org.mono2micro.parser.intake;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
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
 * Non-mutating, authority-bound Maven intake for a sealed multi-module Stage 8 subject.
 * It validates the complete Git/source/cache closure and consumes an exact runtime-bound union of
 * the module compile classpaths. Maven is invoked only with {@code -v}; no lifecycle or application
 * execution occurs during semantic intake.
 */
public final class AuthorityBoundMavenIntake {
    private final ControlledProcessRunner processes = new ControlledProcessRunner();

    /** Production v6 path: inspect one exact independently sealed Maven root. */
    public AuthorityBoundBuildRootSliceExecution inspect(
            AuthorityBoundBuildRootSliceRequest request) throws IOException {
        return new AuthorityBoundBuildRootSliceIntake().inspect(request, BuildSystem.MAVEN);
    }

    public Execution inspect(AuthorityBoundMavenIntakeRequest request) throws IOException {
        verifyHash(request.mavenExecutable(), request.mavenExecutableSha256(),
                "Maven executable");
        verifyHash(request.mavenDistributionZip(), request.mavenDistributionSha256(),
                "Maven distribution ZIP");
        verifyToolchain(request);
        verifyMavenVersion(request);
        verifyDescriptors(request);

        Manifest repositoryManifest = readManifest(request.repositoryManifest(), "repository");
        Manifest sourceManifest = readManifest(request.productionJavaManifest(), "production Java");
        Manifest cacheManifest = readManifest(request.dependencyCacheManifest(), "dependency cache");
        Manifest transitiveManifest = readManifest(
                request.transitiveDependencyManifest(), "transitive dependency");

        RepositorySnapshotManifest snapshot = new GitRepositoryInspector().inspect(
                request.repositoryPath(), request.repositoryKey(), request.expectedCommit(),
                Duration.ofMillis(request.timeoutMillis()));
        requireEqual(request.expectedGitTree(), snapshot.gitTree(), "subject Git tree");
        verifyRepositoryClosure(snapshot, repositoryManifest);
        verifyCacheClosure(request.dependencyCache(), cacheManifest);
        verifyTransitiveClosure(cacheManifest, transitiveManifest);
        List<String> classpath = verifyCompileClasspath(request, transitiveManifest);

        var identities = new CanonicalProjectIdentities(new IdentityService());
        String buildRoot = request.buildRoot();
        String unitId = identities.buildUnitId(
                snapshot.snapshotId(), BuildSystem.MAVEN.name(), buildRoot);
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
        verifySourceClosure(sources, sourceManifest);

        ModuleClosure modules = moduleClosure(request, identities, unitId);
        Map<String, String> sourceOwnership = sourceOwnership(sources, modules);
        ModuleVisibility visibility = moduleVisibility(request, modules, transitiveManifest);

        ResolutionEnvironment environment = new ResolutionEnvironment(
                "Eclipse Temurin JDK:" + request.javaVersion(), classpath, List.of(),
                Map.of("release", Integer.toString(request.languageLevel()),
                        "file.encoding", request.sourceScope().encoding()), Completeness.COMPLETE);
        BuildUnit unit = new BuildUnit(unitId, buildRoot, BuildSystem.MAVEN,
                request.languageLevel(), roots, environment);
        ProjectModel projectModel = new ProjectModel(List.of(unit), Set.of());
        String buildModelHash = Hashing.sha256Hex(String.join("\n",
                request.repositoryManifest().sha256(), request.productionJavaManifest().sha256(),
                request.transitiveDependencyManifest().sha256(),
                request.compileClasspathManifestSha256(), request.mavenVersion(),
                Integer.toString(request.languageLevel()), visibility.graphHash(),
                visibility.classpathHash()));
        SemanticBuildMetadata metadata = new SemanticBuildMetadata(BuildSystem.MAVEN,
                request.mavenVersion(), request.languageLevel(), classpath, buildModelHash,
                request.compileClasspathManifestSha256(),
                request.transitiveDependencyManifest().sha256(), classpath.size(),
                transitiveManifest.entries().size(), modules.semanticOwnership(), sourceOwnership,
                Map.of("transitive", unitId, "compile-classpath", unitId),
                visibility.moduleDependencies(), visibility.moduleClasspaths(),
                modules.semanticOwnership().keySet().stream().collect(java.util.stream.Collectors.toMap(
                        value -> value, ignored -> request.languageLevel())),
                mavenClasspathOrigins(request, classpath),
                modules.moduleBindings().entrySet().stream().collect(
                        java.util.stream.Collectors.toMap(Map.Entry::getKey,
                                entry -> entry.getValue().repositoryPath())),
                modules.semanticOwnership().keySet().stream().collect(
                        java.util.stream.Collectors.toMap(value -> value, ignored -> unitId)),
                modules.moduleBindings().entrySet().stream().collect(
                        java.util.stream.Collectors.toMap(Map.Entry::getKey,
                                entry -> List.of(entry.getValue().productionJavaRoot()))),
                modules.semanticOwnership().keySet().stream().collect(
                        java.util.stream.Collectors.toMap(value -> value, ignored -> List.of())));
        SemanticProjectIntake intake = new SemanticProjectIntake(snapshot, sources.manifest(),
                sources.scopeLedger(), metadata,
                projectModel, sources.sources());
        Evidence evidence = new Evidence(request.repositoryManifest().sha256(),
                request.productionJavaManifest().sha256(), request.dependencyCacheManifest().sha256(),
                request.transitiveDependencyManifest().sha256(),
                request.compileClasspathManifestSha256(), sources.sources().size(), classpath.size(),
                transitiveManifest.entries().size(), modules.semanticOwnership().size(), "PASS");
        return new Execution(intake, evidence);
    }

    private static Map<String, String> mavenClasspathOrigins(
            AuthorityBoundMavenIntakeRequest request, List<String> classpath) {
        Map<String, String> result = new TreeMap<>();
        for (int index = 0; index < classpath.size(); index++) {
            AuthorityBoundMavenClasspathEntry entry = request.compileClasspath().get(index);
            String relative = entry.cacheRelativePath().replace('\\', '/');
            String[] parts = relative.split("/");
            String coordinate = relative;
            if (parts.length >= 4) {
                String artifact = parts[parts.length - 3];
                String version = parts[parts.length - 2];
                String group = String.join(".", java.util.Arrays.copyOf(parts, parts.length - 3));
                coordinate = group + ":" + artifact + ":" + version;
            }
            result.put(classpath.get(index), coordinate + "@sha256:" + entry.sha256());
        }
        return Map.copyOf(result);
    }

    private void verifyMavenVersion(AuthorityBoundMavenIntakeRequest request) throws IOException {
        List<String> command = new ArrayList<>();
        if (IntakePaths.isWindows()) {
            command.addAll(List.of("cmd.exe", "/d", "/c", "call", request.mavenExecutable().toString()));
        } else {
            command.add(request.mavenExecutable().toString());
        }
        command.add("-v");
        Map<String, String> environment = new HashMap<>();
        environment.put("JAVA_HOME", request.javaHome().toString());
        String systemPath = System.getenv("PATH");
        environment.put("PATH", request.javaHome().resolve("bin") + java.io.File.pathSeparator
                + (systemPath == null ? "" : systemPath));
        ControlledProcessResult result = processes.run(request.repositoryPath(), command, environment,
                Duration.ofMillis(request.timeoutMillis()));
        String output = result.stdout() + result.stderr();
        if (result.exitCode() != 0
                || !output.contains("Apache Maven " + request.mavenVersion())
                || !output.contains("Java version: " + releaseVersion(request.javaVersion()))) {
            throw new IllegalArgumentException("Authority-bound Maven/JDK version validation failed");
        }
    }

    private static String releaseVersion(String value) {
        int plus = value.indexOf('+');
        return plus < 0 ? value : value.substring(0, plus);
    }

    private static void verifyToolchain(AuthorityBoundMavenIntakeRequest request) throws IOException {
        String executable = IntakePaths.isWindows() ? "java.exe" : "java";
        String compiler = IntakePaths.isWindows() ? "javac.exe" : "javac";
        verifyHash(request.javaHome().resolve("bin").resolve(executable),
                request.javaExecutableSha256(), "subject Java executable");
        verifyHash(request.javaHome().resolve("bin").resolve(compiler),
                request.javacExecutableSha256(), "subject javac executable");
        verifyHash(request.javaHome().resolve("release"), request.javaReleaseFileSha256(),
                "subject Java release file");
    }

    private static void verifyDescriptors(AuthorityBoundMavenIntakeRequest request) {
        for (String relative : request.descriptorPaths()) {
            if (!Files.isRegularFile(resolveInside(request.repositoryPath(), relative, "Maven descriptor"))) {
                throw new IllegalArgumentException("Authority-bound Maven descriptor is absent: " + relative);
            }
        }
        for (AuthorityBoundMavenModule module : request.modules()) {
            String descriptor = module.repositoryPath() + "/pom.xml";
            if (!request.descriptorPaths().contains(descriptor)) {
                throw new IllegalArgumentException("Owned Maven module descriptor is unbound: " + descriptor);
            }
        }
    }

    private static Manifest readManifest(CanonicalFileManifestBinding binding, String label)
            throws IOException {
        verifyHash(binding.file(), binding.sha256(), label + " manifest");
        byte[] bytes = Files.readAllBytes(binding.file());
        if (bytes.length == 0 || bytes[bytes.length - 1] != '\n') {
            throw new IllegalArgumentException(label + " manifest has no terminal LF");
        }
        for (byte value : bytes) {
            if (value == '\r') throw new IllegalArgumentException(label + " manifest contains CR");
        }
        String[] lines = new String(bytes, StandardCharsets.UTF_8).split("\n", -1);
        Map<String, ManifestEntry> entries = new LinkedHashMap<>();
        long totalBytes = 0;
        byte[] previous = null;
        for (int index = 0; index < lines.length - 1; index++) {
            String[] fields = lines[index].split("\t", -1);
            if (fields.length != 4 || !"REGULAR_FILE".equals(fields[1])) {
                throw new IllegalArgumentException(label + " manifest row is malformed: " + (index + 1));
            }
            String path = IntakePaths.requireRelative(fields[0], label + " manifest path");
            long length;
            try { length = Long.parseLong(fields[2]); }
            catch (NumberFormatException failure) {
                throw new IllegalArgumentException(label + " manifest length is malformed", failure);
            }
            String hash = IntakeText.requireSha256(fields[3], label + " manifest hash");
            byte[] encoded = path.getBytes(StandardCharsets.UTF_8);
            if (previous != null && unsignedCompare(previous, encoded) >= 0) {
                throw new IllegalArgumentException(label + " manifest paths are not canonically ordered");
            }
            previous = encoded;
            if (entries.put(path, new ManifestEntry(path, length, hash)) != null) {
                throw new IllegalArgumentException(label + " manifest contains a duplicate path: " + path);
            }
            totalBytes = Math.addExact(totalBytes, length);
        }
        if (entries.size() != binding.entryCount() || totalBytes != binding.totalBytes()) {
            throw new IllegalArgumentException(label + " manifest counts differ from authority");
        }
        return new Manifest(Map.copyOf(entries), totalBytes);
    }

    private static int unsignedCompare(byte[] left, byte[] right) {
        int length = Math.min(left.length, right.length);
        for (int index = 0; index < length; index++) {
            int compared = Integer.compare(Byte.toUnsignedInt(left[index]), Byte.toUnsignedInt(right[index]));
            if (compared != 0) return compared;
        }
        return Integer.compare(left.length, right.length);
    }

    private static void verifyRepositoryClosure(RepositorySnapshotManifest snapshot, Manifest manifest) {
        if (snapshot.entries().size() != manifest.entries().size()) {
            throw new IllegalArgumentException("Repository manifest membership differs from Git snapshot");
        }
        for (RepositoryContentEntry actual : snapshot.entries()) {
            ManifestEntry expected = manifest.entries().get(actual.path());
            if (expected == null || expected.bytes() != actual.byteLength()
                    || !expected.sha256().equals(actual.sha256())) {
                throw new IllegalArgumentException("Repository manifest differs: " + actual.path());
            }
        }
    }

    private static void verifyCacheClosure(Path cache, Manifest manifest) throws IOException {
        Set<String> seen = new HashSet<>();
        try (var stream = Files.walk(cache)) {
            for (Path path : stream.toList()) {
                if (path.equals(cache)) continue;
                if (Files.isSymbolicLink(path)) {
                    throw new IllegalArgumentException("Dependency cache contains a symlink: " + path);
                }
                if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) continue;
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IllegalArgumentException("Dependency cache contains a non-regular entry: " + path);
                }
                String relative = IntakePaths.requireRelative(
                        cache.relativize(path).toString(), "dependency cache path");
                ManifestEntry expected = manifest.entries().get(relative);
                if (expected == null || expected.bytes() != Files.size(path)
                        || !expected.sha256().equals(Hashing.sha256HexOfFile(path))) {
                    throw new IllegalArgumentException("Dependency cache differs: " + relative);
                }
                seen.add(relative);
            }
        }
        if (!seen.equals(manifest.entries().keySet())) {
            throw new IllegalArgumentException("Dependency cache manifest membership differs");
        }
    }

    private static void verifyTransitiveClosure(Manifest cache, Manifest transitive) {
        Set<String> derived = new HashSet<>();
        cache.entries().forEach((path, entry) -> {
            String lower = path.toLowerCase(java.util.Locale.ROOT);
            String name = Path.of(path).getFileName().toString().toLowerCase(java.util.Locale.ROOT);
            if ((lower.endsWith(".jar") || lower.endsWith(".pom") || lower.endsWith(".module")
                    || lower.endsWith(".xml"))
                    && !(name.startsWith("maven-metadata-") && name.endsWith(".xml"))) {
                derived.add(path);
            }
        });
        if (!derived.equals(transitive.entries().keySet())) {
            throw new IllegalArgumentException("Transitive dependency manifest membership differs");
        }
        transitive.entries().forEach((path, expected) -> {
            ManifestEntry actual = cache.entries().get(path);
            if (actual == null || !actual.equals(expected)) {
                throw new IllegalArgumentException("Transitive dependency differs: " + path);
            }
        });
    }

    private static List<String> verifyCompileClasspath(AuthorityBoundMavenIntakeRequest request,
                                                        Manifest transitive) throws IOException {
        requireEqual(request.compileClasspathManifestSha256(),
                AuthorityBoundMavenClasspathEntry.manifestSha256(request.compileClasspath()),
                "compile classpath manifest");
        Set<String> seen = new HashSet<>();
        List<String> result = new ArrayList<>();
        for (AuthorityBoundMavenClasspathEntry entry : request.compileClasspath()) {
            if (!seen.add(entry.cacheRelativePath())) {
                throw new IllegalArgumentException("Duplicate Maven compile classpath artifact: "
                        + entry.cacheRelativePath());
            }
            ManifestEntry sealed = transitive.entries().get(entry.cacheRelativePath());
            Path actual = resolveInside(request.dependencyCache(), entry.cacheRelativePath(),
                    "Maven compile classpath artifact");
            if (sealed == null || sealed.bytes() != entry.bytes()
                    || !sealed.sha256().equals(entry.sha256()) || !Files.isRegularFile(actual)
                    || Files.size(actual) != entry.bytes()
                    || !Hashing.sha256HexOfFile(actual).equals(entry.sha256())) {
                throw new IllegalArgumentException("Maven compile classpath differs: "
                        + entry.cacheRelativePath());
            }
            result.add(actual.toAbsolutePath().normalize().toString());
        }
        return List.copyOf(result);
    }

    private static void verifySourceClosure(SourceInventoryBuilder.Result actual, Manifest sealed) {
        if (actual.sources().size() != sealed.entries().size()) {
            throw new IllegalArgumentException("Semantic Java source count differs from sealed manifest");
        }
        for (IntakeSource source : actual.sources()) {
            ManifestEntry expected = sealed.entries().get(source.repositoryRelativePath());
            if (expected == null || expected.bytes() != source.document().originalBytes().length
                    || !expected.sha256().equals(source.document().contentHash())) {
                throw new IllegalArgumentException("Semantic Java source differs: "
                        + source.repositoryRelativePath());
            }
        }
    }

    private static ModuleClosure moduleClosure(AuthorityBoundMavenIntakeRequest request,
                                                CanonicalProjectIdentities identities,
                                                String unitId) {
        Map<String, String> authorityToCanonical = new TreeMap<>();
        Map<String, String> semanticOwnership = new TreeMap<>();
        Map<String, String> rootsToModules = new TreeMap<>();
        Map<String, AuthorityBoundMavenModule> moduleBindings = new TreeMap<>();
        for (AuthorityBoundMavenModule module : request.modules()) {
            String moduleId = identities.buildModuleId(unitId, module.repositoryPath());
            if (authorityToCanonical.put(module.authorityModuleId(), moduleId) != null
                    || semanticOwnership.put(moduleId, module.serviceId()) != null
                    || rootsToModules.put(module.productionJavaRoot(), moduleId) != null
                    || moduleBindings.put(moduleId, module) != null) {
                throw new IllegalArgumentException("Duplicate Maven module boundary: "
                        + module.repositoryPath());
            }
        }
        return new ModuleClosure(Map.copyOf(authorityToCanonical), Map.copyOf(semanticOwnership),
                Map.copyOf(rootsToModules), Map.copyOf(moduleBindings));
    }

    private static ModuleVisibility moduleVisibility(AuthorityBoundMavenIntakeRequest request,
                                                      ModuleClosure modules,
                                                      Manifest transitive) throws IOException {
        Map<String, AuthorityBoundMavenClasspathEntry> union = new TreeMap<>();
        request.compileClasspath().forEach(entry -> union.put(entry.cacheRelativePath(), entry));
        Set<String> combined = new HashSet<>();
        Map<String, List<String>> dependencies = new TreeMap<>();
        Map<String, List<String>> classpaths = new TreeMap<>();
        StringBuilder graphRows = new StringBuilder();
        StringBuilder classpathRows = new StringBuilder();
        for (Map.Entry<String, AuthorityBoundMavenModule> binding
                : modules.moduleBindings().entrySet()) {
            String canonicalModule = binding.getKey();
            AuthorityBoundMavenModule module = binding.getValue();
            List<String> canonicalDependencies = new ArrayList<>();
            for (String dependency : module.reactorDependencies()) {
                String target = modules.authorityToCanonical().get(dependency);
                if (target == null) {
                    throw new IllegalArgumentException(
                            "Maven reactor dependency targets an unowned module: " + dependency);
                }
                if (target.equals(canonicalModule)) {
                    throw new IllegalArgumentException(
                            "Maven module declares a dependency on itself: " + dependency);
                }
                canonicalDependencies.add(target);
            }
            canonicalDependencies = canonicalDependencies.stream().distinct().sorted().toList();
            dependencies.put(canonicalModule, canonicalDependencies);
            graphRows.append(canonicalModule).append('\t')
                    .append(String.join(",", canonicalDependencies)).append('\n');

            List<String> moduleClasspath = new ArrayList<>();
            for (AuthorityBoundMavenClasspathEntry entry : module.compileClasspath()) {
                AuthorityBoundMavenClasspathEntry unionEntry = union.get(entry.cacheRelativePath());
                ManifestEntry sealed = transitive.entries().get(entry.cacheRelativePath());
                Path actual = resolveInside(request.dependencyCache(), entry.cacheRelativePath(),
                        "Maven module compile classpath artifact");
                if (unionEntry == null || sealed == null
                        || unionEntry.bytes() != entry.bytes()
                        || !unionEntry.sha256().equals(entry.sha256())
                        || sealed.bytes() != entry.bytes()
                        || !sealed.sha256().equals(entry.sha256())
                        || !Files.isRegularFile(actual) || Files.size(actual) != entry.bytes()
                        || !Hashing.sha256HexOfFile(actual).equals(entry.sha256())) {
                    throw new IllegalArgumentException("Maven module compile classpath differs: "
                            + module.repositoryPath() + " -> " + entry.cacheRelativePath());
                }
                combined.add(entry.cacheRelativePath());
                moduleClasspath.add(actual.toAbsolutePath().normalize().toString());
                classpathRows.append(canonicalModule).append('\t').append(entry.ordinal())
                        .append('\t').append(entry.cacheRelativePath()).append('\t')
                        .append(entry.bytes()).append('\t').append(entry.sha256()).append('\n');
            }
            classpaths.put(canonicalModule, List.copyOf(moduleClasspath));
        }
        if (!combined.equals(union.keySet())) {
            throw new IllegalArgumentException(
                    "Maven module classpath union differs from the authority-bound compile union");
        }
        return new ModuleVisibility(Map.copyOf(dependencies), Map.copyOf(classpaths),
                Hashing.sha256Hex(graphRows.toString()),
                Hashing.sha256Hex(classpathRows.toString()));
    }

    private static Map<String, String> sourceOwnership(SourceInventoryBuilder.Result sources,
                                                        ModuleClosure modules) {
        Map<String, String> result = new TreeMap<>();
        for (IntakeSource source : sources.sources()) {
            String module = modules.rootsToModules().entrySet().stream()
                    .filter(entry -> source.repositoryRelativePath().startsWith(entry.getKey() + "/"))
                    .map(Map.Entry::getValue).findFirst().orElseThrow(() ->
                            new IllegalArgumentException("Source has no Maven module owner: "
                                    + source.repositoryRelativePath()));
            if (result.put(source.document().fileId(), module) != null) {
                throw new IllegalArgumentException("Duplicate source ownership: "
                        + source.repositoryRelativePath());
            }
        }
        return Map.copyOf(result);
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

    private record ManifestEntry(String path, long bytes, String sha256) { }
    private record Manifest(Map<String, ManifestEntry> entries, long totalBytes) { }
    private record ModuleClosure(Map<String, String> authorityToCanonical,
                                 Map<String, String> semanticOwnership,
                                 Map<String, String> rootsToModules,
                                 Map<String, AuthorityBoundMavenModule> moduleBindings) { }

    private record ModuleVisibility(Map<String, List<String>> moduleDependencies,
                                    Map<String, List<String>> moduleClasspaths,
                                    String graphHash, String classpathHash) { }

    public record Evidence(String repositoryManifestSha256, String sourceManifestSha256,
                           String dependencyCacheManifestSha256,
                           String transitiveDependencyManifestSha256,
                           String compileClasspathManifestSha256, int admittedJavaFileCount,
                           int dependencyArtifactCount, int resolutionArtifactCount,
                           int ownedModuleCount, String mavenValidationStatus) { }

    public record Execution(SemanticProjectIntake intake, Evidence evidence) {
        public Execution {
            if (intake == null || evidence == null) {
                throw new IllegalArgumentException("Maven intake execution is incomplete");
            }
        }
    }
}
