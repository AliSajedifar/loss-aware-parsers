package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.frontend.IndependentJavaOccurrence;
import org.mono2micro.parser.frontend.IndependentJavaOccurrenceCensus;
import org.mono2micro.parser.source.SourceDocument;

class IndependentJdtOccurrenceCensusTest {
    @Test void inventoriesEveryRequiredFamilyAndLanguageSyntheticTerminalWithoutDuplicateKeys() {
        String text = """
                package census;

                /** source annotation */
                @interface Mark { String value() default "default"; }
                record Rec(@Mark("component") String name) { }
                class Fixture {
                    static final Class<?> TOKEN = String.class;
                    { Object local = new Object() { }; }
                    @Mark("method") String work(@Mark("parameter") String input) {
                        @Mark("local") String value = input.trim();
                        java.util.function.Supplier<String> factory = String::new;
                        return value;
                    }
                }
                """;
        SourceDocument source = SourceDocument.decode(
                "file:census", text.getBytes(StandardCharsets.UTF_8), "UTF-8");

        IndependentJavaOccurrenceCensus census =
                IndependentJdtOccurrenceCensus.parse("subject:census", source, 21);

        assertThat(census.parseStatus()).isEqualTo("PARSED");
        assertThat(census.duplicateKeyCount()).isZero();
        assertThat(census.occurrences()).extracting(IndependentJavaOccurrence::family)
                .contains("annotation.application", "annotation.member", "annotation.value", "comment",
                        "declaration", "invocation", "lexical.identifier", "structural_relation");
        assertThat(census.occurrences().stream().map(IndependentJavaOccurrence::syntheticKind)
                .filter(value -> value != null).collect(Collectors.toSet()))
                .contains("ANONYMOUS_CONSTRUCTOR", "IMPLICIT_CONSTRUCTOR", "INSTANCE_INITIALIZER",
                        "STATIC_INITIALIZER", "RECORD_ACCESSOR");
        assertThat(census.occurrences()).filteredOn(value -> value.syntheticKind() == null)
                .allSatisfy(value -> assertThat(source.slice(value.occurrenceSpan()))
                        .isEqualTo(value.exactRawSlice()));
        Set<String> stableKeys = census.occurrences().stream()
                .map(value -> value.stableKey(census.subjectId(), census.fileId()))
                .collect(Collectors.toSet());
        assertThat(stableKeys).hasSameSizeAs(census.occurrences());
    }

    @Test void treatsNestedAnnotationsAsValuesRatherThanIndependentApplications() {
        String text = """
                package census;
                @interface Inner { String value(); }
                @interface Outer { Inner inner(); }
                @Outer(inner = @Inner(value = "kept")) class Fixture { }
                """;
        SourceDocument source = SourceDocument.decode(
                "file:nested", text.getBytes(StandardCharsets.UTF_8), "UTF-8");

        IndependentJavaOccurrenceCensus census =
                IndependentJdtOccurrenceCensus.parse("subject:census", source, 21);

        assertThat(census.occurrences()).filteredOn(value ->
                value.family().equals("annotation.application")).hasSize(1);
        assertThat(census.occurrences()).filteredOn(value ->
                value.family().equals("annotation.member") && value.exactKind().equals("EXPLICIT"))
                .hasSize(2);
        assertThat(census.occurrences()).filteredOn(value ->
                value.family().equals("annotation.value")).hasSize(2);
    }

    @Test void assignsAnonymousConstructionTypeReferencesToTheirExecutableInitializer() {
        String text = "class Fixture { { Object local = new Object() { }; } }";
        SourceDocument source = SourceDocument.decode(
                "file:anonymous-owner", text.getBytes(StandardCharsets.UTF_8), "UTF-8");

        IndependentJavaOccurrenceCensus census =
                IndependentJdtOccurrenceCensus.parse("subject:census", source, 21);
        List<IndependentJavaOccurrence> references = census.occurrences().stream()
                .filter(value -> value.family().equals("structural_relation"))
                .filter(value -> value.exactKind().equals("GENERAL_TYPE_REFERENCE"))
                .filter(value -> "Object".equals(value.exactRawSlice()))
                .sorted(Comparator.comparingLong(value -> value.occurrenceSpan().startUtf8Byte()))
                .toList();

        assertThat(references).hasSize(2);
        assertThat(references.get(0).ownerAnchor()).startsWith("LOCAL:");
        assertThat(references.get(1).ownerAnchor())
                .startsWith("synthetic:INSTANCE_INITIALIZER:TYPE:");
    }
}
