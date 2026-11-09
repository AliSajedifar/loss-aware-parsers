package org.mono2micro.parser.orchestration;

import java.util.Map;
import java.util.Objects;
import org.mono2micro.parser.representation.RepresentationBundle;

/**
 * Opaque per-file semantic output that may contain run-local references. It has no public
 * representation accessor, so callers cannot pass it to a serializer or an adapter before the
 * run-level aggregation boundary has consumed it.
 */
public final class PreLocalizationBundle {
    private final RepresentationBundle delegate;
    private final Map<String, String> localReferenceAliases;

    PreLocalizationBundle(RepresentationBundle delegate,
                          Map<String, String> localReferenceAliases) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.localReferenceAliases = Map.copyOf(Objects.requireNonNull(
                localReferenceAliases, "localReferenceAliases"));
    }

    RepresentationBundle unwrap() { return delegate; }

    Map<String, String> localReferenceAliases() { return localReferenceAliases; }
}
