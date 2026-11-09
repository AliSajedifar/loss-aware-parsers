package org.mono2micro.parser.validation.harness;

import java.util.Objects;

/** Child-process result metadata. Canonical bytes are retained separately and checksum-bound here. */
public record Stage7CellResult(
        String manifestHash,
        String scientificInputHash,
        String executionId,
        long processId,
        String jvmInstance,
        Stage7CellOutcome outcome,
        String analysisId,
        String resultHash,
        String canonicalSha256,
        long startedEpochMillis,
        long completedEpochMillis,
        String failureClass,
        String failureMessage) {

    public Stage7CellResult {
        requireSha256(manifestHash, "manifestHash");
        requireSha256(scientificInputHash, "scientificInputHash");
        requireText(executionId, "executionId");
        if (processId < 1) throw new IllegalArgumentException("processId must be positive");
        requireText(jvmInstance, "jvmInstance");
        Objects.requireNonNull(outcome, "outcome");
        if (completedEpochMillis < startedEpochMillis)
            throw new IllegalArgumentException("completion cannot precede start");
        if (outcome == Stage7CellOutcome.SUCCESS) {
            requireText(analysisId, "analysisId");
            requireSha256(resultHash, "resultHash");
            requireSha256(canonicalSha256, "canonicalSha256");
            if (failureClass != null || failureMessage != null)
                throw new IllegalArgumentException("Successful cells cannot carry failure evidence");
        } else if (failureClass == null || failureMessage == null) {
            throw new IllegalArgumentException("Non-success cells require failure evidence");
        }
    }

    private static void requireSha256(String value, String label) {
        requireText(value, label);
        if (!value.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException(label + " must be a lowercase SHA-256 value");
    }

    private static void requireText(String value, String label) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(label + " is required");
    }
}
