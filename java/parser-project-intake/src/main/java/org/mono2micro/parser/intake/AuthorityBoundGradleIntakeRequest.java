package org.mono2micro.parser.intake;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/** Exact sealed inputs needed by the deliberately narrow Stage 8 Gradle adapter. */
public record AuthorityBoundGradleIntakeRequest(
        Path repositoryPath,
        String repositoryKey,
        String expectedCommit,
        String expectedGitTree,
        SourceScope sourceScope,
        long timeoutMillis,
        String gradleVersion,
        int languageLevel,
        Path gradleUserHome,
        List<String> descriptorPaths,
        Path sourceInventoryFile,
        String sourceInventoryFileSha256,
        Path serviceInventoryFile,
        String serviceInventoryFileSha256,
        Path directDependenciesFile,
        String directDependenciesFileSha256,
        Path transitiveDependenciesFile,
        String transitiveDependenciesFileSha256,
        Path toolchainManifestFile,
        String toolchainManifestFileSha256,
        String generatedSourcePolicy) {

    public AuthorityBoundGradleIntakeRequest {
        repositoryPath = requiredDirectory(repositoryPath, "repositoryPath");
        repositoryKey = IntakeText.requireText(repositoryKey, "repositoryKey");
        expectedCommit = IntakeText.requireText(expectedCommit, "expectedCommit");
        if (!expectedCommit.matches("[0-9a-f]{40}")) {
            throw new IllegalArgumentException("expectedCommit must be a full lowercase Git commit");
        }
        expectedGitTree = IntakeText.requireText(expectedGitTree, "expectedGitTree");
        if (!expectedGitTree.matches("[0-9a-f]{40}")) {
            throw new IllegalArgumentException("expectedGitTree must be a full lowercase Git tree");
        }
        Objects.requireNonNull(sourceScope, "sourceScope");
        if (timeoutMillis < 1) throw new IllegalArgumentException("timeoutMillis must be positive");
        gradleVersion = IntakeText.requireText(gradleVersion, "gradleVersion");
        if (!gradleVersion.matches("[0-9]+(?:\\.[0-9]+)+")) {
            throw new IllegalArgumentException("gradleVersion is invalid");
        }
        if (languageLevel < 8 || languageLevel > 21) {
            throw new IllegalArgumentException("languageLevel must be 8..21");
        }
        gradleUserHome = requiredDirectory(gradleUserHome, "gradleUserHome");
        descriptorPaths = Objects.requireNonNull(descriptorPaths, "descriptorPaths").stream()
                .map(value -> IntakePaths.requireRelative(value, "Gradle descriptor")).distinct().sorted()
                .toList();
        String buildRoot = buildRoot(descriptorPaths);
        String prefix = ".".equals(buildRoot) ? "" : buildRoot + "/";
        if (!descriptorPaths.contains(prefix + "build.gradle")) {
            throw new IllegalArgumentException("Gradle build-root descriptor is absent: " + buildRoot);
        }
        List<String> settings = descriptorPaths.stream()
                .filter(path -> path.endsWith("settings.gradle")).toList();
        if (settings.size() > 1 || (!settings.isEmpty()
                && !settings.get(0).equals(prefix + "settings.gradle"))) {
            throw new IllegalArgumentException("Gradle settings descriptor is outside the build root");
        }
        sourceInventoryFile = requiredFile(sourceInventoryFile, "sourceInventoryFile");
        sourceInventoryFileSha256 = IntakeText.requireSha256(
                sourceInventoryFileSha256, "sourceInventoryFileSha256");
        serviceInventoryFile = requiredFile(serviceInventoryFile, "serviceInventoryFile");
        serviceInventoryFileSha256 = IntakeText.requireSha256(
                serviceInventoryFileSha256, "serviceInventoryFileSha256");
        directDependenciesFile = requiredFile(directDependenciesFile, "directDependenciesFile");
        directDependenciesFileSha256 = IntakeText.requireSha256(
                directDependenciesFileSha256, "directDependenciesFileSha256");
        transitiveDependenciesFile = requiredFile(
                transitiveDependenciesFile, "transitiveDependenciesFile");
        transitiveDependenciesFileSha256 = IntakeText.requireSha256(
                transitiveDependenciesFileSha256, "transitiveDependenciesFileSha256");
        toolchainManifestFile = requiredFile(toolchainManifestFile, "toolchainManifestFile");
        toolchainManifestFileSha256 = IntakeText.requireSha256(
                toolchainManifestFileSha256, "toolchainManifestFileSha256");
        generatedSourcePolicy = IntakeText.requireText(generatedSourcePolicy, "generatedSourcePolicy");
    }

    /** Repository-relative root owned by this independently wrapped Gradle build. */
    public String buildRoot() { return buildRoot(descriptorPaths); }

    static String buildRoot(List<String> descriptors) {
        List<String> wrappers = descriptors.stream()
                .filter(path -> path.endsWith("gradle/wrapper/gradle-wrapper.properties")).toList();
        List<String> jars = descriptors.stream()
                .filter(path -> path.endsWith("gradle/wrapper/gradle-wrapper.jar")).toList();
        if (wrappers.size() != 1 || jars.size() != 1) {
            throw new IllegalArgumentException("Exactly one Gradle wrapper is required per build root");
        }
        String suffix = "gradle/wrapper/gradle-wrapper.properties";
        String root = wrappers.get(0).substring(0, wrappers.get(0).length() - suffix.length());
        if (root.endsWith("/")) root = root.substring(0, root.length() - 1);
        if (root.isEmpty()) root = ".";
        String prefix = ".".equals(root) ? "" : root + "/";
        if (!jars.get(0).equals(prefix + "gradle/wrapper/gradle-wrapper.jar")) {
            throw new IllegalArgumentException("Gradle wrapper files do not share one build root");
        }
        return ".".equals(root) ? root : IntakePaths.requireRelative(root, "Gradle build root");
    }

    private static Path requiredDirectory(Path value, String name) {
        Path path = Objects.requireNonNull(value, name).toAbsolutePath().normalize();
        if (!Files.isDirectory(path)) throw new IllegalArgumentException(name + " is not a directory: " + path);
        return path;
    }

    private static Path requiredFile(Path value, String name) {
        Path path = Objects.requireNonNull(value, name).toAbsolutePath().normalize();
        if (!Files.isRegularFile(path)) throw new IllegalArgumentException(name + " is not a file: " + path);
        return path;
    }
}
