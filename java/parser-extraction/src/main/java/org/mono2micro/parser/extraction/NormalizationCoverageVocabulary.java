package org.mono2micro.parser.extraction;

import java.util.Map;
import org.mono2micro.parser.coverage.CoverageDimension;
import org.mono2micro.parser.coverage.CoverageInvariantException;

/**
 * Translates pre-normalization frontend observation families to the existing canonical coverage kinds.
 *
 * <p>{@code NormalizationDrop.family} participates in native candidate conservation and therefore uses the
 * frontend-neutral observation vocabulary. A canonical coverage event must instead use the public fact-family
 * vocabulary. Keeping this translation in shared extraction prevents an adapter from defining canonical terms
 * and keeps unknown observation families fail-closed.
 */
final class NormalizationCoverageVocabulary {
    private static final Map<String, Family> FAMILIES = Map.of(
            "declaration", new Family(CoverageDimension.ENTITY, "entity.declaration"),
            "invocation", new Family(CoverageDimension.RELATION, "relation.invocation"),
            "annotation", new Family(CoverageDimension.ANNOTATION, "annotation.record"),
            "comment", new Family(CoverageDimension.LEXICAL, "comment.record"));

    private NormalizationCoverageVocabulary() { }

    static String canonicalKind(String observationFamily) {
        return family(observationFamily).kind();
    }

    static CoverageDimension canonicalDimension(String observationFamily) {
        return family(observationFamily).dimension();
    }

    private static Family family(String observationFamily) {
        Family canonical = FAMILIES.get(observationFamily);
        if (canonical == null)
            throw new CoverageInvariantException(
                    "Unknown normalization coverage observation family: " + observationFamily);
        return canonical;
    }

    private record Family(CoverageDimension dimension, String kind) { }
}
