package org.mono2micro.parser.frontend.jdt;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.jar.JarFile;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTParser;
import org.eclipse.jdt.core.dom.AbstractTypeDeclaration;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.Modifier;
import org.eclipse.jdt.core.dom.PackageDeclaration;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.frontend.FrontendRunContext;
import org.mono2micro.parser.frontend.NativeEvidenceSink;
import org.mono2micro.parser.frontend.ParseRequest;
import org.mono2micro.parser.project.BuildUnit;

/**
 * Materializes only supplied neutral source bytes and creates one binding environment per semantic module.
 * No source is discovered from fixture paths, and unrelated modules never share a source-path cluster.
 */
final class JdtProjectEnvironment implements AutoCloseable {
    private final Path sessionRoot;
    private final Map<String, UnitInput> inputsBySourceId;
    private final Map<String, List<UnitInput>> inputsByModule;
    private final Map<String, BuildUnit> buildUnitsById;
    private final Set<String> projectEdges;
    private final Map<String, Set<String>> visibleModuleIdsById;
    private final Map<String, List<String>> moduleClasspaths;
    private final Map<String, Integer> moduleLanguageLevels;
    private final Map<String, String> binaryOrigins;
    private final Map<EnvironmentKey, BuildUnitEnvironment> environmentCache = new HashMap<>();
    private boolean closed;

    JdtProjectEnvironment(FrontendRunContext context) {
        Objects.requireNonNull(context, "context");
        try {
            this.sessionRoot = Files.createTempDirectory("mono2micro-jdt-session-").toAbsolutePath().normalize();
            this.buildUnitsById = context.projectModel().buildUnits().stream().collect(
                    java.util.stream.Collectors.toUnmodifiableMap(BuildUnit::id, value -> value));
            this.projectEdges = Set.copyOf(context.projectModel().dependencyEdges());
            this.moduleClasspaths = context.moduleClasspaths();
            this.moduleLanguageLevels = context.moduleLanguageLevels();
            this.binaryOrigins = context.binaryOrigins();
            List<ParseRequest> ordered = context.sourceInputs().stream()
                    .sorted(Comparator.comparing(input -> input.source().fileId())).toList();
            List<PlannedInput> planned = ordered.stream().map(request -> {
                String module = context.sourceModuleOwnership().get(request.source().fileId());
                int level = context.moduleLanguageLevels().getOrDefault(module, request.buildUnit().languageLevel());
                return new PlannedInput(request, layout(request, level));
            }).toList();
            Map<String, Long> unitNameCounts = new HashMap<>();
            for (PlannedInput input : planned) {
                unitNameCounts.merge(input.layout().unitName(), 1L, Long::sum);
            }
            Map<String, UnitInput> indexed = new LinkedHashMap<>();
            Map<String, List<UnitInput>> grouped = new HashMap<>();
            for (PlannedInput plannedInput : planned) {
                ParseRequest request = plannedInput.request();
                UnitLayout layout = plannedInput.layout();
                String unitHash = Hashing.sha256Hex(request.buildUnit().id()).substring(0, 16);
                String moduleId = context.sourceModuleOwnership().get(request.source().fileId());
                if (moduleId == null) {
                    throw new IllegalArgumentException(
                            "JDT source input has no semantic module ownership: " + request.source().fileId());
                }
                String moduleHash = Hashing.sha256Hex(moduleId).substring(0, 16);
                boolean isolatedFallback = unitNameCounts.get(layout.unitName()) > 1L;
                String sourceHash = Hashing.sha256Hex(request.source().fileId()).substring(0, 16);
                Path moduleRoot = sessionRoot.resolve("units").resolve(unitHash)
                        .resolve("modules").resolve(moduleHash);
                Path materializedRoot = (isolatedFallback
                        ? moduleRoot.resolve("duplicates").resolve(sourceHash)
                        : moduleRoot.resolve("shared"))
                        .toAbsolutePath().normalize();
                requireWithinSession(materializedRoot);
                Path file = materializedRoot.resolve(layout.unitName().replace('/', java.io.File.separatorChar))
                        .toAbsolutePath().normalize();
                requireWithinSession(file);
                Files.createDirectories(file.getParent());
                Files.write(file, request.source().canonicalUtf8Bytes(), StandardOpenOption.CREATE_NEW,
                        StandardOpenOption.WRITE);
                UnitInput input = new UnitInput(request, moduleId, materializedRoot, file,
                        layout.unitName(), layout.packageName(), layout.primaryQualifiedName(),
                        layout.declaredQualifiedNames(),
                        isolatedFallback);
                if (indexed.put(request.source().fileId(), input) != null)
                    throw new IllegalArgumentException("Duplicate JDT source input: " + request.source().fileId());
                grouped.computeIfAbsent(moduleId, ignored -> new ArrayList<>()).add(input);
            }
            grouped.replaceAll((ignored, values) -> values.stream()
                    .sorted(Comparator.comparing(value -> value.request().source().fileId())).toList());
            this.inputsBySourceId = Map.copyOf(indexed);
            this.inputsByModule = Map.copyOf(grouped);
            Map<String, Set<String>> directDependencies = new HashMap<>();
            context.moduleDependencies().forEach((module, dependencies) ->
                    directDependencies.computeIfAbsent(module, ignored -> new HashSet<>())
                            .addAll(dependencies));
            for (BuildUnit source : buildUnitsById.values()) {
                for (BuildUnit candidate : buildUnitsById.values()) {
                    if (dependsOn(source, candidate)) {
                        directDependencies.computeIfAbsent(source.id(), ignored -> new HashSet<>())
                                .add(candidate.id());
                    }
                }
            }
            Set<String> modules = new HashSet<>(grouped.keySet());
            modules.addAll(directDependencies.keySet());
            directDependencies.values().forEach(modules::addAll);
            Map<String, Set<String>> visibility = new HashMap<>();
            for (String module : modules) {
                Set<String> visible = new HashSet<>();
                collectVisibleModules(module, directDependencies, visible);
                visibility.put(module, Set.copyOf(visible));
            }
            this.visibleModuleIdsById = Map.copyOf(visibility);
        } catch (IOException | RuntimeException exception) {
            throw new IllegalStateException("Unable to create the isolated Eclipse JDT source environment", exception);
        }
    }

    UnitInput requireInput(ParseRequest request) {
        ensureOpen();
        UnitInput input = inputsBySourceId.get(request.source().fileId());
        if (input == null || input.request().buildUnit() != request.buildUnit()
                && !input.request().buildUnit().equals(request.buildUnit())) {
            throw new IllegalArgumentException("Parse request is outside the opened JDT run session");
        }
        if (!java.util.Arrays.equals(input.request().source().originalBytes(), request.source().originalBytes()))
            throw new IllegalArgumentException("Parse request bytes differ from the opened JDT run input");
        return input;
    }

    List<UnitInput> orderedInputs() {
        ensureOpen();
        return inputsBySourceId.values().stream()
                .sorted(Comparator.comparing(value -> value.request().source().fileId())).toList();
    }

    Set<String> visibleModuleIds(UnitInput current) {
        ensureOpen();
        return visibleModuleIdsById.getOrDefault(current.semanticModuleId(), Set.of(current.semanticModuleId()));
    }

    List<UnitInput> visibleInputs(UnitInput current) {
        ensureOpen();
        Map<String, List<UnitInput>> byUnitName = new TreeMap<>();
        for (String moduleId : visibleModuleIds(current).stream().sorted().toList()) {
            for (UnitInput input : inputsByModule.getOrDefault(moduleId, List.of())) {
                byUnitName.computeIfAbsent(input.unitName(), ignored -> new ArrayList<>()).add(input);
            }
        }
        List<UnitInput> selected = new ArrayList<>();
        for (List<UnitInput> candidates : byUnitName.values()) {
            List<UnitInput> owned = candidates.stream()
                    .filter(value -> value.semanticModuleId().equals(current.semanticModuleId())).toList();
            if (owned.size() == 1) {
                selected.add(owned.getFirst());
            } else if (owned.size() > 1 && owned.contains(current)) {
                selected.add(current);
            } else {
                selected.addAll(candidates);
            }
        }
        return selected.stream().distinct().sorted(Comparator
                .comparing((UnitInput value) ->
                        !value.semanticModuleId().equals(current.semanticModuleId()))
                .thenComparing(value -> value.request().source().fileId())).toList();
    }

    Set<String> ambiguousQualifiedNames(UnitInput current) {
        ensureOpen();
        Map<String, List<UnitInput>> candidates = new HashMap<>();
        for (UnitInput input : visibleInputs(current)) {
            for (String qualifiedName : input.declaredQualifiedNames()) {
                candidates.computeIfAbsent(qualifiedName, ignored -> new ArrayList<>()).add(input);
            }
        }
        Set<String> ambiguous = new HashSet<>();
        candidates.forEach((qualifiedName, values) -> {
            long distinctModules = values.stream().map(UnitInput::semanticModuleId).distinct().count();
            long owned = values.stream()
                    .filter(value -> value.semanticModuleId().equals(current.semanticModuleId())).count();
            if (values.size() > 1 && (owned != 1 || distinctModules == 1)) ambiguous.add(qualifiedName);
        });
        return Set.copyOf(ambiguous);
    }

    NativeEvidenceSink scopedEvidenceSink(NativeEvidenceSink sink) {
        ensureOpen();
        return Objects.requireNonNull(sink, "sink").withOperationalLocation(
                "source-materialization-root", sessionRoot.toString());
    }

    synchronized BuildUnitEnvironment environment(UnitInput current, boolean resolveBindings) {
        ensureOpen();
        EnvironmentKey key = new EnvironmentKey(current.semanticModuleId(),
                current.isolatedFallback() ? current.request().source().fileId() : "<shared>",
                resolveBindings);
        return environmentCache.computeIfAbsent(key, ignored -> buildEnvironment(current, resolveBindings));
    }

    private BuildUnitEnvironment buildEnvironment(UnitInput current, boolean resolveBindings) {
        BuildUnit unit = current.request().buildUnit();
        List<String> sourcePaths = visibleInputs(current).stream()
                .map(value -> value.materializedRoot().toString()).distinct().toList();
        List<String> encodings = sourcePaths.stream().map(ignored -> StandardCharsets.UTF_8.name()).toList();
        List<String> classpath = absoluteEntries(moduleClasspaths.getOrDefault(
                current.semanticModuleId(), unit.environment().classpath()));
        List<String> modulePath = absoluteEntries(unit.environment().modulePath());
        List<String> binaries = new ArrayList<>(classpath);
        modulePath.forEach(value -> {
            if (!binaries.contains(value)) binaries.add(value);
        });
        int languageLevel = moduleLanguageLevels.getOrDefault(current.semanticModuleId(), unit.languageLevel());
        JdtPlatformReleaseSymbols platform = JdtPlatformReleaseSymbols.forRelease(languageLevel);
        if (!platform.usesRunningPlatform())
            binaries.addFirst(platform.materializeClasspath(sessionRoot).toString());
        return new BuildUnitEnvironment(List.copyOf(classpath), List.copyOf(modulePath), List.copyOf(binaries),
                sourcePaths, encodings, compilerOptions(unit, languageLevel), languageLevel,
                binaryTypeOrigins(classpath), platform, resolveBindings);
    }

    private Map<String, String> binaryTypeOrigins(List<String> classpath) {
        Map<String, String> result = new LinkedHashMap<>();
        for (String entry : classpath) {
            Path path = Path.of(entry).toAbsolutePath().normalize();
            String origin = binaryOrigins.get(path.toString());
            if (origin == null) continue;
            if (Files.isRegularFile(path)) {
                try (JarFile jar = new JarFile(path.toFile())) {
                    jar.stream().filter(value -> !value.isDirectory() && value.getName().endsWith(".class"))
                            .map(value -> className(value.getName()))
                            .filter(value -> value != null).forEach(value -> result.putIfAbsent(value, origin));
                } catch (IOException failure) {
                    throw new IllegalArgumentException("Cannot index sealed binary origin: " + path, failure);
                }
            } else if (Files.isDirectory(path)) {
                try (var walk = Files.walk(path)) {
                    walk.filter(Files::isRegularFile)
                            .map(path::relativize)
                            .map(value -> value.toString().replace('\\', '/'))
                            .filter(value -> value.endsWith(".class"))
                            .map(this::className).filter(value -> value != null)
                            .forEach(value -> result.putIfAbsent(value, origin));
                } catch (IOException failure) {
                    throw new IllegalArgumentException(
                            "Cannot index sealed binary directory origin: " + path, failure);
                }
            }
        }
        return Map.copyOf(result);
    }

    private String className(String entry) {
        String name = entry;
        if (name.startsWith("META-INF/versions/")) {
            int slash = name.indexOf('/', "META-INF/versions/".length());
            if (slash < 0) return null;
            name = name.substring(slash + 1);
        }
        if (name.equals("module-info.class") || name.endsWith("/module-info.class")) return null;
        return name.substring(0, name.length() - ".class".length()).replace('/', '.').replace('$', '.');
    }

    private boolean dependsOn(BuildUnit source, BuildUnit target) {
        Set<String> edges = new HashSet<>(projectEdges);
        edges.addAll(source.dependencyEdges());
        for (String edge : edges) {
            if (edge.equals(target.id()) || edge.equals(target.path())) return true;
            int arrow = edge.indexOf("->");
            if (arrow > 0) {
                String left = edge.substring(0, arrow).strip();
                String right = edge.substring(arrow + 2).strip();
                if ((left.equals(source.id()) || left.equals(source.path()))
                        && (right.equals(target.id()) || right.equals(target.path()))) return true;
            }
        }
        return false;
    }

    private static void collectVisibleModules(String module,
                                              Map<String, Set<String>> directDependencies,
                                              Set<String> visible) {
        if (!visible.add(module)) return;
        for (String dependency : directDependencies.getOrDefault(module, Set.of())) {
            collectVisibleModules(dependency, directDependencies, visible);
        }
    }

    private List<String> absoluteEntries(List<String> entries) {
        // A sealed provenance token is not a binary filesystem location. Source visibility
        // is supplied independently through the exact materialized source-module graph.
        return entries.stream().filter(value -> !org.mono2micro.parser.contract.resolution.ExternalOrigin.isAttributed(value))
                .map(value -> Path.of(value).toAbsolutePath().normalize().toString())
                .distinct().toList();
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private Map<String, String> compilerOptions(BuildUnit unit, int languageLevel) {
        Map options = new HashMap();
        JavaCore.setComplianceOptions(javaLevel(languageLevel), options);
        options.put(JavaCore.COMPILER_RELEASE, JavaCore.ENABLED);
        options.put(JavaCore.COMPILER_DOC_COMMENT_SUPPORT, JavaCore.ENABLED);
        options.put(JavaCore.COMPILER_PB_ENABLE_PREVIEW_FEATURES, JavaCore.DISABLED);
        options.put(JavaCore.COMPILER_PB_REPORT_PREVIEW_FEATURES, JavaCore.IGNORE);
        unit.environment().compilerOptions().forEach((key, value) -> {
            if (key.startsWith("org.eclipse.jdt.core.compiler.")) options.put(key, value);
        });
        TreeMap<String, String> typed = new TreeMap<>();
        options.forEach((key, value) -> typed.put(key.toString(), value.toString()));
        return Map.copyOf(typed);
    }

    private String javaLevel(int level) {
        return level == 8 ? JavaCore.VERSION_1_8 : Integer.toString(level);
    }

    @SuppressWarnings("unchecked")
    private UnitLayout layout(ParseRequest request, int languageLevel) {
        ASTParser parser = ASTParser.newParser(AST.getJLSLatest());
        parser.setKind(ASTParser.K_COMPILATION_UNIT);
        parser.setSource(request.source().text().toCharArray());
        parser.setCompilerOptions(compilerOptions(request.buildUnit(), languageLevel));
        CompilationUnit unit = (CompilationUnit) parser.createAST(null);
        PackageDeclaration packageDeclaration = unit.getPackage();
        String packageName = packageDeclaration == null ? "" : packageDeclaration.getName().getFullyQualifiedName();
        List<AbstractTypeDeclaration> types = (List<AbstractTypeDeclaration>) (List<?>) unit.types();
        AbstractTypeDeclaration primary = types.stream().filter(value -> Modifier.isPublic(value.getModifiers()))
                .findFirst().orElse(types.isEmpty() ? null : types.getFirst());
        String fileName;
        String primaryQualifiedName = null;
        if (primary != null) {
            fileName = primary.getName().getIdentifier() + ".java";
            primaryQualifiedName = packageName.isBlank() ? primary.getName().getIdentifier()
                    : packageName + "." + primary.getName().getIdentifier();
        } else if (request.source().text().contains("module ")
                || request.source().text().contains("open module ")) {
            fileName = "module-info.java";
        } else {
            fileName = "package-info.java";
        }
        String unitName = packageName.isBlank() ? fileName : packageName.replace('.', '/') + "/" + fileName;
        Set<String> declaredQualifiedNames = types.stream().map(value -> packageName.isBlank()
                ? value.getName().getIdentifier()
                : packageName + "." + value.getName().getIdentifier())
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        return new UnitLayout(unitName, packageName, primaryQualifiedName, declaredQualifiedNames);
    }

    @Override
    public void close() {
        if (closed) throw new IllegalStateException("Eclipse JDT project environment was already closed");
        closed = true;
        environmentCache.clear();
        try {
            Path verified = sessionRoot.toAbsolutePath().normalize();
            if (!verified.getFileName().toString().startsWith("mono2micro-jdt-session-"))
                throw new IllegalStateException("Refusing to delete an unverified JDT session directory");
            try (var paths = Files.walk(verified)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to delete the Eclipse JDT session directory", exception);
        }
    }

    private void ensureOpen() {
        if (closed) throw new IllegalStateException("Eclipse JDT project environment is closed");
    }

    private void requireWithinSession(Path path) {
        if (!path.startsWith(sessionRoot))
            throw new IllegalStateException("Materialized JDT path escaped its session directory");
    }

    record UnitInput(ParseRequest request, String semanticModuleId, Path materializedRoot,
                     Path materializedFile, String unitName, String packageName,
                     String primaryQualifiedName, Set<String> declaredQualifiedNames,
                     boolean isolatedFallback) { }

    record BuildUnitEnvironment(List<String> classpath, List<String> modulePath, List<String> binaryEntries,
                                 List<String> sourcePaths, List<String> sourceEncodings,
                                 Map<String, String> compilerOptions, int languageLevel,
                                 Map<String, String> binaryOrigins,
                                 JdtPlatformReleaseSymbols platformSymbols, boolean resolveBindings) { }

    private record UnitLayout(String unitName, String packageName, String primaryQualifiedName,
                              Set<String> declaredQualifiedNames) { }

    private record PlannedInput(ParseRequest request, UnitLayout layout) { }

    private record EnvironmentKey(String semanticModuleId, String collisionSourceId,
                                  boolean resolveBindings) { }
}
