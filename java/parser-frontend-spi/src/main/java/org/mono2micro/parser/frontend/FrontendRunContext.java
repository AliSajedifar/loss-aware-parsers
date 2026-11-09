package org.mono2micro.parser.frontend;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.mono2micro.parser.contract.AnalysisRequest;
import org.mono2micro.parser.project.ProjectModel;

/** Complete candidate-neutral inputs supplied once when a run-scoped frontend session is opened. */
public record FrontendRunContext(
        ProjectModel projectModel,
        List<ParseRequest> sourceInputs,
        AnalysisRequest analysisRequest,
        Map<String, String> executionControls,
        NativeEvidenceSink nativeEvidenceSink,
        Map<String, String> sourceModuleOwnership,
        Map<String, List<String>> moduleDependencies,
        Map<String, List<String>> moduleClasspaths,
        Map<String, Integer> moduleLanguageLevels,
        Map<String, String> binaryOrigins) {

    public FrontendRunContext(ProjectModel projectModel, List<ParseRequest> sourceInputs,
                              AnalysisRequest analysisRequest, Map<String, String> executionControls,
                              NativeEvidenceSink nativeEvidenceSink,
                              Map<String, String> sourceModuleOwnership,
                              Map<String, List<String>> moduleDependencies,
                              Map<String, List<String>> moduleClasspaths) {
        this(projectModel, sourceInputs, analysisRequest, executionControls, nativeEvidenceSink,
                sourceModuleOwnership, moduleDependencies, moduleClasspaths, Map.of(), Map.of());
    }

    public FrontendRunContext(ProjectModel projectModel, List<ParseRequest> sourceInputs,
                              AnalysisRequest analysisRequest, Map<String, String> executionControls) {
        this(projectModel, sourceInputs, analysisRequest, executionControls,
                NativeEvidenceSink.discarding(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of());
    }

    public FrontendRunContext(ProjectModel projectModel, List<ParseRequest> sourceInputs,
                              AnalysisRequest analysisRequest, Map<String, String> executionControls,
                              NativeEvidenceSink nativeEvidenceSink) {
        this(projectModel, sourceInputs, analysisRequest, executionControls,
                nativeEvidenceSink, Map.of(), Map.of(), Map.of(), Map.of(), Map.of());
    }

    public FrontendRunContext(ProjectModel projectModel, List<ParseRequest> sourceInputs,
                              AnalysisRequest analysisRequest, Map<String, String> executionControls,
                              NativeEvidenceSink nativeEvidenceSink,
                              Map<String, String> sourceModuleOwnership,
                              Map<String, List<String>> moduleDependencies) {
        this(projectModel, sourceInputs, analysisRequest, executionControls, nativeEvidenceSink,
                sourceModuleOwnership, moduleDependencies, Map.of(), Map.of(), Map.of());
    }

    public FrontendRunContext {
        Objects.requireNonNull(projectModel, "projectModel");
        sourceInputs = List.copyOf(Objects.requireNonNull(sourceInputs, "sourceInputs"));
        if (sourceInputs.isEmpty()) throw new IllegalArgumentException("sourceInputs must not be empty");
        Objects.requireNonNull(analysisRequest, "analysisRequest");
        Objects.requireNonNull(nativeEvidenceSink, "nativeEvidenceSink");
        var projectUnitIds = projectModel.buildUnits().stream().map(value -> value.id()).collect(java.util.stream.Collectors.toSet());
        var sourceIds = new HashSet<String>();
        for (ParseRequest input : sourceInputs) {
            if (!projectUnitIds.contains(input.buildUnit().id()))
                throw new IllegalArgumentException("Source input refers to a build unit outside the project model");
            if (!sourceIds.add(input.source().fileId()))
                throw new IllegalArgumentException("Duplicate source input: " + input.source().fileId());
        }
        TreeMap<String, String> controls = new TreeMap<>();
        Objects.requireNonNull(executionControls, "executionControls").forEach((key, value) -> {
            if (key == null || key.isBlank() || value == null || value.isBlank())
                throw new IllegalArgumentException("Execution controls require non-blank keys and values");
            controls.put(key, value);
        });
        executionControls = Map.copyOf(controls);

        TreeMap<String, String> ownership = new TreeMap<>();
        Objects.requireNonNull(sourceModuleOwnership, "sourceModuleOwnership")
                .forEach((sourceId, moduleId) -> {
                    if (sourceId == null || sourceId.isBlank() || moduleId == null || moduleId.isBlank()) {
                        throw new IllegalArgumentException(
                                "Source module ownership requires non-blank source and module ids");
                    }
                    if (!sourceIds.contains(sourceId)) {
                        throw new IllegalArgumentException(
                                "Source module ownership refers to a source outside the run: " + sourceId);
                    }
                    ownership.put(sourceId, moduleId);
                });
        for (ParseRequest input : sourceInputs) {
            ownership.putIfAbsent(input.source().fileId(), input.buildUnit().id());
        }
        sourceModuleOwnership = Map.copyOf(ownership);

        TreeMap<String, List<String>> dependencies = new TreeMap<>();
        Objects.requireNonNull(moduleDependencies, "moduleDependencies").forEach((moduleId, values) -> {
            if (moduleId == null || moduleId.isBlank() || values == null) {
                throw new IllegalArgumentException("Module dependencies require a module id and dependency list");
            }
            List<String> canonical = values.stream().map(value -> {
                if (value == null || value.isBlank()) {
                    throw new IllegalArgumentException("Module dependency ids must be non-blank");
                }
                return value;
            }).filter(value -> !value.equals(moduleId)).distinct().sorted().toList();
            dependencies.put(moduleId, canonical);
        });
        sourceModuleOwnership.values().forEach(moduleId -> dependencies.putIfAbsent(moduleId, List.of()));
        dependencies.forEach((moduleId, values) -> values.forEach(dependency -> {
            if (!dependencies.containsKey(dependency)) {
                throw new IllegalArgumentException(
                        "Module dependency targets a module outside the run graph: " + dependency);
            }
        }));
        moduleDependencies = Map.copyOf(dependencies);

        TreeMap<String, List<String>> classpaths = new TreeMap<>();
        Objects.requireNonNull(moduleClasspaths, "moduleClasspaths").forEach((moduleId, values) -> {
            if (moduleId == null || moduleId.isBlank() || values == null) {
                throw new IllegalArgumentException(
                        "Module classpaths require a module id and entry list");
            }
            if (!dependencies.containsKey(moduleId)) {
                throw new IllegalArgumentException(
                        "Module classpath refers to a module outside the run graph: " + moduleId);
            }
            List<String> canonical = values.stream().map(value -> {
                if (value == null || value.isBlank()) {
                    throw new IllegalArgumentException("Module classpath entries must be non-blank");
                }
                return value;
            }).distinct().toList();
            classpaths.put(moduleId, canonical);
        });
        if (!classpaths.isEmpty() && !classpaths.keySet().equals(dependencies.keySet())) {
            throw new IllegalArgumentException(
                    "Module classpaths must cover the exact semantic module graph");
        }
        moduleClasspaths = Map.copyOf(classpaths);

        TreeMap<String, Integer> levels = new TreeMap<>();
        Objects.requireNonNull(moduleLanguageLevels, "moduleLanguageLevels").forEach((moduleId, level) -> {
            if (!dependencies.containsKey(moduleId) || level == null || level < 8 || level > 21)
                throw new IllegalArgumentException("Module language level is invalid: " + moduleId);
            levels.put(moduleId, level);
        });
        if (!levels.isEmpty() && !levels.keySet().equals(dependencies.keySet()))
            throw new IllegalArgumentException("Module language levels must cover the exact semantic module graph");
        moduleLanguageLevels = Map.copyOf(levels);

        TreeMap<String, String> origins = new TreeMap<>();
        Objects.requireNonNull(binaryOrigins, "binaryOrigins").forEach((entry, origin) -> {
            if (entry == null || entry.isBlank() || origin == null || origin.isBlank())
                throw new IllegalArgumentException("Binary origins require non-blank entry and origin");
            origins.put(java.nio.file.Path.of(entry).toAbsolutePath().normalize().toString(), origin);
        });
        moduleClasspaths.values().stream().flatMap(List::stream).forEach(entry -> {
            String canonical = java.nio.file.Path.of(entry).toAbsolutePath().normalize().toString();
            if (!origins.isEmpty() && !origins.containsKey(canonical))
                throw new IllegalArgumentException("Module classpath entry lacks a sealed binary origin: " + entry);
        });
        binaryOrigins = Map.copyOf(origins);
    }
}
