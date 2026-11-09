package org.mono2micro.parser.coverage;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

public record CoverageSummary(
        String contractVersion,
        long observedCandidates,
        long terminalCandidates,
        Map<String, Long> terminalBuckets,
        long unobservableDenominators,
        boolean conserved,
        List<CoverageEvent> events,
        Map<String, String> denominatorDefinitions,
        Map<String, Boolean> conservationChecks,
        long silentLossCount,
        CoverageInvariantStatus invariantStatus,
        List<String> requirementRefs) {

    public CoverageSummary {
        Objects.requireNonNull(contractVersion, "contractVersion");
        terminalBuckets = Map.copyOf(new TreeMap<>(Objects.requireNonNull(terminalBuckets, "terminalBuckets")));
        events = Objects.requireNonNull(events, "events").stream().sorted().toList();
        denominatorDefinitions = Map.copyOf(new TreeMap<>(Objects.requireNonNull(
                denominatorDefinitions, "denominatorDefinitions")));
        conservationChecks = Map.copyOf(new TreeMap<>(Objects.requireNonNull(
                conservationChecks, "conservationChecks")));
        Objects.requireNonNull(invariantStatus, "invariantStatus");
        requirementRefs = Objects.requireNonNull(requirementRefs, "requirementRefs").stream().distinct().sorted().toList();
        if (requirementRefs.isEmpty()) throw new IllegalArgumentException("Coverage requirementRefs are required");
        if (observedCandidates < 0 || terminalCandidates < 0 || unobservableDenominators < 0
                || silentLossCount < 0) {
            throw new IllegalArgumentException("Coverage counts must be non-negative");
        }
        if (conserved && observedCandidates != terminalCandidates) {
            throw new IllegalArgumentException("A conserved summary must close its denominator");
        }
        if (events.size() != terminalCandidates) {
            throw new IllegalArgumentException("Coverage events must enumerate every terminal candidate");
        }
        Map<String, Long> derivedBuckets = terminalBucketsFor(events);
        if (!terminalBuckets.equals(derivedBuckets)) {
            throw new IllegalArgumentException("Coverage terminal buckets must equal the dimension/kind/status "
                    + "aggregation derived from events: " + derivedBuckets);
        }
        if (conserved && (silentLossCount != 0 || invariantStatus != CoverageInvariantStatus.SATISFIED
                || conservationChecks.values().stream().anyMatch(value -> !value))) {
            throw new IllegalArgumentException("Conserved coverage cannot contain failed checks or silent loss");
        }
    }

    /** The canonical flat representation of the required dimension/kind/status summary. */
    public static Map<String, Long> terminalBucketsFor(List<CoverageEvent> events) {
        TreeMap<String, Long> derived = new TreeMap<>();
        Objects.requireNonNull(events, "events").forEach(event -> derived.merge(
                event.candidate().dimension() + "/" + event.candidate().kind() + "/" + event.terminalState(),
                1L, Long::sum));
        return Map.copyOf(derived);
    }

    /**
     * Recomputes every canonical numeric verdict from independent denominators and terminal events.
     *
     * <p>Schema 2.1 historically defines {@code denominator_definitions} as prose. New native
     * ledgers use {@code count=N}; frozen Schema 2.1 reference bundles retain their authored prose
     * and derive the same counts from the exhaustive terminal-event universe. Mixing the two
     * encodings is rejected so a producer cannot selectively evade a numeric denominator.
     */
    public static Derived deriveCanonical(List<CoverageEvent> events, Map<String, String> definitions) {
        Objects.requireNonNull(events, "events");
        Objects.requireNonNull(definitions, "definitions");
        TreeMap<String, Long> eventCounts = new TreeMap<>();
        events.forEach(event -> eventCounts.merge(event.candidate().kind(), 1L, Long::sum));
        TreeMap<String, Boolean> checks = new TreeMap<>();
        long observedNative = 0;
        boolean numeric = definitions.values().stream().allMatch(value ->
                value != null && value.matches("count=(0|[1-9][0-9]*)"));
        boolean descriptive = definitions.values().stream().allMatch(value ->
                value != null && !value.isBlank() && !value.startsWith("count="));
        if (!numeric && !descriptive)
            throw new IllegalArgumentException("Coverage denominator definitions mix or misuse encodings");
        for (Map.Entry<String, String> definition : definitions.entrySet()) {
            String value = definition.getValue();
            long count;
            if (numeric) {
                try {
                    count = Long.parseLong(value.substring("count=".length()));
                } catch (NumberFormatException exception) {
                    throw new IllegalArgumentException("Coverage denominator is out of range: "
                            + definition, exception);
                }
            } else {
                count = eventCounts.getOrDefault(definition.getKey(), 0L);
            }
            try {
                observedNative = Math.addExact(observedNative, count);
            } catch (ArithmeticException exception) {
                throw new IllegalArgumentException("Coverage denominator total is out of range", exception);
            }
            checks.put(definition.getKey(), eventCounts.getOrDefault(definition.getKey(), 0L) == count);
        }
        boolean knownFamilies = definitions.keySet().equals(eventCounts.keySet());
        long terminal = events.size();
        long silentLoss = Math.max(0L, observedNative - terminal);
        long unobservable = events.stream().filter(event ->
                event.terminalState() == TerminalState.UNOBSERVABLE_DENOMINATOR).count();
        boolean conserved = knownFamilies && terminal == observedNative
                && checks.values().stream().allMatch(Boolean::booleanValue);
        return new Derived(observedNative, terminal, unobservable, Map.copyOf(checks), silentLoss, conserved);
    }

    public record Derived(long observedNative, long terminalCount, long unobservable,
                          Map<String, Boolean> familyChecks, long silentLoss, boolean conserved) { }
}
