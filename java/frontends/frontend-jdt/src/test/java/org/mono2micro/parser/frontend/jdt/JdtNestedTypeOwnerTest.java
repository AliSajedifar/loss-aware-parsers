package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.frontend.DeclarationCandidate;
import org.mono2micro.parser.frontend.DeclarationKind;

/**
 * A local or anonymous type may be written in a class-body initializer or a field initializer, where
 * Java provides no enclosing method or constructor. The owner recorded for such a type must be a
 * declaration the bundle can name as an enclosing element, which is the declaring type, never the
 * field whose initializer happens to hold the expression.
 */
class JdtNestedTypeOwnerTest {
    private static final String SOURCE = """
            package p;
            class Holder {
                static Runnable staticField = new Runnable() { public void run() { } };
                Runnable instanceField = new Runnable() { public void run() { } };
                static {
                    Runnable inStatic = new Runnable() { public void run() { } };
                    class Clash { }
                    new Clash();
                }
                { Runnable inInstance = new Runnable() { public void run() { } }; }
                void method() {
                    Runnable inMethod = new Runnable() { public void run() { } };
                    class Clash { }
                    new Clash();
                }
            }
            """;

    @Test void nestedTypesOutsideExecutablesAreOwnedByTheirDeclaringTypeAndNeverByAField() {
        List<DeclarationCandidate> declarations = declarations();
        Map<Long, DeclarationCandidate> byToken = new java.util.HashMap<>();
        declarations.forEach(value -> byToken.put(value.token(), value));

        List<DeclarationCandidate> nested = declarations.stream()
                .filter(value -> "ANONYMOUS".equals(value.nestingKind())
                        || "LOCAL".equals(value.nestingKind()))
                .toList();
        assertThat(nested).hasSize(7);
        assertThat(nested).allSatisfy(value -> {
            assertThat(value.ownerToken()).as("nested type owner").isNotNull();
            DeclarationCandidate owner = byToken.get(value.ownerToken());
            assertThat(owner).isNotNull();
            assertThat(owner.kind()).as("owner kind of %s", value.nestingKind())
                    .isNotEqualTo(DeclarationKind.FIELD);
        });

        DeclarationCandidate holder = declarations.stream()
                .filter(value -> value.kind() == DeclarationKind.CLASS && "Holder".equals(value.simpleName()))
                .findFirst().orElseThrow();
        DeclarationCandidate method = declarations.stream()
                .filter(value -> value.kind() == DeclarationKind.METHOD && "method".equals(value.simpleName()))
                .findFirst().orElseThrow();
        long ownedByHolder = nested.stream()
                .filter(value -> value.ownerToken().equals(holder.token())).count();
        long ownedByMethod = nested.stream()
                .filter(value -> value.ownerToken().equals(method.token())).count();
        assertThat(ownedByHolder).as("field and class-body initializer nested types").isEqualTo(5);
        assertThat(ownedByMethod).as("method-body nested types").isEqualTo(2);
    }

    @Test void fieldsKeepTheirOwnDeclaringOwner() {
        List<DeclarationCandidate> declarations = declarations();
        DeclarationCandidate holder = declarations.stream()
                .filter(value -> value.kind() == DeclarationKind.CLASS && "Holder".equals(value.simpleName()))
                .findFirst().orElseThrow();

        assertThat(declarations).filteredOn(value -> value.kind() == DeclarationKind.FIELD)
                .hasSize(2)
                .allSatisfy(value -> assertThat(value.ownerToken()).isEqualTo(holder.token()));
    }

    @Test void sameNamedLocalReceiverBindingsJoinToTheirExactDeclarationTokens() {
        JdtTestSupport.Observation observation = observation();
        List<SymbolReference.External> receivers = observation.unit().invocations().stream()
                .filter(value -> "Clash".equals(value.lexicalName()))
                .map(value -> observation.resolutions().get(value.token()).receiverTypeReference())
                .map(SymbolReference.External.class::cast)
                .toList();

        assertThat(receivers).hasSize(2);
        assertThat(receivers).extracting(SymbolReference.External::descriptor)
                .containsOnly("p.Holder.Clash");
        assertThat(receivers).extracting(SymbolReference.External::externalId)
                .doesNotHaveDuplicates();
        assertThat(receivers).allSatisfy(receiver -> {
            assertThat(receiver.origin()).matches("jdt-source-binding@sha256:[0-9a-f]{64}");
            Long token = observation.unit().localReferenceDeclarationTokens()
                    .get(receiver.externalId());
            assertThat(token).isNotNull();
            DeclarationCandidate declaration = observation.unit().declarations().stream()
                    .filter(value -> value.token() == token).findFirst().orElseThrow();
            assertThat(declaration.simpleName()).isEqualTo("Clash");
            assertThat(declaration.nestingKind()).isEqualTo("LOCAL");
        });
        assertThat(receivers.stream().map(receiver -> observation.unit()
                        .localReferenceDeclarationTokens().get(receiver.externalId())).toList())
                .doesNotHaveDuplicates();
    }

    private List<DeclarationCandidate> declarations() {
        return observation().unit().declarations();
    }

    private JdtTestSupport.Observation observation() {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:nested-type-owner", ".", List.of("src/main/java"), List.of());
        var request = JdtTestSupport.source(build, "file:nested-type-owner", SOURCE);
        var context = JdtTestSupport.context(provider, List.of(build), List.of(request), Set.of(),
                "DECLARED_TARGETS", org.mono2micro.parser.contract.RequirementCatalog.P1.stream()
                        .sorted().toList());
        try (var session = provider.open(context)) {
            return JdtTestSupport.parse(session, request);
        }
    }
}
