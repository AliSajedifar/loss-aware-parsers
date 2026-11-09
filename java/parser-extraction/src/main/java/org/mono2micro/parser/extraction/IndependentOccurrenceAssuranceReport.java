package org.mono2micro.parser.extraction;

/** Result of comparing an independent source census with producer candidates. */
public record IndependentOccurrenceAssuranceReport(
        String contractVersion, long censusOccurrences, long terminalOccurrences,
        long missingOccurrences, long extraOccurrences, long duplicateTerminals,
        long spanMismatches, long ownerMismatches, long kindMismatches) {
    public static final IndependentOccurrenceAssuranceReport NOT_AVAILABLE =
            new IndependentOccurrenceAssuranceReport("NOT_AVAILABLE", 0, 0, 0, 0, 0, 0, 0, 0);

    public boolean passes() {
        return missingOccurrences == 0 && extraOccurrences == 0 && duplicateTerminals == 0
                && spanMismatches == 0 && ownerMismatches == 0 && kindMismatches == 0;
    }
}
