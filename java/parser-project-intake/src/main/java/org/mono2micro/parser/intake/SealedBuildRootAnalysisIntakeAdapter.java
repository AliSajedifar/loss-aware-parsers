package org.mono2micro.parser.intake;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.mono2micro.parser.repository.BuildSystem;
import org.mono2micro.parser.scope.SourceRole;

/** Context-checked bridge to the existing sealed Maven/Gradle semantic intake implementations. */
public final class SealedBuildRootAnalysisIntakeAdapter {
    public SemanticProjectIntake inspect(AuthorityBoundBuildRootSliceRequest slice,
            Path checkout, String repositoryKey, String commit, String tree,
            String descriptor, BuildSystem system, SourceScope scope) throws IOException {
        validateContext(slice, checkout, repositoryKey, commit, tree, descriptor, system, scope);
        return switch (system) {
            case MAVEN -> new AuthorityBoundMavenIntake().inspect(slice).intake();
            case GRADLE -> new AuthorityBoundGradleIntake().inspect(slice).intake();
            default -> throw new IllegalArgumentException("Unsupported sealed build kind");
        };
    }

    static void validateContext(AuthorityBoundBuildRootSliceRequest slice,
            Path checkout, String repositoryKey, String commit, String tree,
            String descriptor, BuildSystem system, SourceScope scope) {
        if (!slice.repositoryPath().equals(checkout.toAbsolutePath().normalize())
                || !slice.repositoryKey().equals(repositoryKey) || !slice.expectedCommit().equals(commit)
                || !slice.expectedGitTree().equals(tree))
            throw new IllegalArgumentException("Sealed build slice differs from subject identity");
        if (slice.buildSystem() != system || (system != BuildSystem.MAVEN && system != BuildSystem.GRADLE))
            throw new IllegalArgumentException("Sealed build slice reached the wrong build kind");
        Path descriptorPath = Path.of(IntakePaths.requireRelative(descriptor, "descriptor"));
        String root = descriptorPath.getParent() == null ? "." : descriptorPath.getParent().toString().replace('\\', '/');
        String name = descriptorPath.getFileName().toString();
        if (!slice.buildRoot().equals(root) || slice.descriptors().stream().noneMatch(d -> d.path().equals(descriptor))
                || (system == BuildSystem.MAVEN && !name.equals("pom.xml"))
                || (system == BuildSystem.GRADLE && !List.of("settings.gradle", "settings.gradle.kts").contains(name)))
            throw new IllegalArgumentException("Sealed build slice has the wrong descriptor root");
        List<String> roots = slice.modules().stream().flatMap(m -> m.sourceRoots().stream()).distinct().sorted().toList();
        if (!scope.excludedPaths().isEmpty() || !scope.encoding().equals("UTF-8")
                || scope.includedRoots().stream().anyMatch(r -> r.role() != SourceRole.PRODUCTION)
                || !roots.equals(scope.includedRoots().stream().map(SourceRootSpec::path).sorted().toList()))
            throw new IllegalArgumentException("Sealed build slice differs from authority source scope");
    }
}
