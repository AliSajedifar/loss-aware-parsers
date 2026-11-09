package org.mono2micro.parser.project;

import java.util.Comparator;
import java.util.List;
import java.util.Set;

public record ProjectModel(List<BuildUnit> buildUnits, Set<String> dependencyEdges) {
    public ProjectModel {
        buildUnits = buildUnits.stream().sorted(Comparator.comparing(BuildUnit::id)).toList();
        dependencyEdges = Set.copyOf(dependencyEdges);
        if (buildUnits.stream().map(BuildUnit::id).distinct().count() != buildUnits.size())
            throw new IllegalArgumentException("Duplicate BuildUnit id");
    }
}
