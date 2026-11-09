package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.serialization.BundleSerializer;

/**
 * Contract tests over the B03 oracle package shape and independent-review boundary. They do not
 * constrain which legal authoring state the independent author has reached.
 */
class B03OracleTemplateContractTest {
    private final Path fixture = Path.of("..", "fixtures", "B03-calls-entities-identity")
            .toAbsolutePath().normalize();

    @Test void everyExpectedDocumentLoadsWithCurrentFieldNames() throws Exception {
        var loaded = new SyntheticFixtureLoader().load(fixture);

        assertThat(loaded.expectedFactDrafts()).containsOnlyKeys("expected-coverage.yaml",
                "expected-entities.yaml", "expected-mode.yaml", "expected-relations.yaml");
        loaded.expectedFactDrafts().forEach((name, document) -> {
            assertThat(document.path("facts").isObject()).as(name + " facts must be a family-keyed object").isTrue();
            assertThat(document.path("authoring_status").asText()).as(name).isIn(
                    "PENDING_INDEPENDENT_AUTHORING", "AUTHORING_IN_PROGRESS",
                    "AUTHORING_COMPLETE", "AUTHORING_BLOCKED");
            assertThat(document.path("closed_world").isBoolean()).as(name).isTrue();
            assertThat(document.path("authoring_required_fields").isArray()).as(name).isTrue();
        });
    }

    @Test void noObsoleteExpectedFactsOrRequiredReviewFieldShapeRemains() throws Exception {
        try (var files = Files.list(fixture.resolve("oracle"))) {
            for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                String content = Files.readString(file);
                assertThat(content).as(file.getFileName() + " must not use the obsolete array shape")
                        .doesNotContain("expected_facts:")
                        .doesNotContain("required_review_fields:");
            }
        }
    }

    @Test void reviewRecordCarriesTheClosedWorldFamilyManifestAndIsFrozen() throws Exception {
        var loaded = new SyntheticFixtureLoader().load(fixture);
        JsonNode review = loaded.reviewRecord();
        JsonNode requiredFamilies = review.path("required_families");

        List<String> requiredVariants = textValues(loaded.manifest().path("variants"));
        List<String> manifestedVariants = new java.util.ArrayList<>();
        requiredFamilies.fieldNames().forEachRemaining(manifestedVariants::add);

        assertThat(review.path("review_status").asText()).isEqualTo("FROZEN");
        assertThat(review.path("reviewer").asText()).isEqualTo("independent-stage3-oracle-review");
        assertThat(review.path("scientific_facts_authored").asBoolean()).isTrue();
        assertThat(review.path("implementation_output_may_update_oracle").asBoolean(true)).isFalse();
        assertThat(requiredFamilies.isObject()).isTrue();
        assertThat(manifestedVariants).containsExactlyInAnyOrderElementsOf(requiredVariants);
        requiredVariants.forEach(variant -> {
            assertThat(requiredFamilies.path(variant).isArray()).as(variant).isTrue();
            assertThat(textValues(requiredFamilies.path(variant))).as(variant)
                    .isNotEmpty().doesNotHaveDuplicates();
        });
        assertThat(review.path("reviewed_expected_hashes").isObject()).isTrue();
        assertThat(review.path("reviewed_expected_hashes")).isNotEmpty();
        assertThat(review.path("reviewed_input_hashes").isObject()).isTrue();
        assertThat(review.path("reviewed_input_hashes")).isNotEmpty();
        assertThat(loaded.expectedFactDrafts().values()).allSatisfy(document -> {
            assertThat(document.path("authoring_status").asText()).isEqualTo("AUTHORING_COMPLETE");
            assertThat(document.path("closed_world").asBoolean()).isTrue();
        });
        assertThat(OracleLifecycle.validate(review, loaded.expectedFactDrafts())).isEmpty();
        loaded.oracleSnapshot().assertUnchanged();
    }

    /**
     * The family manifest must actually cover the bundle B03 emits, otherwise a future independent
     * reviewer could not close the world at all. Every top-level member is accounted for.
     */
    @Test void familyManifestAccountsForEveryTopLevelBundleMember() throws Exception {
        var loaded = new SyntheticFixtureLoader().load(fixture);
        var completed = new SyntheticFixtureExecutor().execute(loaded);
        var actual = new BundleSerializer().readValidated(completed.serialized().bytes());
        String variant = loaded.manifest().path("default_variant").asText();
        JsonNode requiredFamilies = loaded.reviewRecord().path("required_families");

        assertThat(requiredFamilies.isObject()).isTrue();
        assertThat(requiredFamilies.path(variant).isArray()).as(variant).isTrue();
        List<String> declared = textValues(requiredFamilies.path(variant));
        assertThat(declared).isNotEmpty().doesNotHaveDuplicates();
        List<String> expected = new java.util.ArrayList<>();
        loaded.expectedFactDrafts().forEach((name, document) -> {
            JsonNode unit = document.path("expectation_unit");
            assertThat(unit.path("fixture_id").asText()).as(name).isEqualTo(loaded.fixtureId());
            assertThat(unit.path("variant_id").asText()).as(name).isEqualTo(variant);
            assertThat(document.path("authoring_status").asText()).as(name)
                    .isEqualTo("AUTHORING_COMPLETE");
            assertThat(document.path("closed_world").asBoolean()).as(name).isTrue();
            document.path("facts").fieldNames().forEachRemaining(expected::add);
        });
        List<String> emitted = new java.util.ArrayList<>();
        actual.fieldNames().forEachRemaining(emitted::add);

        assertThat(expected).doesNotHaveDuplicates();
        assertThat(declared).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(declared).containsExactlyInAnyOrderElementsOf(emitted);
        loaded.oracleSnapshot().assertUnchanged();
    }

    /** Frozen acceptance requires intact bindings and never turns implementation output into oracle truth. */
    @Test void frozenPackageAcceptsQualifiedReferenceAndRejectsMismatchedReviewBindings() throws Exception {
        var loaded = new SyntheticFixtureLoader().load(fixture);
        var completed = new SyntheticFixtureExecutor().execute(loaded);
        var actual = new BundleSerializer().readValidated(completed.serialized().bytes());
        String variant = loaded.manifest().path("default_variant").asText();
        ObjectNode expected = selectedExpectedBundle(loaded, variant);
        var comparator = new FixtureExpectationComparator();

        var matching = comparator.compare(loaded, variant, expected,
                ComparisonMode.CLOSED_WORLD_ACCEPTANCE);
        var closed = comparator.compare(loaded, variant, actual,
                ComparisonMode.CLOSED_WORLD_ACCEPTANCE);

        assertThat(matching.status()).isEqualTo(OracleComparisonStatus.ACCEPTED);
        assertThat(matching.accepted()).isTrue();
        assertThat(matching.differences()).isEmpty();
        assertThat(closed.status()).isEqualTo(OracleComparisonStatus.MISMATCH);
        assertThat(closed.accepted()).isFalse();
        assertThat(closed.differences()).singleElement().satisfies(difference -> {
            assertThat(difference.code()).isEqualTo("EXPECTED_RECORD_MISMATCH");
            assertThat(difference.path()).isEqualTo("/coverage");
        });
        B03CurrentCoverageContract.assertCurrentBundle(loaded, actual);

        ObjectNode mismatchedReview = ((ObjectNode) loaded.reviewRecord()).deepCopy();
        ((ObjectNode) mismatchedReview.path("reviewed_expected_hashes"))
                .put("expected-coverage.yaml", "0".repeat(64));
        var mismatchedBindings = new LoadedSyntheticFixture(
                loaded.fixtureRoot(), loaded.fixtureId(), loaded.fixtureStatus(), loaded.manifest(),
                loaded.sourceRelativePath(), loaded.source(), loaded.frontendDefinition(),
                loaded.expectedFactDrafts(), mismatchedReview, loaded.oracleSnapshot(),
                loaded.variantId(), loaded.variant());
        var rejectedBindings = comparator.compare(mismatchedBindings, variant, expected,
                ComparisonMode.CLOSED_WORLD_ACCEPTANCE);
        assertThat(rejectedBindings.status()).isEqualTo(OracleComparisonStatus.INCOMPLETE_EXPECTED_PACKAGE);
        assertThat(rejectedBindings.accepted()).isFalse();
        assertThat(rejectedBindings.differences()).extracting(FixtureDifference::code)
                .contains("EXPECTED_HASH_MISMATCH");
        loaded.oracleSnapshot().assertUnchanged();
    }

    private static ObjectNode selectedExpectedBundle(LoadedSyntheticFixture fixture, String variant) {
        ObjectNode result = JsonNodeFactory.instance.objectNode();
        for (Map.Entry<String, JsonNode> entry : fixture.expectedFactDrafts().entrySet()) {
            JsonNode document = entry.getValue();
            if (!variant.equals(document.path("expectation_unit").path("variant_id").asText())) continue;
            document.path("facts").fields().forEachRemaining(family -> {
                assertThat(result.has(family.getKey())).as(entry.getKey() + ":" + family.getKey()).isFalse();
                result.set(family.getKey(), family.getValue().deepCopy());
            });
        }
        assertThat(result).isNotEmpty();
        return result;
    }

    private static List<String> textValues(JsonNode array) {
        List<String> values = new java.util.ArrayList<>();
        array.forEach(value -> values.add(value.asText()));
        return values;
    }
}
