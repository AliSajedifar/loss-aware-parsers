package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.frontend.DeclarationCandidate;
import org.mono2micro.parser.frontend.InvocationKind;

class JdtInitializerInvocationCompletenessTest {
    private static final String SOURCE = """
            package p;
            import java.util.function.Supplier;
            class Holder {
                static String staticValue = helper();
                Object instanceValue = new Object();
                Runnable lambda = () -> helper();
                Supplier<String> reference = Holder::helper;
                static { helper(); }
                { helper(); }
                static String helper() { return "x"; }
                void body() { helper(); }
            }
            enum Choice {
                A(1), B(new Object());
                Choice(Object value) { }
                Choice(int value) { }
            }
            """;

    @Test void everyValidInitializerOccurrenceHasADeterministicSyntheticCaller() {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:initializer-completeness", ".",
                List.of("src/main/java"), List.of());
        var request = JdtTestSupport.source(build, "file:initializer-completeness", SOURCE);
        var context = JdtTestSupport.context(provider, List.of(build), List.of(request), Set.of(),
                "DECLARED_TARGETS", org.mono2micro.parser.contract.RequirementCatalog.P1.stream()
                        .sorted().toList());
        try (var session = provider.open(context)) {
            var unit = JdtTestSupport.parse(session, request).unit();
            Map<Long, DeclarationCandidate> declarations = unit.declarations().stream()
                    .collect(Collectors.toMap(DeclarationCandidate::token, Function.identity()));

            assertThat(unit.normalizationDrops()).noneMatch(drop ->
                    drop.family().equals("invocation") && drop.causeCode().equals("NO_EXECUTABLE_OWNER"));
            assertThat(unit.nativeCandidateCounts().get("invocation")).isEqualTo(unit.invocations().size());
            assertThat(unit.invocations()).allSatisfy(invocation ->
                    assertThat(declarations).containsKey(invocation.callerToken()));
            assertThat(unit.invocations()).filteredOn(invocation ->
                    request.source().slice(invocation.span()).contains("helper()")
                            && !request.source().slice(invocation.span()).equals("helper()")
                    || invocation.lexicalName().equals("helper"))
                    .anySatisfy(invocation -> assertThat(declarations.get(invocation.callerToken()).simpleName())
                            .isIn("$static_initializer", "$instance_initializer", "body"));
            assertThat(unit.invocations()).filteredOn(invocation ->
                    declarations.get(invocation.callerToken()).simpleName().equals("$static_initializer"))
                    .hasSizeGreaterThanOrEqualTo(4);
            assertThat(unit.invocations()).filteredOn(invocation ->
                    declarations.get(invocation.callerToken()).simpleName().equals("$instance_initializer"))
                    .hasSizeGreaterThanOrEqualTo(4);
            assertThat(unit.invocations()).filteredOn(invocation -> invocation.kind() == InvocationKind.METHOD_REFERENCE)
                    .singleElement().satisfies(invocation ->
                            assertThat(declarations.get(invocation.callerToken()).simpleName())
                                    .isEqualTo("$instance_initializer"));
            assertThat(unit.invocations()).filteredOn(invocation ->
                    invocation.kind() == InvocationKind.CONSTRUCTOR_CALL
                            && request.source().slice(invocation.span()).startsWith("A("))
                    .hasSize(1);
            assertThat(unit.invocations()).filteredOn(invocation ->
                    invocation.kind() == InvocationKind.CONSTRUCTOR_CALL
                            && request.source().slice(invocation.span()).startsWith("B("))
                    .hasSize(1);
        }
    }
}
