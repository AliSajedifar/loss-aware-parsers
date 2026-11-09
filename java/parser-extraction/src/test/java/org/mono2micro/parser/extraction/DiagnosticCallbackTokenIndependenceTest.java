package org.mono2micro.parser.extraction;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongUnaryOperator;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.coverage.CoverageLedger;
import org.mono2micro.parser.diagnostics.DiagnosticRecord;
import org.mono2micro.parser.frontend.AnnotationCandidate;
import org.mono2micro.parser.frontend.AnnotationValueCandidate;
import org.mono2micro.parser.frontend.DeclarationCandidate;
import org.mono2micro.parser.frontend.DeclarationKind;
import org.mono2micro.parser.frontend.InvocationCandidate;
import org.mono2micro.parser.frontend.InvocationKind;
import org.mono2micro.parser.frontend.JavaAnnotationSemanticsCandidate;
import org.mono2micro.parser.frontend.JavaInvocationSemanticsCandidate;
import org.mono2micro.parser.frontend.JavaStaticSemanticsCandidates;
import org.mono2micro.parser.frontend.JavaStructuralRelationCandidate;
import org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate;
import org.mono2micro.parser.frontend.ParseStatus;
import org.mono2micro.parser.frontend.ParsedUnit;
import org.mono2micro.parser.frontend.SemanticResolver;
import org.mono2micro.parser.source.SourcePosition;
import org.mono2micro.parser.source.SourceSpan;

/**
 * Guards the P0 invariant "callback-local frontend tokens are absent from canonical
 * identity/coverage/diagnostics" (Frontend SPI lifetime contract, JPR-DET-001) on the shared
 * extraction paths the harness guard cannot reach.
 *
 * <p>{@code CallbackTokenIndependenceTest} drives the B03 synthetic fixture, and
 * {@code SyntheticFixtureLoader} carries no {@link JavaStaticSemanticsCandidates}, so the
 * java-static-semantics and annotation-occurrence resolutions were never exercised. Those are
 * exactly the resolutions whose diagnostics used to fall back to an internal candidate key when the
 * resolver supplied no descriptor of its own, which made content-derived diagnostic IDs depend on
 * callback-local numbering.
 *
 * <p>This test builds a small neutral unit rather than an accepted subject, and renames every
 * callback-local token consistently while holding source text, controlled resolution conditions,
 * candidate relationships and requested families fixed.
 */
class DiagnosticCallbackTokenIndependenceTest {
    private static final String FILE = "file:neutral";
    private static final long DELTA = 10_000L;

    // Logical candidate identities. A frontend is free to number these however it likes.
    private static final long TYPE = 1, EXEC = 2, FIELD = 3, CALL = 4, ANNOTATION = 5, ANNOTATION_VALUE = 6;
    private static final long REL_BINDING_FREE = 10, REL_SUPPLIED_DESCRIPTOR = 11, REL_AMBIGUOUS = 12;
    private static final long REL_PARTIAL_FIRST = 13, REL_PARTIAL_SECOND = 14;
    private static final long EXT_ANNOTATION = 20, EXT_ANNOTATION_VALUE = 21;

    @Test void renamingEveryCallbackLocalTokenCannotChangeCanonicalDiagnostics() {
        List<DiagnosticRecord> first = extract(token -> token);
        List<DiagnosticRecord> second = extract(token -> token + DELTA);

        assertThat(first).isNotEmpty();
        assertThat(second).containsExactlyElementsOf(first);
    }

    @Test void noCanonicalDiagnosticParameterCarriesACallbackLocalToken() {
        for (LongUnaryOperator numbering : List.<LongUnaryOperator>of(token -> token, token -> token + DELTA)) {
            List<String> values = new ArrayList<>();
            extract(numbering).forEach(record -> values.addAll(record.parameters().values()));

            assertThat(values).isNotEmpty();
            assertThat(values).noneMatch(value -> value.contains("java-static-relation"))
                    .noneMatch(value -> value.contains("java-static-annotation"))
                    .noneMatch(value -> value.contains("java-annotation-occurrence"))
                    .noneMatch(value -> value.contains(Long.toString(DELTA)));
        }
    }

    @Test void aResolverSuppliedDescriptorIsPreserved() {
        assertThat(descriptors()).contains("org.neutral.Absent");
    }

    @Test void aBindingFreeResolutionFallsBackToTheSourceDerivedDescriptor() {
        // NOT_ATTEMPTED and RECOVERED_PARTIAL carry no descriptor; the requested target text stands in.
        assertThat(descriptors()).contains("MissingType");
        // The extension annotation-occurrence value uses its token-independent structural path.
        assertThat(descriptors()).anyMatch(value -> value.endsWith("#value:|member=label"));
    }

    @Test void distinctSourceOccurrencesStayDistinct() {
        // Two relations differing only by source span must not collapse into one diagnostic.
        List<DiagnosticRecord> repeated = extract(token -> token).stream()
                .filter(record -> "MissingType".equals(record.parameters().get("descriptor")))
                .toList();

        assertThat(repeated).hasSizeGreaterThan(1);
        assertThat(repeated).extracting(DiagnosticRecord::diagnosticId).doesNotHaveDuplicates();
        assertThat(repeated).extracting(record -> record.location().startUtf8Byte()).doesNotHaveDuplicates();
    }

    @Test void anAmbiguousResolutionNamesItsSourceDerivedCandidate() {
        DiagnosticRecord ambiguous = extract(token -> token).stream()
                .filter(record -> "M2M-SYMBOL-AMBIGUOUS".equals(record.code().stableCode()))
                .findFirst().orElseThrow();

        assertThat(ambiguous.parameters()).containsEntry("candidate", "Neutral::run")
                .containsEntry("status", ResolutionStatus.AMBIGUOUS.name());
    }

    private List<String> descriptors() {
        return extract(token -> token).stream().map(record -> record.parameters().get("descriptor"))
                .filter(Objects::nonNull).toList();
    }

    /** Extracts the neutral unit under one callback-local numbering and returns its diagnostics. */
    private List<DiagnosticRecord> extract(LongUnaryOperator numbering) {
        return new StandardExtractor().extract(unit(numbering), resolver(numbering), new CoverageLedger())
                .diagnostics().stream()
                .sorted(Comparator.comparing(DiagnosticRecord::diagnosticId)).toList();
    }

    private ParsedUnit unit(LongUnaryOperator id) {
        var declarations = List.of(
                new DeclarationCandidate(id.applyAsLong(TYPE), DeclarationKind.CLASS, "Neutral", null,
                        List.of(), 0, false, span(0, 400), "SOURCE"),
                new DeclarationCandidate(id.applyAsLong(EXEC), DeclarationKind.METHOD, "run",
                        id.applyAsLong(TYPE), List.of(), 0, false, span(40, 120), "SOURCE"),
                new DeclarationCandidate(id.applyAsLong(FIELD), DeclarationKind.FIELD, "value",
                        id.applyAsLong(TYPE), List.of(), 0, false, span(10, 30), null, "SOURCE",
                        "MEMBER", false, 0, "MissingType"));
        var invocations = List.of(new InvocationCandidate(id.applyAsLong(CALL), InvocationKind.METHOD_CALL,
                id.applyAsLong(EXEC), "helper()", span(60, 70)));
        var annotations = List.of(new AnnotationCandidate(id.applyAsLong(ANNOTATION), id.applyAsLong(EXEC),
                span(130, 180), List.of(value("mode", id.applyAsLong(ANNOTATION_VALUE)))));
        return new ParsedUnit(FILE, "org.neutral", ParseStatus.PARSED_FULL, declarations, invocations,
                annotations, List.of(), List.of(),
                Map.of("declaration", 3L, "invocation", 1L, "annotation", 1L, "comment", 0L),
                List.of(), List.of(), semantics(id));
    }

    private JavaStaticSemanticsCandidates semantics(LongUnaryOperator id) {
        var relations = List.of(
                // Binding-free: no descriptor at all. This is the path that used to leak the key.
                relation(id, REL_BINDING_FREE, "FIELD_TYPE", FIELD, "MissingType",
                        ResolutionResult.notAttempted("PROFILE_NOT_REQUESTED"), span(20, 27)),
                // A descriptor the resolver actually supplied must survive untouched.
                relation(id, REL_SUPPLIED_DESCRIPTOR, "GENERAL_TYPE_REFERENCE", EXEC, "Absent",
                        ResolutionResult.unresolved("org.neutral.Absent", "SYMBOL_NOT_FOUND"), span(80, 86)),
                relation(id, REL_AMBIGUOUS, "REFERENCES_EXECUTABLE", EXEC, "Neutral::run",
                        new ResolutionResult<SymbolReference>(true, true, ResolutionStatus.AMBIGUOUS, null,
                                List.of(), null, "UNENUMERATED_AMBIGUITY", List.of()), span(90, 102)),
                // Two partial recoveries that differ only by source occurrence.
                relation(id, REL_PARTIAL_FIRST, "GENERAL_TYPE_REFERENCE", EXEC, "MissingType",
                        partial(), span(104, 111)),
                relation(id, REL_PARTIAL_SECOND, "GENERAL_TYPE_REFERENCE", EXEC, "MissingType",
                        partial(), span(112, 119)));
        var extensionAnnotations = List.of(new JavaAnnotationSemanticsCandidate(
                id.applyAsLong(EXT_ANNOTATION), id.applyAsLong(EXEC), "PARAMETER", "Flag",
                ResolutionResult.notAttempted("PROFILE_NOT_REQUESTED"), span(130, 140),
                List.of(value("label", id.applyAsLong(EXT_ANNOTATION_VALUE)))));
        var invocations = List.of(new JavaInvocationSemanticsCandidate(
                id.applyAsLong(CALL), "METHOD_INVOCATION", null, null));
        return new JavaStaticSemanticsCandidates(List.of(), relations, extensionAnnotations, invocations);
    }

    private JavaStructuralRelationCandidate relation(LongUnaryOperator id, long token, String kind,
                                                     long source, String requestedTarget,
                                                     ResolutionResult<SymbolReference> resolution,
                                                     SourceSpan span) {
        return new JavaStructuralRelationCandidate(id.applyAsLong(token), kind, id.applyAsLong(source),
                requestedTarget, resolution, span);
    }

    private ResolutionResult<SymbolReference> partial() {
        return new ResolutionResult<>(true, true, ResolutionStatus.RECOVERED_PARTIAL, null, List.of(),
                null, "JDT_RECOVERED_BINDING", List.of());
    }

    private AnnotationValueCandidate value(String memberName, long resolutionToken) {
        return new AnnotationValueCandidate(memberName, "ENUM", memberName,
                new NormalizedAnnotationValueCandidate.Literal("STRING", memberName), "EXPLICIT",
                resolutionToken);
    }

    /** Resolves by logical role, so the controlled conditions are identical under either numbering. */
    private SemanticResolver resolver(LongUnaryOperator id) {
        Map<Long, ResolutionResult<SymbolReference>> byToken = new HashMap<>();
        byToken.put(id.applyAsLong(FIELD), ResolutionResult.notAttempted("PROFILE_NOT_REQUESTED"));
        byToken.put(id.applyAsLong(CALL), ResolutionResult.unresolved("helper()", "SYMBOL_NOT_FOUND"));
        byToken.put(id.applyAsLong(ANNOTATION), ResolutionResult.notAttempted("PROFILE_NOT_REQUESTED"));
        byToken.put(id.applyAsLong(ANNOTATION_VALUE), ResolutionResult.notAttempted("PROFILE_NOT_REQUESTED"));
        byToken.put(id.applyAsLong(EXT_ANNOTATION_VALUE), ResolutionResult.notAttempted("PROFILE_NOT_REQUESTED"));
        return query -> byToken.getOrDefault(query.candidateToken(),
                ResolutionResult.notAttempted("PROFILE_NOT_REQUESTED"));
    }

    private static SourceSpan span(long start, long end) {
        return new SourceSpan(FILE, start, end, start, end,
                new SourcePosition(1, (int) start + 1), new SourcePosition(1, (int) end + 1));
    }
}
