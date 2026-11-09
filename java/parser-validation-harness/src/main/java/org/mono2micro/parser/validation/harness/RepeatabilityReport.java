package org.mono2micro.parser.validation.harness;

import java.util.List;

/** Two-or-more fresh-process observations from exactly one candidate/version/configuration cell. */
public record RepeatabilityReport(String cellKey, int repetitionCount, List<String> executionIds,
                                  List<String> resultHashes, List<String> canonicalPayloadHashes,
                                  boolean canonicalBytesEqual, boolean resultHashesEqual,
                                  boolean executionIdsDistinct, List<String> failures) {
    public RepeatabilityReport {
        executionIds = List.copyOf(executionIds); resultHashes = List.copyOf(resultHashes);
        canonicalPayloadHashes = List.copyOf(canonicalPayloadHashes); failures = List.copyOf(failures);
    }
    public boolean passed() { return failures.isEmpty(); }
}
