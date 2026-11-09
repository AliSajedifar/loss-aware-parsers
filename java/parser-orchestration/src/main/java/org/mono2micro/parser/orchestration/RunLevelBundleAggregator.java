package org.mono2micro.parser.orchestration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import org.mono2micro.parser.contract.AnalysisMode;
import org.mono2micro.parser.coverage.CoverageEvent;
import org.mono2micro.parser.coverage.CoverageInvariantStatus;
import org.mono2micro.parser.coverage.CoverageSummary;
import org.mono2micro.parser.representation.AnalysisManifest;
import org.mono2micro.parser.representation.BuildUnitRecord;
import org.mono2micro.parser.representation.RepresentationBundle;

/** Deterministically consumes opaque per-file observations into one run-level bundle. */
public final class RunLevelBundleAggregator {
    public AggregatedPreLocalizationBundle aggregate(List<PreLocalizationBundle> inputs) {
        return aggregate(inputs, Map.of(), Map.of());
    }

    public AggregatedPreLocalizationBundle aggregate(
            List<PreLocalizationBundle> inputs,
            Map<String, String> sourceModuleOwnership,
            Map<String, List<String>> moduleDependencies) {
        return aggregate(inputs, sourceModuleOwnership, moduleDependencies, List.of(), Map.of());
    }

    public AggregatedPreLocalizationBundle aggregate(
            List<PreLocalizationBundle> inputs,
            Map<String, String> sourceModuleOwnership,
            Map<String, List<String>> moduleDependencies,
            List<BuildUnitRecord> supplementaryBuildUnits,
            Map<String, String> preparedModuleBuildUnits) {
        if (inputs.isEmpty()) throw new IllegalArgumentException("A run-level bundle requires an analyzed file");
        List<RepresentationBundle> bundles = inputs.stream().map(PreLocalizationBundle::unwrap).toList();
        AnalysisManifest first = bundles.getFirst().analysis();
        for (RepresentationBundle input : bundles) {
            AnalysisManifest candidate = input.analysis();
            if (!first.analysisId().equals(candidate.analysisId())
                    || !first.scientificConfigHash().equals(candidate.scientificConfigHash())
                    || !first.implementationConfigHash().equals(candidate.implementationConfigHash())
                    || !first.semanticEnvironment().equals(candidate.semanticEnvironment())
                    || !first.scopeManifestHash().equals(candidate.scopeManifestHash())) {
                throw new IllegalArgumentException("Per-file result does not belong to the same AnalysisRequest");
            }
        }
        AnalysisMode achieved = bundles.stream().anyMatch(value ->
                value.analysis().achievedMode() == AnalysisMode.DEGRADED)
                ? AnalysisMode.DEGRADED : AnalysisMode.FULL;
        AnalysisManifest analysis = new AnalysisManifest(first.analysisId(), first.schemaVersion(),
                first.identityVersion(), first.requestedMode(), achieved, first.scientificConfigHash(),
                first.implementationConfigHash(), first.scopeManifestHash(), first.semanticEnvironment(),
                first.activeRequirements(), first.activeProfiles());

        List<BuildUnitRecord> buildUnits = new ArrayList<>(
                unique(bundles, RepresentationBundle::buildUnits, value -> value.id()));
        Set<String> unitIds = buildUnits.stream().map(BuildUnitRecord::id)
                .collect(java.util.stream.Collectors.toCollection(java.util.HashSet::new));
        Set<String> snapshotIds = bundles.stream().flatMap(bundle -> bundle.repositorySnapshots().stream())
                .map(value -> value.id()).collect(java.util.stream.Collectors.toSet());
        for (BuildUnitRecord unit : supplementaryBuildUnits) {
            var key = org.mono2micro.parser.identity.IdentityKeyBuilders.buildUnit(
                    unit.repositorySnapshotId(), unit.buildSystem(), unit.modulePath());
            if (!unitIds.add(unit.id()) || !snapshotIds.contains(unit.repositorySnapshotId())
                    || !preparedModuleBuildUnits.containsValue(unit.id())
                    || !key.canonicalString().equals(unit.semanticKey())
                    || !new org.mono2micro.parser.identity.IdentityService().idFor(key).value().equals(unit.id()))
                throw new IllegalArgumentException("Duplicate, conflicting or unknown supplementary BuildUnit");
            buildUnits.add(unit);
        }
        RepresentationBundle aggregate = new RepresentationBundle(analysis,
                unique(bundles, RepresentationBundle::repositorySnapshots, value -> value.id()),
                buildUnits,
                unique(bundles, RepresentationBundle::sourceRoots, value -> value.id()),
                unique(bundles, RepresentationBundle::scopeDecisions, value -> value.id()),
                unique(bundles, RepresentationBundle::sourceFiles, value -> value.id()),
                unique(bundles, RepresentationBundle::entities, value -> value.id()),
                unique(bundles, RepresentationBundle::javaTypes, value -> value.entityId()),
                unique(bundles, RepresentationBundle::executables, value -> value.entityId()),
                unique(bundles, RepresentationBundle::fields, value -> value.entityId()),
                unique(bundles, RepresentationBundle::annotationFacts, value -> value.id()),
                unique(bundles, RepresentationBundle::lexicalFacts, value -> value.id()),
                unique(bundles, RepresentationBundle::commentFacts, value -> value.id()),
                unique(bundles, RepresentationBundle::invocationSites, value -> value.id()),
                unique(bundles, RepresentationBundle::relations, value -> value.id()),
                unique(bundles, RepresentationBundle::diagnostics, value -> value.diagnosticId()),
                coverage(bundles), unique(bundles, RepresentationBundle::extensions, value -> value.id()));
        Visibility visibility = visibility(
                aggregate, sourceModuleOwnership, moduleDependencies);
        aggregate = canonicalBuildUnitVisibility(aggregate, visibility, preparedModuleBuildUnits);
        Map<String, Map<String, List<String>>> aliases = aliases(
                inputs, aggregate, visibility.sourceOwnership());
        return new AggregatedPreLocalizationBundle(aggregate, aliases,
                visibility.sourceOwnership(), visibility.dependencies());
    }

    private Visibility visibility(
            RepresentationBundle aggregate,
            Map<String, String> suppliedOwnership,
            Map<String, List<String>> suppliedDependencies) {
        Map<String, String> ownership = new TreeMap<>();
        if (suppliedOwnership.isEmpty()) {
            Map<String, String> unitsByRoot = aggregate.sourceRoots().stream().collect(
                    java.util.stream.Collectors.toMap(value -> value.id(), value -> value.buildUnitId()));
            aggregate.sourceFiles().forEach(file -> {
                String unit = unitsByRoot.get(file.sourceRootId());
                if (unit == null)
                    throw new IllegalArgumentException(
                            "Run-level source file has no build-unit ownership");
                ownership.put(file.id(), unit);
            });
        } else {
            ownership.putAll(suppliedOwnership);
        }
        Set<String> sourceIds = aggregate.sourceFiles().stream().map(value -> value.id())
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        if (!ownership.keySet().equals(sourceIds)
                || ownership.values().stream().anyMatch(value -> value == null || value.isBlank()))
            throw new IllegalArgumentException(
                    "Run-level source-module ownership must cover the exact source universe");

        Map<String, List<String>> dependencies = new TreeMap<>();
        if (suppliedDependencies.isEmpty() && suppliedOwnership.isEmpty()) {
            // Default callers still have an authoritative graph: the declared canonical
            // BuildUnit edges. Resolve it only now, when every endpoint is represented.
            Map<String, String> paths = new TreeMap<>();
            Map<String, List<String>> edges = new TreeMap<>();
            aggregate.buildUnits().forEach(unit -> {
                paths.put(unit.id(), unit.modulePath());
                edges.put(unit.id(), unit.dependencyEdges());
            });
            Map<String, String> roots = new TreeMap<>();
            aggregate.sourceRoots().forEach(root -> roots.put(root.id(), root.buildUnitId()));
            Map<String, String> files = new TreeMap<>();
            aggregate.sourceFiles().forEach(file -> files.put(file.id(), file.sourceRootId()));
            org.mono2micro.parser.validation.AuthoritativeModuleVisibility
                    .fromCanonical(paths, edges, roots, files);
            Map<String, String> moduleIds = new TreeMap<>();
            paths.forEach((id, path) -> { moduleIds.put(id, id); moduleIds.put(path, id); });
            Map<String, Set<String>> direct = new TreeMap<>();
            paths.keySet().forEach(id -> direct.put(id, new java.util.TreeSet<>()));
            edges.forEach((carrier, values) -> values.forEach(raw -> {
                String[] endpoints = raw.strip().split("->", -1);
                String source = endpoints.length == 1 ? carrier : moduleIds.get(endpoints[0].strip());
                String target = moduleIds.get(endpoints[endpoints.length - 1].strip());
                if (!source.equals(target)) direct.get(source).add(target);
            }));
            direct.forEach((module, targets) -> dependencies.put(module, List.copyOf(targets)));
        }
        suppliedDependencies.forEach((module, values) -> dependencies.put(module,
                values.stream().filter(value -> !value.equals(module)).distinct().sorted().toList()));
        ownership.values().forEach(module -> dependencies.putIfAbsent(module, List.of()));
        dependencies.forEach((module, values) -> values.forEach(dependency -> {
            if (!dependencies.containsKey(dependency))
                throw new IllegalArgumentException(
                        "Run-level module dependency targets an unknown semantic module");
        }));
        return new Visibility(Map.copyOf(ownership), Map.copyOf(dependencies));
    }

    /**
     * Projects declared semantic-module edges onto their canonical BuildUnit owners, including
     * prepared resolution-only owners when supplied. Exact localization continues to use
     * the finer semantic-module graph; this projection is a necessary canonical superset and
     * cannot admit a sibling alias.
     */
    private RepresentationBundle canonicalBuildUnitVisibility(
            RepresentationBundle input, Visibility visibility,
            Map<String, String> preparedModuleBuildUnits) {
        Map<String, String> unitsByRoot = input.sourceRoots().stream().collect(
                java.util.stream.Collectors.toMap(value -> value.id(),
                        value -> value.buildUnitId()));
        Map<String, String> unitsByFile = new TreeMap<>();
        input.sourceFiles().forEach(file -> {
            String unit = unitsByRoot.get(file.sourceRootId());
            if (unit == null) {
                throw new IllegalArgumentException(
                        "Run-level source file has no canonical BuildUnit");
            }
            unitsByFile.put(file.id(), unit);
        });
        Map<String, String> unitsByModule = new TreeMap<>();
        if (!preparedModuleBuildUnits.isEmpty()) {
            Set<String> unitIds = input.buildUnits().stream().map(BuildUnitRecord::id)
                    .collect(java.util.stream.Collectors.toSet());
            if (!preparedModuleBuildUnits.keySet().equals(visibility.dependencies().keySet())
                    || !Set.copyOf(preparedModuleBuildUnits.values()).equals(unitIds))
                throw new IllegalArgumentException("Prepared module owners must cover the exact BuildUnit universe");
            unitsByModule.putAll(preparedModuleBuildUnits);
        }
        visibility.sourceOwnership().forEach((file, module) -> {
            String unit = unitsByFile.get(file);
            if (unit == null) {
                throw new IllegalArgumentException(
                        "Semantic-module ownership names a non-emitted source file");
            }
            String previous = unitsByModule.putIfAbsent(module, unit);
            if (previous != null && !previous.equals(unit)) {
                throw new IllegalArgumentException(
                        "One semantic module spans multiple canonical BuildUnits");
            }
        });

        Map<String, java.util.SortedSet<String>> edgesByUnit = new TreeMap<>();
        input.buildUnits().forEach(unit -> edgesByUnit.put(unit.id(),
                new java.util.TreeSet<>(unit.dependencyEdges())));
        // Preserve already declared direct edges in their original representation. A semantic
        // module projection adds only edges not already represented by a path, ID or arrow.
        Map<String, String> unitAliases = new TreeMap<>();
        input.buildUnits().forEach(unit -> {
            unitAliases.put(unit.id(), unit.id());
            unitAliases.put(unit.modulePath(), unit.id());
        });
        Map<String, Set<String>> declared = new TreeMap<>();
        input.buildUnits().forEach(unit -> declared.put(unit.id(), new java.util.HashSet<>()));
        input.buildUnits().forEach(unit -> unit.dependencyEdges().forEach(raw -> {
            String[] endpoints = raw.strip().split("->", -1);
            String source = endpoints.length == 1 ? unit.id() : unitAliases.get(endpoints[0].strip());
            String target = unitAliases.get(endpoints[endpoints.length - 1].strip());
            if (endpoints.length > 2 || source == null || target == null)
                throw new IllegalArgumentException("Declared dependency has unknown or malformed endpoints");
            declared.get(source).add(target);
        }));
        visibility.dependencies().forEach((sourceModule, dependencies) -> {
            String sourceUnit = unitsByModule.get(sourceModule);
            if (sourceUnit == null) return;
            for (String dependency : dependencies) {
                String targetUnit = unitsByModule.get(dependency);
                if (targetUnit != null && !sourceUnit.equals(targetUnit)
                        && !declared.get(sourceUnit).contains(targetUnit)) {
                    edgesByUnit.get(sourceUnit).add(targetUnit);
                }
            }
        });
        List<BuildUnitRecord> buildUnits = input.buildUnits().stream().map(unit ->
                new BuildUnitRecord(unit.id(), unit.semanticKey(), unit.repositorySnapshotId(),
                        unit.buildSystem(), unit.modulePath(), unit.compilerLevel(),
                        unit.compilerOptions(), unit.orderedClasspath(), unit.orderedModulePath(),
                        List.copyOf(edgesByUnit.get(unit.id())), unit.environmentHash(),
                        unit.completenessStatus(), unit.diagnosticIds(), unit.requirementRefs()))
                .toList();
        return new RepresentationBundle(input.analysis(), input.repositorySnapshots(), buildUnits,
                input.sourceRoots(), input.scopeDecisions(), input.sourceFiles(), input.entities(),
                input.javaTypes(), input.executables(), input.fields(), input.annotationFacts(),
                input.lexicalFacts(), input.commentFacts(), input.invocationSites(),
                input.relations(), input.diagnostics(), input.coverage(), input.extensions());
    }

    /**
     * Indexes each exact frontend alias once in the semantic module that owns its declaration.
     * An alias is lookup metadata: repeating the same spelling in another module adds a candidate
     * to that module's bucket and never copies or renames the canonical entity.
     */
    private Map<String, Map<String, List<String>>> aliases(
            List<PreLocalizationBundle> inputs, RepresentationBundle aggregate,
            Map<String, String> sourceOwnership) {
        Map<String, org.mono2micro.parser.representation.EntityRecord> entities =
                aggregate.entities().stream().collect(java.util.stream.Collectors.toMap(
                        value -> value.id(), value -> value));
        Map<String, Map<String, java.util.SortedSet<String>>> grouped = new TreeMap<>();
        for (PreLocalizationBundle input : inputs) {
            input.localReferenceAliases().forEach((alias, canonicalId) -> {
                if (!alias.matches("external:[0-9a-f]{64}"))
                    throw new IllegalArgumentException("Invalid run-level local-reference alias");
                var entity = entities.get(canonicalId);
                if (entity == null || !"INCLUDED".equals(entity.inclusionState()))
                    throw new IllegalArgumentException(
                            "Run-level local-reference alias does not identify one admitted entity");
                String module = sourceOwnership.get(entity.fileId());
                if (module == null)
                    throw new IllegalArgumentException(
                            "Run-level local-reference declaration has no semantic-module owner");
                grouped.computeIfAbsent(module, ignored -> new TreeMap<>())
                        .computeIfAbsent(alias, ignored -> new java.util.TreeSet<>())
                        .add(canonicalId);
            });
        }
        Map<String, Map<String, List<String>>> aliases = new TreeMap<>();
        grouped.forEach((module, values) -> {
            Map<String, List<String>> moduleAliases = new TreeMap<>();
            values.forEach((alias, canonicalIds) ->
                    moduleAliases.put(alias, List.copyOf(canonicalIds)));
            aliases.put(module, Map.copyOf(moduleAliases));
        });
        return Map.copyOf(aliases);
    }

    private CoverageSummary coverage(List<RepresentationBundle> inputs) {
        Map<String, CoverageEvent> events = new LinkedHashMap<>();
        Map<String, Long> denominatorCounts = new TreeMap<>();
        long unobservable = 0;
        for (RepresentationBundle input : inputs) {
            CoverageSummary coverage = input.coverage();
            if (!coverage.conserved()) throw new IllegalArgumentException("Cannot aggregate non-conserving coverage");
            unobservable += coverage.unobservableDenominators();
            coverage.denominatorDefinitions().forEach((key, definition) ->
                    denominatorCounts.merge(key, parseCount(definition), Long::sum));
            for (CoverageEvent event : coverage.events()) {
                String key = event.candidate().canonicalString();
                CoverageEvent previous = events.putIfAbsent(key, event);
                if (previous != null) throw new IllegalArgumentException(
                        "Duplicate run-level coverage candidate: " + key);
            }
        }
        Map<String, String> definitions = new TreeMap<>();
        denominatorCounts.forEach((key, count) -> definitions.put(key, "count=" + count));
        Map<String, Boolean> checks;
        if (definitions.keySet().stream().anyMatch(key -> key.contains("."))) {
            checks = new TreeMap<>();
            definitions.keySet().forEach(key -> checks.put(key, true));
        } else {
            checks = Map.of("candidate_terminalization", true, "bucket_sum", true,
                    "denominator_conservation", true);
        }
        List<CoverageEvent> orderedEvents = events.values().stream().sorted().toList();
        long count = orderedEvents.size();
        return new CoverageSummary("2.0.0", count, count, CoverageSummary.terminalBucketsFor(orderedEvents),
                unobservable, true, orderedEvents, definitions, checks, 0,
                CoverageInvariantStatus.SATISFIED,
                List.of("JPR-COV-001", "JPR-DIAG-001", "JPR-VAL-001"));
    }

    private long parseCount(String definition) {
        if (definition == null || !definition.startsWith("count="))
            throw new IllegalArgumentException("Unsupported denominator definition: " + definition);
        return Long.parseLong(definition.substring("count=".length()));
    }

    private <T> List<T> unique(List<RepresentationBundle> inputs,
                               Function<RepresentationBundle, List<T>> family,
                               Function<T, String> identity) {
        Map<String, T> records = new LinkedHashMap<>();
        for (RepresentationBundle input : inputs) for (T value : family.apply(input)) {
            String key = identity.apply(value);
            T previous = records.putIfAbsent(key, value);
            if (previous != null && !previous.equals(value))
                throw new IllegalArgumentException("Conflicting run-level record: " + key);
        }
        return new ArrayList<>(records.values());
    }

    private record Visibility(Map<String, String> sourceOwnership,
                              Map<String, List<String>> dependencies) { }
}
