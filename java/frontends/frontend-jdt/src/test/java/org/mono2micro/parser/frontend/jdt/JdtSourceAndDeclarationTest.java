package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.RequirementCatalog;
import org.mono2micro.parser.frontend.DeclarationKind;
import org.mono2micro.parser.frontend.DeclarationCandidate;
import org.mono2micro.parser.frontend.ParseStatus;
import org.mono2micro.parser.frontend.tck.FrontendContractAssertions;

class JdtSourceAndDeclarationTest {
    @Test void java21BaselineParsesFinalRecordAndPatternSwitchSyntax() {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:java21", ".", List.of("src/main/java"), List.of());
        var source = JdtTestSupport.source(build, "file:java21",
                "sealed interface Shape permits Circle {} record Circle(int radius) implements Shape {} "
                        + "class Area { int value(Shape shape) { return switch (shape) { "
                        + "case Circle(int radius) -> radius * radius; }; } }");
        var context = JdtTestSupport.context(provider, List.of(build), List.of(source), Set.of(),
                "DECLARED_TARGETS", List.of());

        try (var session = provider.open(context)) {
            var unit = JdtTestSupport.parse(session, source).unit();
            assertThat(unit.status()).isEqualTo(ParseStatus.PARSED_FULL);
            assertThat(unit.declarations().stream().map(value -> value.kind()).toList())
                    .contains(DeclarationKind.INTERFACE, DeclarationKind.RECORD, DeclarationKind.CLASS);
            assertThat(unit.diagnostics()).noneSatisfy(diagnostic ->
                    assertThat(diagnostic.code()).isEqualTo(
                            org.mono2micro.parser.diagnostics.DiagnosticCode.PARSE_FAILED));
        }
    }

    @Test void unicodeAndMixedLineEndingsRoundTripThroughUtf8Spans() {
        String text = "package p;\r\n/** café 😀 */\nclass Café {\r\n"
                + "  String emoji = \"😀\";\n"
                + "  void mé() { System.out.println(emoji); }\r\n}\n";
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:unicode", ".", List.of("src/main/java"), List.of());
        var request = JdtTestSupport.source(build, "file:unicode", text);
        var context = JdtTestSupport.context(provider, List.of(build), List.of(request), Set.of(),
                "DECLARED_TARGETS", RequirementCatalog.P1.stream().sorted().toList());

        try (var session = provider.open(context)) {
            var unit = JdtTestSupport.parse(session, request).unit();
            assertThat(unit.status()).isEqualTo(ParseStatus.PARSED_FULL);
            FrontendContractAssertions.assertCallbackTokenIsolation(unit);
            FrontendContractAssertions.assertSourceCoordinates(request.source(), unit);
            assertThat(unit.declarations()).anySatisfy(value -> {
                assertThat(value.simpleName()).isEqualTo("mé");
                assertThat(request.source().slice(value.span())).contains("void mé()");
            });
            assertThat(unit.comments()).singleElement().satisfies(value ->
                    assertThat(request.source().slice(value.span())).isEqualTo("/** café 😀 */"));
            assertThat(unit.lexicalFacts()).anySatisfy(value ->
                    assertThat(request.source().slice(value.span())).isEqualTo("mé"));
        }
    }

    @Test void emitsSourceAndLanguageImplicitConstructorsAndPreservesDeclarationShapes() {
        String text = "package shapes; class Empty {} enum E { ONE } record R(int n) {} "
                + "@interface Tag { String value() default \"x\"; } "
                + "class Explicit { Explicit() {} Object x = new Object() { void local() {} }; }";
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:shapes", ".", List.of("src/main/java"), List.of());
        var request = JdtTestSupport.source(build, "file:shapes", text);
        var context = JdtTestSupport.context(provider, List.of(build), List.of(request), Set.of(),
                "DECLARED_TARGETS", RequirementCatalog.P1.stream().sorted().toList());

        try (var session = provider.open(context)) {
            var unit = JdtTestSupport.parse(session, request).unit();
            assertThat(unit.status()).isEqualTo(ParseStatus.PARSED_FULL);
            assertThat(unit.declarations()).filteredOn(value -> value.kind() == DeclarationKind.CONSTRUCTOR)
                    .hasSize(5).anySatisfy(value -> {
                        assertThat(value.simpleName()).isEqualTo("Explicit");
                        assertThat(value.implicit()).isFalse();
                        assertThat(request.source().slice(value.span())).isEqualTo("Explicit() {}");
                    });
            assertThat(unit.declarations()).filteredOn(value ->
                            value.kind() == DeclarationKind.CONSTRUCTOR && value.implicit())
                    .extracting(DeclarationCandidate::simpleName)
                    .containsExactlyInAnyOrder("Empty", "E", "R", "Object");
            assertThat(unit.declarations()).filteredOn(value ->
                            value.kind() == DeclarationKind.CONSTRUCTOR && value.implicit())
                    .allSatisfy(value -> {
                        assertThat(value.provenance()).isEqualTo("LANGUAGE_IMPLICIT");
                        assertThat(value.span()).isNull();
                        assertThat(unit.localReferenceDeclarationTokens())
                                .containsValue(value.token());
                    });
            assertThat(unit.declarations()).filteredOn(value -> value.provenance().equals("SOURCE"))
                    .allSatisfy(value -> assertThat(value.implicit()).isFalse());
            assertThat(unit.declarations()).filteredOn(value ->
                            value.provenance().equals("LANGUAGE_IMPLICIT"))
                    .filteredOn(value -> value.kind() == DeclarationKind.METHOD)
                    .extracting(DeclarationCandidate::simpleName)
                    .containsExactlyInAnyOrder("n", "values", "valueOf");
            assertThat(unit.declarations()).filteredOn(value -> value.provenance().equals("LANGUAGE_IMPLICIT")
                    && value.kind() == DeclarationKind.METHOD).allSatisfy(value -> {
                assertThat(value.span()).isNull();
                var owner = unit.declarations().stream().filter(d -> d.token() == value.ownerToken())
                        .findFirst().orElseThrow();
                assertThat(owner.simpleName()).isEqualTo(value.simpleName().equals("n") ? "R" : "E");
                assertThat(value.parameterTypes()).containsExactlyElementsOf(
                        value.simpleName().equals("valueOf") ? List.of("java.lang.String") : List.of());
            });
            assertThat(unit.declarations()).anySatisfy(value -> {
                assertThat(value.kind()).isEqualTo(DeclarationKind.RECORD);
                assertThat(value.recordComponentTypes()).containsExactly("int");
            });
            assertThat(unit.declarations()).anySatisfy(value -> assertThat(value.nestingKind()).isEqualTo("ANONYMOUS"));
        }
    }
}
