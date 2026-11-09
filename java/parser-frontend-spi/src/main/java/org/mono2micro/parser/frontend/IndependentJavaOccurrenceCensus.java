package org.mono2micro.parser.frontend;

import java.util.List;
import java.util.Objects;

/** Immutable result of the separate JDT/source-byte occurrence traversal. */
public record IndependentJavaOccurrenceCensus(
        String contractVersion,
        String subjectId,
        String fileId,
        String parseStatus,
        List<IndependentJavaOccurrence> occurrences) {
    public static final String CONTRACT_VERSION = "independent-java-occurrence-census-v1";

    public IndependentJavaOccurrenceCensus {
        if (!CONTRACT_VERSION.equals(contractVersion))
            throw new IllegalArgumentException("Unsupported occurrence-census contract");
        subjectId = requireText(subjectId, "subjectId");
        fileId = requireText(fileId, "fileId");
        parseStatus = requireText(parseStatus, "parseStatus");
        occurrences = Objects.requireNonNull(occurrences, "occurrences").stream().sorted().toList();
    }

    public long duplicateKeyCount() {
        return occurrences.stream().collect(java.util.stream.Collectors.groupingBy(
                        IndependentJavaOccurrence::comparisonKey,
                        java.util.stream.Collectors.counting()))
                .values().stream().filter(value -> value > 1).mapToLong(value -> value - 1).sum();
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " is required");
        return value;
    }
}
