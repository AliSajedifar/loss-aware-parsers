package org.mono2micro.parser.extraction;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.coverage.CandidateKey;
import org.mono2micro.parser.coverage.CoverageAssessment;
import org.mono2micro.parser.coverage.CoverageDimension;
import org.mono2micro.parser.coverage.CoverageLedger;
import org.mono2micro.parser.coverage.CoverageSummary;
import org.mono2micro.parser.frontend.AnnotationCandidate;
import org.mono2micro.parser.frontend.AnnotationValueCandidate;
import org.mono2micro.parser.frontend.DeclarationCandidate;
import org.mono2micro.parser.frontend.DeclarationKind;
import org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate;
import org.mono2micro.parser.frontend.ParseStatus;
import org.mono2micro.parser.frontend.ParsedUnit;
import org.mono2micro.parser.source.SourcePosition;
import org.mono2micro.parser.source.SourceSpan;

/**
 * MAJOR-2 adversarial coverage for arrays of nested annotations, the
 * {@code @NamedQueries({@NamedQuery(name = "a"), @NamedQuery(name = "b")})} shape. Both nested
 * annotations declare a member called {@code name}; without the enclosing array position in the
 * structural path their coverage candidate keys collide.
 */
class NestedAnnotationArrayCoverageTest {
    @Test void repeatedMemberNamesAcrossArrayElementsGetDistinctStructuralCandidateKeys() {
        CoverageLedger ledger = new CoverageLedger();

        var extraction = extract(arrayOfNestedAnnotations(), ledger);
        CoverageSummary summary = ledger.freeze();

        List<String> annotationValueKeys = summary.events().stream()
                .map(org.mono2micro.parser.coverage.CoverageEvent::candidate)
                .filter(candidate -> candidate.dimension() == CoverageDimension.RESOLUTION
                        && "resolution.candidate".equals(candidate.kind())
                        && candidate.sourceKey().contains("#value:"))
                .map(CandidateKey::sourceKey).sorted().toList();

        assertThat(annotationValueKeys).doesNotHaveDuplicates().hasSize(3);
        assertThat(annotationValueKeys).anyMatch(key -> key.endsWith("|member=value|element=0|member=name"))
                .anyMatch(key -> key.endsWith("|member=value|element=1|member=name"))
                .anyMatch(key -> key.endsWith("|member=value") && !key.contains("element="));
        assertThat(extraction.annotations()).singleElement().satisfies(annotation ->
                assertThat(annotation.memberValues()).hasSize(1));
    }

    /** The declared resolution denominator must recurse through arrays, not stop at the array node. */
    @Test void recursiveResolutionDenominatorConservesThroughArrayElements() {
        CoverageLedger ledger = new CoverageLedger();

        extract(arrayOfNestedAnnotations(), ledger);
        CoverageAssessment assessment = ledger.assess();

        assertThat(assessment.satisfied()).isTrue();
        assertThat(assessment.findings()).isEmpty();
        assertThat(assessment.summary().denominatorDefinitions())
                .containsEntry("resolution.candidate", "count=4")
                .containsEntry("annotation.value", "count=5");
        assertThat(assessment.summary().conservationChecks())
                .containsEntry("resolution.candidate", true)
                .containsEntry("annotation.value", true);
    }

    /** No nested annotation member may be lost between the traversal and the emitted draft tree. */
    @Test void everyTraversedCandidateIsObservedExactlyOnceAndTerminalized() {
        CoverageLedger ledger = new CoverageLedger();
        ParsedUnit unit = arrayOfNestedAnnotations();

        extract(unit, ledger);
        CoverageSummary summary = ledger.freeze();

        long traversed = AnnotationValueTraversal.count(unit.annotations().getFirst().memberValues());
        List<String> observed = summary.events().stream()
                .map(org.mono2micro.parser.coverage.CoverageEvent::candidate)
                .filter(candidate -> candidate.dimension() == CoverageDimension.RESOLUTION
                        && "resolution.candidate".equals(candidate.kind())
                        && candidate.sourceKey().contains("#value:"))
                .map(CandidateKey::sourceKey).toList();

        assertThat(traversed).isEqualTo(3);
        assertThat(observed).hasSize(3).doesNotHaveDuplicates();
        assertThat(summary.observedCandidates()).isEqualTo(summary.terminalCandidates());
        assertThat(summary.events()).hasSize((int) summary.terminalCandidates());
    }

    /** Deeper nesting keeps distinct paths for arrays inside arrays and constant wrappers. */
    @Test void structuralPathsRemainUniqueForNestedArraysAndConstantWrappers() {
        var member = new AnnotationValueCandidate("value", "ARRAY", "{{...}}",
                new NormalizedAnnotationValueCandidate.Array(List.of(
                        new NormalizedAnnotationValueCandidate.Array(List.of(nested("name"), nested("name"))),
                        new NormalizedAnnotationValueCandidate.Constant(local("field:1", "Constants.Q"),
                                nested("name")))), "EXPLICIT", 40);

        List<String> paths = AnnotationValueTraversal.paths(List.of(member), "annotation:1");

        assertThat(paths).doesNotHaveDuplicates().containsExactly(
                "annotation:1|member=value",
                "annotation:1|member=value|element=0|element=0|member=name",
                "annotation:1|member=value|element=0|element=1|member=name",
                "annotation:1|member=value|element=1|constant|member=name");
    }

    /** Member enumeration order inside one array element cannot change the enumerated path set. */
    @Test void traversedPathSetIsIndependentOfMemberEnumerationOrder() {
        var forward = arrayElement(List.of(memberValue("name", 41), memberValue("cacheable", 42)));
        var reverse = arrayElement(List.of(memberValue("cacheable", 42), memberValue("name", 41)));

        assertThat(AnnotationValueTraversal.paths(List.of(forward), "a").stream().sorted().toList())
                .isEqualTo(AnnotationValueTraversal.paths(List.of(reverse), "a").stream().sorted().toList());
    }

    private ExtractionResult extract(ParsedUnit unit, CoverageLedger ledger) {
        return new StandardExtractor().extract(unit, query -> ResolutionResult.resolved(
                ResolutionStatus.RESOLVED_LOCAL, local("type:1", "Target"), "Target"), ledger);
    }

    private ParsedUnit arrayOfNestedAnnotations() {
        var owner = new DeclarationCandidate(1, DeclarationKind.CLASS, "Entity", null, List.of(), 0, false,
                span(0, 40), null, "SOURCE", "TOP_LEVEL", false, 0, null);
        var member = new AnnotationValueCandidate("value", "ARRAY",
                "{@NamedQuery(name = \"a\"), @NamedQuery(name = \"b\")}",
                new NormalizedAnnotationValueCandidate.Array(List.of(nested("name"), nested("name"))),
                "EXPLICIT", 30);
        var annotation = new AnnotationCandidate(10, 1, span(0, 20), List.of(member));
        return new ParsedUnit("file:test", "", ParseStatus.PARSED_FULL, List.of(owner), List.of(),
                List.of(annotation), List.of(), List.of(),
                Map.of("declaration", 1L, "invocation", 0L, "annotation", 1L, "comment", 0L), List.of());
    }

    private NormalizedAnnotationValueCandidate.NestedAnnotation nested(String memberName) {
        return new NormalizedAnnotationValueCandidate.NestedAnnotation(local("type:2", "NamedQuery"),
                List.of(memberValue(memberName, 31)));
    }

    private AnnotationValueCandidate arrayElement(List<AnnotationValueCandidate> members) {
        return new AnnotationValueCandidate("value", "ARRAY", "{...}",
                new NormalizedAnnotationValueCandidate.Array(List.of(
                        new NormalizedAnnotationValueCandidate.NestedAnnotation(local("type:2", "NamedQuery"),
                                members))), "EXPLICIT", 40);
    }

    private AnnotationValueCandidate memberValue(String memberName, long token) {
        return new AnnotationValueCandidate(memberName, "LITERAL", "\"x\"",
                new NormalizedAnnotationValueCandidate.Literal("STRING", "x"), "EXPLICIT", token);
    }

    private SymbolReference local(String id, String descriptor) {
        return new SymbolReference.Local(id, descriptor);
    }

    private SourceSpan span(int start, int end) {
        return new SourceSpan("file:test", start, end, start, end,
                new SourcePosition(1, start), new SourcePosition(1, end));
    }
}
