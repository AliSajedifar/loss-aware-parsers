package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.diagnostics.DiagnosticCode;
import org.mono2micro.parser.diagnostics.DiagnosticDisposition;
import org.mono2micro.parser.diagnostics.DiagnosticFactory;
import org.mono2micro.parser.diagnostics.DiagnosticSeverity;
import org.mono2micro.parser.diagnostics.DiagnosticStage;
import org.mono2micro.parser.schema.SchemaRegistry;
import org.mono2micro.parser.source.SourcePosition;
import org.mono2micro.parser.source.SourceSpan;
import org.mono2micro.parser.validation.JsonSemanticInvariantValidator;
import org.mono2micro.parser.validation.SchemaValidator;

class OracleFreezeClosureIntegrationTest {
    private static final PublicOracleFixtures SELECTION = PublicOracleFixtures.current();
    private static final Path FIXTURES = SELECTION.packageRoot().resolve("fixtures");
    private static final List<FixtureVariant> AUTHORED_VARIANTS = List.of(
            new FixtureVariant("B01-incomplete-classpath", "baseline"),
            new FixtureVariant("B01-incomplete-classpath", "removed-dependency"),
            new FixtureVariant("B02-missing-module", "complete"),
            new FixtureVariant("B02-missing-module", "missing-module"),
            new FixtureVariant("B02-missing-module", "excluded-module"),
            new FixtureVariant("B03-calls-entities-identity", "degraded"),
            new FixtureVariant("B04-broken-build", "normal"),
            new FixtureVariant("B04-broken-build", "broken-non-source-build"),
            new FixtureVariant("B04-broken-build", "manual-model"),
            new FixtureVariant("B05-annotations", "semantically-resolved"),
            new FixtureVariant("B05-annotations", "syntactic"),
            new FixtureVariant("B06-neutral-export", "valid"));

    @Test void everyFrozenClosedWorldVariantLoadsWithMatchingBindingsAndRejectsMutation() throws Exception {
        var loader = new SyntheticFixtureLoader();
        var schema = new SchemaValidator(new SchemaRegistry());
        var semantics = new JsonSemanticInvariantValidator();
        var comparator = new FixtureExpectationComparator();

        for (FixtureVariant fixtureVariant : AUTHORED_VARIANTS) {
            var fixture = loader.loadVariant(FIXTURES.resolve(fixtureVariant.fixture()), fixtureVariant.variant());
            var expected = selectedExpectedBundle(fixture, fixtureVariant.variant());

            assertThat(fixture.expectedFactDrafts()).as(fixtureVariant.toString()).isNotEmpty();
            assertThat(fixture.expectedFactDrafts().values()).allSatisfy(document -> {
                assertThat(document.path("authoring_status").asText()).isEqualTo("AUTHORING_COMPLETE");
                assertThat(document.path("closed_world").asBoolean()).isTrue();
                assertThat(document.toString()).doesNotMatch(".*\\\"id[0-9]{3}\\\".*");
            });
            assertThat(OracleLifecycle.validate(fixture.reviewRecord(), fixture.expectedFactDrafts()))
                    .as(fixtureVariant.toString()).isEmpty();
            assertThat(fixture.reviewRecord().path("review_status").asText())
                    .isEqualTo("FROZEN");
            assertThat(fixture.reviewRecord().path("reviewer").asText())
                    .isEqualTo(SELECTION.reviewer(fixture.fixtureId()));
            TreeMap<String, String> expectedHashes = new TreeMap<>(fixture.oracleSnapshot().contentHashes());
            expectedHashes.remove("review.yaml");
            assertThat(textMap(fixture.reviewRecord().path("reviewed_expected_hashes")))
                    .as(fixtureVariant.toString()).isEqualTo(expectedHashes);
            assertThat(textMap(fixture.reviewRecord().path("reviewed_input_hashes")))
                    .as(fixtureVariant.toString()).isEqualTo(currentInputHashes(fixture.fixtureRoot()));

            assertThat(schema.validate(expected).errors()).as(fixtureVariant.toString()).isEmpty();
            assertThat(semantics.validate(expected).errors()).as(fixtureVariant.toString()).isEmpty();

            var closedWorld = comparator.compare(fixture, fixtureVariant.variant(), expected,
                    ComparisonMode.CLOSED_WORLD_ACCEPTANCE);
            assertThat(closedWorld.status()).as(fixtureVariant.toString())
                    .isEqualTo(OracleComparisonStatus.ACCEPTED);
            assertThat(closedWorld.differences()).isEmpty();
            assertThat(closedWorld.accepted()).isTrue();

            ObjectNode mutated = expected.deepCopy();
            String removedFamily = mutated.fieldNames().next();
            mutated.remove(removedFamily);
            var rejectedMutation = comparator.compare(fixture, fixtureVariant.variant(), mutated,
                    ComparisonMode.CLOSED_WORLD_ACCEPTANCE);
            assertThat(rejectedMutation.status()).as(fixtureVariant.toString())
                    .isEqualTo(OracleComparisonStatus.MISMATCH);
            assertThat(rejectedMutation.accepted()).isFalse();
            assertThat(rejectedMutation.differences()).extracting(FixtureDifference::code)
                    .contains("FAMILY_SHAPE_MISMATCH");
            fixture.oracleSnapshot().assertUnchanged();
        }
    }

    @Test void authoredYamlIsAliasFreeAndAdversarialClosureMutationsAreRejected() throws Exception {
        try (var files = Files.walk(FIXTURES)) {
            List<Path> expectedDocuments = files.filter(Files::isRegularFile)
                    .filter(path -> path.getParent().getFileName().toString().equals("oracle"))
                    .filter(path -> path.getFileName().toString().startsWith("expected-"))
                    .filter(path -> path.getFileName().toString().endsWith(".yaml"))
                    .sorted().toList();
            assertThat(expectedDocuments).hasSize(15);
            for (Path document : expectedDocuments) {
                String yaml = Files.readString(document, StandardCharsets.UTF_8);
                assertThat(yaml).as(document.toString())
                        .doesNotContainPattern("(?m)(^|\\s)[&*][A-Za-z0-9_-]+");
            }
        }

        var loader = new SyntheticFixtureLoader();
        var semantics = new JsonSemanticInvariantValidator();

        var b06 = loader.loadVariant(FIXTURES.resolve("B06-neutral-export"), "valid");
        ObjectNode incorrectCoverage = selectedExpectedBundle(b06, "valid").deepCopy();
        ObjectNode terminalBuckets = (ObjectNode) incorrectCoverage.path("coverage").path("terminal_buckets");
        long terminalCandidates = incorrectCoverage.path("coverage").path("terminal_candidates").asLong();
        terminalBuckets.removeAll();
        terminalBuckets.put("EMITTED", terminalCandidates);
        assertThat(semantics.validate(incorrectCoverage).errors())
                .anyMatch(error -> error.contains("bucket counts"));

        ObjectNode missingReceiver = selectedExpectedBundle(b06, "valid").deepCopy();
        ObjectNode site = (ObjectNode) missingReceiver.path("invocation_sites").valueStream()
                .filter(value -> "field.toString()".equals(value.path("lexical_descriptor").asText()))
                .findFirst().orElseThrow();
        site.remove("receiver_static_type_reference");
        assertThat(semantics.validate(missingReceiver).errors())
                .anyMatch(error -> error.contains("receiver static type disagrees"));

        var b05 = loader.loadVariant(FIXTURES.resolve("B05-annotations"), "syntactic");
        ObjectNode danglingDiagnostic = selectedExpectedBundle(b05, "syntactic").deepCopy();
        ObjectNode diagnostic = (ObjectNode) danglingDiagnostic.path("diagnostics").valueStream()
                .filter(value -> "ANNOTATION_VALUE".equals(
                        value.path("parameters").path("expected_kind").asText()))
                .findFirst().orElseThrow();
        diagnostic.withArray("related_fact_ids").set(0,
                JsonNodeFactory.instance.textNode("annotation:missing#value:|member=missing"));
        assertThat(semantics.validate(danglingDiagnostic).errors())
                .anyMatch(error -> error.contains("Dangling Diagnostic related fact"));
    }

    @Test void syntacticAnnotationDiagnosticsCloseOnTheRepresentedAnnotationFact() throws Exception {
        var fixture = new SyntheticFixtureLoader().loadVariant(
                FIXTURES.resolve("B05-annotations"), "syntactic");
        ObjectNode expected = selectedExpectedBundle(fixture, "syntactic");
        String annotationId = expected.path("annotation_facts").get(0).path("id").asText();

        assertThat(expected.path("diagnostics"))
                .filteredOn(diagnostic -> "ANNOTATION_VALUE".equals(
                        diagnostic.path("parameters").path("expected_kind").asText()))
                .hasSize(7)
                .allSatisfy(diagnostic -> {
                    assertThat(diagnostic.path("related_fact_ids"))
                            .extracting(JsonNode::asText).containsExactly(annotationId);
                    assertThat(diagnostic.path("diagnostic_id").asText())
                            .isEqualTo(recreateAnnotationDiagnosticId(diagnostic, annotationId));
                });
        assertThat(new JsonSemanticInvariantValidator().validate(expected).errors()).isEmpty();
    }

    private static String recreateAnnotationDiagnosticId(JsonNode diagnostic, String annotationId) {
        JsonNode location = diagnostic.path("location");
        JsonNode start = location.path("start_position");
        JsonNode end = location.path("end_position");
        var span = new SourceSpan(
                location.path("file_id").asText(),
                location.path("start_utf8_byte").asLong(),
                location.path("end_utf8_byte").asLong(),
                location.path("start_original_byte").asLong(),
                location.path("end_original_byte").asLong(),
                new SourcePosition(start.path("line").asInt(), start.path("column").asInt()),
                new SourcePosition(end.path("line").asInt(), end.path("column").asInt()));
        return DiagnosticFactory.create(
                DiagnosticCode.SYMBOL_UNRESOLVED,
                DiagnosticSeverity.WARNING,
                DiagnosticStage.RESOLUTION,
                span,
                Map.of(
                        "descriptor", diagnostic.path("parameters").path("descriptor").asText(),
                        "expected_kind", "ANNOTATION_VALUE"),
                List.of(annotationId),
                DiagnosticDisposition.MODE_DOWNGRADED).diagnosticId();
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

    private static Map<String, String> textMap(JsonNode object) {
        TreeMap<String, String> result = new TreeMap<>();
        object.fields().forEachRemaining(entry -> result.put(entry.getKey(), entry.getValue().asText()));
        return result;
    }

    private static Map<String, String> currentInputHashes(Path root) throws Exception {
        TreeMap<String, String> hashes = new TreeMap<>();
        try (var files = Files.walk(root)) {
            for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                String relative = root.relativize(file).toString().replace('\\', '/');
                if (relative.startsWith("oracle/") || relative.contains("/target/")) continue;
                hashes.put(relative, Hashing.sha256Hex(Files.readAllBytes(file)));
            }
        }
        return hashes;
    }

    private record FixtureVariant(String fixture, String variant) { }
}
