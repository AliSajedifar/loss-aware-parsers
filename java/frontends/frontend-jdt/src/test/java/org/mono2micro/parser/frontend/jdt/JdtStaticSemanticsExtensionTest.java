package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.RequirementCatalog;
import org.mono2micro.parser.frontend.JavaStructuralRelationCandidate;

class JdtStaticSemanticsExtensionTest {
    private static final String SOURCE = """
            @Mark package p;
            import java.lang.annotation.ElementType;
            import java.lang.annotation.Target;
            import java.util.List;
            import java.util.function.Supplier;

            @Target({ElementType.TYPE_USE, ElementType.PARAMETER, ElementType.PACKAGE,
                    ElementType.RECORD_COMPONENT, ElementType.LOCAL_VARIABLE})
            @interface Mark { }
            interface Left { }
            interface Right { }
            interface Both extends Left, Right { }
            class Base<T> { }
            class Sample<T extends Base<String>> extends Base<T> implements Left, Right {
                public static final List<String> names = List.of();
                private int count;
                protected @Mark String transform(final @Mark List<String> input) {
                    @Mark String local = input.get(0);
                    java.lang.@Mark String typed = local;
                    Supplier<String> methodReference = this::helper;
                    Supplier<Sample<String>> constructorReference = Sample::new;
                    new Sample<String>();
                    return local;
                }
                private String helper() { return "x"; }
                static class Nested { }
            }
            record Rec(@Mark String value) { }
            """;

    @Test void emitsEveryActiveStructuralFamilyAndAdapterEnablingDeclarationFact() {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:java-extension", ".",
                List.of("src/main/java"), List.of());
        var request = JdtTestSupport.source(build, "file:java-extension", SOURCE);
        var context = JdtTestSupport.context(provider, List.of(build), List.of(request), Set.of(),
                "DECLARED_TARGETS", RequirementCatalog.P1.stream().sorted().toList());
        try (var session = provider.open(context)) {
            var unit = JdtTestSupport.parse(session, request).unit();
            var facts = unit.javaStaticSemantics();

            assertThat(facts.structuralRelations().stream()
                    .map(JavaStructuralRelationCandidate::kind).collect(Collectors.toSet()))
                    .containsAll(JavaStructuralRelationCandidate.ACTIVE_KINDS);
            assertThat(facts.structuralRelations()).allSatisfy(relation -> {
                assertThat(relation.sourceDeclarationToken()).isPositive();
                assertThat(request.source().slice(relation.span())).isEqualTo(relation.requestedTarget());
            });
            assertThat(facts.declarations()).extracting(value -> value.kind())
                    .contains("PARAMETER", "LOCAL", "INITIALIZER", "RECORD_COMPONENT", "PACKAGE", "TYPE_USE");
            assertThat(facts.declarations()).filteredOn(value -> value.name().equals("transform"))
                    .anySatisfy(value -> {
                    assertThat(value.returnTypeSyntax()).isEqualTo("String");
                    assertThat(value.visibility()).isEqualTo("PROTECTED");
                    assertThat(value.modifiers()).contains("PROTECTED");
            });
            assertThat(facts.declarations()).filteredOn(value -> value.name().equals("names"))
                    .anySatisfy(value -> {
                    assertThat(value.visibility()).isEqualTo("PUBLIC");
                    assertThat(value.modifiers()).contains("PUBLIC", "STATIC", "FINAL");
            });
            assertThat(facts.annotations()).extracting(value -> value.targetKind())
                    .contains("PARAMETER", "LOCAL", "PACKAGE", "TYPE_USE", "RECORD_COMPONENT");
            assertThat(facts.invocations()).extracting(value -> value.exactKind())
                    .contains("METHOD_INVOCATION", "CONSTRUCTOR_INVOCATION", "METHOD_REFERENCE",
                            "CONSTRUCTOR_REFERENCE");
            assertThat(facts.invocations()).allSatisfy(value -> assertThat(unit.invocations())
                    .anyMatch(invocation -> invocation.token() == value.invocationToken()));
        }
    }
}
