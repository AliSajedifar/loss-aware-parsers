package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.RequirementCatalog;
import org.mono2micro.parser.contract.resolution.SymbolReference;

class JdtReceiverClassificationTest {
    private static final String SOURCE = """
            package p;
            import static p.Util.ping;
            class Util { static void ping() { } }
            class Base { Base() { } void inherited() { } }
            interface Face { default void face() { } }
            class Child extends Base implements Face {
                Child() { super(); }
                void call() {
                    ping();
                    super.inherited();
                    Runnable reference = Face.super::face;
                }
            }
            """;

    @Test void staticImportsAndSuperFormsUseTheirResolvedDeclaringReceiver() {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:receiver", ".", List.of("src/main/java"), List.of());
        var request = JdtTestSupport.source(build, "file:receiver", SOURCE);
        var context = JdtTestSupport.context(provider, List.of(build), List.of(request), Set.of(),
                "DECLARED_TARGETS", RequirementCatalog.P1.stream().sorted().toList());
        try (var session = provider.open(context)) {
            var observation = JdtTestSupport.parse(session, request);
            assertReceiver(observation, request, "ping()", "p.Util");
            assertReceiver(observation, request, "super();", "p.Base");
            assertReceiver(observation, request, "super.inherited()", "p.Base");
            assertReceiver(observation, request, "Face.super::face", "p.Face");
        }
    }

    private void assertReceiver(JdtTestSupport.Observation observation,
                                org.mono2micro.parser.frontend.ParseRequest request,
                                String slice, String expectedDescriptor) {
        var invocation = observation.unit().invocations().stream()
                .filter(value -> request.source().slice(value.span()).equals(slice)).findFirst().orElseThrow();
        var receiver = observation.resolutions().get(invocation.token()).receiverTypeReference();
        String descriptor = switch (receiver) {
            case SymbolReference.Local value -> value.descriptor();
            case SymbolReference.External value -> value.descriptor();
            case SymbolReference.ProjectExcluded value -> value.descriptor();
            default -> null;
        };
        assertThat(descriptor).isEqualTo(expectedDescriptor);
    }
}
