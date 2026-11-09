package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.assertThat;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.RequirementCatalog;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.frontend.DeclarationKind;
import org.mono2micro.parser.coverage.CoverageLedger;
import org.mono2micro.parser.extraction.StandardExtractor;

class AnonymousConstructorSupportTest {
    @Test void distinctAllocationsCaptureAndSuperclassArgumentsRetainTheirOwnConstructors() {
        String text = "class Host { int state; void use(int captured) { "
                + "Runnable a = new Runnable() { public void run() { state = captured; } }; "
                + "Runnable b = new Runnable() { public void run() { state++; } }; "
                + "Base c = new Base(7, \"x\", \"y\") { int value() { return captured; } }; } } "
                + "class Base { Base(int n, String... values) {} Base(String alternative) {} }";
        observe(text, false);
    }
    @Test void missingSuperclassDoesNotManufactureAnAnonymousConstructor() {
        observe("class Host { void use() { Object x = new Missing(3) { }; } }", true);
    }
    private void observe(String text, boolean missing) {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:anonymous-support", ".", List.of("src"), List.of());
        var request = JdtTestSupport.source(build, "file:anonymous-support", text);
        var context = JdtTestSupport.context(provider, List.of(build), List.of(request), Set.of(),
                "DECLARED_TARGETS", RequirementCatalog.P1.stream().sorted().toList());
        try (var session = provider.open(context)) {
            var observed = JdtTestSupport.parse(session, request);
            var types = observed.unit().declarations().stream()
                    .filter(value -> "ANONYMOUS".equals(value.nestingKind())).toList();
            assertThat(types).hasSize(missing ? 1 : 3);
            var constructors = observed.unit().declarations().stream()
                    .filter(value -> value.kind() == DeclarationKind.CONSTRUCTOR
                            && types.stream().anyMatch(type -> Long.valueOf(type.token()).equals(value.ownerToken())))
                    .toList();
            if (missing) {
                assertThat(constructors).isEmpty();
                assertThat(observed.resolutions().values()).anyMatch(value ->
                        value.status() == ResolutionStatus.UNRESOLVED || value.status() == ResolutionStatus.RECOVERED_PARTIAL);
            } else {
                assertThat(constructors).hasSize(3).allSatisfy(value -> {
                    assertThat(value.implicit()).isTrue();
                    assertThat(value.provenance()).isEqualTo("LANGUAGE_IMPLICIT");
                    assertThat(value.span()).isNull();
                    assertThat(value.bodySpan()).isNull();
                });
                assertThat(constructors.stream().filter(value -> value.parameterTypes().isEmpty())).hasSize(2);
                assertThat(constructors.stream().filter(value -> !value.parameterTypes().isEmpty()))
                        .singleElement().satisfies(value -> {
                            assertThat(value.parameterTypes()).containsExactly("int", "java.lang.String[]");
                            assertThat(value.varargs()).isTrue();
                        });
            }
            session.withParsedUnit(request, (unit, resolver) -> {
                var ledger = new CoverageLedger();
                var extraction = new StandardExtractor().extract(unit, resolver, ledger);
                assertThat(ledger.freeze().conserved()).isTrue();
                if (!missing) assertThat(extraction.diagnostics()).noneMatch(value ->
                        value.code().name().equals("GENERATED_MEMBER_GAP"));
                return null;
            });
        }
    }
}
