package org.mono2micro.parser.validation.harness;

import java.util.Locale;

/**
 * The independent create-once packages a subject execution is decomposed into.
 *
 * <p>Each checkpoint consumes its predecessor read-only, publishes into its own create-once root,
 * and is independently resumable, so a downstream defect never forces the expensive upstream
 * stages to be recomputed. The checkpoint boundary is operational: it changes neither the analysed
 * evidence nor any produced scientific byte.
 */
enum Stage7Checkpoint {
    VALIDATED_ANALYSIS_PACKAGE("validated_analysis_package"),
    RECEIVER_PROJECTION_PACKAGE("receiver_projection_package"),
    DECOMPOSITION_PACKAGE("decomposition_package"),
    POST_RUN_INTEGRITY_PACKAGE("post_run_integrity_package");

    private final String authorityKey;

    Stage7Checkpoint(String authorityKey) {
        this.authorityKey = authorityKey;
    }

    String authorityKey() {
        return authorityKey;
    }

    static Stage7Checkpoint parse(String value) {
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            throw new IllegalArgumentException("Unknown checkpoint: " + value
                    + ". Expected one of " + java.util.Arrays.toString(values()), unknown);
        }
    }
}
