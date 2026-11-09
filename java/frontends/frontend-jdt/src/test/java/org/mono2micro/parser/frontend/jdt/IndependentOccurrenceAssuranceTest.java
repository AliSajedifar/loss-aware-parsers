package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mono2micro.parser.contract.RequirementCatalog;
import org.mono2micro.parser.coverage.CoverageInvariantException;
import org.mono2micro.parser.coverage.CoverageLedger;
import org.mono2micro.parser.extraction.StandardExtractor;
import org.mono2micro.parser.frontend.JavaAnnotationSemanticsCandidate;
import org.mono2micro.parser.frontend.JavaAnnotationOccurrenceCandidate;
import org.mono2micro.parser.frontend.JavaStaticSemanticsCandidates;
import org.mono2micro.parser.frontend.ParsedUnit;

class IndependentOccurrenceAssuranceTest {
    private static final String SOURCE = """
            package p;
            import java.lang.annotation.*;
            import java.util.function.Supplier;
            @Target({ElementType.TYPE, ElementType.PARAMETER, ElementType.LOCAL_VARIABLE})
            @interface Mark { String value() default "d"; }
            @interface Nested { String[] columnNames(); }
            @interface Container { Nested[] value(); }
            class Base { }
            @Container({@Nested(columnNames = {"left", "right"})})
            @Mark("type") class Sample extends Base {
                static abstract class Generic<T> { }
                static String seed = make();
                { seed = make(); }
                Sample() { this(1); }
                Sample(@Mark("p") int count) {
                    @Mark("l") String local = make();
                    Supplier<String> method = this::make;
                    Supplier<Sample> constructor = Sample::new;
                    new Sample();
                }
                static String make() { return "x"; }
                Generic<String> anonymous() { return new Generic<>() { }; }
                void localAnonymous() {
                    Generic<String> local = new Generic<String>() { };
                }
                void consume(int raw) { }
            }
            """;

    @Test void completeProducerProjectionClosesToIndependentCensus() {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:occurrence-assurance", ".",
                List.of("src/main/java"), List.of());
        var request = JdtTestSupport.source(build, "file:occurrence-assurance", SOURCE);
        var context = JdtTestSupport.context(provider, List.of(build), List.of(request), Set.of(),
                "DECLARED_TARGETS", RequirementCatalog.P1.stream().sorted().toList());
        try (var session = provider.open(context)) {
            var result = session.withParsedUnit(request, (unit, resolver) ->
                    new StandardExtractor().extract(unit, resolver, new CoverageLedger(),
                            unit.sourceId(), unit.packageName()));
            assertThat(result.independentOccurrenceAssurance().passes()).isTrue();
            assertThat(result.independentOccurrenceAssurance().censusOccurrences()).isPositive();
            assertThat(result.independentOccurrenceAssurance().censusOccurrences())
                    .isEqualTo(result.independentOccurrenceAssurance().terminalOccurrences());
        }
    }

    @ParameterizedTest
    @EnumSource(Omission.class)
    void independentCensusRejectsOmissionThatSelfDerivedCoverageAccepts(Omission omission) {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:occurrence-mutation-" + omission.name().toLowerCase(), ".",
                List.of("src/main/java"), List.of());
        var request = JdtTestSupport.source(build, "file:occurrence-mutation", SOURCE);
        var context = JdtTestSupport.context(provider, List.of(build), List.of(request), Set.of(),
                "DECLARED_TARGETS", RequirementCatalog.P1.stream().sorted().toList());
        try (var session = provider.open(context)) {
            session.withParsedUnit(request, (unit, resolver) -> {
                ParsedUnit mutated = mutate(unit, omission, true);
                assertThatThrownBy(() -> new StandardExtractor().extract(
                        mutated, resolver, new CoverageLedger(), unit.sourceId(), unit.packageName()))
                        .isInstanceOf(CoverageInvariantException.class);

                ParsedUnit oldSelfDerivedRoute = copy(mutated, null);
                var oldCoverage = new CoverageLedger();
                assertThatCode(() -> {
                    new StandardExtractor().extract(oldSelfDerivedRoute, resolver, oldCoverage,
                            unit.sourceId(), unit.packageName());
                    oldCoverage.freeze();
                }).doesNotThrowAnyException();
                return null;
            });
        }
    }

    @ParameterizedTest
    @EnumSource(Mismatch.class)
    void rejectsDuplicateSpanOwnerAndKindMismatches(Mismatch mismatch) {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:occurrence-mismatch-" + mismatch.name().toLowerCase(), ".",
                List.of("src/main/java"), List.of());
        var request = JdtTestSupport.source(build, "file:occurrence-mismatch", SOURCE);
        var context = JdtTestSupport.context(provider, List.of(build), List.of(request), Set.of(),
                "DECLARED_TARGETS", RequirementCatalog.P1.stream().sorted().toList());
        try (var session = provider.open(context)) {
            session.withParsedUnit(request, (unit, resolver) -> {
                ParsedUnit mutated = mismatch(unit, mismatch);
                assertThatThrownBy(() -> new StandardExtractor().extract(
                        mutated, resolver, new CoverageLedger(), unit.sourceId(), unit.packageName()))
                        .isInstanceOf(CoverageInvariantException.class);
                return null;
            });
        }
    }

    private ParsedUnit mutate(ParsedUnit unit, Omission omission, boolean retainCensus) {
        var declarations = new ArrayList<>(unit.javaStaticSemantics().declarations());
        var relations = new ArrayList<>(unit.javaStaticSemantics().structuralRelations());
        var annotations = new ArrayList<>(unit.javaStaticSemantics().annotations());
        var invocations = new ArrayList<>(unit.javaStaticSemantics().invocations());
        var defaults = new ArrayList<>(unit.javaStaticSemantics().annotationDefaults());
        var annotationOccurrences = new ArrayList<>(unit.javaStaticSemantics().annotationOccurrences());
        var baseInvocations = new ArrayList<>(unit.invocations());
        var lexical = new ArrayList<>(unit.lexicalFacts());
        Map<String, Long> counts = new HashMap<>(unit.nativeCandidateCounts());

        switch (omission) {
            case INITIALIZER -> declarations.remove(declarations.stream()
                    .filter(value -> value.kind().equals("INITIALIZER")).findFirst().orElseThrow());
            case PARAMETER -> declarations.remove(declarations.stream()
                    .filter(value -> value.kind().equals("PARAMETER") && value.name().equals("raw"))
                    .findFirst().orElseThrow());
            case ANNOTATION_VALUE -> {
                JavaAnnotationSemanticsCandidate selected = annotations.stream()
                        .filter(value -> value.memberValues().stream()
                                .anyMatch(member -> "EXPLICIT".equals(member.origin())))
                        .findFirst().orElseThrow();
                annotations.remove(selected);
                annotations.add(new JavaAnnotationSemanticsCandidate(selected.token(),
                        selected.targetSemanticsToken(), selected.targetKind(), selected.annotationType(),
                        selected.typeResolution(), selected.span(), List.of()));
                annotationOccurrences.removeIf(value ->
                        value.targetSemanticsToken() == selected.targetSemanticsToken());
            }
            case LEXICAL -> lexical.removeFirst();
            case METHOD_INVOCATION -> removeInvocation("METHOD_INVOCATION", invocations,
                    baseInvocations, counts);
            case CONSTRUCTOR_INVOCATION -> removeInvocation("CONSTRUCTOR_INVOCATION", invocations,
                    baseInvocations, counts);
            case METHOD_REFERENCE -> removeInvocation("METHOD_REFERENCE", invocations,
                    baseInvocations, counts);
            case STRUCTURAL_RELATION -> relations.removeFirst();
        }
        JavaStaticSemanticsCandidates semantics = new JavaStaticSemanticsCandidates(
                declarations, relations, annotations, invocations, defaults, annotationOccurrences);
        return new ParsedUnit(unit.sourceId(), unit.packageName(), unit.status(), unit.declarations(),
                baseInvocations, unit.annotations(), unit.comments(), unit.diagnostics(), counts,
                unit.normalizationDrops(), lexical, semantics,
                retainCensus ? unit.independentOccurrenceCensus() : null);
    }

    private void removeInvocation(String exactKind,
                                  List<org.mono2micro.parser.frontend.JavaInvocationSemanticsCandidate> details,
                                  List<org.mono2micro.parser.frontend.InvocationCandidate> invocations,
                                  Map<String, Long> counts) {
        var detail = details.stream().filter(value -> value.exactKind().equals(exactKind))
                .findFirst().orElseThrow();
        details.remove(detail);
        invocations.removeIf(value -> value.token() == detail.invocationToken());
        counts.compute("invocation", (ignored, value) -> value - 1);
    }

    private ParsedUnit copy(ParsedUnit unit,
                            org.mono2micro.parser.frontend.IndependentJavaOccurrenceCensus census) {
        return new ParsedUnit(unit.sourceId(), unit.packageName(), unit.status(), unit.declarations(),
                unit.invocations(), unit.annotations(), unit.comments(), unit.diagnostics(),
                unit.nativeCandidateCounts(), unit.normalizationDrops(), unit.lexicalFacts(),
                unit.javaStaticSemantics(), census);
    }

    private ParsedUnit mismatch(ParsedUnit unit, Mismatch mismatch) {
        var occurrences = new ArrayList<>(unit.javaStaticSemantics().annotationOccurrences());
        JavaAnnotationOccurrenceCandidate selected = occurrences.stream()
                .filter(value -> value.span() != null).findFirst().orElseThrow();
        switch (mismatch) {
            case DUPLICATE -> occurrences.add(selected);
            case SPAN -> occurrences.set(occurrences.indexOf(selected),
                    new JavaAnnotationOccurrenceCandidate(selected.family(), selected.exactKind(),
                            selected.targetSemanticsToken(), selected.ownerSuffix(),
                            unit.javaStaticSemantics().annotations().getFirst().span(), null, null));
            case OWNER -> occurrences.set(occurrences.indexOf(selected),
                    new JavaAnnotationOccurrenceCandidate(selected.family(), selected.exactKind(),
                            selected.targetSemanticsToken(), selected.ownerSuffix() + "|wrong",
                            selected.span(), null, null));
            case KIND -> occurrences.set(occurrences.indexOf(selected),
                    new JavaAnnotationOccurrenceCandidate(selected.family(), "WRONG_KIND",
                            selected.targetSemanticsToken(), selected.ownerSuffix(),
                            selected.span(), null, null));
        }
        var current = unit.javaStaticSemantics();
        var semantics = new JavaStaticSemanticsCandidates(current.declarations(),
                current.structuralRelations(), current.annotations(), current.invocations(),
                current.annotationDefaults(), occurrences);
        return new ParsedUnit(unit.sourceId(), unit.packageName(), unit.status(), unit.declarations(),
                unit.invocations(), unit.annotations(), unit.comments(), unit.diagnostics(),
                unit.nativeCandidateCounts(), unit.normalizationDrops(), unit.lexicalFacts(),
                semantics, unit.independentOccurrenceCensus());
    }

    private enum Omission {
        INITIALIZER,
        PARAMETER,
        ANNOTATION_VALUE,
        LEXICAL,
        METHOD_INVOCATION,
        CONSTRUCTOR_INVOCATION,
        METHOD_REFERENCE,
        STRUCTURAL_RELATION
    }

    private enum Mismatch { DUPLICATE, SPAN, OWNER, KIND }
}
