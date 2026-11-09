package org.mono2micro.parser.frontend;

import java.util.List;
import java.util.Map;

/** Run-scoped, candidate-neutral channel for evidence that must remain outside RepresentationBundle. */
@FunctionalInterface
public interface NativeEvidenceSink {
    String record(NativeEvidenceKind kind, String content, List<String> canonicalFactIds,
                  Map<String, String> attributes);

    default String record(NativeEvidenceKind kind, String content, Map<String, String> attributes) {
        return record(kind, content, List.of(), attributes);
    }

    /**
     * Returns a sink whose evidence retains the raw operational location while content addressing uses the
     * supplied stable logical identifier. Providers can scope any volatile workspace, process, or session
     * location without exposing provider-specific rules to the shared addressing algorithm.
     */
    default NativeEvidenceSink withOperationalLocation(String logicalIdentifier, String rawLocation) {
        NativeEvidenceSink delegate = this;
        return (kind, content, canonicalFactIds, attributes) -> delegate.record(kind, content,
                canonicalFactIds, NativeEvidence.withOperationalLocation(
                        attributes, logicalIdentifier, rawLocation));
    }

    static NativeEvidenceSink discarding() {
        return (kind, content, canonicalFactIds, attributes) ->
                NativeEvidence.reference(kind, content, attributes);
    }
}
