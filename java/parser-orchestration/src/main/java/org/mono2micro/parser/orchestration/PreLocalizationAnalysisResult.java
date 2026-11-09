package org.mono2micro.parser.orchestration;

import java.time.Instant;
import java.util.Objects;

/**
 * Explicitly provisional per-file output that is not safe for publication or downstream use
 * until run-level aggregation, reference localization, and strict serialization have completed.
 */
public sealed interface PreLocalizationAnalysisResult permits
        PreLocalizationAnalysisResult.Completed, PreLocalizationAnalysisResult.Failed {
    record Completed(PreLocalizationBundle bundle, String executionId, Instant startedAt,
                     String frontendId) implements PreLocalizationAnalysisResult {
        public Completed {
            Objects.requireNonNull(bundle, "bundle");
            if (executionId == null || executionId.isBlank())
                throw new IllegalArgumentException("executionId is required");
            Objects.requireNonNull(startedAt, "startedAt");
            if (frontendId == null || frontendId.isBlank())
                throw new IllegalArgumentException("frontendId is required");
        }
    }

    /** Operational failure evidence; never part of a canonical representation bundle. */
    record Failed(String executionId, String causeCode, String message, RuntimeException cause)
            implements PreLocalizationAnalysisResult {
        public Failed(String executionId, String causeCode, String message) {
            this(executionId, causeCode, message, null);
        }
    }
}
