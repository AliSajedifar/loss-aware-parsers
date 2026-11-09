package org.mono2micro.parser.intake;

import java.util.List;
import java.util.Objects;

/** Exact authority-owned Maven module, reactor visibility, and compile classpath. */
public record AuthorityBoundMavenModule(
        String authorityModuleId, String repositoryPath, String serviceId,
        String productionJavaRoot, List<String> reactorDependencies,
        List<AuthorityBoundMavenClasspathEntry> compileClasspath,
        String compileClasspathManifestSha256) implements Comparable<AuthorityBoundMavenModule> {

    public AuthorityBoundMavenModule {
        authorityModuleId = IntakeText.requireText(authorityModuleId, "authorityModuleId");
        repositoryPath = IntakePaths.requireRelative(repositoryPath, "repositoryPath");
        serviceId = IntakeText.requireText(serviceId, "serviceId");
        productionJavaRoot = IntakePaths.requireRelative(productionJavaRoot, "productionJavaRoot");
        if (!productionJavaRoot.equals(repositoryPath + "/src/main/java")) {
            throw new IllegalArgumentException("Maven module/source-root boundary differs: " + repositoryPath);
        }
        String selfModule = authorityModuleId;
        reactorDependencies = Objects.requireNonNull(reactorDependencies, "reactorDependencies")
                .stream().map(value -> IntakeText.requireText(value, "reactor dependency"))
                .filter(value -> !value.equals(selfModule)).distinct().sorted().toList();
        compileClasspath = Objects.requireNonNull(compileClasspath, "compileClasspath")
                .stream().sorted().toList();
        for (int index = 0; index < compileClasspath.size(); index++) {
            if (compileClasspath.get(index).ordinal() != index) {
                throw new IllegalArgumentException(
                        "Maven module classpath ordinals are not contiguous: " + repositoryPath);
            }
        }
        compileClasspathManifestSha256 = IntakeText.requireSha256(
                compileClasspathManifestSha256, "compileClasspathManifestSha256");
        if (!AuthorityBoundMavenClasspathEntry.manifestSha256(compileClasspath)
                .equals(compileClasspathManifestSha256)) {
            throw new IllegalArgumentException(
                    "Maven module classpath manifest differs: " + repositoryPath);
        }
    }

    @Override public int compareTo(AuthorityBoundMavenModule other) {
        return repositoryPath.compareTo(other.repositoryPath);
    }
}
