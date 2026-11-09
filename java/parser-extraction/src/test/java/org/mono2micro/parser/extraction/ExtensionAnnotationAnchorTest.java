package org.mono2micro.parser.extraction;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.coverage.CoverageLedger;
import org.mono2micro.parser.diagnostics.DiagnosticCode;
import org.mono2micro.parser.frontend.*;
import org.mono2micro.parser.identity.IdentityKeyBuilders;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.source.SourcePosition;
import org.mono2micro.parser.source.SourceSpan;

class ExtensionAnnotationAnchorTest {
    private static final String FILE = "file:annotation-anchor";
    private static final SourceSpan SPAN = new SourceSpan(FILE, 0, 20, 0, 20,
            new SourcePosition(1, 1), new SourcePosition(1, 21));

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void annotationValuesKeepExistingEntityOrUseSourceFile(boolean existingAnchor) {
        verify(existingAnchor, false);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void declaredDefaultsAndNestedValuesUseTheSameAnchor(boolean existingAnchor) {
        verify(existingAnchor, true);
    }

    private void verify(boolean existingAnchor, boolean declaredDefault) {
        // Models @Parameter(hidden = true) with a default nested @ArraySchema value.
        // The parameter token has no core entity, unlike the existing class token.
        long target = existingAnchor ? 1 : 99;
        var nestedMember = new AnnotationValueCandidate("schema", "STRING", null,
                new NormalizedAnnotationValueCandidate.Literal("STRING", "missing"), "DEFAULT", 3);
        var value = new AnnotationValueCandidate("array", "ANNOTATION", null,
                new NormalizedAnnotationValueCandidate.NestedAnnotation(
                        new org.mono2micro.parser.contract.resolution.SymbolReference.Unresolved("ArraySchema", "TYPE"),
                        List.of(nestedMember)), "DEFAULT", 2);
        var annotations = declaredDefault ? List.<JavaAnnotationSemanticsCandidate>of()
                : List.of(new JavaAnnotationSemanticsCandidate(4, target, "PARAMETER", "Parameter",
                        ResolutionResult.unresolved("Parameter", "SYMBOL_NOT_FOUND"), SPAN, List.of(value)));
        var defaults = declaredDefault ? List.of(new JavaAnnotationDefaultSemanticsCandidate(
                target, "array", SPAN, SPAN, SPAN, value)) : List.<JavaAnnotationDefaultSemanticsCandidate>of();
        var declarations = existingAnchor ? List.of(new DeclarationCandidate(1,
                DeclarationKind.INTERFACE, "Neutral", null, List.of(), 0, false, SPAN, "SOURCE"))
                : List.<DeclarationCandidate>of();
        var semantics = new JavaStaticSemanticsCandidates(List.of(), List.of(), annotations, List.of(), defaults);
        var unit = new ParsedUnit(FILE, "", ParseStatus.PARSED_FULL, declarations, List.of(), List.of(),
                List.of(), List.of(), Map.of("declaration", (long) declarations.size(), "invocation", 0L,
                "annotation", 0L, "comment", 0L), List.of(), List.of(), semantics);
        var coverage = new CoverageLedger();
        var result = new StandardExtractor().extract(unit, query -> new ResolutionResult<>(true, true,
                ResolutionStatus.UNRESOLVED, null, List.of(), null,
                "INCOMPLETE_BINDING_EVIDENCE", List.of()), coverage);
        String anchor = existingAnchor ? new IdentityService().idFor(IdentityKeyBuilders.type(
                FILE, "", "", "INTERFACE", "Neutral")).value() : FILE;
        assertThat(result.diagnostics()).hasSize(declaredDefault ? 2 : 3).allSatisfy(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo(DiagnosticCode.SYMBOL_UNRESOLVED);
            assertThat(diagnostic.relatedFactIds()).containsExactly(anchor);
            assertThat(diagnostic.location()).isEqualTo(SPAN);
            assertThat(diagnostic.parameters().values()).noneMatch(text -> text.contains("null#value"));
        });
        AnnotationValueDraft draft = declaredDefault ? result.javaAnnotationDefaults().getFirst().value()
                : result.javaAnnotationOccurrences().getFirst().memberValues().getFirst();
        assertThat(draft.origin()).isEqualTo("DEFAULT");
        assertThat(draft.resolution().status()).isEqualTo(ResolutionStatus.UNRESOLVED);
        assertThat(draft.resolution().causeCode()).isEqualTo("INCOMPLETE_BINDING_EVIDENCE");
        assertThat(draft.resolution().diagnosticIds()).hasSize(1);
        var nested = (NormalizedAnnotationValueDraft.NestedAnnotation) draft.normalizedValue();
        assertThat(nested.memberValues().getFirst().resolution().status()).isEqualTo(ResolutionStatus.UNRESOLVED);
        assertThat(result.diagnostics()).filteredOn(d -> d.parameters().get("descriptor").contains("#value:"))
                .allSatisfy(d -> assertThat(d.parameters().get("descriptor")).startsWith(anchor + "#value:"));
        assertThat(coverage.freeze().silentLossCount()).isZero();
    }
}
