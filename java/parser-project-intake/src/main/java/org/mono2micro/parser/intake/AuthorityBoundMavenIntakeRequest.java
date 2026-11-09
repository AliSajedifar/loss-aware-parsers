package org.mono2micro.parser.intake;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/** Exact sealed inputs for the non-mutating Stage 8 Maven semantic intake. */
public record AuthorityBoundMavenIntakeRequest(
        Path repositoryPath,
        String repositoryKey,
        String expectedCommit,
        String expectedGitTree,
        SourceScope sourceScope,
        long timeoutMillis,
        String mavenVersion,
        int languageLevel,
        Path mavenExecutable,
        String mavenExecutableSha256,
        Path mavenDistributionZip,
        String mavenDistributionSha256,
        Path javaHome,
        String javaVersion,
        String javaExecutableSha256,
        String javacExecutableSha256,
        String javaReleaseFileSha256,
        Path dependencyCache,
        List<String> descriptorPaths,
        CanonicalFileManifestBinding repositoryManifest,
        CanonicalFileManifestBinding productionJavaManifest,
        CanonicalFileManifestBinding dependencyCacheManifest,
        CanonicalFileManifestBinding transitiveDependencyManifest,
        List<AuthorityBoundMavenClasspathEntry> compileClasspath,
        String compileClasspathManifestSha256,
        List<AuthorityBoundMavenModule> modules,
        String generatedSourcePolicy) {

    public AuthorityBoundMavenIntakeRequest {
        repositoryPath = requiredDirectory(repositoryPath, "repositoryPath");
        repositoryKey = IntakeText.requireText(repositoryKey, "repositoryKey");
        expectedCommit = IntakeText.requireText(expectedCommit, "expectedCommit");
        expectedGitTree = IntakeText.requireText(expectedGitTree, "expectedGitTree");
        if (!expectedCommit.matches("[0-9a-f]{40}") || !expectedGitTree.matches("[0-9a-f]{40}")) {
            throw new IllegalArgumentException("Maven subject commit and tree must be full lowercase Git IDs");
        }
        Objects.requireNonNull(sourceScope, "sourceScope");
        if (timeoutMillis < 1) throw new IllegalArgumentException("timeoutMillis must be positive");
        mavenVersion = IntakeText.requireText(mavenVersion, "mavenVersion");
        if (!mavenVersion.matches("[0-9]+(?:\\.[0-9]+)+")) {
            throw new IllegalArgumentException("mavenVersion is invalid");
        }
        if (languageLevel < 8 || languageLevel > 21) {
            throw new IllegalArgumentException("languageLevel must be 8..21");
        }
        mavenExecutable = requiredFile(mavenExecutable, "mavenExecutable");
        mavenExecutableSha256 = IntakeText.requireSha256(
                mavenExecutableSha256, "mavenExecutableSha256");
        mavenDistributionZip = requiredFile(mavenDistributionZip, "mavenDistributionZip");
        mavenDistributionSha256 = IntakeText.requireSha256(
                mavenDistributionSha256, "mavenDistributionSha256");
        javaHome = requiredDirectory(javaHome, "javaHome");
        javaVersion = IntakeText.requireText(javaVersion, "javaVersion");
        javaExecutableSha256 = IntakeText.requireSha256(
                javaExecutableSha256, "javaExecutableSha256");
        javacExecutableSha256 = IntakeText.requireSha256(
                javacExecutableSha256, "javacExecutableSha256");
        javaReleaseFileSha256 = IntakeText.requireSha256(
                javaReleaseFileSha256, "javaReleaseFileSha256");
        dependencyCache = requiredDirectory(dependencyCache, "dependencyCache");
        descriptorPaths = Objects.requireNonNull(descriptorPaths, "descriptorPaths").stream()
                .map(value -> IntakePaths.requireRelative(value, "Maven descriptor"))
                .distinct().sorted().toList();
        Objects.requireNonNull(repositoryManifest, "repositoryManifest");
        Objects.requireNonNull(productionJavaManifest, "productionJavaManifest");
        Objects.requireNonNull(dependencyCacheManifest, "dependencyCacheManifest");
        Objects.requireNonNull(transitiveDependencyManifest, "transitiveDependencyManifest");
        compileClasspath = Objects.requireNonNull(compileClasspath, "compileClasspath").stream()
                .sorted().toList();
        if (compileClasspath.isEmpty()) throw new IllegalArgumentException("Maven compile classpath is empty");
        for (int index = 0; index < compileClasspath.size(); index++) {
            if (compileClasspath.get(index).ordinal() != index) {
                throw new IllegalArgumentException("Maven compile classpath ordinals are not contiguous");
            }
        }
        compileClasspathManifestSha256 = IntakeText.requireSha256(
                compileClasspathManifestSha256, "compileClasspathManifestSha256");
        modules = Objects.requireNonNull(modules, "modules").stream().distinct().sorted().toList();
        if (modules.isEmpty()) throw new IllegalArgumentException("Maven module inventory is empty");
        String buildRoot = buildRoot(descriptorPaths, modules);
        String rootPom = ".".equals(buildRoot) ? "pom.xml" : buildRoot + "/pom.xml";
        if (!descriptorPaths.contains(rootPom)) {
            throw new IllegalArgumentException("Root Maven descriptor is absent: " + rootPom);
        }
        generatedSourcePolicy = IntakeText.requireText(generatedSourcePolicy, "generatedSourcePolicy");
    }

    /** Repository-relative root owned by this independent Maven build. */
    public String buildRoot() { return buildRoot(descriptorPaths, modules); }

    static String buildRoot(List<String> descriptors,
                            List<AuthorityBoundMavenModule> modules) {
        return descriptors.stream().filter(path -> path.equals("pom.xml") || path.endsWith("/pom.xml"))
                .map(path -> path.equals("pom.xml") ? "."
                        : path.substring(0, path.length() - "/pom.xml".length()))
                .filter(candidate -> modules.stream().allMatch(module ->
                        ".".equals(candidate) || module.repositoryPath().equals(candidate)
                                || module.repositoryPath().startsWith(candidate + "/")))
                .max(java.util.Comparator.comparingInt(String::length))
                .map(path -> ".".equals(path) ? path
                        : IntakePaths.requireRelative(path, "Maven build root"))
                .orElseThrow(() -> new IllegalArgumentException(
                        "No Maven descriptor owns the complete module inventory"));
    }

    private static Path requiredDirectory(Path value, String label) {
        Path path = Objects.requireNonNull(value, label).toAbsolutePath().normalize();
        if (!Files.isDirectory(path)) throw new IllegalArgumentException(label + " is not a directory: " + path);
        return path;
    }

    private static Path requiredFile(Path value, String label) {
        Path path = Objects.requireNonNull(value, label).toAbsolutePath().normalize();
        if (!Files.isRegularFile(path)) throw new IllegalArgumentException(label + " is not a file: " + path);
        return path;
    }
}
