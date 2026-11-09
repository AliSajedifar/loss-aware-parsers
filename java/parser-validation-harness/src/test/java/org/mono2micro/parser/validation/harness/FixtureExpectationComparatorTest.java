package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mono2micro.parser.contract.Hashing;

class FixtureExpectationComparatorTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @TempDir Path temporary;

    @Test void acceptsOnlyAnExactReviewedClosedWorldMultiset() throws Exception {
        ObjectNode actual = actual(record("one", "TYPE"));
        LoadedSyntheticFixture fixture = fixture(expected(record("one", "TYPE")), review("APPROVED", "reviewer-1",
                "entities", false, false));

        var report = new FixtureExpectationComparator().compare(fixture, actual,
                ComparisonMode.CLOSED_WORLD_ACCEPTANCE);

        assertThat(report.status()).isEqualTo(OracleComparisonStatus.ACCEPTED);
        assertThat(report.accepted()).isTrue();
        assertThat(report.differences()).isEmpty();
        fixture.oracleSnapshot().assertUnchanged();
    }

    @Test void pendingReviewCannotBecomeAcceptance() throws Exception {
        assertIncomplete(expected(record("one", "TYPE")), review("PENDING", "reviewer-1",
                "entities", false, false), "REVIEW_NOT_APPROVED");
    }

    @Test void unassignedReviewerCannotBecomeAcceptance() throws Exception {
        assertIncomplete(expected(record("one", "TYPE")), review("APPROVED", "unassigned",
                "entities", false, false), "REVIEWER_UNASSIGNED");
    }

    @Test void reviewedExpectedHashDriftCannotBecomeAcceptance() throws Exception {
        assertIncomplete(expected(record("one", "TYPE")), review("APPROVED", "reviewer-1",
                "entities", true, false), "EXPECTED_HASH_MISMATCH");
    }

    @Test void reviewedInputHashDriftCannotBecomeAcceptance() throws Exception {
        assertIncomplete(expected(record("one", "TYPE")), review("APPROVED", "reviewer-1",
                "entities", false, true), "INPUT_HASH_MISMATCH");
    }

    @Test void emptyFactsObjectCannotBecomeAcceptance() throws Exception {
        ObjectNode expected = expected();
        ((ObjectNode) expected.path("facts")).remove("entities");
        assertIncomplete(expected, review("APPROVED", "reviewer-1", "entities", false, false),
                "REQUIRED_FAMILY_MISSING");
    }

    @Test void omittedRequiredFieldIsAnExactMismatch() throws Exception {
        ObjectNode expected = expected(record("one", null));
        assertMismatch(expected, actual(record("one", "TYPE")), "EXPECTED_FACT_MISSING");
    }

    @Test void extraActualRecordIsRejected() throws Exception {
        ObjectNode actual = actual(record("one", "TYPE"), record("two", "TYPE"));
        assertMismatch(expected(record("one", "TYPE")), actual, "UNEXPECTED_ACTUAL_FACT");
    }

    @Test void duplicateMultiplicityIsRejected() throws Exception {
        ObjectNode expected = expected(record("one", "TYPE"), record("one", "TYPE"));
        assertMismatch(expected, actual(record("one", "TYPE")), "FACT_MULTIPLICITY_MISMATCH");
    }

    @Test void unmanifestedActualFactFamilyIsRejected() throws Exception {
        ObjectNode actual = actual(record("one", "TYPE"));
        actual.putArray("relations").add(record("r1", "INVOKES_DECLARED"));
        assertMismatch(expected(record("one", "TYPE")), actual, "UNEXPECTED_ACTUAL_FAMILY");
    }

    /** A future family must not evade closed-world detection by not being an array. */
    @Test void unmanifestedNonArrayActualFamilyIsAlsoRejected() throws Exception {
        ObjectNode objectFamily = actual(record("one", "TYPE"));
        objectFamily.putObject("future_singleton_family").put("achieved_mode", "FULL");
        assertMismatch(expected(record("one", "TYPE")), objectFamily, "UNEXPECTED_ACTUAL_FAMILY");

        ObjectNode scalarFamily = actual(record("one", "TYPE"));
        scalarFamily.put("future_scalar_family", 7);
        assertMismatch(expected(record("one", "TYPE")), scalarFamily, "UNEXPECTED_ACTUAL_FAMILY");
    }

    /** Singleton object families are expressible in the closed world, not only array families. */
    @Test void manifestedSingletonObjectFamilyIsComparedAsAWholeRecord() throws Exception {
        ObjectNode expected = mapper.createObjectNode();
        expected.put("authoring_status", "AUTHORING_COMPLETE");
        expected.put("closed_world", true);
        expected.putObject("facts").putObject("coverage").put("silent_loss_count", 0);
        ObjectNode actual = mapper.createObjectNode();
        actual.putObject("coverage").put("silent_loss_count", 0);

        LoadedSyntheticFixture fixture = fixture(expected,
                review("APPROVED", "reviewer-1", "coverage", false, false));
        var report = new FixtureExpectationComparator().compare(fixture, actual,
                ComparisonMode.CLOSED_WORLD_ACCEPTANCE);

        assertThat(report.status()).isEqualTo(OracleComparisonStatus.ACCEPTED);

        ObjectNode drifted = mapper.createObjectNode();
        drifted.putObject("coverage").put("silent_loss_count", 1);
        var mismatch = new FixtureExpectationComparator().compare(fixture, drifted,
                ComparisonMode.CLOSED_WORLD_ACCEPTANCE);

        assertThat(mismatch.status()).isEqualTo(OracleComparisonStatus.MISMATCH);
        assertThat(mismatch.differences()).extracting(FixtureDifference::code)
                .contains("EXPECTED_RECORD_MISMATCH");
    }

    @Test void defaultComparisonRemainsNonAcceptingAuthoringPreview() throws Exception {
        LoadedSyntheticFixture fixture = fixture(expected(record("one", "TYPE")),
                review("APPROVED", "reviewer-1", "entities", false, false));

        var report = new FixtureExpectationComparator().compare(fixture, actual(record("one", "TYPE")));

        assertThat(report.status()).isEqualTo(OracleComparisonStatus.PREVIEW_CONSISTENT);
        assertThat(report.accepted()).isFalse();
    }

    @Test void expectationUnitsAllowTheSameFamilyForTwoVariants() throws Exception {
        var documents = Map.of(
                "expected-v1.yaml", expectedFor("multi", "v1", "entities", mapper.createArrayNode()
                        .add(record("one", "TYPE"))),
                "expected-v2.yaml", expectedFor("multi", "v2", "entities", mapper.createArrayNode()
                        .add(record("two", "TYPE"))));
        var fixture = multiVariantFixture(documents, List.of("v1", "v2"), familyMap("v1", "v2"));

        assertThat(new FixtureExpectationComparator().compare(fixture, "v1", actual(record("one", "TYPE")),
                ComparisonMode.CLOSED_WORLD_ACCEPTANCE).status()).isEqualTo(OracleComparisonStatus.ACCEPTED);
        assertThat(new FixtureExpectationComparator().compare(fixture, "v2", actual(record("two", "TYPE")),
                ComparisonMode.CLOSED_WORLD_ACCEPTANCE).status()).isEqualTo(OracleComparisonStatus.ACCEPTED);
    }

    @Test void duplicateFamilyWithinOneExpectationUnitFailsLoudly() throws Exception {
        var documents = Map.of(
                "expected-v1-a.yaml", expectedFor("multi", "v1", "entities", mapper.createArrayNode()),
                "expected-v1-b.yaml", expectedFor("multi", "v1", "entities", mapper.createArrayNode()));
        var fixture = multiVariantFixture(documents, List.of("v1"), familyMap("v1"));

        var report = new FixtureExpectationComparator().compare(fixture, "v1", actual(),
                ComparisonMode.CLOSED_WORLD_ACCEPTANCE);

        assertThat(report.status()).isEqualTo(OracleComparisonStatus.INCOMPLETE_EXPECTED_PACKAGE);
        assertThat(report.differences()).extracting(FixtureDifference::code)
                .contains("DUPLICATE_EXPECTED_FAMILY");
    }

    @Test void selectorCrossChecksFixtureAndVariantAndDefaultsAbsentSelector() throws Exception {
        var defaultDocument = expected(record("one", "TYPE"));
        var fallback = multiVariantFixture(Map.of("expected.yaml", defaultDocument),
                List.of("v1"), familyMap("v1"));
        assertThat(new FixtureExpectationComparator().compare(fallback, "v1", actual(record("one", "TYPE")),
                ComparisonMode.CLOSED_WORLD_ACCEPTANCE).status()).isEqualTo(OracleComparisonStatus.ACCEPTED);

        var wrongFixture = multiVariantFixture(Map.of("expected.yaml",
                expectedFor("wrong", "v1", "entities", mapper.createArrayNode())),
                List.of("v1"), familyMap("v1"));
        var mismatch = new FixtureExpectationComparator().compare(wrongFixture, "v1", actual(),
                ComparisonMode.CLOSED_WORLD_ACCEPTANCE);
        assertThat(mismatch.differences()).extracting(FixtureDifference::code)
                .contains("EXPECTATION_FIXTURE_ID_MISMATCH");

        var unknownVariant = multiVariantFixture(Map.of("expected.yaml",
                expectedFor("multi", "unknown", "entities", mapper.createArrayNode())),
                List.of("v1"), familyMap("v1"));
        var unknown = new FixtureExpectationComparator().compare(unknownVariant, "v1", actual(),
                ComparisonMode.CLOSED_WORLD_ACCEPTANCE);
        assertThat(unknown.differences()).extracting(FixtureDifference::code)
                .contains("UNKNOWN_EXPECTATION_VARIANT");
    }

    @Test void everyRequiredAnalysisVariantMustExistButNonRunsAreExempt() throws Exception {
        var v1 = expectedFor("multi", "v1", "entities", mapper.createArrayNode());
        var missing = multiVariantFixture(Map.of("expected-v1.yaml", v1), List.of("v1", "v2"),
                familyMap("v1", "v2"));
        var incomplete = new FixtureExpectationComparator().compare(missing, "v1", actual(),
                ComparisonMode.CLOSED_WORLD_ACCEPTANCE);
        assertThat(incomplete.differences()).extracting(FixtureDifference::code)
                .contains("REQUIRED_VARIANT_EXPECTATIONS_MISSING");

        ObjectNode manifest = familyMap("v1");
        manifest.put("v2", "NOT_AN_ANALYSIS_RUN");
        var exempt = multiVariantFixture(Map.of("expected-v1.yaml", v1), List.of("v1", "v2"), manifest);
        assertThat(new FixtureExpectationComparator().compare(exempt, "v1", actual(),
                ComparisonMode.CLOSED_WORLD_ACCEPTANCE).status()).isEqualTo(OracleComparisonStatus.ACCEPTED);
    }

    @Test void implementationHashIsPresenceOnlyWhileScientificControlsAndCoverageKeyAreExact() throws Exception {
        ObjectNode expectedAnalysis = mapper.createObjectNode()
                .put("analysis_id", "analysis:a")
                .put("scientific_config_hash", "1".repeat(64))
                .put("implementation_config_hash", "2".repeat(64));
        expectedAnalysis.putObject("semantic_environment").put("environment_hash", "4".repeat(64));
        ObjectNode expectedCoverage = mapper.createObjectNode();
        expectedCoverage.putArray("events").addObject().putObject("candidate")
                .put("dimension", "ENTITY").put("kind", "declaration").put("source_key", "type:canonical");
        ObjectNode actualAnalysis = expectedAnalysis.deepCopy();
        actualAnalysis.put("implementation_config_hash", "3".repeat(64));
        var fixture = multiVariantFixture(Map.of(
                        "expected-analysis.yaml", expectedFor("multi", "v1", "analysis", expectedAnalysis),
                        "expected-coverage.yaml", expectedFor("multi", "v1", "coverage", expectedCoverage)),
                List.of("v1"), familyMapFor("v1", "analysis", "coverage"));
        ObjectNode actual = mapper.createObjectNode();
        actual.set("analysis", actualAnalysis);
        actual.set("coverage", expectedCoverage.deepCopy());

        assertThat(new FixtureExpectationComparator().compare(fixture, "v1", actual,
                ComparisonMode.CLOSED_WORLD_ACCEPTANCE).status()).isEqualTo(OracleComparisonStatus.ACCEPTED);

        for (String field : List.of("analysis_id", "scientific_config_hash")) {
            ObjectNode drifted = actual.deepCopy();
            ((ObjectNode) drifted.path("analysis")).put(field, "drift");
            assertThat(new FixtureExpectationComparator().compare(fixture, "v1", drifted,
                    ComparisonMode.CLOSED_WORLD_ACCEPTANCE).status()).as(field)
                    .isEqualTo(OracleComparisonStatus.MISMATCH);
        }
        ObjectNode environmentDrift = actual.deepCopy();
        ((ObjectNode) environmentDrift.path("analysis").path("semantic_environment"))
                .put("environment_hash", "5".repeat(64));
        assertThat(new FixtureExpectationComparator().compare(fixture, "v1", environmentDrift,
                ComparisonMode.CLOSED_WORLD_ACCEPTANCE).status()).isEqualTo(OracleComparisonStatus.MISMATCH);
        ObjectNode sourceKeyDrift = actual.deepCopy();
        ((ObjectNode) sourceKeyDrift.path("coverage").path("events").get(0).path("candidate"))
                .put("source_key", "type:drift");
        assertThat(new FixtureExpectationComparator().compare(fixture, "v1", sourceKeyDrift,
                ComparisonMode.CLOSED_WORLD_ACCEPTANCE).status()).isEqualTo(OracleComparisonStatus.MISMATCH);
    }

    private void assertIncomplete(ObjectNode expected, ReviewSpec review, String code) throws Exception {
        LoadedSyntheticFixture fixture = fixture(expected, review);
        var report = new FixtureExpectationComparator().compare(fixture, actual(record("one", "TYPE")),
                ComparisonMode.CLOSED_WORLD_ACCEPTANCE);
        assertThat(report.status()).isEqualTo(OracleComparisonStatus.INCOMPLETE_EXPECTED_PACKAGE);
        assertThat(report.accepted()).isFalse();
        assertThat(report.differences()).extracting(FixtureDifference::code).contains(code);
    }

    private void assertMismatch(ObjectNode expected, ObjectNode actual, String code) throws Exception {
        LoadedSyntheticFixture fixture = fixture(expected,
                review("APPROVED", "reviewer-1", "entities", false, false));
        var report = new FixtureExpectationComparator().compare(fixture, actual,
                ComparisonMode.CLOSED_WORLD_ACCEPTANCE);
        assertThat(report.status()).isEqualTo(OracleComparisonStatus.MISMATCH);
        assertThat(report.accepted()).isFalse();
        assertThat(report.differences()).extracting(FixtureDifference::code).contains(code);
    }

    private LoadedSyntheticFixture fixture(ObjectNode expected, ReviewSpec spec) throws Exception {
        Path root = Files.createDirectory(temporary.resolve("case-" + Files.list(temporary).count()));
        Path oracle = Files.createDirectory(root.resolve("oracle"));
        byte[] inputBytes = "independent fixture input".getBytes(StandardCharsets.UTF_8);
        Files.write(root.resolve("input.txt"), inputBytes);
        byte[] expectedBytes = mapper.writeValueAsBytes(expected);
        Files.write(oracle.resolve("expected-facts.yaml"), expectedBytes);
        Files.writeString(oracle.resolve("review.yaml"), "review record captured separately", StandardCharsets.UTF_8);

        ObjectNode review = mapper.createObjectNode();
        review.put("review_status", spec.status());
        review.put("reviewer", spec.reviewer());
        review.putArray("required_families").add(spec.family());
        String expectedHash = Hashing.sha256Hex(expectedBytes);
        String inputHash = Hashing.sha256Hex(inputBytes);
        review.putObject("reviewed_expected_hashes").put("expected-facts.yaml",
                spec.corruptExpectedHash() ? "0".repeat(64) : expectedHash);
        review.putObject("reviewed_input_hashes").put("input.txt",
                spec.corruptInputHash() ? "f".repeat(64) : inputHash);

        LoadedSyntheticFixture base = new SyntheticFixtureLoader().load(
                Path.of("..", "fixtures", "B03-calls-entities-identity"));
        return new LoadedSyntheticFixture(root, "closed-world-test", "TECHNICAL_INPUTS_COMPLETE",
                base.manifest(), base.sourceRelativePath(), base.source(), base.frontendDefinition(),
                Map.of("expected-facts.yaml", expected), review, OracleSnapshot.capture(oracle));
    }

    private ReviewSpec review(String status, String reviewer, String family,
                              boolean corruptExpectedHash, boolean corruptInputHash) {
        return new ReviewSpec(status, reviewer, family, corruptExpectedHash, corruptInputHash);
    }

    private ObjectNode expected(ObjectNode... records) {
        ObjectNode document = mapper.createObjectNode();
        document.put("authoring_status", "AUTHORING_COMPLETE");
        document.put("closed_world", true);
        ArrayNode entities = document.putObject("facts").putArray("entities");
        for (ObjectNode record : records) entities.add(record);
        return document;
    }

    private ObjectNode expectedFor(String fixtureId, String variantId, String family, JsonNode facts) {
        ObjectNode document = mapper.createObjectNode();
        document.put("authoring_status", "AUTHORING_COMPLETE");
        document.put("closed_world", true);
        document.putObject("expectation_unit").put("fixture_id", fixtureId).put("variant_id", variantId);
        document.putObject("facts").set(family, facts);
        return document;
    }

    private ObjectNode familyMap(String... variants) {
        ObjectNode result = mapper.createObjectNode();
        for (String variant : variants) result.putArray(variant).add("entities");
        return result;
    }

    private ObjectNode familyMapFor(String variant, String... families) {
        ObjectNode result = mapper.createObjectNode();
        ArrayNode array = result.putArray(variant);
        for (String family : families) array.add(family);
        return result;
    }

    private LoadedSyntheticFixture multiVariantFixture(Map<String, ObjectNode> documents,
                                                       List<String> variants, ObjectNode requiredFamilies)
            throws Exception {
        Path root = Files.createDirectory(temporary.resolve("multi-" + Files.list(temporary).count()));
        Path oracle = Files.createDirectory(root.resolve("oracle"));
        byte[] input = "independent fixture input".getBytes(StandardCharsets.UTF_8);
        Files.write(root.resolve("input.txt"), input);
        ObjectNode expectedHashes = mapper.createObjectNode();
        for (Map.Entry<String, ObjectNode> entry : documents.entrySet()) {
            byte[] bytes = mapper.writeValueAsBytes(entry.getValue());
            Files.write(oracle.resolve(entry.getKey()), bytes);
            expectedHashes.put(entry.getKey(), Hashing.sha256Hex(bytes));
        }
        Files.writeString(oracle.resolve("review.yaml"), "review record captured separately",
                StandardCharsets.UTF_8);
        ObjectNode review = mapper.createObjectNode();
        review.put("review_status", "APPROVED");
        review.put("reviewer", "reviewer-1");
        review.set("required_families", requiredFamilies);
        review.set("reviewed_expected_hashes", expectedHashes);
        review.putObject("reviewed_input_hashes").put("input.txt", Hashing.sha256Hex(input));

        LoadedSyntheticFixture base = new SyntheticFixtureLoader().load(
                Path.of("..", "fixtures", "B03-calls-entities-identity"));
        ObjectNode manifest = ((ObjectNode) base.manifest()).deepCopy();
        manifest.put("default_variant", variants.getFirst());
        ArrayNode declared = manifest.putArray("required_variants");
        variants.forEach(declared::add);
        Map<String, JsonNode> expectedDocuments = new java.util.TreeMap<>();
        expectedDocuments.putAll(documents);
        return new LoadedSyntheticFixture(root, "multi", "TECHNICAL_INPUTS_COMPLETE", manifest,
                base.sourceRelativePath(), base.source(), base.frontendDefinition(),
                expectedDocuments, review, OracleSnapshot.capture(oracle));
    }

    private ObjectNode actual(ObjectNode... records) {
        ObjectNode actual = mapper.createObjectNode();
        ArrayNode entities = actual.putArray("entities");
        for (ObjectNode record : records) entities.add(record);
        return actual;
    }

    private ObjectNode record(String id, String kind) {
        ObjectNode value = mapper.createObjectNode().put("id", id);
        if (kind != null) value.put("kind", kind);
        return value;
    }

    private record ReviewSpec(String status, String reviewer, String family,
                              boolean corruptExpectedHash, boolean corruptInputHash) { }
}
