package org.mono2micro.parser.coverage;

/**
 * Declares which observed candidates a denominator is accountable for, so the ledger can compare a
 * declared count against a derived candidate universe instead of guessing from key spelling.
 *
 * <p>JPR-COV-001 requires auditable terminal-state counts per "entity/relation kind and resolution
 * status". Most denominators are declared for exactly one candidate kind. The resolution-attempt
 * denominator is different by design: one declared count covers every resolution candidate in the
 * dimension ({@code declared-type}, {@code declared-target}, {@code annotation-type},
 * {@code annotation-value}), matching the specification's single resolution-candidate equation.
 */
public enum DenominatorScope {
    /** The declared count covers candidates whose dimension and kind both match the declaration. */
    KIND,
    /** The declared count covers every candidate in the dimension, across all of its kinds. */
    DIMENSION
}
