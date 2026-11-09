package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.Hashing;

class FixtureCatalogTest {
    @Test void allPlannedFixtureDefinitionsExistAndOraclesCannotSelfUpdate() throws Exception {
        Path fixtures = Path.of("..", "fixtures").toAbsolutePath().normalize();
        for (String name : List.of("B01-incomplete-classpath", "B02-missing-module",
                "B03-calls-entities-identity", "B04-broken-build", "B05-annotations",
                "B06-neutral-export", "B07-generated-source", "B07-L-lombok",
                "B08-malformed-comments", "C01-determinism")) {
            assertThat(fixtures.resolve(name).resolve("fixture.yaml")).exists();
        }
        var frozen = new SyntheticFixtureLoader().load(fixtures.resolve("B03-calls-entities-identity"));
        assertThat(frozen.reviewRecord().path("review_status").asText()).isEqualTo("FROZEN");
        assertThat(frozen.reviewRecord().path("implementation_output_may_update_oracle").asBoolean(true))
                .isFalse();
        assertThat(OracleLifecycle.validate(frozen.reviewRecord(), frozen.expectedFactDrafts())).isEmpty();
        frozen.oracleSnapshot().assertUnchanged();
    }

    @Test void preparedB01ToB06PackagesHaveVerifiedInputManifestsAndFrozenReadOnlyOracles() throws Exception {
        Path fixtures = Path.of("..", "fixtures").toAbsolutePath().normalize();
        var yaml = new ObjectMapper(new YAMLFactory());
        for (String name : List.of("B01-incomplete-classpath", "B02-missing-module",
                "B03-calls-entities-identity", "B04-broken-build", "B05-annotations", "B06-neutral-export")) {
            Path root = fixtures.resolve(name);
            var definition = yaml.readTree(Files.readAllBytes(root.resolve("fixture.yaml")));
            assertThat(definition.path("status").asText()).isEqualTo("TECHNICALLY_PREPARED_FOR_ORACLE_AUTHORING");
            Path manifestPath = root.resolve(definition.path("input_manifest").asText());
            var manifest = yaml.readTree(Files.readAllBytes(manifestPath));
            assertThat(manifest.path("status").asText()).isEqualTo("TECHNICAL_UNREVIEWED");
            Set<String> declaredInputs = new TreeSet<>();
            var fields = manifest.path("files").fields();
            while (fields.hasNext()) {
                var entry = fields.next();
                declaredInputs.add(entry.getKey());
                assertThat(Hashing.sha256Hex(Files.readAllBytes(root.resolve(entry.getKey()))))
                        .as(name + "/" + entry.getKey()).isEqualTo(entry.getValue().asText());
            }
            Set<String> actualInputs = new TreeSet<>();
            try (var files = Files.walk(root)) {
                files.filter(Files::isRegularFile).forEach(path -> {
                    String relative = root.relativize(path).toString().replace('\\', '/');
                    if (!relative.startsWith("oracle/") && !relative.equals("fixture.yaml")
                            && !relative.equals("input-manifest.yaml")) actualInputs.add(relative);
                });
            }
            assertThat(declaredInputs).as(name + " closed technical input manifest")
                    .containsExactlyElementsOf(actualInputs);
            Path oracle = root.resolve("oracle");
            OracleSnapshot snapshot = OracleSnapshot.capture(oracle);
            Map<String, JsonNode> expectedDocuments = new TreeMap<>();
            try (var files = Files.list(oracle)) {
                for (Path path : files.filter(file -> file.getFileName().toString().startsWith("expected-"))
                        .sorted().toList()) {
                    JsonNode document = yaml.readTree(Files.readAllBytes(path));
                    expectedDocuments.put(path.getFileName().toString(), document);
                    assertThat(document.path("authoring_status").asText()).isEqualTo("AUTHORING_COMPLETE");
                    assertThat(document.path("closed_world").asBoolean()).isTrue();
                }
            }
            assertThat(expectedDocuments).isNotEmpty();
            var review = yaml.readTree(Files.readAllBytes(oracle.resolve("review.yaml")));
            assertThat(review.path("review_status").asText()).isEqualTo("FROZEN");
            assertThat(review.path("reviewer").asText()).isEqualTo("independent-stage3-oracle-review");
            assertThat(review.path("implementation_output_may_update_oracle").asBoolean(true)).isFalse();
            assertThat(review.path("reviewed_expected_hashes")).hasSize(expectedDocuments.size());
            assertThat(review.path("reviewed_input_hashes")).isNotEmpty();
            assertThat(OracleLifecycle.validate(review, expectedDocuments)).isEmpty();
            snapshot.assertUnchanged();
        }
    }
}
