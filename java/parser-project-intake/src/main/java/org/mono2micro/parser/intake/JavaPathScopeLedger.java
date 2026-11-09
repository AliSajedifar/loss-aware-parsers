package org.mono2micro.parser.intake;

import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.mono2micro.parser.contract.Hashing;

/** Independently derived, numerically closed Git Java-path universe. */
public record JavaPathScopeLedger(
        String contractVersion,
        long discoveredJavaPaths,
        Map<String, Long> terminalCounts,
        List<JavaPathScopeEntry> entries,
        String ledgerSha256,
        boolean conserved) {

    public JavaPathScopeLedger {
        if (!"java-path-scope-v1".equals(contractVersion))
            throw new IllegalArgumentException("Unsupported Java scope ledger contract");
        entries = List.copyOf(entries.stream().sorted().toList());
        if (new HashSet<>(entries.stream().map(JavaPathScopeEntry::path).toList()).size() != entries.size())
            throw new IllegalArgumentException("A Java path has more than one scope terminal");
        Map<String, Long> derivedCounts = counts(entries);
        long derivedDiscovered = entries.size();
        String derivedHash = hash(entries);
        boolean derivedConserved = derivedCounts.values().stream().mapToLong(Long::longValue).sum()
                == derivedDiscovered;
        if (discoveredJavaPaths != derivedDiscovered || !derivedCounts.equals(terminalCounts)
                || !derivedHash.equals(ledgerSha256) || conserved != derivedConserved) {
            throw new IllegalArgumentException("Java scope ledger verdict fields are not derived from entries");
        }
        terminalCounts = Map.copyOf(new TreeMap<>(terminalCounts));
    }

    public static JavaPathScopeLedger of(List<JavaPathScopeEntry> entries) {
        List<JavaPathScopeEntry> ordered = entries.stream().sorted().toList();
        return new JavaPathScopeLedger("java-path-scope-v1", ordered.size(), counts(ordered), ordered,
                hash(ordered), true);
    }

    public long admittedProductionCount() {
        return terminalCounts.getOrDefault(JavaPathScopeTerminal.ADMITTED_PRODUCTION.name(), 0L);
    }

    public static JavaPathScopeLedger admittedInventoryOnly(SourceInventoryManifest inventory) {
        return of(inventory.entries().stream().map(entry -> new JavaPathScopeEntry(entry.path(),
                JavaPathScopeTerminal.ADMITTED_PRODUCTION, "sealed-source-inventory")).toList());
    }

    public static JavaPathScopeLedger resolutionOnly(RepositorySnapshotManifest snapshot) {
        return of(snapshot.entries().stream().map(RepositoryContentEntry::path)
                .filter(path -> path.endsWith(".java"))
                .map(path -> new JavaPathScopeEntry(path, JavaPathScopeTerminal.RESOLUTION_ONLY,
                        "authority-resolution-only-build-root")).toList());
    }

    /** Combines non-overlapping build-root views of the same Git discovery universe. */
    public static JavaPathScopeLedger merge(List<JavaPathScopeLedger> ledgers) {
        if (ledgers == null || ledgers.isEmpty()) throw new IllegalArgumentException("Scope ledgers are required");
        Map<String, List<JavaPathScopeEntry>> byPath = new TreeMap<>();
        ledgers.forEach(ledger -> ledger.entries().forEach(entry ->
                byPath.computeIfAbsent(entry.path(), ignored -> new java.util.ArrayList<>()).add(entry)));
        int expected = ledgers.getFirst().entries().size();
        if (byPath.size() != expected || ledgers.stream().anyMatch(ledger -> ledger.entries().size() != expected))
            throw new IllegalArgumentException("Build-root scope ledgers do not share one Git Java universe");
        return of(byPath.values().stream().map(entries -> entries.stream()
                .min(java.util.Comparator.comparingInt(entry -> priority(entry.terminal())))
                .orElseThrow()).toList());
    }

    private static int priority(JavaPathScopeTerminal terminal) {
        return switch (terminal) {
            case ADMITTED_PRODUCTION -> 0;
            case RESOLUTION_ONLY -> 1;
            case EXCLUDED_TEST -> 2;
            case EXCLUDED_GENERATED -> 3;
            case EXCLUDED_OPERATIONAL -> 4;
            case EXCLUDED_DORMANT -> 5;
            case EXCLUDED_SHARED_OR_AUXILIARY -> 6;
            case UNSUPPORTED_SOURCE_ROLE -> 7;
            case SCOPE_UNRESOLVED -> 8;
        };
    }

    private static Map<String, Long> counts(List<JavaPathScopeEntry> entries) {
        EnumMap<JavaPathScopeTerminal, Long> counts = new EnumMap<>(JavaPathScopeTerminal.class);
        for (JavaPathScopeTerminal terminal : JavaPathScopeTerminal.values()) counts.put(terminal, 0L);
        entries.forEach(entry -> counts.merge(entry.terminal(), 1L, Long::sum));
        TreeMap<String, Long> result = new TreeMap<>();
        counts.forEach((terminal, count) -> result.put(terminal.name(), count));
        return Map.copyOf(result);
    }

    private static String hash(List<JavaPathScopeEntry> entries) {
        return Hashing.sha256Hex("java-path-scope-v1\n" + entries.stream()
                .map(entry -> entry.path() + "\t" + entry.terminal() + "\t" + entry.authorityBasis())
                .collect(java.util.stream.Collectors.joining("\n")));
    }
}
