package org.mono2micro.parser.intake;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.mono2micro.parser.repository.BuildSystem;

/** Exact build-tool-neutral input for one independently sealed real build root. */
public record AuthorityBoundBuildRootSliceRequest(
        Path repositoryPath,
        String repositoryKey,
        String expectedCommit,
        String expectedGitTree,
        String buildRoot,
        BuildSystem buildSystem,
        String buildToolVersion,
        int languageLevel,
        List<SealedFile> descriptors,
        List<Module> modules,
        List<SealedSource> sources,
        Path classpathRoot,
        List<ClasspathEntry> classpath,
        List<ModuleDependency> sameBuildDependencies,
        String generatedSourcePolicy,
        String semanticKey,
        ExternalDependencyContext externalDependencyContext) {

    public static final String GENERATED_SOURCE_POLICY = "NO_GENERATED_JAVA_ADMITTED";

    public AuthorityBoundBuildRootSliceRequest {
        repositoryPath = requiredDirectory(repositoryPath, "repositoryPath");
        repositoryKey = IntakeText.requireText(repositoryKey, "repositoryKey");
        expectedCommit = requireGitId(expectedCommit, "expectedCommit");
        expectedGitTree = requireGitId(expectedGitTree, "expectedGitTree");
        buildRoot = normalizeRoot(buildRoot);
        Objects.requireNonNull(buildSystem, "buildSystem");
        if (buildSystem != BuildSystem.MAVEN && buildSystem != BuildSystem.GRADLE) {
            throw new IllegalArgumentException("A build-root slice must be Maven or Gradle");
        }
        buildToolVersion = IntakeText.requireText(buildToolVersion, "buildToolVersion");
        if (languageLevel < 8 || languageLevel > 21) {
            throw new IllegalArgumentException("languageLevel must be 8..21");
        }
        descriptors = Objects.requireNonNull(descriptors, "descriptors").stream()
                .distinct().sorted().toList();
        if (descriptors.isEmpty()) {
            throw new IllegalArgumentException("Every build root requires a sealed descriptor");
        }
        modules = Objects.requireNonNull(modules, "modules").stream().distinct().sorted().toList();
        if (modules.isEmpty()) {
            throw new IllegalArgumentException("Every build root requires an authority module");
        }
        sources = Objects.requireNonNull(sources, "sources").stream().distinct().sorted().toList();
        classpathRoot = requiredDirectory(classpathRoot, "classpathRoot");
        classpath = Objects.requireNonNull(classpath, "classpath").stream().sorted().toList();
        sameBuildDependencies = Objects.requireNonNull(
                sameBuildDependencies, "sameBuildDependencies").stream()
                .distinct().sorted().toList();
        Set<String> moduleIds = modules.stream().map(Module::authorityModuleId)
                .collect(java.util.stream.Collectors.toSet());
        if (externalDependencyContext != null) {
            externalDependencyContext.validate(modules, classpath);
        }
        for (ModuleDependency dependency : sameBuildDependencies) {
            if (!moduleIds.contains(dependency.sourceAuthorityModuleId())
                    || !moduleIds.contains(dependency.targetAuthorityModuleId())) {
                throw new IllegalArgumentException(
                        "Same-build dependency refers outside its build root");
            }
        }
        for (int index = 0; index < classpath.size(); index++) {
            if (classpath.get(index).ordinal() != index) {
                throw new IllegalArgumentException("Classpath ordinals are not contiguous: " + buildRoot);
            }
        }
        for (Module module : modules) for (int ordinal : module.classpathOrdinals()) {
            if (ordinal >= classpath.size())
                throw new IllegalArgumentException("Module classpath ordinal is outside the sealed classpath");
        }
        generatedSourcePolicy = IntakeText.requireText(
                generatedSourcePolicy, "generatedSourcePolicy");
        if (!GENERATED_SOURCE_POLICY.equals(generatedSourcePolicy)) {
            throw new IllegalArgumentException("Generated-source policy differs");
        }
        semanticKey = IntakeText.requireSha256(semanticKey, "semanticKey");

        String prefix = ".".equals(buildRoot) ? "" : buildRoot + "/";
        for (SealedFile descriptor : descriptors) {
            if (!descriptor.path().startsWith(prefix)) {
                throw new IllegalArgumentException(
                        "Descriptor is outside its build root: " + descriptor.path());
            }
        }
        for (Module module : modules) {
            if (!(module.repositoryPath().equals(buildRoot)
                    || ".".equals(buildRoot)
                    || module.repositoryPath().startsWith(prefix))) {
                throw new IllegalArgumentException(
                        "Module is outside its build root: " + module.repositoryPath());
            }
        }
        for (SealedSource source : sources) {
            if (!source.path().startsWith(prefix)
                    || modules.stream().noneMatch(module ->
                            module.authorityModuleId().equals(source.authorityModuleId())
                                    && module.sourceRoots().stream().anyMatch(root ->
                                    sourceWithinRoot(source.path(), root)))) {
                throw new IllegalArgumentException(
                        "Source is outside the exact production ownership boundary: " + source.path());
            }
        }
    }

    /** Source-compatible constructor for authorities with no declared same-build edges. */
    public AuthorityBoundBuildRootSliceRequest(
            Path repositoryPath, String repositoryKey, String expectedCommit,
            String expectedGitTree, String buildRoot, BuildSystem buildSystem,
            String buildToolVersion, int languageLevel, List<SealedFile> descriptors,
            List<Module> modules, List<SealedSource> sources, Path classpathRoot,
            List<ClasspathEntry> classpath, String generatedSourcePolicy, String semanticKey) {
        this(repositoryPath, repositoryKey, expectedCommit, expectedGitTree, buildRoot,
                buildSystem, buildToolVersion, languageLevel, descriptors, modules, sources,
                classpathRoot, classpath, List.of(), generatedSourcePolicy, semanticKey);
    }

    /** Historical authorities remain strict and retain their original semantic key. */
    public AuthorityBoundBuildRootSliceRequest(Path repositoryPath, String repositoryKey,
            String expectedCommit, String expectedGitTree, String buildRoot, BuildSystem buildSystem,
            String buildToolVersion, int languageLevel, List<SealedFile> descriptors,
            List<Module> modules, List<SealedSource> sources, Path classpathRoot,
            List<ClasspathEntry> classpath, List<ModuleDependency> sameBuildDependencies,
            String generatedSourcePolicy, String semanticKey) {
        this(repositoryPath, repositoryKey, expectedCommit, expectedGitTree, buildRoot, buildSystem,
                buildToolVersion, languageLevel, descriptors, modules, sources, classpathRoot,
                classpath, sameBuildDependencies, generatedSourcePolicy, semanticKey, null);
    }

    public record SealedFile(String path, long bytes, String sha256)
            implements Comparable<SealedFile> {
        public SealedFile {
            path = IntakePaths.requireRelative(path, "sealed file path");
            if (bytes < 0) throw new IllegalArgumentException("sealed file bytes must be non-negative");
            sha256 = IntakeText.requireSha256(sha256, "sealed file sha256");
        }
        @Override public int compareTo(SealedFile other) { return path.compareTo(other.path); }
    }

    public record Module(String authorityModuleId, String repositoryPath, String serviceId,
                         List<String> sourceRoots, int languageLevel,
                         List<Integer> classpathOrdinals) implements Comparable<Module> {
        public Module(String authorityModuleId, String repositoryPath, String serviceId,
                      List<String> sourceRoots) {
            this(authorityModuleId, repositoryPath, serviceId, sourceRoots, 0, List.of());
        }
        public Module {
            authorityModuleId = IntakeText.requireText(authorityModuleId, "authorityModuleId");
            repositoryPath = normalizeRoot(repositoryPath);
            serviceId = IntakeText.requireText(serviceId, "serviceId");
            sourceRoots = Objects.requireNonNull(sourceRoots, "sourceRoots").stream()
                    .map(value -> IntakePaths.requireRelative(value, "source root"))
                    .distinct().sorted().toList();
            if (languageLevel != 0 && (languageLevel < 8 || languageLevel > 21))
                throw new IllegalArgumentException("module languageLevel must be 8..21");
            classpathOrdinals = Objects.requireNonNull(classpathOrdinals, "classpathOrdinals").stream()
                    .distinct().sorted().toList();
            if (classpathOrdinals.stream().anyMatch(value -> value == null || value < 0))
                throw new IllegalArgumentException("module classpath ordinals must be non-negative");
        }
        @Override public int compareTo(Module other) {
            return authorityModuleId.compareTo(other.authorityModuleId);
        }
    }

    public record SealedSource(String path, String authorityModuleId, long bytes, String sha256,
                               String provenance)
            implements Comparable<SealedSource> {
        public static final String AUTHORITY_DECLARED_PRODUCTION = "AUTHORITY_DECLARED_PRODUCTION";
        public SealedSource(String path, String authorityModuleId, long bytes, String sha256) {
            this(path, authorityModuleId, bytes, sha256, AUTHORITY_DECLARED_PRODUCTION);
        }
        public SealedSource {
            path = IntakePaths.requireRelative(path, "source path");
            authorityModuleId = IntakeText.requireText(authorityModuleId, "authorityModuleId");
            if (bytes < 0) throw new IllegalArgumentException("source bytes must be non-negative");
            sha256 = IntakeText.requireSha256(sha256, "source sha256");
            provenance = IntakeText.requireText(provenance, "source provenance");
            if (!AUTHORITY_DECLARED_PRODUCTION.equals(provenance))
                throw new IllegalArgumentException("Generated or unknown source provenance is not admitted: " + path);
        }
        @Override public int compareTo(SealedSource other) { return path.compareTo(other.path); }
    }

    public record ClasspathEntry(int ordinal, String relativePath, long bytes, String sha256,
                                 String coordinate)
            implements Comparable<ClasspathEntry> {
        public ClasspathEntry(int ordinal, String relativePath, long bytes, String sha256) {
            this(ordinal, relativePath, bytes, sha256, "content:sha256:" + sha256);
        }
        public ClasspathEntry {
            if (ordinal < 0) throw new IllegalArgumentException("classpath ordinal must be non-negative");
            relativePath = IntakePaths.requireRelative(relativePath, "classpath relative path");
            if (bytes < 0) throw new IllegalArgumentException("classpath bytes must be non-negative");
            sha256 = IntakeText.requireSha256(sha256, "classpath sha256");
            coordinate = IntakeText.requireText(coordinate, "classpath coordinate");
        }
        @Override public int compareTo(ClasspathEntry other) {
            int compared = Integer.compare(ordinal, other.ordinal);
            return compared != 0 ? compared : relativePath.compareTo(other.relativePath);
        }
    }

    public record ModuleDependency(String sourceAuthorityModuleId,
                                   String targetAuthorityModuleId)
            implements Comparable<ModuleDependency> {
        public ModuleDependency {
            sourceAuthorityModuleId = IntakeText.requireText(
                    sourceAuthorityModuleId, "sourceAuthorityModuleId");
            targetAuthorityModuleId = IntakeText.requireText(
                    targetAuthorityModuleId, "targetAuthorityModuleId");
            if (sourceAuthorityModuleId.equals(targetAuthorityModuleId)) {
                throw new IllegalArgumentException("Same-build dependency cannot target itself");
            }
        }
        @Override public int compareTo(ModuleDependency other) {
            int compared = sourceAuthorityModuleId.compareTo(other.sourceAuthorityModuleId);
            return compared != 0 ? compared
                    : targetAuthorityModuleId.compareTo(other.targetAuthorityModuleId);
        }
    }

    private static String normalizeRoot(String value) {
        String text = IntakeText.requireText(value, "build root");
        return ".".equals(text) ? text : IntakePaths.requireRelative(text, "build root");
    }

    private static boolean sourceWithinRoot(String path, String root) {
        return root.equals(".") || path.equals(root) || path.startsWith(root + "/");
    }

    private static String requireGitId(String value, String label) {
        String text = IntakeText.requireText(value, label);
        if (!text.matches("[0-9a-f]{40}")) {
            throw new IllegalArgumentException(label + " must be a full lowercase Git ID");
        }
        return text;
    }

    private static Path requiredDirectory(Path value, String label) {
        Path path = Objects.requireNonNull(value, label).toAbsolutePath().normalize();
        if (!Files.isDirectory(path)) {
            throw new IllegalArgumentException(label + " is not a directory: " + path);
        }
        return path;
    }
}
