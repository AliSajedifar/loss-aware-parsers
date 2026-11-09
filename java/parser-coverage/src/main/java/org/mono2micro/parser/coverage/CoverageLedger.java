package org.mono2micro.parser.coverage;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Closed coverage and information-loss ledger (JPR-COV-001).
 *
 * <p>The ledger never asserts success. {@link #assess()} derives the whole verdict from declared
 * denominators plus observed and terminalized evidence; {@link #freeze()} derives the same
 * assessment and then enforces the invariant, because the specification classifies a non-conserving
 * ledger as COVERAGE_INVARIANT_FAILURE/SILENT_LOSS that blocks acceptance.
 *
 * <p>Structural violations that are detectable at the call site — observing a candidate twice,
 * terminalizing before observing, terminalizing twice — still fail eagerly rather than being
 * deferred to the summary, which is strictly stronger than reporting them at freeze time.
 *
 * <p>An explicitly unobservable denominator stays legitimate: such a candidate is observed and
 * terminalized as {@link TerminalState#UNOBSERVABLE_DENOMINATOR}, so it conserves, and it is
 * counted in {@code unobservableDenominators} so mode policy can refuse to claim FULL. It is never
 * converted into false FULL confidence.
 */
public final class CoverageLedger {
    private final Map<CandidateKey, MutableCandidate> candidates = new HashMap<>();
    private final Map<String, Declaration> declarations = new TreeMap<>();
    private boolean frozen;

    /** Declares a denominator accountable for exactly the candidates of {@code family}. */
    public synchronized void declareDenominator(CoverageDimension dimension, String family, long count) {
        declareDenominator(dimension, family, count, DenominatorScope.KIND);
    }

    public synchronized void declareDenominator(CoverageDimension dimension, String family, long count,
                                                DenominatorScope scope) {
        requireMutable();
        Objects.requireNonNull(dimension, "dimension");
        Objects.requireNonNull(scope, "scope");
        if (family == null || family.isBlank() || count < 0)
            throw new IllegalArgumentException("Denominator family/count is invalid");
        String key = dimension + "/" + family;
        if (declarations.putIfAbsent(key, new Declaration(dimension, family, count, scope)) != null)
            throw new CoverageInvariantException("Denominator declared twice: " + key);
    }

    public synchronized void observe(CandidateKey candidate) {
        requireMutable();
        Objects.requireNonNull(candidate, "candidate");
        if (candidates.containsKey(candidate)) {
            throw new CoverageInvariantException("Candidate observed twice: " + candidate.canonicalString());
        }
        candidates.put(candidate, new MutableCandidate());
    }

    public synchronized void terminalize(CandidateKey candidate, TerminalState terminalState) {
        requireMutable();
        Objects.requireNonNull(candidate, "candidate");
        Objects.requireNonNull(terminalState, "terminalState");
        if (!candidates.containsKey(candidate)) {
            throw new CoverageInvariantException("Candidate terminalized before observation: " + candidate.canonicalString());
        }
        terminalize(candidate, terminalState,
                terminalState == TerminalState.EMITTED ? null : terminalState.name(), List.of());
    }

    public synchronized void terminalize(CandidateKey candidate, TerminalState terminalState,
                                         String causeCode, List<String> diagnosticIds) {
        requireMutable();
        Objects.requireNonNull(candidate, "candidate");
        Objects.requireNonNull(terminalState, "terminalState");
        MutableCandidate state = candidates.get(candidate);
        if (state == null) {
            throw new CoverageInvariantException("Candidate terminalized before observation: " + candidate.canonicalString());
        }
        if (state.terminalState != null) {
            throw new CoverageInvariantException("Candidate terminalized twice: " + candidate.canonicalString());
        }
        state.terminalState = terminalState;
        state.causeCode = causeCode;
        state.diagnosticIds = List.copyOf(diagnosticIds);
    }

    /**
     * Derives the truthful summary and its findings without throwing and without sealing the ledger.
     * Nothing here is reconstructed from successful output: denominators come from what was
     * declared, and every count comes from observed/terminal evidence.
     */
    public synchronized CoverageAssessment assess() {
        List<String> findings = new ArrayList<>();
        long physicallyObserved = candidates.size();
        long terminal = candidates.values().stream().filter(value -> value.terminalState != null).count();

        List<String> unterminalized = candidates.entrySet().stream()
                .filter(entry -> entry.getValue().terminalState == null)
                .map(entry -> entry.getKey().canonicalString()).sorted().toList();
        unterminalized.forEach(key -> findings.add("CANDIDATE_NOT_TERMINALIZED: " + key));

        TreeMap<String, Long> buckets = new TreeMap<>();
        for (Map.Entry<CandidateKey, MutableCandidate> entry : candidates.entrySet()) {
            if (entry.getValue().terminalState == null) continue;
            buckets.merge(entry.getKey().dimension() + "/" + entry.getKey().kind() + "/"
                    + entry.getValue().terminalState, 1L, Long::sum);
        }
        long bucketTotal = buckets.values().stream().mapToLong(Long::longValue).sum();
        if (bucketTotal != terminal) {
            findings.add("BUCKET_SUM_MISMATCH: buckets=" + bucketTotal + ", terminalized=" + terminal);
        }

        long missingObservations = 0;
        boolean denominatorConserved = true;
        TreeMap<String, String> denominatorDefinitions = new TreeMap<>();
        TreeMap<String, Boolean> denominatorChecks = new TreeMap<>();
        boolean canonicalVocabulary = declarations.values().stream()
                .anyMatch(declaration -> declaration.family().contains("."));
        for (Declaration declaration : declarations.values()) {
            String key = declaration.key();
            String publicKey = declaration.family().contains(".") ? declaration.family() : key;
            boolean kindObserved = candidates.keySet().stream()
                    .anyMatch(candidate -> candidate.kind().equals(declaration.family()));
            if (!canonicalVocabulary || declaration.count() > 0 || kindObserved)
                denominatorDefinitions.put(publicKey, "count=" + declaration.count());
            long observedInScope = candidates.keySet().stream().filter(declaration::covers).count();
            long terminalInScope = candidates.entrySet().stream()
                    .filter(entry -> declaration.covers(entry.getKey()))
                    .filter(entry -> entry.getValue().terminalState != null).count();
            boolean declarationConserved = true;
            if (observedInScope < declaration.count()) {
                missingObservations += declaration.count() - observedInScope;
                denominatorConserved = false;
                declarationConserved = false;
                findings.add("DENOMINATOR_UNDER_OBSERVED: " + key + " declared=" + declaration.count()
                        + ", observed=" + observedInScope);
            } else if (observedInScope > declaration.count()) {
                denominatorConserved = false;
                declarationConserved = false;
                findings.add("DENOMINATOR_OVER_OBSERVED: " + key + " declared=" + declaration.count()
                        + ", observed=" + observedInScope);
            }
            if (terminalInScope != observedInScope) {
                denominatorConserved = false;
                declarationConserved = false;
                findings.add("DENOMINATOR_NOT_TERMINALIZED: " + key + " observed=" + observedInScope
                        + ", terminalized=" + terminalInScope);
            }
            if (declaration.count() > 0 || (canonicalVocabulary && kindObserved))
                denominatorChecks.put(publicKey, declarationConserved);
        }

        long unobservable = candidates.values().stream()
                .filter(value -> value.terminalState == TerminalState.UNOBSERVABLE_DENOMINATOR).count();
        List<CoverageEvent> events = candidates.entrySet().stream()
                .filter(entry -> entry.getValue().terminalState != null)
                .map(entry -> new CoverageEvent(entry.getKey(), entry.getValue().terminalState,
                        entry.getValue().causeCode, entry.getValue().diagnosticIds))
                .sorted().toList();

        boolean terminalizationConserved = unterminalized.isEmpty();
        boolean bucketConserved = bucketTotal == terminal;
        long silentLoss = missingObservations + unterminalized.size();
        Map<String, Boolean> conservationChecks = canonicalVocabulary ? denominatorChecks : new TreeMap<>(Map.of(
                "candidate_terminalization", terminalizationConserved,
                "bucket_sum", bucketConserved,
                "denominator_conservation", denominatorConserved));
        boolean conserved = terminalizationConserved && bucketConserved && denominatorConserved && silentLoss == 0;
        long observed = canonicalVocabulary
                ? declarations.values().stream().mapToLong(Declaration::count).sum()
                : physicallyObserved;
        if (canonicalVocabulary) {
            terminal = events.size();
            silentLoss = Math.max(0L, observed - terminal);
            conserved = terminalizationConserved && bucketConserved && denominatorConserved
                    && terminal == observed && silentLoss == 0;
        }
        CoverageInvariantStatus status = conserved
                ? CoverageInvariantStatus.SATISFIED : CoverageInvariantStatus.VIOLATED;
        var summary = new CoverageSummary("2.0.0", observed, terminal, buckets, unobservable, conserved, events,
                denominatorDefinitions, conservationChecks, silentLoss, status,
                List.of("JPR-COV-001", "JPR-DIAG-001", "JPR-VAL-001"));
        return new CoverageAssessment(summary, findings);
    }

    /**
     * Seals the ledger and returns the derived summary. A derived violation is fatal, so a
     * success-looking summary can never be emitted for a ledger that did not conserve.
     */
    public synchronized CoverageSummary freeze() {
        requireMutable();
        frozen = true;
        CoverageAssessment assessment = assess();
        if (!assessment.satisfied()) {
            throw new CoverageInvariantException("COVERAGE_INVARIANT_FAILURE: " + assessment.findings());
        }
        return assessment.summary();
    }

    private void requireMutable() {
        if (frozen) throw new CoverageInvariantException("Coverage ledger is frozen");
    }

    private record Declaration(CoverageDimension dimension, String family, long count, DenominatorScope scope) {
        private String key() { return dimension + "/" + family; }

        private boolean covers(CandidateKey candidate) {
            if (candidate.dimension() != dimension) return false;
            return scope == DenominatorScope.DIMENSION || candidate.kind().equals(family);
        }
    }

    private static final class MutableCandidate {
        private TerminalState terminalState;
        private String causeCode;
        private List<String> diagnosticIds = List.of();
    }
}
