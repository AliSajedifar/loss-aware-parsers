package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.RequirementCatalog;
import org.mono2micro.parser.frontend.JavaDeclarationSemanticsCandidate;

class JdtReturnTypeSourceProvenanceTest {
    private static final String SOURCE = """
            package neutral;
            import java.lang.annotation.ElementType;
            import java.lang.annotation.Target;
            import java.util.List;
            import java.util.Map;
            import java.util.function.Supplier;
            @Target(ElementType.TYPE_USE) @interface TypeMark { }
            @interface Options { Class<?> value() default void.class; int count(); }
            class ForwardingMap<K, V> {
                static { }
                { }
                ForwardingMap() { }
                public void noResult() { }
                public int number() { return 1; }
                public V get(Object key) { return null; }
                public V put(K key, V value) { return value; }
                public V remove(Object key) { return null; }
                public <T> T generic() { return null; }
                public <T> List<T> parameterized() { return null; }
                public Map<String, ? extends Number> wildcard() { return null; }
                public String[] array() { return null; }
                public @TypeMark String annotated() { return null; }
                public MissingType unresolved() { return null; }
                public Supplier<V> lambdaFactory() { return () -> null; }
            }
            record Compact(int value) { Compact { } }
            """;

    @Test void everyDeclaredReturnTypeIsTheExactJdtAstSourceSlice() {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:return-types", ".",
                List.of("src/main/java"), List.of());
        var request = JdtTestSupport.source(build, "file:return-types", SOURCE);
        var context = JdtTestSupport.context(provider, List.of(build), List.of(request), Set.of(),
                "DECLARED_TARGETS", RequirementCatalog.P1.stream().sorted().toList());
        try (var session = provider.open(context)) {
            var facts = JdtTestSupport.parse(session, request).unit().javaStaticSemantics().declarations();

            assertReturn(facts, request, "noResult", "void");
            assertReturn(facts, request, "number", "int");
            assertReturn(facts, request, "get", "V");
            assertReturn(facts, request, "put", "V");
            assertReturn(facts, request, "remove", "V");
            assertReturn(facts, request, "generic", "T");
            assertReturn(facts, request, "parameterized", "List<T>");
            assertReturn(facts, request, "wildcard", "Map<String, ? extends Number>");
            assertReturn(facts, request, "array", "String[]");
            assertReturn(facts, request, "annotated", "String");
            assertReturn(facts, request, "unresolved", "MissingType");
            assertReturn(facts, request, "lambdaFactory", "Supplier<V>");
            assertReturn(facts, request, "value", "Class<?>");
            assertReturn(facts, request, "count", "int");

            assertThat(facts).filteredOn(value -> value.kind().equals("EXECUTABLE_DETAIL")
                            && (value.name().equals("ForwardingMap") || value.name().equals("Compact")))
                    .allSatisfy(value -> {
                        assertThat(value.returnTypeSyntax()).isNull();
                        assertThat(value.returnTypeSpan()).isNull();
                    });
            assertThat(facts).filteredOn(value -> value.kind().equals("INITIALIZER"))
                    .allSatisfy(value -> {
                        assertThat(value.returnTypeSyntax()).isNull();
                        assertThat(value.returnTypeSpan()).isNull();
                    });
            assertThat(facts).noneMatch(value -> value.kind().equals("EXECUTABLE_DETAIL")
                    && value.name().contains("lambda" ) && !value.name().equals("lambdaFactory"));
        }
    }

    private static void assertReturn(List<JavaDeclarationSemanticsCandidate> facts,
                                     org.mono2micro.parser.frontend.ParseRequest request,
                                     String name, String expected) {
        assertThat(facts).filteredOn(value -> value.kind().equals("EXECUTABLE_DETAIL")
                        && value.name().equals(name) && expected.equals(value.returnTypeSyntax()))
                .singleElement().satisfies(value -> {
                    assertThat(value.returnTypeSpan()).isNotNull();
                    assertThat(request.source().slice(value.returnTypeSpan())).isEqualTo(expected);
                    assertThat(value.returnTypeSpan().endUtf8Byte()
                            - value.returnTypeSpan().startUtf8Byte())
                            .isEqualTo(expected.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
                });
    }
}
