package org.mono2micro.parser.contract.resolution;

public enum ResolutionStatus {
    RESOLVED_LOCAL,
    RESOLVED_PROJECT_EXCLUDED,
    RESOLVED_EXTERNAL,
    RECOVERED_PARTIAL,
    AMBIGUOUS,
    UNRESOLVED,
    NOT_ATTEMPTED,
    NOT_APPLICABLE,
    EXCLUDED,
    FAILED
}

