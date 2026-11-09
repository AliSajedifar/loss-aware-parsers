package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.mono2micro.parser.contract.Hashing;

/** Read-only comparison of independently-authored expected facts with an actual bundle. */
public final class FixtureExpectationComparator {
    public FixtureComparisonReport compare(LoadedSyntheticFixture fixture, JsonNode actualBundle,
                                           ComparisonMode mode) {
        String variantId = fixture.variantId().isBlank() ? defaultVariant(fixture) : fixture.variantId();
        return compare(fixture, variantId, actualBundle, mode);
    }

    public FixtureComparisonReport compare(LoadedSyntheticFixture fixture, String variantId,
                                           JsonNode actualBundle, ComparisonMode mode) {
        fixture.oracleSnapshot().assertUnchanged();
        List<FixtureDifference> differences = new ArrayList<>();
        validateExpectationUnitSelection(fixture, variantId, differences);
        OracleComparisonStatus status = mode == ComparisonMode.AUTHORING_PREVIEW
                ? preview(fixture, variantId, actualBundle, differences)
                : closedWorld(fixture, variantId, null, actualBundle, differences);
        fixture.oracleSnapshot().assertUnchanged();
        return new FixtureComparisonReport(fixture.fixtureId(), status, differences);
    }

    /** The safe default is preview; callers must opt in explicitly to acceptance. */
    public FixtureComparisonReport compare(LoadedSyntheticFixture fixture, JsonNode actualBundle) {
        return compare(fixture, actualBundle, ComparisonMode.AUTHORING_PREVIEW);
    }

    public FixtureComparisonReport compare(LoadedSyntheticFixture fixture, String variantId,
                                           JsonNode actualBundle) {
        return compare(fixture, variantId, actualBundle, ComparisonMode.AUTHORING_PREVIEW);
    }

    /** Closed-world comparison after both sides passed the same candidate-neutral projection. */
    public FixtureComparisonReport compareProjected(LoadedSyntheticFixture fixture, String variantId,
                                                    JsonNode projectedExpected, JsonNode projectedActual) {
        fixture.oracleSnapshot().assertUnchanged();
        List<FixtureDifference> differences = new ArrayList<>();
        validateExpectationUnitSelection(fixture, variantId, differences);
        OracleComparisonStatus status = closedWorld(fixture, variantId, projectedExpected, projectedActual,
                differences);
        fixture.oracleSnapshot().assertUnchanged();
        return new FixtureComparisonReport(fixture.fixtureId(), status, differences);
    }

    /** Merges the reviewed expectation documents without altering their closed-world content. */
    public JsonNode frozenExpectedBundle(LoadedSyntheticFixture fixture, String variantId) {
        fixture.oracleSnapshot().assertUnchanged();
        ObjectNode bundle = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();
        selectedDocuments(fixture, variantId).forEach((name, document) -> {
            JsonNode facts = document.path("facts");
            if (!facts.isObject()) throw new IllegalArgumentException("Malformed expected facts: " + name);
            facts.fields().forEachRemaining(entry -> {
                if (bundle.has(entry.getKey()))
                    throw new IllegalArgumentException("Duplicate expected family: " + entry.getKey());
                bundle.set(entry.getKey(), entry.getValue().deepCopy());
            });
        });
        fixture.oracleSnapshot().assertUnchanged();
        return bundle;
    }

    private OracleComparisonStatus preview(LoadedSyntheticFixture fixture, String variantId, JsonNode actual,
                                           List<FixtureDifference> differences) {
        Map<String, JsonNode> selected = selectedDocuments(fixture, variantId);
        boolean pending = selected.isEmpty() || selected.values().stream().anyMatch(this::pending);
        selected.forEach((name, document) ->
                compareDocuments(name, document, actual, differences, false));
        if (pending) {
            differences.add(new FixtureDifference("PREVIEW_EXPECTATIONS_PENDING", "/oracle",
                    "independently completed expected package", "pending authoring material"));
            return OracleComparisonStatus.PREVIEW_PENDING;
        }
        return differences.isEmpty() ? OracleComparisonStatus.PREVIEW_CONSISTENT
                : OracleComparisonStatus.PREVIEW_DIFFERENCES;
    }

    private OracleComparisonStatus closedWorld(LoadedSyntheticFixture fixture, String variantId,
                                               JsonNode projectedExpected, JsonNode actual,
                                               List<FixtureDifference> differences) {
        JsonNode review = fixture.reviewRecord();
        String reviewStatus = review.path("review_status").asText();
        if (!Set.of("APPROVED", "FROZEN").contains(reviewStatus))
            differences.add(new FixtureDifference("REVIEW_NOT_APPROVED", "/review/review_status",
                    "APPROVED or FROZEN", reviewStatus));
        String reviewer = review.path("reviewer").asText();
        if (reviewer.isBlank() || "unassigned".equalsIgnoreCase(reviewer)) {
            differences.add(new FixtureDifference("REVIEWER_UNASSIGNED", "/review/reviewer",
                    "assigned independent reviewer", reviewer));
        }

        Set<String> requiredFamilies = requiredFamilies(review, variantId);
        if (requiredFamilies.isEmpty()) {
            differences.add(new FixtureDifference("REQUIRED_FAMILY_MANIFEST_MISSING",
                    "/review/required_families", "non-empty closed family manifest", "absent or empty"));
        }
        Map<String, JsonNode> selected = selectedDocuments(fixture, variantId);
        if (selected.isEmpty()) {
            differences.add(new FixtureDifference("EXPECTED_PACKAGE_EMPTY", "/oracle",
                    "one or more completed expected documents", "none"));
        }

        validateAllRequiredVariants(fixture, review, differences);

        Map<String, JsonNode> expectedFamilies = new TreeMap<>();
        selected.forEach((name, document) -> {
            if (pending(document)) {
                differences.add(new FixtureDifference("EXPECTED_DOCUMENT_PENDING", "/" + name,
                        "authoring_status: AUTHORING_COMPLETE", document.path("authoring_status").asText()));
            }
            if (!document.path("closed_world").asBoolean(false)) {
                differences.add(new FixtureDifference("EXPECTED_DOCUMENT_NOT_CLOSED", "/" + name,
                        "closed_world: true", document.path("closed_world").toString()));
            }
            JsonNode facts = document.path("facts");
            if (!facts.isObject()) {
                differences.add(new FixtureDifference("MALFORMED_EXPECTED_FACTS", "/" + name + "/facts",
                        "object keyed by canonical fact family", facts.getNodeType().name()));
                return;
            }
            facts.fields().forEachRemaining(entry -> {
                if (expectedFamilies.putIfAbsent(entry.getKey(), entry.getValue()) != null) {
                    differences.add(new FixtureDifference("DUPLICATE_EXPECTED_FAMILY",
                            "/" + name + "/facts/" + entry.getKey(), "one authoritative family", "duplicate"));
                }
            });
        });

        for (String family : requiredFamilies) {
            if (!expectedFamilies.containsKey(family)) {
                differences.add(new FixtureDifference("REQUIRED_FAMILY_MISSING", "/facts/" + family,
                        "complete expected family", "absent"));
            }
        }
        for (String family : expectedFamilies.keySet()) {
            if (!requiredFamilies.contains(family)) {
                differences.add(new FixtureDifference("UNMANIFESTED_EXPECTED_FAMILY", "/facts/" + family,
                        "family declared by review manifest", "undeclared"));
            }
        }
        compareReviewedHashes(fixture, review, "FROZEN".equals(reviewStatus), differences);

        if (projectedExpected != null) {
            if (!projectedExpected.isObject()) {
                differences.add(new FixtureDifference("PROJECTED_EXPECTED_MALFORMED", "/projection/expected",
                        "complete object", projectedExpected.getNodeType().name()));
            } else {
                Set<String> projectedFamilies = new java.util.TreeSet<>();
                projectedExpected.fieldNames().forEachRemaining(projectedFamilies::add);
                if (!projectedFamilies.equals(requiredFamilies)) {
                    differences.add(new FixtureDifference("PROJECTED_EXPECTED_FAMILIES_MISMATCH",
                            "/projection/expected", requiredFamilies.toString(), projectedFamilies.toString()));
                } else {
                    expectedFamilies.clear();
                    projectedExpected.fields().forEachRemaining(entry ->
                            expectedFamilies.put(entry.getKey(), entry.getValue()));
                }
            }
        }

        if (!differences.isEmpty()) return OracleComparisonStatus.INCOMPLETE_EXPECTED_PACKAGE;
        // Every top-level bundle member is a closed-world family, whatever its JSON shape. A future
        // fact family added as an object or a scalar must not evade detection just because it is not
        // an array, so no node-type filter is applied here.
        Set<String> actualFamilies = new java.util.TreeSet<>();
        actual.fieldNames().forEachRemaining(actualFamilies::add);
        for (String family : actualFamilies) {
            if (!requiredFamilies.contains(family)) {
                differences.add(new FixtureDifference("UNEXPECTED_ACTUAL_FAMILY", "/" + family,
                        "family declared by closed-world review manifest", "unmanifested actual array family"));
            }
        }
        expectedFamilies.forEach((family, expected) -> compareClosedFamily(family, expected, actual, differences));
        return differences.isEmpty() ? OracleComparisonStatus.ACCEPTED : OracleComparisonStatus.MISMATCH;
    }

    private void compareReviewedHashes(LoadedSyntheticFixture fixture, JsonNode review, boolean bindingsRequired,
                                       List<FixtureDifference> differences) {
        Map<String, String> expectedHashes = textMap(review.path("reviewed_expected_hashes"));
        Map<String, String> currentExpected = new TreeMap<>(fixture.oracleSnapshot().contentHashes());
        currentExpected.remove("review.yaml");
        compareHashMap("EXPECTED_HASH", expectedHashes, currentExpected, bindingsRequired, differences);
        Map<String, String> inputHashes = textMap(review.path("reviewed_input_hashes"));
        compareHashMap("INPUT_HASH", inputHashes, currentInputHashes(fixture.fixtureRoot()),
                bindingsRequired, differences);
    }

    private Map<String, String> currentInputHashes(Path root) {
        TreeMap<String, String> hashes = new TreeMap<>();
        try (var files = Files.walk(root)) {
            for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                String relative = root.relativize(file).toString().replace('\\', '/');
                if (relative.startsWith("oracle/") || relative.contains("/target/")) continue;
                hashes.put(relative, Hashing.sha256Hex(Files.readAllBytes(file)));
            }
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to hash fixture inputs", exception);
        }
        return hashes;
    }

    private void compareHashMap(String prefix, Map<String, String> reviewed, Map<String, String> current,
                                boolean bindingsRequired,
                                List<FixtureDifference> differences) {
        if (reviewed.isEmpty()) {
            if (bindingsRequired) differences.add(new FixtureDifference(prefix + "_MANIFEST_MISSING", "/review",
                    current.toString(), "absent or empty"));
            return;
        }
        if (!reviewed.equals(current)) {
            differences.add(new FixtureDifference(prefix + "_MISMATCH", "/review",
                    current.toString(), reviewed.toString()));
        }
    }

    private void compareDocuments(String name, JsonNode expectedDocument, JsonNode actualBundle,
                                  List<FixtureDifference> differences, boolean closed) {
        JsonNode families = expectedDocument.path("facts");
        if (!families.isObject()) {
            if (!pending(expectedDocument)) differences.add(new FixtureDifference("MALFORMED_EXPECTED_FACTS",
                    "/" + name + "/facts", "object keyed by canonical fact family",
                    families.getNodeType().name()));
            return;
        }
        families.fields().forEachRemaining(family ->
                compareFamily(family.getKey(), family.getValue(), actualBundle, differences, closed));
    }

    private void compareClosedFamily(String family, JsonNode expected, JsonNode actualBundle,
                                     List<FixtureDifference> differences) {
        compareFamily(family, expected, actualBundle, differences, true);
    }

    /**
     * Compares one declared family. Array families are occurrence multisets; singleton object
     * families such as {@code analysis} and {@code coverage} are compared as whole records, so the
     * closed-world contract is expressible for every top-level bundle member rather than only for
     * arrays.
     */
    private void compareFamily(String family, JsonNode expected, JsonNode actualBundle,
                               List<FixtureDifference> differences, boolean closed) {
        JsonNode actual = actualBundle.path(family);
        if (expected.isArray() && actual.isArray()) {
            compareMultiset(family, expected, actual, differences, closed);
            return;
        }
        if (expected.isObject() && actual.isObject()) {
            JsonNode comparableExpected = expected;
            JsonNode comparableActual = actual;
            if (family.equals("analysis")) {
                validateImplementationHash(expected.path("implementation_config_hash"),
                        "/analysis/implementation_config_hash", "expected", differences);
                validateImplementationHash(actual.path("implementation_config_hash"),
                        "/analysis/implementation_config_hash", "actual", differences);
                ObjectNode expectedCopy = ((ObjectNode) expected).deepCopy();
                ObjectNode actualCopy = ((ObjectNode) actual).deepCopy();
                expectedCopy.remove("implementation_config_hash");
                actualCopy.remove("implementation_config_hash");
                comparableExpected = expectedCopy;
                comparableActual = actualCopy;
            }
            boolean equal = closed ? comparableExpected.equals(comparableActual)
                    : partialEquals(comparableExpected, comparableActual);
            if (!equal) differences.add(new FixtureDifference("EXPECTED_RECORD_MISMATCH", "/" + family,
                    expected.toString(), actual.toString()));
            return;
        }
        differences.add(new FixtureDifference("FAMILY_SHAPE_MISMATCH", "/" + family,
                expected.getNodeType().name(), actual.getNodeType().name()));
    }

    private void compareMultiset(String family, JsonNode expected, JsonNode actual,
                                 List<FixtureDifference> differences, boolean closed) {
        Set<Integer> consumed = new HashSet<>();
        int expectedIndex = 0;
        for (JsonNode expectedRecord : expected) {
            int match = -1;
            for (int i = 0; i < actual.size(); i++) {
                boolean equal = closed ? expectedRecord.equals(actual.get(i))
                        : partialEquals(expectedRecord, actual.get(i));
                if (!consumed.contains(i) && equal) { match = i; break; }
            }
            if (match < 0) differences.add(new FixtureDifference("EXPECTED_FACT_MISSING",
                    "/" + family + "/" + expectedIndex, expectedRecord.toString(),
                    closed ? "no exact-match candidate" : "no preview partial-match candidate"));
            else consumed.add(match);
            expectedIndex++;
        }
        if (actual.size() > consumed.size()) {
            differences.add(new FixtureDifference("UNEXPECTED_ACTUAL_FACT", "/" + family,
                    Integer.toString(consumed.size()), Integer.toString(actual.size())));
        }
        if (actual.size() != expected.size()) differences.add(new FixtureDifference("FACT_MULTIPLICITY_MISMATCH",
                "/" + family, Integer.toString(expected.size()), Integer.toString(actual.size())));
    }

    private boolean pending(JsonNode document) {
        return !"AUTHORING_COMPLETE".equals(document.path("authoring_status").asText());
    }

    private void validateImplementationHash(JsonNode value, String path, String side,
                                            List<FixtureDifference> differences) {
        if (!value.isTextual() || !value.asText().matches("[0-9a-f]{64}"))
            differences.add(new FixtureDifference("IMPLEMENTATION_CONFIG_HASH_INVALID", path,
                    "required 64-character lowercase hexadecimal " + side + " hash", value.toString()));
    }

    private String defaultVariant(LoadedSyntheticFixture fixture) {
        String value = fixture.manifest().path("default_variant").asText();
        return value.isBlank() ? "<default>" : value;
    }

    private List<String> requiredVariants(LoadedSyntheticFixture fixture) {
        List<String> variants = new ArrayList<>();
        JsonNode declared = fixture.manifest().path("required_variants");
        if (declared.isArray()) declared.forEach(value -> variants.add(value.asText()));
        if (variants.isEmpty()) variants.add(defaultVariant(fixture));
        return variants.stream().filter(value -> !value.isBlank()).distinct().sorted().toList();
    }

    private void validateExpectationUnitSelection(LoadedSyntheticFixture fixture, String variantId,
                                                  List<FixtureDifference> differences) {
        if (variantId == null || variantId.isBlank() || !requiredVariants(fixture).contains(variantId))
            differences.add(new FixtureDifference("UNKNOWN_EXPECTATION_VARIANT", "/expectation_unit/variant_id",
                    requiredVariants(fixture).toString(), String.valueOf(variantId)));
        fixture.expectedFactDrafts().forEach((name, document) -> {
            JsonNode unit = document.path("expectation_unit");
            if (!unit.isMissingNode() && !unit.isObject()) {
                differences.add(new FixtureDifference("MALFORMED_EXPECTATION_UNIT", "/" + name
                        + "/expectation_unit", "object", unit.getNodeType().name()));
                return;
            }
            if (unit.isObject()) {
                String selectedFixture = unit.path("fixture_id").asText();
                String selectedVariant = unit.path("variant_id").asText();
                if (!fixture.fixtureId().equals(selectedFixture))
                    differences.add(new FixtureDifference("EXPECTATION_FIXTURE_ID_MISMATCH", "/" + name
                            + "/expectation_unit/fixture_id", fixture.fixtureId(), selectedFixture));
                if (!requiredVariants(fixture).contains(selectedVariant))
                    differences.add(new FixtureDifference("UNKNOWN_EXPECTATION_VARIANT", "/" + name
                            + "/expectation_unit/variant_id", requiredVariants(fixture).toString(), selectedVariant));
            }
        });
    }

    private Map<String, JsonNode> selectedDocuments(LoadedSyntheticFixture fixture, String variantId) {
        TreeMap<String, JsonNode> result = new TreeMap<>();
        fixture.expectedFactDrafts().forEach((name, document) -> {
            JsonNode unit = document.path("expectation_unit");
            String documentVariant = unit.isObject() ? unit.path("variant_id").asText() : defaultVariant(fixture);
            if (variantId.equals(documentVariant)) result.put(name, document);
        });
        return result;
    }

    private Set<String> requiredFamilies(JsonNode review, String variantId) {
        JsonNode manifest = review.path("required_families");
        if (manifest.isArray()) return stringSet(manifest);
        if (manifest.isObject()) {
            JsonNode selected = manifest.path(variantId);
            return selected.isTextual() && "NOT_AN_ANALYSIS_RUN".equals(selected.asText())
                    ? Set.of() : stringSet(selected);
        }
        return Set.of();
    }

    private boolean notAnalysisRun(JsonNode review, String variantId) {
        JsonNode manifest = review.path("required_families");
        return manifest.isObject() && manifest.path(variantId).isTextual()
                && "NOT_AN_ANALYSIS_RUN".equals(manifest.path(variantId).asText());
    }

    private void validateAllRequiredVariants(LoadedSyntheticFixture fixture, JsonNode review,
                                             List<FixtureDifference> differences) {
        for (String variant : requiredVariants(fixture)) {
            if (notAnalysisRun(review, variant)) continue;
            Set<String> required = requiredFamilies(review, variant);
            Map<String, JsonNode> documents = selectedDocuments(fixture, variant);
            if (required.isEmpty()) differences.add(new FixtureDifference("REQUIRED_FAMILY_MANIFEST_MISSING",
                    "/review/required_families/" + variant, "non-empty family manifest", "absent or empty"));
            if (documents.isEmpty()) {
                differences.add(new FixtureDifference("REQUIRED_VARIANT_EXPECTATIONS_MISSING",
                        "/expectation_unit/" + variant, "complete expected package", "absent"));
                continue;
            }
            Set<String> found = new java.util.TreeSet<>();
            for (Map.Entry<String, JsonNode> entry : documents.entrySet()) {
                JsonNode document = entry.getValue();
                if (pending(document) || !document.path("closed_world").asBoolean(false))
                    differences.add(new FixtureDifference("REQUIRED_VARIANT_INCOMPLETE",
                            "/" + entry.getKey(), "AUTHORING_COMPLETE and closed_world", document.toString()));
                JsonNode facts = document.path("facts");
                if (facts.isObject()) facts.fieldNames().forEachRemaining(family -> {
                    if (!found.add(family)) differences.add(new FixtureDifference("DUPLICATE_EXPECTED_FAMILY",
                            "/" + entry.getKey() + "/facts/" + family,
                            "one family per expectation unit", "duplicate for " + variant));
                });
            }
            if (!found.containsAll(required)) differences.add(new FixtureDifference("REQUIRED_VARIANT_INCOMPLETE",
                    "/expectation_unit/" + variant, required.toString(), found.toString()));
        }
    }

    private boolean partialEquals(JsonNode expected, JsonNode actual) {
        if (expected.isObject()) {
            var fields = expected.fields();
            while (fields.hasNext()) {
                var field = fields.next();
                if (!actual.has(field.getKey()) || !partialEquals(field.getValue(), actual.get(field.getKey()))) return false;
            }
            return true;
        }
        if (expected.isArray()) {
            if (!actual.isArray() || expected.size() != actual.size()) return false;
            for (int i = 0; i < expected.size(); i++) if (!partialEquals(expected.get(i), actual.get(i))) return false;
            return true;
        }
        return expected.equals(actual);
    }

    private void requireText(JsonNode node, String field, String expected, String path,
                             List<FixtureDifference> differences, String code) {
        String actual = node.path(field).asText();
        if (!expected.equals(actual)) differences.add(new FixtureDifference(code, path, expected, actual));
    }

    private Set<String> stringSet(JsonNode array) {
        Set<String> result = new java.util.TreeSet<>();
        if (array.isArray()) array.forEach(value -> { if (!value.asText().isBlank()) result.add(value.asText()); });
        return result;
    }

    private Map<String, String> textMap(JsonNode object) {
        TreeMap<String, String> result = new TreeMap<>();
        if (object.isObject()) object.fields().forEachRemaining(entry -> result.put(entry.getKey(), entry.getValue().asText()));
        return result;
    }
}
