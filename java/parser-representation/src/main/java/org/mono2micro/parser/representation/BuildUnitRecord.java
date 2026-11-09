package org.mono2micro.parser.representation;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public record BuildUnitRecord(
        String id,
        String semanticKey,
        String repositorySnapshotId,
        String buildSystem,
        String modulePath,
        int compilerLevel,
        Map<String, String> compilerOptions,
        List<String> orderedClasspath,
        List<String> orderedModulePath,
        List<String> dependencyEdges,
        String environmentHash,
        String completenessStatus,
        List<String> diagnosticIds,
        List<String> requirementRefs) implements Comparable<BuildUnitRecord> {

    public BuildUnitRecord {
        requireText(id, "id"); requireText(semanticKey, "semanticKey");
        requireText(repositorySnapshotId, "repositorySnapshotId"); requireText(buildSystem, "buildSystem");
        requireText(modulePath, "modulePath"); requireText(environmentHash, "environmentHash");
        requireText(completenessStatus, "completenessStatus");
        if (compilerLevel < 8 || compilerLevel > 21) throw new IllegalArgumentException("compilerLevel must be 8..21");
        compilerOptions = Map.copyOf(new TreeMap<>(compilerOptions));
        orderedClasspath = List.copyOf(orderedClasspath);
        orderedModulePath = List.copyOf(orderedModulePath);
        dependencyEdges = dependencyEdges.stream().distinct().sorted().toList();
        diagnosticIds = diagnosticIds.stream().distinct().sorted().toList();
        requirementRefs = requirementRefs.stream().distinct().sorted().toList();
    }

    @Override public int compareTo(BuildUnitRecord other) { return id.compareTo(other.id); }
    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
    }
}
