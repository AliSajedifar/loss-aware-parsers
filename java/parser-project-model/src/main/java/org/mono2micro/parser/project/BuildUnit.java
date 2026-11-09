package org.mono2micro.parser.project;

import java.util.List;
import java.util.Objects;
import org.mono2micro.parser.repository.BuildSystem;

public record BuildUnit(String id, String path, BuildSystem buildSystem, int languageLevel,
                        List<SourceRoot> sourceRoots, ResolutionEnvironment environment,
                        List<String> dependencyEdges, List<String> diagnosticIds) {
    public BuildUnit(String id, String path, BuildSystem buildSystem, int languageLevel,
                     List<SourceRoot> sourceRoots, ResolutionEnvironment environment) {
        this(id, path, buildSystem, languageLevel, sourceRoots, environment, List.of(), List.of());
    }

    public BuildUnit {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("id is required");
        if (path == null || path.isBlank()) throw new IllegalArgumentException("path is required");
        Objects.requireNonNull(buildSystem, "buildSystem");
        if (languageLevel < 8 || languageLevel > 21) throw new IllegalArgumentException("Unsupported language level");
        sourceRoots = sourceRoots.stream().sorted().toList();
        Objects.requireNonNull(environment, "environment");
        dependencyEdges = dependencyEdges.stream().map(value -> requireText(value, "dependencyEdge"))
                .distinct().sorted().toList();
        diagnosticIds = diagnosticIds.stream().map(value -> requireText(value, "diagnosticId"))
                .distinct().sorted().toList();
        if (environment.completeness() != Completeness.COMPLETE && diagnosticIds.isEmpty()) {
            throw new IllegalArgumentException("Incomplete/failed BuildUnit requires an attributable diagnostic");
        }
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
        return value;
    }
}
