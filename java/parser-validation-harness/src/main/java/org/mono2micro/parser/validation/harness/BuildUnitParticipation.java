package org.mono2micro.parser.validation.harness;

/**
 * How a declared fixture build unit participates in one variant's execution.
 *
 * <p>The distinction is technical, not scientific: it records the input condition a variant sets up,
 * and never what resolution outcome the analyzer is expected to produce.
 */
public enum BuildUnitParticipation {
    /** Present in the variant's project model and analyzed. */
    ACTIVE,
    /**
     * Present but deliberately taken out of the analysis universe. Its source roots stay in the
     * scope manifest as excluded, so references into it can be classified against a known-excluded
     * project region rather than an unknown one.
     */
    EXCLUDED,
    /**
     * Absent from the variant's project model altogether. Its source roots are not in the scope
     * manifest at all, so the analysis has no evidence that the region exists.
     */
    MISSING;

    /** True only for units the executor actually analyzes. */
    public boolean analyzed() { return this == ACTIVE; }
}
