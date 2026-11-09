package org.mono2micro.parser.intake;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.project.BuildUnit;
import org.mono2micro.parser.project.ProjectModel;
import org.mono2micro.parser.repository.BuildSystem;

/** Deterministic build-tool-neutral composition of independently sealed build-root intakes. */
public final class SemanticProjectIntakes {
    private SemanticProjectIntakes() { }

    public static SemanticProjectIntake merge(List<SemanticProjectIntake> intakes) {
        return merge(intakes, List.of());
    }

    /**
     * Merges independently sealed roots and admits only explicitly declared cross-build module
     * visibility. Module-specific classpaths remain exact per-root lists; the aggregate classpath
     * is metadata only and is never injected into a module.
     */
    public static SemanticProjectIntake merge(
            List<SemanticProjectIntake> intakes,
            List<DeclaredCrossBuildDependency> crossBuildDependencies) {
        if (intakes == null || intakes.size() < 2) {
            throw new IllegalArgumentException("At least two build-root intakes are required");
        }
        if (crossBuildDependencies == null) {
            throw new IllegalArgumentException("Cross-build dependency declarations are required");
        }
        List<SemanticProjectIntake> ordered = intakes.stream()
                .sorted(java.util.Comparator.comparing(SemanticProjectIntakes::firstBuildUnitId))
                .toList();
        RepositorySnapshotManifest snapshot = ordered.get(0).repositorySnapshot();
        int languageLevel = ordered.stream().mapToInt(
                value -> value.buildMetadata().languageLevel()).max().orElseThrow();

        List<SourceInventoryEntry> inventory = new ArrayList<>();
        List<IntakeSource> sources = new ArrayList<>();
        List<BuildUnit> units = new ArrayList<>();
        Set<String> projectEdges = new LinkedHashSet<>();
        List<String> classpath = new ArrayList<>();
        Map<String, String> modules = new TreeMap<>();
        Map<String, String> sourceOwners = new TreeMap<>();
        Map<String, String> dependencyOwners = new TreeMap<>();
        Map<String, List<String>> moduleDependencies = new TreeMap<>();
        Map<String, List<String>> moduleClasspaths = new TreeMap<>();
        Map<String, Integer> moduleLanguageLevels = new TreeMap<>();
        Map<String, String> classpathOrigins = new TreeMap<>();
        Map<String, String> modulePaths = new TreeMap<>();
        Map<String, List<String>> moduleSourceRoots = new TreeMap<>();
        Map<String, List<String>> crossBuildModuleDependencies = new TreeMap<>();
        Set<BuildSystem> systems = new LinkedHashSet<>();
        Set<String> tools = new LinkedHashSet<>();
        List<String> modelHashes = new ArrayList<>();
        List<String> classpathHashes = new ArrayList<>();
        List<String> closureHashes = new ArrayList<>();
        int resolutionArtifacts = 0;

        Set<String> sourcePaths = new LinkedHashSet<>();
        Set<String> sourceIds = new LinkedHashSet<>();
        Set<String> unitIds = new LinkedHashSet<>();
        Set<String> unitPaths = new LinkedHashSet<>();
        Map<String, String> moduleBuildUnits = new TreeMap<>();
        for (SemanticProjectIntake intake : ordered) {
            for (BuildUnit unit : intake.projectModel().buildUnits()) {
                if (!unitIds.add(unit.id()) || !unitPaths.add(unit.path())) {
                    throw new IllegalArgumentException("Build-root identity collision: " + unit.path());
                }
            }
        }
        for (SemanticProjectIntake intake : ordered) {
            if (!snapshot.equals(intake.repositorySnapshot())) {
                throw new IllegalArgumentException("Build-root intakes do not bind one repository snapshot");
            }
            SemanticBuildMetadata metadata = intake.buildMetadata();
            if (!metadata.moduleOwnership().isEmpty()
                    && !metadata.moduleClasspaths().keySet().equals(metadata.moduleOwnership().keySet())) {
                throw new IllegalArgumentException(
                        "Every merged semantic module requires an exact module-specific classpath");
            }
            for (SourceInventoryEntry entry : intake.sourceInventory().entries()) {
                if (!sourcePaths.add(entry.path()) || !sourceIds.add(entry.sourceId())) {
                    throw new IllegalArgumentException("Source ownership overlaps across build roots: " + entry.path());
                }
                inventory.add(entry);
            }
            for (IntakeSource source : intake.sources()) {
                if (sources.stream().anyMatch(existing -> existing.repositoryRelativePath()
                        .equals(source.repositoryRelativePath()))) {
                    throw new IllegalArgumentException(
                            "Source document overlaps across build roots: " + source.repositoryRelativePath());
                }
                sources.add(source);
            }
            for (BuildUnit unit : intake.projectModel().buildUnits()) {
                units.add(unit);
            }
            String sliceUnit = firstBuildUnitId(intake);
            metadata.moduleOwnership().keySet().forEach(module -> {
                if (moduleBuildUnits.putIfAbsent(module, sliceUnit) != null) {
                    throw new IllegalArgumentException("Duplicate semantic module ID: " + module);
                }
            });
            projectEdges.addAll(intake.projectModel().dependencyEdges());
            metadata.orderedClasspath().forEach(value -> { if (!classpath.contains(value)) classpath.add(value); });
            mergeUnique(modules, metadata.moduleOwnership(), "module ownership");
            mergeUnique(sourceOwners, metadata.sourceOwnership(), "source ownership");
            String namespace = firstBuildUnitId(intake);
            metadata.dependencyOwnership().forEach((key, value) ->
                    dependencyOwners.put(namespace + ":" + key, value));
            mergeUnique(moduleDependencies, metadata.moduleDependencies(), "module dependency");
            mergeUnique(moduleClasspaths, metadata.moduleClasspaths(), "module classpath");
            mergeUnique(moduleLanguageLevels, metadata.moduleLanguageLevels(), "module language level");
            mergeConsistent(classpathOrigins, metadata.classpathOrigins(), "classpath origin");
            mergeUnique(modulePaths, metadata.modulePaths(), "module path");
            mergeConsistent(moduleBuildUnits, metadata.moduleBuildUnits(), "module BuildUnit");
            mergeUnique(moduleSourceRoots, metadata.moduleSourceRoots(), "module source roots");
            mergeUnique(crossBuildModuleDependencies, metadata.crossBuildDependencies(),
                    "cross-build dependency evidence");
            systems.add(metadata.buildSystem());
            tools.add(metadata.buildSystem().name() + "=" + metadata.buildToolVersion());
            modelHashes.add(metadata.buildModelHash());
            classpathHashes.add(metadata.classpathManifestHash());
            closureHashes.add(metadata.dependencyClosureHash());
            resolutionArtifacts = Math.addExact(
                    resolutionArtifacts, metadata.resolutionArtifactCount());
        }
        Set<DeclaredCrossBuildDependency> uniqueCrossBuild = new LinkedHashSet<>();
        for (DeclaredCrossBuildDependency dependency
                : crossBuildDependencies.stream().sorted().toList()) {
            if (!uniqueCrossBuild.add(dependency)) {
                throw new IllegalArgumentException("Duplicate cross-build dependency: " + dependency);
            }
            String sourceUnit = moduleBuildUnits.get(dependency.sourceModuleId());
            String targetUnit = moduleBuildUnits.get(dependency.targetModuleId());
            if (sourceUnit == null || targetUnit == null || sourceUnit.equals(targetUnit)) {
                throw new IllegalArgumentException(
                        "Cross-build dependency is missing, local, or ambiguous: " + dependency);
            }
            List<String> updated = new ArrayList<>(moduleDependencies.getOrDefault(
                    dependency.sourceModuleId(), List.of()));
            updated.add(dependency.targetModuleId());
            moduleDependencies.put(dependency.sourceModuleId(),
                    updated.stream().distinct().sorted().toList());
            List<String> admittedCross = new ArrayList<>(crossBuildModuleDependencies.getOrDefault(
                    dependency.sourceModuleId(), List.of()));
            admittedCross.add(dependency.targetModuleId());
            crossBuildModuleDependencies.put(dependency.sourceModuleId(),
                    admittedCross.stream().distinct().sorted().toList());
            projectEdges.add(dependency.sourceModuleId() + "->" + dependency.targetModuleId());
        }
        modules.keySet().forEach(module -> crossBuildModuleDependencies.putIfAbsent(module, List.of()));
        BuildSystem system = systems.size() == 1 ? systems.iterator().next() : BuildSystem.MIXED;
        SourceInventoryManifest sourceInventory = new SourceInventoryManifest(
                SourceInventoryManifest.calculateHash(inventory), inventory);
        SemanticBuildMetadata metadata = new SemanticBuildMetadata(system,
                String.join(";", tools.stream().sorted().toList()), languageLevel, classpath,
                combinedHash("build-model", modelHashes),
                combinedHash("classpath", classpathHashes),
                combinedHash("dependency-closure", closureHashes), classpath.size(),
                resolutionArtifacts, modules, sourceOwners, dependencyOwners,
                moduleDependencies, moduleClasspaths, moduleLanguageLevels, classpathOrigins,
                modulePaths, moduleBuildUnits, moduleSourceRoots, crossBuildModuleDependencies);
        JavaPathScopeLedger scopeLedger = JavaPathScopeLedger.merge(ordered.stream()
                .map(SemanticProjectIntake::javaPathScopeLedger).toList());
        return new SemanticProjectIntake(snapshot, sourceInventory, scopeLedger, metadata,
                new ProjectModel(units, projectEdges), sources);
    }

    public record DeclaredCrossBuildDependency(String sourceModuleId, String targetModuleId)
            implements Comparable<DeclaredCrossBuildDependency> {
        public DeclaredCrossBuildDependency {
            sourceModuleId = IntakeText.requireText(sourceModuleId, "sourceModuleId");
            targetModuleId = IntakeText.requireText(targetModuleId, "targetModuleId");
            if (sourceModuleId.equals(targetModuleId)) {
                throw new IllegalArgumentException("Cross-build dependency cannot target itself");
            }
        }

        @Override public int compareTo(DeclaredCrossBuildDependency other) {
            int compared = sourceModuleId.compareTo(other.sourceModuleId);
            return compared != 0 ? compared : targetModuleId.compareTo(other.targetModuleId);
        }
    }

    private static String firstBuildUnitId(SemanticProjectIntake intake) {
        return intake.projectModel().buildUnits().get(0).id();
    }

    private static String combinedHash(String label, List<String> hashes) {
        return Hashing.sha256Hex(label + "\n" + String.join("\n", hashes));
    }

    private static <T> void mergeUnique(Map<String, T> target, Map<String, T> additions,
                                         String label) {
        additions.forEach((key, value) -> {
            if (target.putIfAbsent(key, value) != null) {
                throw new IllegalArgumentException("Duplicate " + label + " key: " + key);
            }
        });
    }

    private static <T> void mergeConsistent(Map<String, T> target, Map<String, T> additions,
                                            String label) {
        additions.forEach((key, value) -> {
            T existing = target.putIfAbsent(key, value);
            if (existing != null && !existing.equals(value))
                throw new IllegalArgumentException("Conflicting " + label + " key: " + key);
        });
    }
}
