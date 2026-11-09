package org.mono2micro.parser.frontend;

import java.util.Objects;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.source.SourceSpan;

/** One independently observed Java source or language-synthetic occurrence. */
public record IndependentJavaOccurrence(
        String family,
        String exactKind,
        SourceSpan occurrenceSpan,
        SourceSpan extentSpan,
        String ownerAnchor,
        String syntheticKind,
        String syntheticAnchor,
        String exactRawSlice) implements Comparable<IndependentJavaOccurrence> {

    public IndependentJavaOccurrence {
        family = requireText(family, "family");
        exactKind = requireText(exactKind, "exactKind");
        ownerAnchor = requireText(ownerAnchor, "ownerAnchor");
        if ((occurrenceSpan == null) == (syntheticKind == null))
            throw new IllegalArgumentException(
                    "Occurrence must be exactly one of source-backed or synthetic");
        if (occurrenceSpan != null) {
            if (syntheticAnchor != null)
                throw new IllegalArgumentException("Source occurrence cannot have a synthetic anchor");
            if (exactRawSlice == null)
                throw new IllegalArgumentException("Source occurrence requires an exact raw slice");
            if (extentSpan != null && (!extentSpan.fileId().equals(occurrenceSpan.fileId())
                    || extentSpan.startUtf8Byte() > occurrenceSpan.startUtf8Byte()
                    || extentSpan.endUtf8Byte() < occurrenceSpan.endUtf8Byte()))
                throw new IllegalArgumentException("Extent must contain the occurrence span");
        } else {
            syntheticKind = requireText(syntheticKind, "syntheticKind");
            syntheticAnchor = requireText(syntheticAnchor, "syntheticAnchor");
            if (extentSpan != null || exactRawSlice != null)
                throw new IllegalArgumentException("Synthetic occurrence cannot claim source bytes");
        }
    }

    public String stableKey(String subjectId, String fileId) {
        String ingredients;
        if (occurrenceSpan != null) {
            ingredients = requireText(subjectId, "subjectId") + '|' + requireText(fileId, "fileId")
                    + '|' + family + '|' + exactKind + '|'
                    + occurrenceSpan.startUtf8Byte() + '|' + occurrenceSpan.endUtf8Byte()
                    + '|' + ownerAnchor;
        } else {
            ingredients = requireText(subjectId, "subjectId") + '|' + requireText(fileId, "fileId")
                    + '|' + family + '|'
                    + syntheticKind + '|' + ownerAnchor + '|' + syntheticAnchor;
        }
        return "occurrence:" + Hashing.sha256Hex(
                IndependentJavaOccurrenceCensus.CONTRACT_VERSION + '\n' + ingredients);
    }

    public String comparisonKey() {
        if (occurrenceSpan != null)
            return family + '|' + exactKind + '|' + occurrenceSpan.startUtf8Byte() + '|'
                    + occurrenceSpan.endUtf8Byte() + '|' + ownerAnchor;
        return family + '|' + exactKind + "|synthetic|" + syntheticKind + '|'
                + ownerAnchor + '|' + syntheticAnchor;
    }

    @Override public int compareTo(IndependentJavaOccurrence other) {
        return comparisonKey().compareTo(other.comparisonKey());
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " is required");
        return value;
    }
}
