package org.mono2micro.parser.intake;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.mono2micro.parser.repository.BuildSystem;

/** Build-tool-neutral evidence delivered to the semantic analysis boundary. */
public record SemanticBuildMetadata(
        BuildSystem buildSystem,
        String buildToolVersion,
        int languageLevel,
        List<String> orderedClasspath,
        String buildModelHash,
        String classpathManifestHash,
        String dependencyClosureHash,
        int dependencyArtifactCount,
        int resolutionArtifactCount,
        Map<String, String> moduleOwnership,
        Map<String, String> sourceOwnership,
        Map<String, String> dependencyOwnership,
        Map<String, List<String>> moduleDependencies,
        Map<String, List<String>> moduleClasspaths,
        Map<String, Integer> moduleLanguageLevels,
        Map<String, String> classpathOrigins,
        Map<String, String> modulePaths,
        Map<String, String> moduleBuildUnits,
        Map<String, List<String>> moduleSourceRoots,
        Map<String, List<String>> crossBuildDependencies) {

    public SemanticBuildMetadata(BuildSystem buildSystem, String buildToolVersion, int languageLevel,
                                 List<String> orderedClasspath, String buildModelHash,
                                 String classpathManifestHash, String dependencyClosureHash,
                                 int dependencyArtifactCount, int resolutionArtifactCount,
                                 Map<String, String> moduleOwnership,
                                 Map<String, String> sourceOwnership,
                                 Map<String, String> dependencyOwnership,
                                 Map<String, List<String>> moduleDependencies,
                                 Map<String, List<String>> moduleClasspaths,
                                 Map<String, Integer> moduleLanguageLevels,
                                 Map<String, String> classpathOrigins) {
        this(buildSystem, buildToolVersion, languageLevel, orderedClasspath, buildModelHash,
                classpathManifestHash, dependencyClosureHash, dependencyArtifactCount,
                resolutionArtifactCount, moduleOwnership, sourceOwnership, dependencyOwnership,
                moduleDependencies, moduleClasspaths, moduleLanguageLevels, classpathOrigins,
                Map.of(), Map.of(), Map.of(), Map.of());
    }

    public SemanticBuildMetadata(BuildSystem buildSystem, String buildToolVersion, int languageLevel,
                                 List<String> orderedClasspath, String buildModelHash,
                                 String classpathManifestHash, String dependencyClosureHash,
                                 int dependencyArtifactCount, int resolutionArtifactCount,
                                 Map<String, String> moduleOwnership,
                                 Map<String, String> sourceOwnership,
                                 Map<String, String> dependencyOwnership,
                                 Map<String, List<String>> moduleDependencies,
                                 Map<String, List<String>> moduleClasspaths) {
        this(buildSystem, buildToolVersion, languageLevel, orderedClasspath, buildModelHash,
                classpathManifestHash, dependencyClosureHash, dependencyArtifactCount,
                resolutionArtifactCount, moduleOwnership, sourceOwnership, dependencyOwnership,
                moduleDependencies, moduleClasspaths, Map.of(), Map.of());
    }

    public SemanticBuildMetadata(BuildSystem buildSystem, String buildToolVersion, int languageLevel,
                                 List<String> orderedClasspath, String buildModelHash,
                                 String classpathManifestHash, String dependencyClosureHash,
                                 int dependencyArtifactCount, int resolutionArtifactCount,
                                 Map<String, String> moduleOwnership,
                                 Map<String, String> sourceOwnership,
                                 Map<String, String> dependencyOwnership) {
        this(buildSystem, buildToolVersion, languageLevel, orderedClasspath, buildModelHash,
                classpathManifestHash, dependencyClosureHash, dependencyArtifactCount,
                resolutionArtifactCount, moduleOwnership, sourceOwnership, dependencyOwnership,
                Map.of(), Map.of(), Map.of(), Map.of());
    }

    public SemanticBuildMetadata(BuildSystem buildSystem, String buildToolVersion, int languageLevel,
                                 List<String> orderedClasspath, String buildModelHash,
                                 String classpathManifestHash, String dependencyClosureHash,
                                 int dependencyArtifactCount, int resolutionArtifactCount,
                                 Map<String, String> moduleOwnership,
                                 Map<String, String> sourceOwnership,
                                 Map<String, String> dependencyOwnership,
                                 Map<String, List<String>> moduleDependencies) {
        this(buildSystem, buildToolVersion, languageLevel, orderedClasspath, buildModelHash,
                classpathManifestHash, dependencyClosureHash, dependencyArtifactCount,
                resolutionArtifactCount, moduleOwnership, sourceOwnership, dependencyOwnership,
                moduleDependencies, Map.of(), Map.of(), Map.of());
    }

    public SemanticBuildMetadata {
        Objects.requireNonNull(buildSystem, "buildSystem");
        buildToolVersion = IntakeText.requireText(buildToolVersion, "buildToolVersion");
        if (languageLevel < 8 || languageLevel > 21) {
            throw new IllegalArgumentException("languageLevel must be 8..21");
        }
        orderedClasspath = Objects.requireNonNull(orderedClasspath, "orderedClasspath").stream()
                .map(value -> IntakeText.requireText(value, "classpath entry")).toList();
        buildModelHash = IntakeText.requireSha256(buildModelHash, "buildModelHash");
        classpathManifestHash = IntakeText.requireSha256(
                classpathManifestHash, "classpathManifestHash");
        dependencyClosureHash = IntakeText.requireSha256(
                dependencyClosureHash, "dependencyClosureHash");
        if (dependencyArtifactCount < 0 || dependencyArtifactCount != orderedClasspath.size()) {
            throw new IllegalArgumentException(
                    "dependencyArtifactCount must equal the ordered classpath size");
        }
        if (resolutionArtifactCount < dependencyArtifactCount) {
            throw new IllegalArgumentException(
                    "resolutionArtifactCount must cover the semantic classpath");
        }
        Map<String, String> ownership = new TreeMap<>();
        Objects.requireNonNull(moduleOwnership, "moduleOwnership").forEach((module, service) ->
                ownership.put(IntakeText.requireText(module, "module id"),
                        IntakeText.requireText(service, "service id")));
        moduleOwnership = Map.copyOf(ownership);
        sourceOwnership = canonicalReferences(sourceOwnership, "source id", "module id");
        dependencyOwnership = canonicalReferences(
                dependencyOwnership, "dependency manifest", "build-unit id");
        Map<String, List<String>> dependencies = new TreeMap<>();
        Objects.requireNonNull(moduleDependencies, "moduleDependencies").forEach((module, values) -> {
            String canonicalModule = IntakeText.requireText(module, "module id");
            List<String> canonicalValues = Objects.requireNonNull(values, "module dependencies").stream()
                    .map(value -> IntakeText.requireText(value, "dependency module id"))
                    .filter(value -> !value.equals(canonicalModule)).distinct().sorted().toList();
            dependencies.put(canonicalModule, canonicalValues);
        });
        moduleOwnership.keySet().forEach(module -> dependencies.putIfAbsent(module, List.of()));
        if (!moduleOwnership.isEmpty()) {
            for (Map.Entry<String, String> entry : sourceOwnership.entrySet()) {
                if (!moduleOwnership.containsKey(entry.getValue())) {
                    throw new IllegalArgumentException(
                            "Source ownership refers to an unknown semantic module: " + entry.getKey());
                }
            }
            for (Map.Entry<String, List<String>> entry : dependencies.entrySet()) {
                if (!moduleOwnership.containsKey(entry.getKey())) {
                    throw new IllegalArgumentException(
                            "Dependency graph declares an unknown module: " + entry.getKey());
                }
                for (String dependency : entry.getValue()) {
                    if (!moduleOwnership.containsKey(dependency)) {
                        throw new IllegalArgumentException(
                                "Dependency graph targets an unknown semantic module: " + dependency);
                    }
                }
            }
        }
        moduleDependencies = Map.copyOf(dependencies);

        Map<String, List<String>> classpaths = new TreeMap<>();
        List<String> authorityClasspath = orderedClasspath;
        Objects.requireNonNull(moduleClasspaths, "moduleClasspaths").forEach((module, values) -> {
            String canonicalModule = IntakeText.requireText(module, "module classpath id");
            List<String> canonicalValues = Objects.requireNonNull(values, "module classpath").stream()
                    .map(value -> IntakeText.requireText(value, "module classpath entry"))
                    .distinct().toList();
            if (!authorityClasspath.containsAll(canonicalValues)) {
                throw new IllegalArgumentException(
                        "Module classpath contains an entry outside the authority union: " + canonicalModule);
            }
            classpaths.put(canonicalModule, canonicalValues);
        });
        if (!classpaths.isEmpty() && !classpaths.keySet().equals(moduleOwnership.keySet())) {
            throw new IllegalArgumentException(
                    "Module-specific classpaths must cover the exact semantic module inventory");
        }
        moduleClasspaths = Map.copyOf(classpaths);

        Map<String, Integer> levels = new TreeMap<>();
        Set<String> semanticModules = Set.copyOf(moduleOwnership.keySet());
        Objects.requireNonNull(moduleLanguageLevels, "moduleLanguageLevels").forEach((module, level) -> {
            if (!semanticModules.contains(module) || level == null || level < 8 || level > 21)
                throw new IllegalArgumentException("Invalid module language level: " + module);
            levels.put(module, level);
        });
        if (!levels.isEmpty() && !levels.keySet().equals(semanticModules))
            throw new IllegalArgumentException("Module language levels must cover the exact module inventory");
        moduleLanguageLevels = Map.copyOf(levels);

        Map<String, String> origins = new TreeMap<>();
        Set<String> authorityEntries = Set.copyOf(orderedClasspath);
        Objects.requireNonNull(classpathOrigins, "classpathOrigins").forEach((entry, origin) -> {
            String canonicalEntry = IntakeText.requireText(entry, "classpath origin entry");
            if (!authorityEntries.contains(canonicalEntry))
                throw new IllegalArgumentException("Classpath origin is outside the authority classpath");
            origins.put(canonicalEntry, IntakeText.requireText(origin, "classpath origin"));
        });
        if (!origins.isEmpty() && !origins.keySet().equals(authorityEntries))
            throw new IllegalArgumentException("Classpath origins must cover the exact authority classpath");
        classpathOrigins = Map.copyOf(origins);

        modulePaths = canonicalReferences(modulePaths, "module path id", "module path");
        moduleBuildUnits = canonicalReferences(
                moduleBuildUnits, "module build-unit id", "build-unit id");
        moduleSourceRoots = canonicalLists(moduleSourceRoots, "module source roots");
        crossBuildDependencies = canonicalLists(
                crossBuildDependencies, "cross-build dependencies");
        for (Map<?, ?> evidence : List.of(modulePaths, moduleBuildUnits, moduleSourceRoots,
                crossBuildDependencies)) {
            if (!evidence.isEmpty() && !evidence.keySet().equals(semanticModules))
                throw new IllegalArgumentException(
                        "Module-visibility evidence must cover the exact module inventory");
        }
        for (Map.Entry<String, List<String>> entry : crossBuildDependencies.entrySet()) {
            if (!moduleDependencies.getOrDefault(entry.getKey(), List.of())
                    .containsAll(entry.getValue()))
                throw new IllegalArgumentException(
                        "Cross-build dependency is outside the module dependency graph");
        }
    }

    private static Map<String, String> canonicalReferences(Map<String, String> references,
                                                            String keyLabel, String valueLabel) {
        Map<String, String> result = new TreeMap<>();
        Objects.requireNonNull(references, keyLabel + " references").forEach((key, value) ->
                result.put(IntakeText.requireText(key, keyLabel),
                        IntakeText.requireText(value, valueLabel)));
        return Map.copyOf(result);
    }

    private static Map<String, List<String>> canonicalLists(
            Map<String, List<String>> references, String label) {
        Map<String, List<String>> result = new TreeMap<>();
        Objects.requireNonNull(references, label).forEach((key, values) ->
                result.put(IntakeText.requireText(key, label + " module"),
                        Objects.requireNonNull(values, label + " values").stream()
                                .map(value -> IntakeText.requireText(value, label + " value"))
                                .distinct().sorted().toList()));
        return Map.copyOf(result);
    }
}
