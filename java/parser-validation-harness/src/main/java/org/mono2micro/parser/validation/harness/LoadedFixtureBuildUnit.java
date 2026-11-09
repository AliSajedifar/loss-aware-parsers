package org.mono2micro.parser.validation.harness;

import java.util.List;
import java.util.Objects;
import org.mono2micro.parser.repository.BuildSystem;

/**
 * One build unit of a fixture: its own path, build system, source roots, semantic environment and
 * source files. Units are ordered by declared path so iteration never depends on filesystem
 * enumeration, and identity is derived per unit so two units may legitimately declare the same FQN.
 */
public record LoadedFixtureBuildUnit(String path, BuildSystem buildSystem, List<String> sourceRoots,
                                     BuildUnitParticipation participation,
                                     org.mono2micro.parser.project.Completeness completeness,
                                     List<String> dependencyEdges, List<LoadedFixtureFile> files)
        implements Comparable<LoadedFixtureBuildUnit> {
    public LoadedFixtureBuildUnit {
        if (path == null || path.isBlank()) throw new IllegalArgumentException("build unit path is required");
        Objects.requireNonNull(buildSystem, "buildSystem");
        Objects.requireNonNull(participation, "participation");
        Objects.requireNonNull(completeness, "completeness");
        sourceRoots = sourceRoots.stream().distinct().sorted().toList();
        if (sourceRoots.isEmpty()) throw new IllegalArgumentException("build unit " + path + " declares no source root");
        dependencyEdges = dependencyEdges.stream().distinct().sorted().toList();
        files = files.stream().sorted().toList();
    }

    @Override public int compareTo(LoadedFixtureBuildUnit other) { return path.compareTo(other.path); }
}
