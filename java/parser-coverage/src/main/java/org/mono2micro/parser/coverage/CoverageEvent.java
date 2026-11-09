package org.mono2micro.parser.coverage;

import java.util.List;
import java.util.Objects;

public record CoverageEvent(CandidateKey candidate, TerminalState terminalState, String causeCode,
                            List<String> diagnosticIds) implements Comparable<CoverageEvent> {
    public CoverageEvent(CandidateKey candidate, TerminalState terminalState, String causeCode) {
        this(candidate, terminalState, causeCode, List.of());
    }

    public CoverageEvent {
        Objects.requireNonNull(candidate, "candidate");
        Objects.requireNonNull(terminalState, "terminalState");
        diagnosticIds = Objects.requireNonNull(diagnosticIds, "diagnosticIds").stream().distinct().sorted().toList();
        if (terminalState != TerminalState.EMITTED && (causeCode == null || causeCode.isBlank())) {
            throw new IllegalArgumentException("Non-emitted terminal states require a cause code");
        }
        if (java.util.Set.of(TerminalState.EMITTED_PARTIAL, TerminalState.EMITTED_UNRESOLVED,
                TerminalState.NOT_ATTEMPTED, TerminalState.DROPPED_EXPLICIT,
                TerminalState.CLASSIFIED_FAILURE).contains(terminalState) && diagnosticIds.isEmpty()) {
            throw new IllegalArgumentException(terminalState + " requires attributable diagnostic evidence");
        }
    }

    @Override
    public int compareTo(CoverageEvent other) {
        return candidate.canonicalString().compareTo(other.candidate.canonicalString());
    }
}
