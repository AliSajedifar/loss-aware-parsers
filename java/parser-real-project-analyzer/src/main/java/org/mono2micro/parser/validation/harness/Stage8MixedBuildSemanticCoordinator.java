package org.mono2micro.parser.validation.harness;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.mono2micro.parser.intake.AuthorityBoundBuildRootSliceExecution;
import org.mono2micro.parser.intake.AuthorityBoundGradleIntake;
import org.mono2micro.parser.intake.AuthorityBoundMavenIntake;
import org.mono2micro.parser.intake.SemanticProjectIntake;
import org.mono2micro.parser.intake.SemanticProjectIntakes;
import org.mono2micro.parser.repository.BuildSystem;

/** Real production coordinator for all authority-admitted Maven and Gradle build roots. */
public final class Stage8MixedBuildSemanticCoordinator {
    private final AuthorityBoundMavenIntake maven;
    private final AuthorityBoundGradleIntake gradle;

    public Stage8MixedBuildSemanticCoordinator() {
        this(new AuthorityBoundMavenIntake(), new AuthorityBoundGradleIntake());
    }

    Stage8MixedBuildSemanticCoordinator(AuthorityBoundMavenIntake maven,
                                        AuthorityBoundGradleIntake gradle) {
        this.maven = maven;
        this.gradle = gradle;
    }

    public Execution prepare(Stage8SubjectAuthorityComposite subject) throws Exception {
        if (subject == null) throw new IllegalArgumentException("Subject composite is required");
        List<AuthorityBoundBuildRootSliceExecution> slices = new ArrayList<>();
        Map<String, String> authorityToCanonical = new TreeMap<>();
        Map<String, List<String>> exactModuleClasspaths = new TreeMap<>();
        Map<String, String> moduleBuildUnits = new TreeMap<>();
        int mavenRoots = 0;
        int gradleRoots = 0;
        for (Stage8SubjectAuthorityComposite.BuildRoot root : subject.buildRoots()) {
            AuthorityBoundBuildRootSliceExecution slice;
            if (root.system() == BuildSystem.MAVEN) {
                mavenRoots++;
                slice = maven.inspect(root.request());
            } else if (root.system() == BuildSystem.GRADLE) {
                gradleRoots++;
                slice = gradle.inspect(root.request());
            } else {
                throw new IllegalArgumentException("Unsupported authority build system");
            }
            if (!root.path().equals(slice.buildRoot())
                    || !root.request().semanticKey().equals(slice.semanticKey())) {
                throw new IllegalArgumentException("Build-root semantic identity differs: " + root.path());
            }
            slice.authorityToCanonicalModuleIds().forEach((key, value) -> {
                if (authorityToCanonical.putIfAbsent(key, value) != null) {
                    throw new IllegalArgumentException("Duplicate authority module ID: " + key);
                }
                moduleBuildUnits.put(value, slice.intake().projectModel().buildUnits().getFirst().id());
            });
            slice.intake().buildMetadata().moduleClasspaths().forEach((key, value) -> {
                if (exactModuleClasspaths.putIfAbsent(key, value) != null) {
                    throw new IllegalArgumentException("Duplicate canonical module ID: " + key);
                }
            });
            slices.add(slice);
        }
        if (slices.isEmpty()) {
            throw new IllegalArgumentException("At least one real authority build root is required");
        }
        List<SemanticProjectIntakes.DeclaredCrossBuildDependency> declared =
                subject.crossBuildDependencies().stream().map(value -> {
                    String source = authorityToCanonical.get(value.sourceAuthorityModuleId());
                    String target = authorityToCanonical.get(value.targetAuthorityModuleId());
                    if (source == null || target == null) {
                        throw new IllegalArgumentException("Declared cross-build module is absent");
                    }
                    return new SemanticProjectIntakes.DeclaredCrossBuildDependency(source, target);
                }).toList();
        SemanticProjectIntake combined = slices.size() == 1
                ? onlyWithoutCrossBuild(slices.getFirst(), declared)
                : SemanticProjectIntakes.merge(
                slices.stream().map(AuthorityBoundBuildRootSliceExecution::intake).toList(), declared);
        BuildSystem expectedSystem = mavenRoots > 0 && gradleRoots > 0
                ? BuildSystem.MIXED : (mavenRoots > 0 ? BuildSystem.MAVEN : BuildSystem.GRADLE);
        if (combined.buildMetadata().buildSystem() != expectedSystem
                || combined.projectModel().buildUnits().size() != slices.size()
                || !combined.buildMetadata().moduleClasspaths().equals(exactModuleClasspaths)) {
            throw new IllegalArgumentException(
                    "Mixed-build composition lost a root or injected a repository-wide classpath");
        }
        for (Stage8SubjectAuthorityComposite.ServiceOwnership service : subject.services().values()) {
            String canonical = authorityToCanonical.get(service.authorityModuleId());
            if (canonical == null || !service.serviceId().equals(
                    combined.buildMetadata().moduleOwnership().get(canonical))) {
                throw new IllegalArgumentException("Service ownership differs: " + service.serviceId());
            }
        }
        Map<String, List<String>> dependencies = combined.buildMetadata().moduleDependencies();
        long admittedCross = declared.stream().filter(value -> dependencies
                .getOrDefault(value.sourceModuleId(), List.of()).contains(value.targetModuleId())).count();
        long observedCross = dependencies.entrySet().stream().flatMap(entry -> entry.getValue().stream()
                .filter(target -> !moduleBuildUnits.getOrDefault(entry.getKey(), "").equals(
                        moduleBuildUnits.get(target))).map(target -> target)).count();
        if (admittedCross != declared.size() || observedCross != declared.size()) {
            throw new IllegalArgumentException("Undeclared cross-build visibility was admitted");
        }
        return new Execution(combined, List.copyOf(slices), Map.copyOf(authorityToCanonical),
                mavenRoots, gradleRoots, declared.size(), "PASS");
    }

    private static SemanticProjectIntake onlyWithoutCrossBuild(
            AuthorityBoundBuildRootSliceExecution slice,
            List<SemanticProjectIntakes.DeclaredCrossBuildDependency> declared) {
        if (!declared.isEmpty()) {
            throw new IllegalArgumentException("A single build root cannot declare cross-build visibility");
        }
        return slice.intake();
    }

    public record Execution(SemanticProjectIntake intake,
                            List<AuthorityBoundBuildRootSliceExecution> rootExecutions,
                            Map<String, String> authorityToCanonicalModuleIds,
                            int mavenRootCount, int gradleRootCount,
                            int declaredCrossBuildDependencyCount, String status) { }
}
