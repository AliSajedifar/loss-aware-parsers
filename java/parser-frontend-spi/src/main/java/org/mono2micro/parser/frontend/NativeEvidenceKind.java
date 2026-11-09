package org.mono2micro.parser.frontend;

/** Candidate-neutral categories for operational/native evidence retained outside canonical output. */
public enum NativeEvidenceKind {
    NATIVE_MESSAGE,
    NATIVE_HANDLE_REFERENCE,
    RECOVERY_TRACE,
    ENVIRONMENT_CONTEXT,
    LOG,
    FAILURE
}
