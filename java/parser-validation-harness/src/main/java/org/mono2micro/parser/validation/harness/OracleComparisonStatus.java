package org.mono2micro.parser.validation.harness;

public enum OracleComparisonStatus {
    PREVIEW_CONSISTENT,
    PREVIEW_DIFFERENCES,
    PREVIEW_PENDING,
    ACCEPTED,
    MISMATCH,
    INCOMPLETE_EXPECTED_PACKAGE
}
