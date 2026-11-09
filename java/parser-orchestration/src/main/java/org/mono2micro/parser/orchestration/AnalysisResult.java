package org.mono2micro.parser.orchestration;

import org.mono2micro.parser.representation.RepresentationBundle;
import org.mono2micro.parser.serialization.SerializedBundle;

public sealed interface AnalysisResult permits AnalysisResult.Completed, AnalysisResult.Failed {
    record Completed(RepresentationBundle bundle, SerializedBundle serialized, ExecutionReport executionReport)
            implements AnalysisResult { }
    /** Operational failure evidence; never part of a canonical representation bundle. */
    record Failed(String executionId, String causeCode, String message, RuntimeException cause)
            implements AnalysisResult {
        public Failed(String executionId, String causeCode, String message) {
            this(executionId, causeCode, message, null);
        }
    }
}
