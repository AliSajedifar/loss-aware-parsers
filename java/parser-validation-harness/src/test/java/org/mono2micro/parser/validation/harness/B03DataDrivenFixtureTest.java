package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.serialization.BundleSerializer;

class B03DataDrivenFixtureTest {
    private final Path fixture = Path.of("..", "fixtures", "B03-calls-entities-identity")
            .toAbsolutePath().normalize();

    @Test void derivesSpansFromCheckedInBytesAndRejectsOffByOneEnd() throws Exception {
        var loaded = new SyntheticFixtureLoader().load(fixture);

        assertThat(loaded.frontendDefinition().parsedUnit().packageName()).isEmpty();
        assertThat(loaded.source().canonicalUtf8Bytes()).hasSize(194);
        assertThat(loaded.source().originalBytes()).hasSize(194);
        assertThat(loaded.source().contentHash())
                .isEqualTo("65c61e2ad5a9727b12c65a680a3105daae688d7370b0ec5a3a5d7cb8d186dced");
        assertThat(loaded.frontendDefinition().parsedUnit().declarations())
                .filteredOn(candidate -> candidate.simpleName().equals("A")
                        && candidate.kind() == org.mono2micro.parser.frontend.DeclarationKind.CLASS)
                .singleElement().satisfies(candidate -> {
                    assertThat(candidate.span().startUtf8Byte()).isEqualTo(70);
                    assertThat(candidate.span().endUtf8Byte()).isEqualTo(193);
                    assertThat(loaded.source().slice(candidate.span())).startsWith("class A {").endsWith("}");
                });
        assertThat(loaded.frontendDefinition().parsedUnit().declarations())
                .filteredOn(candidate -> candidate.simpleName().equals("run"))
                .singleElement().satisfies(candidate -> {
                    assertThat(candidate.span().startUtf8Byte()).isEqualTo(101);
                    assertThat(candidate.span().endUtf8Byte()).isEqualTo(191);
                    assertThat(candidate.bodySpan().startUtf8Byte()).isEqualTo(112);
                    assertThat(candidate.bodySpan().endUtf8Byte()).isEqualTo(191);
                    assertThat(loaded.source().slice(candidate.span())).startsWith("void run() {")
                            .contains("class Local {}", "new Object() {}", "missing();");
                });
        assertThat(loaded.frontendDefinition().parsedUnit().declarations())
                .filteredOn(candidate -> "LOCAL".equals(candidate.nestingKind())).singleElement()
                .satisfies(candidate -> {
                    assertThat(candidate.span().startUtf8Byte()).isEqualTo(118);
                    assertThat(candidate.span().endUtf8Byte()).isEqualTo(132);
                    assertThat(loaded.source().slice(candidate.span())).isEqualTo("class Local {}");
                });
        assertThat(loaded.frontendDefinition().parsedUnit().declarations())
                .filteredOn(candidate -> "ANONYMOUS".equals(candidate.nestingKind())).singleElement()
                .satisfies(candidate -> {
                    assertThat(candidate.span().startUtf8Byte()).isEqualTo(156);
                    assertThat(candidate.span().endUtf8Byte()).isEqualTo(171);
                    assertThat(loaded.source().slice(candidate.span())).isEqualTo("new Object() {}");
                });
        assertThat(loaded.frontendDefinition().parsedUnit().invocations())
                .filteredOn(candidate -> candidate.lexicalName().equals("missing")).singleElement()
                .satisfies(candidate -> {
                    assertThat(candidate.span().startUtf8Byte()).isEqualTo(177);
                    assertThat(candidate.span().endUtf8Byte()).isEqualTo(186);
                    assertThat(loaded.source().slice(candidate.span())).isEqualTo("missing()");
                });
        assertThatThrownBy(() -> loaded.source().coordinates().utf16OffsetFromUtf8(195))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(loaded.manifest().at("/coordinate_audit/pre_repair_file_utf8_length").asInt()).isEqualTo(38);
        assertThat(loaded.manifest().at("/coordinate_audit/erroneous_draft_end").asInt()).isEqualTo(39);
    }

    @Test void executesActualFixtureInputWithoutReviewingOrMutatingAuthoredOracle() throws Exception {
        var loaded = new SyntheticFixtureLoader().load(fixture);
        var first = new SyntheticFixtureExecutor().execute(loaded);
        var second = new SyntheticFixtureExecutor().execute(loaded);

        assertThat(first.bundle().entities()).hasSize(13);
        assertThat(first.bundle().javaTypes()).hasSize(7);
        assertThat(first.bundle().executables()).hasSize(6);
        assertThat(first.bundle().invocationSites()).hasSize(2);
        assertThat(first.bundle().relations()).hasSize(15)
                .allSatisfy(relation -> assertThat(relation.kind()).isIn("DECLARES_TYPE",
                        "DECLARES_EXECUTABLE", "INVOKES_DECLARED"));
        assertThat(first.bundle().entities()).filteredOn(entity -> "TYPE".equals(entity.kind()))
                .extracting(entity -> entity.qualifiedName())
                .contains("Marker", "Choice", "Pair", "A", "A.Member");
        assertThat(first.bundle().executables()).anySatisfy(executable -> {
            assertThat(executable.executableKind()).isEqualTo("CONSTRUCTOR");
            assertThat(executable.implicit()).isTrue();
            assertThat(executable.declarationSpan()).isNull();
            assertThat(executable.origin()).isEqualTo("LANGUAGE_IMPLICIT");
        });
        assertThat(first.bundle().executables()).filteredOn(executable -> executable.implicit())
                .extracting(executable -> executable.ownerTypeId())
                .hasSize(5).doesNotHaveDuplicates();
        assertThat(first.bundle().javaTypes()).filteredOn(type -> type.nestingKind().equals("LOCAL"))
                .singleElement().satisfies(type -> assertThat(first.bundle().entities().stream()
                        .filter(entity -> entity.id().equals(type.entityId())).findFirst().orElseThrow().semanticKey())
                        .contains("ordinal=1:0"));
        assertThat(first.bundle().javaTypes()).filteredOn(type -> type.nestingKind().equals("ANONYMOUS"))
                .singleElement().satisfies(type -> assertThat(first.bundle().entities().stream()
                        .filter(entity -> entity.id().equals(type.entityId())).findFirst().orElseThrow().semanticKey())
                        .contains("ordinal=1:1"));
        assertThat(first.serialized().bytes()).isEqualTo(second.serialized().bytes());
        assertThat(first.serialized().resultHash()).isEqualTo(second.serialized().resultHash());
        assertThat(first.executionReport().executionId()).isNotEqualTo(second.executionReport().executionId());
        assertThat(loaded.expectedFactDrafts().keySet()).containsExactlyInAnyOrderElementsOf(List.of(
                "expected-coverage.yaml", "expected-entities.yaml", "expected-mode.yaml", "expected-relations.yaml"));

        var actual = new BundleSerializer().readValidated(first.serialized().bytes());
        var comparison = new FixtureExpectationComparator().compare(loaded, actual,
                ComparisonMode.CLOSED_WORLD_ACCEPTANCE);
        loaded.expectedFactDrafts().forEach((name, document) -> {
            assertThat(document.path("authoring_status").asText()).as(name)
                    .isEqualTo("AUTHORING_COMPLETE");
            assertThat(document.path("closed_world").asBoolean()).as(name).isTrue();
        });
        assertThat(loaded.reviewRecord().path("scientific_facts_authored").asBoolean()).isTrue();
        assertThat(loaded.reviewRecord().path("review_status").asText())
                .isEqualTo("FROZEN");
        assertThat(loaded.reviewRecord().path("reviewer").asText())
                .isEqualTo("independent-stage3-oracle-review");
        assertThat(loaded.reviewRecord().path("reviewed_expected_hashes")).isNotEmpty();
        assertThat(loaded.reviewRecord().path("reviewed_input_hashes")).isNotEmpty();
        assertThat(loaded.reviewRecord().path("implementation_output_may_update_oracle").asBoolean(true))
                .isFalse();
        assertThat(OracleLifecycle.validate(loaded.reviewRecord(), loaded.expectedFactDrafts())).isEmpty();
        var sutOutputDifferences = comparison.differences();
        assertThat(comparison.status()).as(sutOutputDifferences.toString())
                .isEqualTo(OracleComparisonStatus.MISMATCH);
        assertThat(sutOutputDifferences).singleElement().satisfies(difference -> {
            assertThat(difference.code()).isEqualTo("EXPECTED_RECORD_MISMATCH");
            assertThat(difference.path()).isEqualTo("/coverage");
        });
        assertThat(comparison.accepted()).isFalse();
        B03CurrentCoverageContract.assertCurrentBundle(loaded, actual);
        loaded.oracleSnapshot().assertUnchanged();
    }
}
