package org.mono2micro.parser.validation;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Replays source-module ownership and internal dependency visibility from canonical records. */
public final class AuthoritativeModuleVisibility {
    private AuthoritativeModuleVisibility() { }

    public static Graph fromCanonical(
            Map<String, String> modulePaths,
            Map<String, List<String>> dependencyEdges,
            Map<String, String> rootModules,
            Map<String, String> fileRoots) {
        return fromCanonical(modulePaths, dependencyEdges, Map.of(), rootModules, fileRoots);
    }

    /**
     * Replays module ownership, declared internal dependency visibility, and the sealed external
     * classpath membership of every persisted module.
     *
     * <p>{@code moduleClasspathOrigins} carries, per canonical build unit, the exact
     * content-addressed identities that unit compiled against. A module that appears in the map
     * has classpath evidence and is answered from that evidence alone: an empty list is a legal
     * empty classpath, not a wildcard. A module absent from the map has no persisted classpath
     * evidence, and external-origin questions about it are simply not answered here rather than
     * being invented from a repository-wide union.
     */
    public static Graph fromCanonical(
            Map<String, String> modulePaths,
            Map<String, List<String>> dependencyEdges,
            Map<String, List<String>> moduleClasspathOrigins,
            Map<String, String> rootModules,
            Map<String, String> fileRoots) {
        if (!modulePaths.keySet().equals(dependencyEdges.keySet()))
            throw invalid("Build-unit paths and dependency edges cover different modules");
        Map<String, String> aliases = new HashMap<>();
        modulePaths.forEach((id, path) -> {
            require(id, "build-unit ID");
            require(path, "build-unit module path");
            putUnique(aliases, id, id);
            putUnique(aliases, path, id);
        });

        Map<String, Set<String>> direct = new TreeMap<>();
        modulePaths.keySet().forEach(id -> direct.put(id, new HashSet<>()));
        dependencyEdges.forEach((carrier, edges) -> {
            if (!modulePaths.containsKey(carrier))
                throw invalid("Dependency carrier is not a canonical build unit: " + carrier);
            for (String raw : edges) {
                require(raw, "dependency edge");
                String edge = raw.strip();
                int arrow = edge.indexOf("->");
                if (arrow < 0) {
                    direct.get(carrier).add(resolve(aliases, edge));
                } else {
                    if (arrow != edge.lastIndexOf("->"))
                        throw invalid("Dependency edge has multiple arrows: " + edge);
                    String source = resolve(aliases, edge.substring(0, arrow).strip());
                    String target = resolve(aliases, edge.substring(arrow + 2).strip());
                    direct.get(source).add(target);
                }
            }
        });
        direct.forEach((id, values) -> values.remove(id));

        Map<String, String> ownership = new TreeMap<>();
        fileRoots.forEach((file, root) -> {
            String module = rootModules.get(root);
            if (module == null || !modulePaths.containsKey(module))
                throw invalid("Source file has no canonical build-unit ownership: " + file);
            ownership.put(file, module);
        });
        if (!rootModules.values().stream().allMatch(modulePaths::containsKey))
            throw invalid("Source root names an unknown build unit");

        Map<String, Set<String>> reachable = new TreeMap<>();
        for (String module : modulePaths.keySet()) {
            Set<String> visible = new HashSet<>();
            ArrayDeque<String> pending = new ArrayDeque<>();
            pending.add(module);
            while (!pending.isEmpty()) {
                String next = pending.removeFirst();
                if (!visible.add(next)) continue;
                pending.addAll(direct.getOrDefault(next, Set.of()));
            }
            reachable.put(module, Set.copyOf(visible));
        }
        Map<String, Set<String>> sealed = new TreeMap<>();
        moduleClasspathOrigins.forEach((module, origins) -> {
            if (!modulePaths.containsKey(module))
                throw invalid("Classpath evidence names an unknown build unit: " + module);
            Set<String> entries = new HashSet<>();
            for (String origin : origins) {
                require(origin, "external classpath origin");
                entries.add(origin.strip());
            }
            sealed.put(module, Set.copyOf(entries));
        });
        return new Graph(Map.copyOf(ownership), Map.copyOf(reachable), Map.copyOf(sealed));
    }

    private static String resolve(Map<String, String> aliases, String value) {
        String resolved = aliases.get(value);
        if (resolved == null)
            throw invalid("Dependency edge names an unknown or ambiguous build unit: " + value);
        return resolved;
    }

    private static void putUnique(Map<String, String> aliases, String alias, String id) {
        String previous = aliases.putIfAbsent(alias, id);
        if (previous != null && !previous.equals(id))
            throw invalid("Build-unit identity/path alias is ambiguous: " + alias);
    }

    private static void require(String value, String label) {
        if (value == null || value.isBlank()) throw invalid(label + " is required");
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }

    public record Graph(Map<String, String> sourceOwnership,
                        Map<String, Set<String>> reachableModules,
                        Map<String, Set<String>> sealedClasspathOrigins) {
        /** The frozen Schema 2.1 platform authority is visible to every admitted module. */
        private static final String PLATFORM = "java.base";
        private static final java.util.regex.Pattern RELEASE_PLATFORM =
                java.util.regex.Pattern.compile("java-se-api:[0-9]+@sha256:[0-9a-f]{64}");
        private static final String TRANSIENT_SOURCE_BINDING_PREFIX = "jdt-source-binding@sha256:";

        public Graph(Map<String, String> sourceOwnership,
                     Map<String, Set<String>> reachableModules) {
            this(sourceOwnership, reachableModules, Map.of());
        }

        public Graph {
            sourceOwnership = Map.copyOf(sourceOwnership);
            reachableModules = Map.copyOf(reachableModules);
            sealedClasspathOrigins = Map.copyOf(sealedClasspathOrigins);
        }

        public boolean visible(String sourceFileId, String targetFileId) {
            // Invalid references must reach the validator's controlled diagnostic. Immutable
            // ownership maps reject null keys before an ordinary missing-ownership check.
            if (sourceFileId == null || targetFileId == null) return false;
            String source = sourceOwnership.get(sourceFileId);
            String target = sourceOwnership.get(targetFileId);
            return source != null && target != null
                    && reachableModules.getOrDefault(source, Set.of()).contains(target);
        }

        /** The canonical build unit that owns a source file, or {@code null} when unowned. */
        public String moduleOf(String sourceFileId) {
            return sourceOwnership.get(sourceFileId);
        }

        /** Whether persisted per-module classpath evidence exists for this file's owner. */
        public boolean hasClasspathEvidence(String sourceFileId) {
            String module = sourceOwnership.get(sourceFileId);
            return module != null && sealedClasspathOrigins.containsKey(module);
        }

        /**
         * Whether an external artifact identity is on the caller module's own sealed classpath.
         * A dependency available only to another module is not visible here, and a module with a
         * legal empty classpath sees only the frozen platform authority.
         */
        public boolean externalOriginVisible(String sourceFileId, String origin) {
            if (origin == null || origin.isBlank()) return false;
            if (PLATFORM.equals(origin) || RELEASE_PLATFORM.matcher(origin).matches()) return true;
            // A run-local JDT source-binding token is not an artifact claim; it is a registry key
            // that run-level localization still owns, and publication eligibility rejects it
            // separately. Classpath membership is not the question it answers.
            if (origin.startsWith(TRANSIENT_SOURCE_BINDING_PREFIX)) return true;
            String module = sourceOwnership.get(sourceFileId);
            if (module == null) return false;
            Set<String> sealed = sealedClasspathOrigins.get(module);
            return sealed == null || sealed.contains(origin);
        }
    }
}
