package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mono2micro.parser.contract.RequirementCatalog;
import org.mono2micro.parser.coverage.CoverageInvariantException;
import org.mono2micro.parser.coverage.CoverageLedger;
import org.mono2micro.parser.extraction.StandardExtractor;
import org.mono2micro.parser.frontend.DeclarationKind;
import org.mono2micro.parser.frontend.IndependentJavaOccurrence;
import org.mono2micro.parser.frontend.ParsedUnit;

class RecordAccessorOccurrenceAssuranceTest {
    static Stream<Arguments> validRecords() {
        return Stream.of(
                Arguments.of("implicit", "record Sample(int value) {}", List.of("value"), 0),
                Arguments.of("explicit", "record Sample(int value) { public int value() { return value; } }",
                        List.of(), 1),
                Arguments.of("overload", "record Sample(int value) { public int value(int other) { return other; } }",
                        List.of("value"), 1),
                Arguments.of("mixed", "record Sample(int left, int right, String label) { public int right() { return right; } }",
                        List.of("left", "label"), 1),
                Arguments.of("compact", "record Sample(int value) { Sample { } public int value() { return value; } }",
                        List.of(), 1),
                Arguments.of("canonical", "record Sample(int value) { Sample(int value) { this.value = value; } public int value() { return value; } }",
                        List.of(), 1),
                Arguments.of("member-order-a", "record Sample(int value) { public int value() { return value; } int helper() { return 0; } }",
                        List.of(), 2),
                Arguments.of("member-order-b", "record Sample(int value) { int helper() { return 0; } public int value() { return value; } }",
                        List.of(), 2),
                Arguments.of("unicode", "/* café فارسی 😀 */ record Sample(int مقدار, int café) { /* حفظ */ public int مقدار() { return مقدار; } }",
                        List.of("café"), 1),
                Arguments.of("raw-unicode-escape", "record Sample(int v\\u0061lue) { public int value() { return v\\u0061lue; } }",
                        List.of(), 1),
                Arguments.of("array", "record Sample(int[] value) { public int value()[] { return value; } }",
                        List.of(), 1),
                Arguments.of("varargs", "record Sample(int... value) { public int[] value() { return value; } }",
                        List.of(), 1),
                Arguments.of("generic-component", "record Sample<T>(T value) { public T value() { return value; } }",
                        List.of(), 1),
                Arguments.of("parameterized-component", "record Sample(java.util.List<String> value) { public java.util.List<String> value() { return value; } }",
                        List.of(), 1),
                Arguments.of("nested-unrelated", "record Sample(int value) { static class Other { public int value() { return 0; } } }",
                        List.of("value"), 1));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("validRecords")
    void conservesRealMapperOccurrences(String label, String text, List<String> implicit, int explicitMethods) {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:record-accessor", ".", List.of("src/main/java"), List.of());
        var request = JdtTestSupport.source(build, "file:record-accessor", text);
        var context = JdtTestSupport.context(provider, List.of(build), List.of(request), Set.of(),
                "DECLARED_TARGETS", RequirementCatalog.P1.stream().sorted().toList());
        try (var session = provider.open(context)) {
            // Repeating the callback changes mapper tokens, but not independent identities.
            List<String> first = session.withParsedUnit(request, (unit, resolver) -> {
                var census = unit.independentOccurrenceCensus();
                assertThat(census.occurrences()).filteredOn(o -> "RECORD_ACCESSOR".equals(o.syntheticKind()))
                        .extracting(IndependentJavaOccurrence::syntheticAnchor)
                        .containsExactlyInAnyOrderElementsOf(implicit);
                assertThat(unit.declarations()).filteredOn(d -> d.kind() == DeclarationKind.METHOD && d.implicit())
                        .extracting(d -> d.simpleName()).containsExactlyInAnyOrderElementsOf(implicit);
                assertThat(unit.declarations()).filteredOn(d -> d.kind() == DeclarationKind.METHOD && !d.implicit())
                        .hasSize(explicitMethods);
                assertThat(census.duplicateKeyCount()).isZero();
                assertThat(census.occurrences()).filteredOn(o -> o.occurrenceSpan() != null)
                        .allSatisfy(o -> {
                            assertThat(request.source().slice(o.occurrenceSpan())).isEqualTo(o.exactRawSlice());
                            assertThat(o.occurrenceSpan().endUtf8Byte() - o.occurrenceSpan().startUtf8Byte())
                                    .isEqualTo(o.exactRawSlice().getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
                        });
                var report = new StandardExtractor().extract(unit, resolver, new CoverageLedger(),
                        unit.sourceId(), unit.packageName()).independentOccurrenceAssurance();
                assertThat(report.passes()).isTrue();
                assertThat(report.censusOccurrences()).isPositive().isEqualTo(report.terminalOccurrences());
                // The independently reparsed source has no mapper candidates or callback tokens.
                var independent = IndependentJdtOccurrenceCensus.parse(census.subjectId(), request.source(), 21);
                assertThat(independent.occurrences()).isEqualTo(census.occurrences());
                return census.occurrences().stream().map(o -> o.stableKey(census.subjectId(), census.fileId())).toList();
            });
            List<String> second = session.withParsedUnit(request, (unit, resolver) -> {
                var census = unit.independentOccurrenceCensus();
                assertThat(new StandardExtractor().extract(unit, resolver, new CoverageLedger(),
                        unit.sourceId(), unit.packageName()).independentOccurrenceAssurance().passes()).isTrue();
                return census.occurrences().stream().map(o -> o.stableKey(census.subjectId(), census.fileId())).toList();
            });
            assertThat(second).isEqualTo(first);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "public static int value() { return 0; }",
            "public private int value() { return value; }",
            "public protected int value() { return value; }",
            "private int value() { return value; }",
            "public long value() { return value; }",
            "public int[] value() { return null; }",
            "public <T> int value() { return value; }",
            "public int value() throws Exception { return value; }",
            "public abstract int value();",
            "public native int value();",
            "public int value( { return value; }"
    })
    void unrelatedOrMalformedMethodsCannotEraseTheIndependentExpectation(String method) {
        var build = JdtTestSupport.build("unit:record-invalid", ".", List.of("src/main/java"), List.of());
        var request = JdtTestSupport.source(build, "file:record-invalid", "record Sample(int value) { " + method + " }");
        var census = IndependentJdtOccurrenceCensus.parse("subject:record-invalid", request.source(), 21);
        assertThat(census.occurrences()).filteredOn(o -> "RECORD_ACCESSOR".equals(o.syntheticKind()))
                .extracting(IndependentJavaOccurrence::syntheticAnchor).containsExactly("value");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "record Sample(java.util.List<String> value) { public java.util.List<Integer> value() { return null; } }",
            "record Sample(String[] value) { public String value() { return null; } }"
    })
    void differentComponentTypesCannotEraseTheIndependentExpectation(String text) {
        var build = JdtTestSupport.build("unit:record-type", ".", List.of("src/main/java"), List.of());
        var source = JdtTestSupport.source(build, "file:record-type", text).source();
        var census = IndependentJdtOccurrenceCensus.parse("subject:record-type", source, 21);
        assertThat(census.occurrences()).filteredOn(o -> "RECORD_ACCESSOR".equals(o.syntheticKind()))
                .extracting(IndependentJavaOccurrence::syntheticAnchor).containsExactly("value");
    }

    @Test void typeUseAnnotationsDoNotChangeAccessorTypeOrOriginalAstOccurrences() {
        String text = "@java.lang.annotation.Target(java.lang.annotation.ElementType.TYPE_USE) @interface Mark {} "
                + "record Sample(@Mark int value) { public int value() { return value; } }";
        var build = JdtTestSupport.build("unit:record-annotation", ".", List.of("src/main/java"), List.of());
        var source = JdtTestSupport.source(build, "file:record-annotation", text).source();
        var census = IndependentJdtOccurrenceCensus.parse("subject:record-annotation", source, 21);
        assertThat(census.occurrences()).noneMatch(o -> "RECORD_ACCESSOR".equals(o.syntheticKind()));
        assertThat(census.occurrences()).anyMatch(o -> "annotation.application".equals(o.family())
                && "@Mark".equals(o.exactRawSlice()));
    }

    @Test void omittedRealAccessorIdentifierStillFailsIndependentAssurance() {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:record-omission", ".", List.of("src/main/java"), List.of());
        var request = JdtTestSupport.source(build, "file:record-omission",
                "record Sample(int value) { public int value() { return value; } }");
        var context = JdtTestSupport.context(provider, List.of(build), List.of(request), Set.of(),
                "DECLARED_TARGETS", RequirementCatalog.P1.stream().sorted().toList());
        try (var session = provider.open(context)) {
            session.withParsedUnit(request, (unit, resolver) -> {
                assertThat(new StandardExtractor().extract(unit, resolver, new CoverageLedger(),
                        unit.sourceId(), unit.packageName()).independentOccurrenceAssurance().passes()).isTrue();
                var accessor = unit.javaStaticSemantics().declarations().stream().filter(d -> d.kind().equals("EXECUTABLE_DETAIL")
                        && d.name().equals("value")).findFirst().orElseThrow();
                var lexical = new ArrayList<>(unit.lexicalFacts());
                assertThat(lexical.removeIf(value -> value.targetToken() == accessor.token())).isTrue();
                assertThat(lexical).hasSize(unit.lexicalFacts().size() - 1);
                var omitted = new ParsedUnit(unit.sourceId(), unit.packageName(), unit.status(), unit.declarations(),
                        unit.invocations(), unit.annotations(), unit.comments(), unit.diagnostics(), unit.nativeCandidateCounts(),
                        unit.normalizationDrops(), lexical, unit.javaStaticSemantics(), unit.independentOccurrenceCensus());
                assertThatThrownBy(() -> new StandardExtractor().extract(omitted, resolver, new CoverageLedger(),
                        unit.sourceId(), unit.packageName())).isInstanceOf(CoverageInvariantException.class)
                        .hasMessageContaining("missing=1").hasMessageContaining("extra=0");
                return null;
            });
        }
    }
}
