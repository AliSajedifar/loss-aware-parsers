package org.mono2micro.parser.validation.harness;

/** Terminal operational outcome of one sealed execution cell; none are silently retried. */
public enum Stage7CellOutcome {
    SUCCESS,
    FAILURE,
    CRASHED,
    TIMED_OUT
}
