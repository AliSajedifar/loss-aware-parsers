package org.mono2micro.parser.intake;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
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
import org.mono2micro.parser.scope.SourceRole;

/** Shared implementation behind the production Maven and Gradle root-slice overloads. */
public final class AuthorityBoundBuildRootSliceIntake {
    AuthorityBoundBuildRootSliceExecution inspect(
            AuthorityBoundBuildRootSliceRequest request, BuildSystem expectedSystem)
            throws IOException {
        if (request.buildSystem() != expectedSystem) {
            throw new IllegalArgumentException("Build-root slice reached the wrong intake: "
                    + request.buildRoot());
        }
        RepositorySnapshotManifest snapshot = new GitRepositoryInspector().inspect(
                request.repositoryPath(), request.repositoryKey(), request.expectedCommit(),
                Duration.ofMinutes(2));
        requireEqual(request.expectedGitTree(), snapshot.gitTree(), "subject Git tree");
        verifyDescriptors(request);
        verifyClasspath(request);

        CanonicalProjectIdentities identities = new CanonicalProjectIdentities(new IdentityService());
        String unitId = identities.buildUnitId(snapshot.snapshotId(), expectedSystem.name(),
                request.buildRoot());
        Map<String, String> authorityToCanonical = new TreeMap<>();
        Map<String, String> moduleOwnership = new TreeMap<>();
        Map<String, List<String>> rootsByModule = new TreeMap<>();
        for (AuthorityBoundBuildRootSliceRequest.Module module : request.modules()) {
            String canonical = identities.buildModuleId(unitId, module.repositoryPath());
            if (authorityToCanonical.putIfAbsent(module.authorityModuleId(), canonical) != null
                    || moduleOwnership.putIfAbsent(canonical, module.serviceId()) != null) {
                throw new IllegalArgumentException("Duplicate build-root module identity: "
                        + module.authorityModuleId());
            }
            rootsByModule.put(canonical, module.sourceRoots());
        }

        Map<String, String> sourceRootIds = new LinkedHashMap<>();
        List<SourceRoot> roots = new ArrayList<>();
        List<SourceRootSpec> specs = request.modules().stream()
                .flatMap(module -> module.sourceRoots().stream())
                .distinct().sorted()
                .map(path -> new SourceRootSpec(path, SourceRole.PRODUCTION)).toList();
        for (SourceRootSpec spec : specs) {
            String rootId = identities.sourceRootId(unitId, spec.path(), spec.role().name(),
                    SourceOrigin.DECLARED_BUILD.name());
            sourceRootIds.put(spec.path(), rootId);
            roots.add(new SourceRoot(rootId, spec.path(), spec.role(), SourceOrigin.DECLARED_BUILD,
                    ScopeInclusion.INCLUDED));
        }

        SourceInventoryManifest sourceInventory;
        List<IntakeSource> sources;
        JavaPathScopeLedger scopeLedger;
        Map<String, String> sourceOwnership = new TreeMap<>();
        if (specs.isEmpty()) {
            if (!request.sources().isEmpty()) {
                throw new IllegalArgumentException("Resolution-only root declares production sources");
            }
            sourceInventory = new SourceInventoryManifest(
                    SourceInventoryManifest.calculateHash(List.of()), List.of());
            sources = List.of();
            scopeLedger = JavaPathScopeLedger.resolutionOnly(snapshot);
        } else {
            SourceInventoryBuilder.Result built = new SourceInventoryBuilder().build(
                    request.repositoryPath(), snapshot,
                    new SourceScope(specs, List.of(), "UTF-8"), unitId, sourceRootIds);
            Map<String, AuthorityBoundBuildRootSliceRequest.SealedSource> expected = new TreeMap<>();
            request.sources().forEach(source -> {
                if (expected.putIfAbsent(source.path(), source) != null) {
                    throw new IllegalArgumentException("Duplicate sealed source: " + source.path());
                }
            });
            for (SourceInventoryEntry entry : built.manifest().entries()) {
                AuthorityBoundBuildRootSliceRequest.SealedSource sealed = expected.remove(entry.path());
                if (sealed == null || sealed.bytes() != entry.byteLength()
                        || !sealed.sha256().equals(entry.contentSha256())) {
                    throw new IllegalArgumentException("Sealed source differs: " + entry.path());
                }
                String canonicalModule = authorityToCanonical.get(sealed.authorityModuleId());
                if (canonicalModule == null || rootsByModule.get(canonicalModule).stream()
                        .noneMatch(root -> root.equals(".") || entry.path().equals(root)
                                || entry.path().startsWith(root + "/"))) {
                    throw new IllegalArgumentException("Source has ambiguous module ownership: "
                            + entry.path());
                }
                sourceOwnership.put(entry.sourceId(), canonicalModule);
            }
            if (!expected.isEmpty()) {
                throw new IllegalArgumentException("Sealed source is absent from live scope: "
                        + expected.keySet());
            }
            sourceInventory = built.manifest();
            sources = built.sources();
            scopeLedger = built.scopeLedger();
        }

        List<String> classpath = request.classpath().stream()
                .map(entry -> resolveInside(request.classpathRoot(), entry.relativePath(),
                        "classpath entry").toString()).toList();
        var dependencyContext = request.externalDependencyContext();
        Map<String, String> compilerOptions = new TreeMap<>(Map.of(
                "release", Integer.toString(request.languageLevel()), "file.encoding", "UTF-8"));
        if (dependencyContext != null) {
            compilerOptions.put("external-dependency-policy", dependencyContext.policy());
            compilerOptions.put("external-dependency-context-sha256", dependencyContext.sha256());
            compilerOptions.put("external-dependency-context", dependencyContext.canonical());
        }
        ResolutionEnvironment environment = new ResolutionEnvironment(
                expectedSystem.name() + ":" + request.buildToolVersion(), classpath, List.of(),
                compilerOptions, dependencyContext != null && dependencyContext.incomplete()
                        ? Completeness.INCOMPLETE : Completeness.COMPLETE);
        BuildUnit unit = new BuildUnit(unitId, request.buildRoot(), expectedSystem,
                request.languageLevel(), roots, environment, List.of(),
                environment.completeness() == Completeness.INCOMPLETE
                        ? List.of(org.mono2micro.parser.project.BuildEnvironmentDiagnostics.incomplete(unitId).diagnosticId())
                        : List.of());

        String observedSemanticKey = semanticKey(request);
        requireEqual(request.semanticKey(), observedSemanticKey, "build-root semantic key");
        String buildModelHash = Hashing.sha256Hex("build-model\n" + observedSemanticKey);
        String classpathHash = classpathHash(request.classpath());
        Map<String, List<String>> localDependencies = new TreeMap<>();
        Map<String, List<String>> moduleClasspaths = new TreeMap<>();
        Map<String, Integer> moduleLanguageLevels = new TreeMap<>();
        for (AuthorityBoundBuildRootSliceRequest.Module module : request.modules()) {
            String canonical = authorityToCanonical.get(module.authorityModuleId());
            localDependencies.put(canonical, List.of());
            moduleLanguageLevels.put(canonical, module.languageLevel() == 0
                    ? request.languageLevel() : module.languageLevel());
            boolean legacyWholeClasspath = module.languageLevel() == 0 && module.classpathOrdinals().isEmpty();
            List<String> moduleClasspath = legacyWholeClasspath ? classpath : module.classpathOrdinals().stream()
                    .map(ordinal -> classpath.get(ordinal)).toList();
            moduleClasspaths.put(canonical, moduleClasspath);
        }
        for (AuthorityBoundBuildRootSliceRequest.ModuleDependency dependency
                : request.sameBuildDependencies()) {
            String source = authorityToCanonical.get(dependency.sourceAuthorityModuleId());
            String target = authorityToCanonical.get(dependency.targetAuthorityModuleId());
            if (source == null || target == null) {
                throw new IllegalArgumentException("Same-build dependency module is absent");
            }
            List<String> values = new java.util.ArrayList<>(
                    localDependencies.getOrDefault(source, List.of()));
            values.add(target);
            localDependencies.put(source, values.stream().distinct().sorted().toList());
        }
        Map<String, String> classpathOrigins = new TreeMap<>();
        for (int index = 0; index < request.classpath().size(); index++) {
            var entry = request.classpath().get(index);
            classpathOrigins.put(classpath.get(index), entry.coordinate() + "@sha256:" + entry.sha256());
        }
        Map<String, String> modulePaths = new TreeMap<>();
        Map<String, String> moduleBuildUnits = new TreeMap<>();
        Map<String, List<String>> moduleSourceRoots = new TreeMap<>();
        Map<String, List<String>> crossBuildDependencies = new TreeMap<>();
        for (AuthorityBoundBuildRootSliceRequest.Module module : request.modules()) {
            String canonical = authorityToCanonical.get(module.authorityModuleId());
            modulePaths.put(canonical, module.repositoryPath());
            moduleBuildUnits.put(canonical, unitId);
            moduleSourceRoots.put(canonical, module.sourceRoots());
            crossBuildDependencies.put(canonical, List.of());
        }
        SemanticBuildMetadata metadata = new SemanticBuildMetadata(expectedSystem,
                request.buildToolVersion(), request.languageLevel(), classpath, buildModelHash,
                classpathHash, classpathHash, classpath.size(), classpath.size(),
                moduleOwnership, sourceOwnership, Map.of("sealed-classpath", unitId),
                localDependencies, moduleClasspaths, moduleLanguageLevels, classpathOrigins,
                modulePaths, moduleBuildUnits, moduleSourceRoots, crossBuildDependencies);
        SemanticProjectIntake intake = new SemanticProjectIntake(snapshot, sourceInventory, scopeLedger,
                metadata, new ProjectModel(List.of(unit), Set.of()), sources);
        return new AuthorityBoundBuildRootSliceExecution(intake, authorityToCanonical,
                request.buildRoot(), observedSemanticKey);
    }

    public static String semanticKey(AuthorityBoundBuildRootSliceRequest request) {
        StringBuilder rows = new StringBuilder();
        rows.append(request.buildSystem()).append('\t').append(request.buildRoot()).append('\t')
                .append(request.buildToolVersion()).append('\t').append(request.languageLevel())
                .append('\n');
        request.descriptors().forEach(value -> rows.append("D\t").append(value.path()).append('\t')
                .append(value.bytes()).append('\t').append(value.sha256()).append('\n'));
        request.modules().forEach(value -> {
            int effectiveLanguageLevel = value.languageLevel() == 0
                    ? request.languageLevel() : value.languageLevel();
            List<Integer> effectiveClasspathOrdinals = value.languageLevel() == 0
                    && value.classpathOrdinals().isEmpty()
                    ? request.classpath().stream().map(
                            AuthorityBoundBuildRootSliceRequest.ClasspathEntry::ordinal).toList()
                    : value.classpathOrdinals();
            rows.append("M\t")
                .append(value.authorityModuleId()).append('\t').append(value.repositoryPath())
                .append('\t').append(value.serviceId()).append('\t')
                .append(String.join(",", value.sourceRoots())).append('\t')
                .append(effectiveLanguageLevel).append('\t')
                .append(effectiveClasspathOrdinals.stream().map(String::valueOf)
                        .collect(java.util.stream.Collectors.joining(","))).append('\n');
        });
        request.sources().forEach(value -> rows.append("S\t").append(value.path()).append('\t')
                .append(value.authorityModuleId()).append('\t').append(value.bytes()).append('\t')
                .append(value.sha256()).append('\t').append(value.provenance()).append('\n'));
        request.classpath().forEach(value -> rows.append("C\t").append(value.ordinal()).append('\t')
                .append(value.relativePath()).append('\t').append(value.bytes()).append('\t')
                .append(value.sha256()).append('\t').append(value.coordinate()).append('\n'));
        request.sameBuildDependencies().forEach(value -> rows.append("L\t")
                .append(value.sourceAuthorityModuleId()).append('\t')
                .append(value.targetAuthorityModuleId()).append('\n'));
        if (request.externalDependencyContext() != null)
            rows.append("E\t").append(request.externalDependencyContext().canonical()).append('\n');
        return Hashing.sha256Hex(rows.toString());
    }

    private static String classpathHash(
            List<AuthorityBoundBuildRootSliceRequest.ClasspathEntry> entries) {
        StringBuilder rows = new StringBuilder();
        entries.forEach(value -> rows.append(value.ordinal()).append('\t')
                .append(value.relativePath()).append('\t').append(value.bytes()).append('\t')
                .append(value.sha256()).append('\t').append(value.coordinate()).append('\n'));
        return Hashing.sha256Hex(rows.toString());
    }

    private static void verifyDescriptors(AuthorityBoundBuildRootSliceRequest request)
            throws IOException {
        for (AuthorityBoundBuildRootSliceRequest.SealedFile descriptor : request.descriptors()) {
            Path file = resolveInside(request.repositoryPath(), descriptor.path(), "descriptor");
            if (!Files.isRegularFile(file) || Files.size(file) != descriptor.bytes()
                    || !Hashing.sha256HexOfFile(file).equals(descriptor.sha256())) {
                throw new IllegalArgumentException("Sealed descriptor differs: " + descriptor.path());
            }
        }
    }

    private static void verifyClasspath(AuthorityBoundBuildRootSliceRequest request)
            throws IOException {
        for (AuthorityBoundBuildRootSliceRequest.ClasspathEntry entry : request.classpath()) {
            Path file = resolveInside(request.classpathRoot(), entry.relativePath(), "classpath entry");
            if (!Files.isRegularFile(file) || Files.size(file) != entry.bytes()
                    || !Hashing.sha256HexOfFile(file).equals(entry.sha256())) {
                throw new IllegalArgumentException("Sealed classpath entry differs: "
                        + request.buildRoot() + " -> " + entry.relativePath());
            }
            String normalized = file.toString().replace('\\', '/');
            if (file.startsWith(request.repositoryPath())
                    && (normalized.contains("/target/classes")
                    || normalized.contains("/build/classes"))) {
                throw new IllegalArgumentException("Repository build output entered the classpath");
            }
        }
    }

    private static Path resolveInside(Path root, String relative, String label) {
        String safe = IntakePaths.requireRelative(relative, label);
        Path path = root.resolve(safe.replace('/', java.io.File.separatorChar)).normalize();
        if (!path.startsWith(root)) throw new IllegalArgumentException(label + " escapes its root");
        return path;
    }

    private static void requireEqual(String expected, String actual, String label) {
        if (!expected.equals(actual)) {
            throw new IllegalArgumentException(label + " differs: expected " + expected
                    + " but was " + actual);
        }
    }
}
