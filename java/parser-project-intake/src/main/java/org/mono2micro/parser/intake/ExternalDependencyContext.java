package org.mono2micro.parser.intake;

import java.util.List;
import java.util.HashSet;
import java.util.Set;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.contract.M2mCanonical;

/** Explicit source-analysis input policy; unavailable coordinates are never binary artifacts. */
public record ExternalDependencyContext(String policy, List<Dependency> dependencies) {
    public static final String STRICT = "REQUIRE_MATERIALIZED_EXTERNALS";
    public static final String PARTIAL = "ALLOW_DECLARED_EXTERNAL_GAPS_V1";

    public ExternalDependencyContext {
        if (!STRICT.equals(policy) && !PARTIAL.equals(policy))
            throw new IllegalArgumentException("Unknown external dependency policy");
        dependencies = List.copyOf(dependencies).stream().sorted(java.util.Comparator
                .comparing(Dependency::authorityModuleId).thenComparing(Dependency::coordinate)).toList();
        Set<String> keys = new HashSet<>();
        for (var dependency : dependencies) {
            if (!keys.add(dependency.authorityModuleId() + "\n" + dependency.coordinate()))
                throw new IllegalArgumentException("Duplicate declared external dependency");
            if (STRICT.equals(policy) && dependency.unavailable())
                throw new IllegalArgumentException("Strict classpath requires materialized external dependencies");
        }
    }

    public record Dependency(String authorityModuleId, String coordinate, String availability,
                             String reason, List<String> dependencyPath, String transitiveClosure) {
        public Dependency {
            authorityModuleId = IntakeText.requireText(authorityModuleId, "dependency module");
            coordinate = IntakeText.requireText(coordinate, "dependency coordinate");
            reason = IntakeText.requireText(reason, "dependency evidence reason");
            dependencyPath = List.copyOf(dependencyPath);
            if (dependencyPath.isEmpty() || dependencyPath.stream().anyMatch(String::isBlank)
                    || !dependencyPath.getFirst().equals(authorityModuleId)
                    || !dependencyPath.getLast().equals(coordinate))
                throw new IllegalArgumentException("Dependency path must join its requesting module and coordinate");
            if (!Set.of("MATERIALIZED", "UNAVAILABLE").contains(availability))
                throw new IllegalArgumentException("Unknown dependency availability");
            if (!(availability.equals("UNAVAILABLE") ? "UNKNOWN" : "OBSERVED").equals(transitiveClosure))
                throw new IllegalArgumentException("Unavailable transitive closure must remain UNKNOWN");
        }
        public boolean unavailable() { return availability.equals("UNAVAILABLE"); }
    }

    public boolean incomplete() { return dependencies.stream().anyMatch(Dependency::unavailable); }

    void validate(List<AuthorityBoundBuildRootSliceRequest.Module> modules,
                  List<AuthorityBoundBuildRootSliceRequest.ClasspathEntry> classpath) {
        Set<String> declared = new HashSet<>();
        for (var dependency : dependencies) {
            var module = modules.stream().filter(value -> value.authorityModuleId().equals(
                    dependency.authorityModuleId())).findFirst().orElseThrow(() ->
                    new IllegalArgumentException("Dependency requesting module is absent"));
            Set<String> available = module.classpathOrdinals().stream().map(index -> classpath.get(index).coordinate())
                    .collect(java.util.stream.Collectors.toSet());
            if (dependency.unavailable() == available.contains(dependency.coordinate()))
                throw new IllegalArgumentException("Declared availability differs from materialized module classpath: "
                        + dependency.coordinate());
            declared.add(dependency.authorityModuleId() + "\n" + dependency.coordinate());
        }
        for (var module : modules) for (int ordinal : module.classpathOrdinals())
            if (!declared.contains(module.authorityModuleId() + "\n" + classpath.get(ordinal).coordinate()))
                throw new IllegalArgumentException("Materialized module dependency lacks a declaration");
    }

    public String canonical() {
        return M2mCanonical.segment("policy", policy) + M2mCanonical.list(dependencies.stream().map(value ->
                M2mCanonical.segment("module", value.authorityModuleId())
                + M2mCanonical.segment("coordinate", value.coordinate())
                + M2mCanonical.segment("availability", value.availability())
                + M2mCanonical.segment("reason", value.reason())
                + M2mCanonical.list(value.dependencyPath())
                + M2mCanonical.segment("transitive", value.transitiveClosure())).toList());
    }
    public String sha256() { return Hashing.sha256Hex(canonical()); }
}
