package org.mono2micro.parser.serialization;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Strict deterministic codec for independently replayable referential-integrity evidence. */
public final class SemanticReferentialIntegrityReportCodec {
    private static final Set<String> FIELDS = Set.of(
            "analysis_id", "canonical_bundle_sha256", "execution_id", "failure_counts",
            "governed_reference_occurrences", "invalid_local_distinct_target_count",
            "invalid_local_occurrences", "java_extension_projection_sha256",
            "publication_eligible", "raw_resolution_status_counts",
            "raw_resolution_status_counts_by_family", "raw_resolved_local_occurrences",
            "referentially_valid_local_occurrences", "report_version", "status",
            "usable_local_occurrences", "validation_scope", "validator_results",
            "valid_governed_reference_occurrences");

    private final ObjectMapper mapper = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());
    private final CanonicalJsonWriter canonical = new CanonicalJsonWriter();

    public byte[] encode(SemanticReferentialIntegrityReport report) {
        ObjectNode root = mapper.createObjectNode();
        root.put("analysis_id", report.analysisId());
        root.put("canonical_bundle_sha256", report.canonicalBundleSha256());
        root.put("execution_id", report.executionId());
        putLongs(root.putObject("failure_counts"), report.failureCounts());
        root.put("governed_reference_occurrences", report.governedReferenceOccurrences());
        root.put("invalid_local_distinct_target_count", report.invalidLocalDistinctTargetCount());
        root.put("invalid_local_occurrences", report.invalidLocalOccurrences());
        root.put("java_extension_projection_sha256", report.javaExtensionProjectionSha256());
        root.put("publication_eligible", report.publicationEligible());
        putLongs(root.putObject("raw_resolution_status_counts"),
                report.rawResolutionStatusCounts());
        ObjectNode families = root.putObject("raw_resolution_status_counts_by_family");
        new TreeMap<>(report.rawResolutionStatusCountsByFamily()).forEach((family, counts) ->
                putLongs(families.putObject(family), counts));
        root.put("raw_resolved_local_occurrences", report.rawResolvedLocalOccurrences());
        root.put("referentially_valid_local_occurrences",
                report.referentiallyValidLocalOccurrences());
        root.put("report_version", report.reportVersion());
        root.put("status", report.status());
        root.put("usable_local_occurrences", report.usableLocalOccurrences());
        root.put("validation_scope", report.validationScope());
        putStrings(root.putObject("validator_results"), report.validatorResults());
        root.put("valid_governed_reference_occurrences",
                report.validGovernedReferenceOccurrences());
        return canonical.write(root);
    }

    public void writeNew(Path target, SemanticReferentialIntegrityReport report) {
        try {
            Files.write(target, encode(report), StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE);
        } catch (IOException failure) {
            throw new IllegalArgumentException(
                    "Referential-integrity report could not be written: " + target, failure);
        }
    }

    public SemanticReferentialIntegrityReport readValidated(Path source) {
        try {
            return readValidated(Files.readAllBytes(source));
        } catch (IOException failure) {
            throw new IllegalArgumentException(
                    "Referential-integrity report could not be read: " + source, failure);
        }
    }

    public SemanticReferentialIntegrityReport readValidated(byte[] bytes) {
        JsonNode root;
        try (JsonParser parser = mapper.getFactory().createParser(new ByteArrayInputStream(bytes))) {
            root = mapper.readTree(parser);
            if (root == null || parser.nextToken() != null) {
                throw new IllegalArgumentException(
                        "Referential-integrity report must contain exactly one JSON value");
            }
        } catch (IOException failure) {
            throw new IllegalArgumentException("Invalid referential-integrity report JSON", failure);
        }
        if (!root.isObject() || !fieldNames(root).equals(FIELDS)) {
            throw new IllegalArgumentException("Referential-integrity report fields differ");
        }
        SemanticReferentialIntegrityReport report = new SemanticReferentialIntegrityReport(
                text(root, "report_version"), text(root, "analysis_id"),
                text(root, "execution_id"), text(root, "canonical_bundle_sha256"),
                text(root, "java_extension_projection_sha256"),
                text(root, "validation_scope"), longs(root, "raw_resolution_status_counts"),
                nestedLongs(root, "raw_resolution_status_counts_by_family"),
                integer(root, "raw_resolved_local_occurrences"),
                integer(root, "referentially_valid_local_occurrences"),
                integer(root, "usable_local_occurrences"),
                integer(root, "invalid_local_occurrences"),
                integer(root, "invalid_local_distinct_target_count"),
                integer(root, "governed_reference_occurrences"),
                integer(root, "valid_governed_reference_occurrences"),
                longs(root, "failure_counts"), strings(root, "validator_results"),
                bool(root, "publication_eligible"), text(root, "status"));
        if (!Arrays.equals(bytes, encode(report))) {
            throw new IllegalArgumentException(
                    "Referential-integrity report is not in its canonical byte form");
        }
        return report;
    }

    private void putLongs(ObjectNode target, Map<String, Long> values) {
        new TreeMap<>(values).forEach(target::put);
    }

    private void putStrings(ObjectNode target, Map<String, String> values) {
        new TreeMap<>(values).forEach(target::put);
    }

    private Set<String> fieldNames(JsonNode node) {
        java.util.HashSet<String> result = new java.util.HashSet<>();
        node.fieldNames().forEachRemaining(result::add);
        return result;
    }

    private String text(JsonNode root, String field) {
        JsonNode value = root.get(field);
        if (value == null || !value.isTextual() || value.textValue().isBlank())
            throw new IllegalArgumentException(field + " must be non-blank text");
        return value.textValue();
    }

    private long integer(JsonNode root, String field) {
        JsonNode value = root.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong())
            throw new IllegalArgumentException(field + " must be a long integer");
        return value.longValue();
    }

    private boolean bool(JsonNode root, String field) {
        JsonNode value = root.get(field);
        if (value == null || !value.isBoolean())
            throw new IllegalArgumentException(field + " must be boolean");
        return value.booleanValue();
    }

    private Map<String, Long> longs(JsonNode root, String field) {
        JsonNode object = root.get(field);
        if (object == null || !object.isObject())
            throw new IllegalArgumentException(field + " must be an object");
        TreeMap<String, Long> result = new TreeMap<>();
        object.fields().forEachRemaining(entry -> {
            if (!entry.getValue().isIntegralNumber() || !entry.getValue().canConvertToLong())
                throw new IllegalArgumentException(field + " values must be long integers");
            result.put(entry.getKey(), entry.getValue().longValue());
        });
        return result;
    }

    private Map<String, Map<String, Long>> nestedLongs(JsonNode root, String field) {
        JsonNode object = root.get(field);
        if (object == null || !object.isObject())
            throw new IllegalArgumentException(field + " must be an object");
        TreeMap<String, Map<String, Long>> result = new TreeMap<>();
        object.fields().forEachRemaining(entry -> {
            ObjectNode holder = mapper.createObjectNode();
            holder.set("value", entry.getValue());
            result.put(entry.getKey(), longs(holder, "value"));
        });
        return result;
    }

    private Map<String, String> strings(JsonNode root, String field) {
        JsonNode object = root.get(field);
        if (object == null || !object.isObject())
            throw new IllegalArgumentException(field + " must be an object");
        TreeMap<String, String> result = new TreeMap<>();
        object.fields().forEachRemaining(entry -> {
            if (!entry.getValue().isTextual() || entry.getValue().textValue().isBlank())
                throw new IllegalArgumentException(field + " values must be non-blank text");
            result.put(entry.getKey(), entry.getValue().textValue());
        });
        return result;
    }
}
