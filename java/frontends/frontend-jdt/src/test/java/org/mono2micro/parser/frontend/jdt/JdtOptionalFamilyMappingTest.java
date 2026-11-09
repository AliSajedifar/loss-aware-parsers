package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTParser;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.RequirementId;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.frontend.DeclarationKind;
import org.mono2micro.parser.frontend.NativeEvidenceSink;

class JdtOptionalFamilyMappingTest {
    private static final String SOURCE = """
            enum Mode { FAST, SLOW }
            class Example {
                // Optional comment and field detail.
                Object value = new Object() { };
                void work() { java.util.function.Supplier<String> factory = String::new; }
            }
            """;

    @Test void structuralOccurrencesRetainExecutableOwnersWhenBaseInvocationsAreDisabled() {
        var mapped = map(List.of());
        var unit = mapped.unit();
        assertThat(unit.invocations()).isEmpty();
        assertThat(unit.javaStaticSemantics().structuralRelations())
                .filteredOn(value -> value.kind().equals("CONSTRUCTS_TYPE")).hasSize(4)
                .allSatisfy(value -> assertThat(unit.declarations())
                        .filteredOn(owner -> owner.token() == value.sourceDeclarationToken())
                        .singleElement().satisfies(owner ->
                                assertThat(owner.kind()).isEqualTo(DeclarationKind.METHOD)));
        assertThat(unit.javaStaticSemantics().structuralRelations())
                .filteredOn(value -> value.kind().equals("REFERENCES_EXECUTABLE")).hasSize(1);
        assertThat(unit.independentOccurrenceCensus().occurrences())
                .filteredOn(value -> value.family().equals("structural_relation")
                        && value.exactKind().equals("CONSTRUCTS_TYPE")).hasSize(4);
    }

    @Test void requestSelectionKeepsEveryEnabledOccurrenceAndLeavesFullCensusAvailable() {
        var none = map(List.of()).unit().independentOccurrenceCensus();
        var all = map(List.of("JPR-ENT-003", "JPR-LEX-002", "JPR-REL-002").stream()
                .map(RequirementId::of).toList()).unit().independentOccurrenceCensus();
        assertThat(none.occurrences()).noneMatch(value -> Set.of("invocation", "comment",
                        "lexical.identifier").contains(value.family())
                || (value.family().equals("declaration") && value.exactKind().equals("FIELD_DETAIL")));
        assertThat(all.occurrences()).containsAll(none.occurrences());
        assertThat(all.occurrences()).extracting(value -> value.family())
                .contains("invocation", "comment", "lexical.identifier");
        var build = JdtTestSupport.build("unit:optional", ".", List.of("src"), List.of());
        var source = JdtTestSupport.source(build, "file:optional", SOURCE);
        assertThat(all.occurrences()).containsExactlyElementsOf(
                IndependentJdtOccurrenceCensus.parse(build.id(), source.source(), 21).occurrences());
        assertThat(all.duplicateKeyCount()).isZero();
    }

    @Test void nativeAnonymousConstructorClosesToItsVerifiedSourceDeclaration() {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:anonymous", ".", List.of("src"), List.of());
        var source = JdtTestSupport.source(build, "file:anonymous",
                "class Example { void work() { Object value = new Object() { }; } }");
        var context = JdtTestSupport.context(provider, List.of(build), List.of(source), Set.of(),
                "DECLARED_TARGETS", List.of());
        try (var session = provider.open(context)) {
            var observed = JdtTestSupport.parse(session, source);
            assertThat(observed.unit().invocations()).hasSize(1);
            var resolution = observed.resolutions().get(observed.unit().invocations().getFirst().token());
            assertThat(resolution.status()).isIn(ResolutionStatus.RESOLVED_LOCAL, ResolutionStatus.RESOLVED_EXTERNAL);
            assertThat(resolution.causeCode()).isNull();
            assertThat(resolution.target()).isNotNull();
            assertThat(observed.unit().declarations()).filteredOn(value -> value.implicit()
                    && value.kind() == DeclarationKind.CONSTRUCTOR).hasSize(2);
            assertThat(resolution.nativeEvidenceReference()).isNotBlank();
        }
    }

    @Test void extractedAnnotationValuesAndResolutionTargetsConsumeTheSameExactLocalAliases() {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:annotations", ".", List.of("src"), List.of());
        var source = JdtTestSupport.source(build, "file:annotations", """
                package test;
                @interface Nested { String value(); }
                @interface Config { int number(); Nested nested(); }
                @Config(number = Constants.NUMBER, nested = @Nested("inside")) class Example { }
                class Constants { static final int NUMBER = 11; }
                """);
        var context = JdtTestSupport.context(provider, List.of(build), List.of(source), Set.of(),
                "DECLARED_TARGETS", List.of(RequirementId.of("JPR-ANN-001"), RequirementId.of("JPR-ENT-003")));
        try (var session = provider.open(context)) {
            var extracted = session.withParsedUnit(source, (unit, resolver) ->
                    new org.mono2micro.parser.extraction.StandardExtractor().extract(unit, resolver,
                            new org.mono2micro.parser.coverage.CoverageLedger()));
            var members = java.util.stream.Stream.concat(
                    extracted.annotations().stream().flatMap(value -> value.memberValues().stream()),
                    extracted.javaAnnotationOccurrences().stream().flatMap(value -> value.memberValues().stream()))
                    .toList();
            assertThat(members).extracting(value -> value.memberName()).contains("nested", "number");
            for (var value : members) {
                var target = switch (value.normalizedValue()) {
                    case org.mono2micro.parser.extraction.NormalizedAnnotationValueDraft.NestedAnnotation nested ->
                            nested.annotationType();
                    case org.mono2micro.parser.extraction.NormalizedAnnotationValueDraft.Constant constant ->
                            constant.constantReference();
                    default -> null;
                };
                if (target != null) {
                    assertThat(target).isInstanceOf(org.mono2micro.parser.contract.resolution.SymbolReference.Local.class);
                    assertThat(value.resolution().target()).isEqualTo(target);
                }
            }
        }
    }

    private JdtMappedUnit map(List<RequirementId> requirements) {
        var build = JdtTestSupport.build("unit:optional", ".", List.of("src"), List.of());
        var source = JdtTestSupport.source(build, "file:optional", SOURCE);
        var parser = ASTParser.newParser(AST.getJLSLatest());
        parser.setSource(SOURCE.toCharArray());
        parser.setKind(ASTParser.K_COMPILATION_UNIT);
        parser.setResolveBindings(false);
        var unit = (CompilationUnit) parser.createAST(null);
        return new JdtUnitMapper(source, unit, false, requirements, NativeEvidenceSink.discarding(),
                "scope:optional", Set.of(), Map.of(), JdtPlatformReleaseSymbols.current()).map();
    }
}
