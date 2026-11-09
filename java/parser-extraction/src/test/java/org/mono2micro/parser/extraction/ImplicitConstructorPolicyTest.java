package org.mono2micro.parser.extraction;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.coverage.CoverageDimension;
import org.mono2micro.parser.coverage.CoverageLedger;
import org.mono2micro.parser.coverage.TerminalState;
import org.mono2micro.parser.diagnostics.DiagnosticCode;
import org.mono2micro.parser.frontend.DeclarationCandidate;
import org.mono2micro.parser.frontend.DeclarationKind;
import org.mono2micro.parser.frontend.ParseStatus;
import org.mono2micro.parser.frontend.ParsedUnit;
import org.mono2micro.parser.source.SourcePosition;
import org.mono2micro.parser.source.SourceSpan;

class ImplicitConstructorPolicyTest {
    @Test void ordinaryClassAndEnumReceiveOneDefaultConstructor() {
        assertImplicitConstructor(type(0, DeclarationKind.CLASS, "C", List.of()), List.of());
        assertImplicitConstructor(type(0, DeclarationKind.ENUM, "E", List.of()), List.of());
    }

    @Test void recordReceivesItsCanonicalSignature() {
        ExtractionResult result = extract(List.of(type(0, DeclarationKind.RECORD, "Pair",
                List.of("int", "java.lang.String"))), new CoverageLedger());

        assertThat(constructors(result)).singleElement().satisfies(constructor -> {
            assertThat(constructor.parameterTypes()).containsExactly("int", "java.lang.String");
            assertThat(constructor.implicit()).isTrue();
            assertThat(constructor.provenance()).isEqualTo("LANGUAGE_IMPLICIT");
        });
    }

    @Test void compactAndExplicitCanonicalConstructorsSuppressSynthesis() {
        DeclarationCandidate record = type(0, DeclarationKind.RECORD, "Pair", List.of("int", "String"));
        for (String provenance : List.of("COMPACT_CONSTRUCTOR", "SOURCE")) {
            DeclarationCandidate canonical = constructor(1, 0, List.of("int", "String"), provenance);
            ExtractionResult result = extract(List.of(record, canonical), new CoverageLedger());
            assertThat(constructors(result)).singleElement().satisfies(value -> assertThat(value.implicit()).isFalse());
        }
    }

    @Test void auxiliaryRecordConstructorDoesNotSuppressCanonicalSynthesis() {
        DeclarationCandidate record = type(0, DeclarationKind.RECORD, "Pair", List.of("int", "String"));
        ExtractionResult result = extract(List.of(record, constructor(1, 0, List.of("int"), "SOURCE")),
                new CoverageLedger());

        assertThat(constructors(result)).hasSize(2);
        assertThat(constructors(result)).filteredOn(EntityDraft::implicit).singleElement()
                .extracting(EntityDraft::parameterTypes).isEqualTo(List.of("int", "String"));
    }

    @Test void unmaterializedAnonymousConstructorRemainsAnExplicitLoss() {
        DeclarationCandidate outer = type(0, DeclarationKind.CLASS, "Outer", List.of());
        DeclarationCandidate explicitOuter = constructor(1, 0, List.of(), "SOURCE");
        DeclarationCandidate method = declaration(2, DeclarationKind.METHOD, "source", 0L,
                List.of(), "NOT_APPLICABLE", List.of(), "SOURCE");
        DeclarationCandidate anonymous = declaration(3, DeclarationKind.CLASS, "<anonymous>", 2L,
                List.of(), "ANONYMOUS", List.of(), "SOURCE");
        CoverageLedger ledger = new CoverageLedger();

        ExtractionResult result = extract(List.of(outer, explicitOuter, method, anonymous), ledger);
        var coverage = ledger.freeze();

        assertThat(constructors(result)).singleElement().satisfies(value -> assertThat(value.ownerToken()).isEqualTo(0L));
        assertThat(result.diagnostics()).filteredOn(value -> value.code() == DiagnosticCode.GENERATED_MEMBER_GAP)
                .singleElement().satisfies(value -> assertThat(value.parameters())
                        .containsEntry("member_kind", "CONSTRUCTOR"));
        assertThat(coverage.events()).filteredOn(event -> event.candidate().dimension() == CoverageDimension.ENTITY
                        && event.terminalState() == TerminalState.DROPPED_EXPLICIT)
                .singleElement().satisfies(event -> {
                    assertThat(event.candidate().sourceKey()).endsWith("#<init>");
                    assertThat(event.causeCode()).isEqualTo("ANONYMOUS_CONSTRUCTOR_NOT_MATERIALIZED");
                });
    }

    @Test void annotationInterfaceHasNoConstructorCandidate() {
        CoverageLedger ledger = new CoverageLedger();
        ExtractionResult result = extract(List.of(type(0, DeclarationKind.ANNOTATION, "Flag", List.of())), ledger);

        assertThat(constructors(result)).isEmpty();
        assertThat(ledger.freeze().events()).noneMatch(event -> event.candidate().sourceKey().endsWith("#<init>"));
    }

    private void assertImplicitConstructor(DeclarationCandidate declaration, List<String> parameters) {
        ExtractionResult result = extract(List.of(declaration), new CoverageLedger());
        assertThat(constructors(result)).singleElement().satisfies(constructor -> {
            assertThat(constructor.implicit()).isTrue();
            assertThat(constructor.parameterTypes()).isEqualTo(parameters);
        });
    }

    private List<EntityDraft> constructors(ExtractionResult result) {
        return result.entities().stream().filter(value -> value.kind() == DeclarationKind.CONSTRUCTOR).toList();
    }

    private ExtractionResult extract(List<DeclarationCandidate> declarations, CoverageLedger ledger) {
        Map<String, Long> nativeCounts = Map.of("declaration", (long) declarations.size(), "invocation", 0L,
                "annotation", 0L, "comment", 0L);
        ParsedUnit unit = new ParsedUnit("file:test", "p", ParseStatus.PARSED_FULL, declarations, List.of(),
                List.of(), List.of(), List.of(), nativeCounts, List.of(), List.of());
        return new StandardExtractor().extract(unit, query -> ResolutionResult.notAttempted("unused"), ledger,
                "m2m-id-v1|kind=4:file|path=6:C.java", "p");
    }

    private DeclarationCandidate type(long token, DeclarationKind kind, String name, List<String> components) {
        return declaration(token, kind, name, null, List.of(), "TOP_LEVEL", components, "SOURCE");
    }

    private DeclarationCandidate constructor(long token, long owner, List<String> parameters, String provenance) {
        return declaration(token, DeclarationKind.CONSTRUCTOR, "<init>", owner, parameters,
                "NOT_APPLICABLE", List.of(), provenance);
    }

    private DeclarationCandidate declaration(long token, DeclarationKind kind, String name, Long owner,
                                             List<String> parameters, String nesting, List<String> components,
                                             String provenance) {
        long start = 10 + token * 10;
        return new DeclarationCandidate(token, kind, name, owner, parameters, 0, false,
                new SourceSpan("file:test", start, start + 5, start, start + 5,
                        new SourcePosition(1, (int) start), new SourcePosition(1, (int) start + 5)),
                null, provenance, nesting, false, 0, null,
                components);
    }
}
