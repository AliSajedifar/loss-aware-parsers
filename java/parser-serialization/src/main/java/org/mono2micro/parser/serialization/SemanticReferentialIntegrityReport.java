package org.mono2micro.parser.serialization;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Deterministic, per-execution evidence produced by the serialized semantic referential-integrity
 * audit. Raw resolution labels are deliberately kept separate from references that survived the
 * joins, and from references that a downstream consumer may use.
 */
public record SemanticReferentialIntegrityReport(
        String reportVersion,
        String analysisId,
        String executionId,
        String canonicalBundleSha256,
        String javaExtensionProjectionSha256,
        String validationScope,
        Map<String, Long> rawResolutionStatusCounts,
        Map<String, Map<String, Long>> rawResolutionStatusCountsByFamily,
        long rawResolvedLocalOccurrences,
        long referentiallyValidLocalOccurrences,
        long usableLocalOccurrences,
        long invalidLocalOccurrences,
        long invalidLocalDistinctTargetCount,
        long governedReferenceOccurrences,
        long validGovernedReferenceOccurrences,
        Map<String, Long> failureCounts,
        Map<String, String> validatorResults,
        boolean publicationEligible,
        String status) {

    public static final String VERSION = "semantic-referential-integrity-v1";
    public static final String SCOPE =
            "SCHEMA_2_1_BASE_AND_ALL_SERIALIZED_EXTENSIONS";
    public static final Set<String> RESOLUTION_STATUSES = Set.of(
            "RESOLVED_LOCAL", "RESOLVED_PROJECT_EXCLUDED", "RESOLVED_EXTERNAL",
            "RECOVERED_PARTIAL", "AMBIGUOUS", "UNRESOLVED", "NOT_ATTEMPTED",
            "NOT_APPLICABLE", "EXCLUDED", "FAILED");
    private static final Set<String> VALIDATORS = Set.of(
            "canonical_referential_integrity", "extension_projection_equivalence");

    public SemanticReferentialIntegrityReport {
        requireText(reportVersion, "reportVersion");
        requireText(analysisId, "analysisId");
        requireText(executionId, "executionId");
        requireSha(canonicalBundleSha256, "canonicalBundleSha256");
        requireSha(javaExtensionProjectionSha256, "javaExtensionProjectionSha256");
        requireText(validationScope, "validationScope");
        requireText(status, "status");
        if (!VERSION.equals(reportVersion) || !SCOPE.equals(validationScope)) {
            throw new IllegalArgumentException("Unknown referential-integrity report contract");
        }
        rawResolutionStatusCounts = longs(rawResolutionStatusCounts,
                "rawResolutionStatusCounts");
        rawResolutionStatusCountsByFamily = nestedLongs(rawResolutionStatusCountsByFamily,
                "rawResolutionStatusCountsByFamily");
        failureCounts = longs(failureCounts, "failureCounts");
        validatorResults = strings(validatorResults, "validatorResults");
        if (!rawResolutionStatusCounts.keySet().equals(RESOLUTION_STATUSES))
            throw new IllegalArgumentException("Resolution-status universe differs");
        HashMap<String, Long> recomputedStatuses = new HashMap<>();
        RESOLUTION_STATUSES.forEach(resolutionStatus ->
                recomputedStatuses.put(resolutionStatus, 0L));
        rawResolutionStatusCountsByFamily.values().forEach(counts -> {
            if (!counts.keySet().equals(RESOLUTION_STATUSES))
                throw new IllegalArgumentException("Family resolution-status universe differs");
            counts.forEach((resolutionStatus, count) ->
                    recomputedStatuses.merge(resolutionStatus, count, Long::sum));
        });
        if (!rawResolutionStatusCounts.equals(recomputedStatuses))
            throw new IllegalArgumentException("Raw status counts are not derived from families");
        if (!validatorResults.keySet().equals(VALIDATORS)
                || validatorResults.values().stream()
                        .anyMatch(value -> !Set.of("PASS", "FAIL").contains(value)))
            throw new IllegalArgumentException("Validator-result contract differs");
        long[] values = {rawResolvedLocalOccurrences, referentiallyValidLocalOccurrences,
                usableLocalOccurrences, invalidLocalOccurrences,
                invalidLocalDistinctTargetCount, governedReferenceOccurrences,
                validGovernedReferenceOccurrences};
        for (long value : values) {
            if (value < 0) throw new IllegalArgumentException(
                    "Referential-integrity counts cannot be negative");
        }
        if (rawResolvedLocalOccurrences
                != rawResolutionStatusCounts.getOrDefault("RESOLVED_LOCAL", 0L)) {
            throw new IllegalArgumentException("Raw RESOLVED_LOCAL count is not derived");
        }
        if (invalidLocalOccurrences
                != rawResolvedLocalOccurrences - referentiallyValidLocalOccurrences
                || referentiallyValidLocalOccurrences > rawResolvedLocalOccurrences) {
            throw new IllegalArgumentException("Local-reference counts are not derived");
        }
        if (validGovernedReferenceOccurrences > governedReferenceOccurrences) {
            throw new IllegalArgumentException("Valid governed-reference count exceeds its universe");
        }
        if (invalidLocalDistinctTargetCount > invalidLocalOccurrences) {
            throw new IllegalArgumentException("Distinct invalid targets exceed invalid occurrences");
        }
        boolean passed = failureCounts.values().stream().allMatch(value -> value == 0L)
                && validatorResults.values().stream().allMatch("PASS"::equals);
        if (!Set.of("PASS", "FAIL").contains(status)
                || passed != "PASS".equals(status) || passed != publicationEligible) {
            throw new IllegalArgumentException("Report status is not derived from validator evidence");
        }
        long expectedUsable = passed ? referentiallyValidLocalOccurrences : 0L;
        if (usableLocalOccurrences != expectedUsable) {
            throw new IllegalArgumentException(
                    "Usable local count must be zero unless the whole report passes");
        }
    }

    public boolean passed() {
        return publicationEligible && "PASS".equals(status);
    }

    private static Map<String, Long> longs(Map<String, Long> source, String label) {
        if (source == null) throw new IllegalArgumentException(label + " is required");
        TreeMap<String, Long> result = new TreeMap<>();
        source.forEach((key, value) -> {
            requireText(key, label + " key");
            if (value == null || value < 0 || result.putIfAbsent(key, value) != null)
                throw new IllegalArgumentException("Invalid " + label + " entry: " + key);
        });
        return Collections.unmodifiableMap(result);
    }

    private static Map<String, Map<String, Long>> nestedLongs(
            Map<String, Map<String, Long>> source, String label) {
        if (source == null) throw new IllegalArgumentException(label + " is required");
        TreeMap<String, Map<String, Long>> result = new TreeMap<>();
        source.forEach((key, value) -> {
            requireText(key, label + " key");
            if (result.putIfAbsent(key, longs(value, label + "." + key)) != null)
                throw new IllegalArgumentException("Duplicate " + label + " entry: " + key);
        });
        return Collections.unmodifiableMap(result);
    }

    private static Map<String, String> strings(Map<String, String> source, String label) {
        if (source == null) throw new IllegalArgumentException(label + " is required");
        TreeMap<String, String> result = new TreeMap<>();
        source.forEach((key, value) -> {
            requireText(key, label + " key");
            requireText(value, label + " value");
            if (result.putIfAbsent(key, value) != null)
                throw new IllegalArgumentException("Duplicate " + label + " entry: " + key);
        });
        if (result.isEmpty()) throw new IllegalArgumentException(label + " cannot be empty");
        return Collections.unmodifiableMap(result);
    }

    private static void requireSha(String value, String label) {
        if (value == null || !value.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException(label + " must be a lowercase SHA-256");
    }

    private static void requireText(String value, String label) {
        if (value == null || value.isBlank())
            throw new IllegalArgumentException(label + " is required");
    }
}
