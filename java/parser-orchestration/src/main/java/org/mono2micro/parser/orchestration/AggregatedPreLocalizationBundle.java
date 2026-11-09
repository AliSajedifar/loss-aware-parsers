package org.mono2micro.parser.orchestration;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.mono2micro.parser.representation.RepresentationBundle;

/**
 * Opaque run-level state whose source-binding aliases have not yet been consumed. The raw bundle
 * and alias registry are deliberately package-private so neither can reach serialization or an
 * adapter without passing through {@link RunLevelReferenceLocalizer}.
 */
public final class AggregatedPreLocalizationBundle {
    private final RepresentationBundle delegate;
    private final Map<String, Map<String, List<String>>> localReferenceAliasesByModule;
    private final Map<String, String> sourceModuleOwnership;
    private final Map<String, List<String>> moduleDependencies;

    AggregatedPreLocalizationBundle(RepresentationBundle delegate,
                                    Map<String, Map<String, List<String>>> localReferenceAliasesByModule,
                                    Map<String, String> sourceModuleOwnership,
                                    Map<String, List<String>> moduleDependencies) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        java.util.TreeMap<String, Map<String, List<String>>> aliases = new java.util.TreeMap<>();
        Objects.requireNonNull(localReferenceAliasesByModule,
                "localReferenceAliasesByModule").forEach((module, values) -> {
            java.util.TreeMap<String, List<String>> moduleAliases = new java.util.TreeMap<>();
            values.forEach((alias, canonicalIds) ->
                    moduleAliases.put(alias, List.copyOf(canonicalIds)));
            aliases.put(module, Map.copyOf(moduleAliases));
        });
        this.localReferenceAliasesByModule = Map.copyOf(aliases);
        this.sourceModuleOwnership = Map.copyOf(Objects.requireNonNull(
                sourceModuleOwnership, "sourceModuleOwnership"));
        java.util.TreeMap<String, List<String>> dependencies = new java.util.TreeMap<>();
        Objects.requireNonNull(moduleDependencies, "moduleDependencies").forEach((module, values) ->
                dependencies.put(module, List.copyOf(values)));
        this.moduleDependencies = Map.copyOf(dependencies);
    }

    RepresentationBundle unwrapForLocalization() { return delegate; }

    Map<String, Map<String, List<String>>> localReferenceAliasesForLocalization() {
        return localReferenceAliasesByModule;
    }

    Map<String, String> sourceModuleOwnershipForLocalization() {
        return sourceModuleOwnership;
    }

    Map<String, List<String>> moduleDependenciesForLocalization() {
        return moduleDependencies;
    }
}
