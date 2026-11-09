package org.mono2micro.parser.repository;

import java.util.List;
import java.util.Objects;
import org.mono2micro.parser.scope.ScopeRule;

public record DiscoveredBuildUnit(String path, BuildSystem buildSystem, List<String> descriptors,
                                  List<String> sourceRoots) {
    public DiscoveredBuildUnit {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(buildSystem, "buildSystem");
        descriptors = List.copyOf(descriptors);
        sourceRoots = List.copyOf(sourceRoots);
    }
}
