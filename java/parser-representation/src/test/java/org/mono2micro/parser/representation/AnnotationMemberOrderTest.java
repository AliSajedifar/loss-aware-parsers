package org.mono2micro.parser.representation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.source.SourcePosition;
import org.mono2micro.parser.source.SourceSpan;

/**
 * MAJOR-1 adversarial coverage: the same semantic annotation presented in different frontend member
 * enumeration orders must produce one canonical representation, while ordered array value elements
 * must keep their element order.
 */
class AnnotationMemberOrderTest {
    @Test void topLevelMemberPermutationsProduceOneCanonicalMemberSequence() {
        var forward = annotation(List.of(value("zebra"), value("alpha"), value("mid")));
        var reverse = annotation(List.of(value("mid"), value("zebra"), value("alpha")));

        assertThat(forward.memberValues()).extracting(AnnotationValueRecord::memberName)
                .containsExactly("alpha", "mid", "zebra");
        assertThat(reverse.memberValues()).isEqualTo(forward.memberValues());
        assertThat(reverse).isEqualTo(forward);
    }

    @Test void nestedAnnotationMemberPermutationsProduceOneCanonicalMemberSequence() {
        var forward = nested(List.of(value("name"), value("cacheable"), value("query")));
        var reverse = nested(List.of(value("query"), value("name"), value("cacheable")));

        assertThat(forward.memberValues()).extracting(AnnotationValueRecord::memberName)
                .containsExactly("cacheable", "name", "query");
        assertThat(reverse).isEqualTo(forward);
    }

    @Test void permutedNestedMembersInsideAnArrayStillCanonicalizePerElement() {
        var forward = annotation(List.of(new AnnotationValueRecord("value", "ARRAY", "{...}",
                new ArrayAnnotationValue(List.of(nested(List.of(value("name"), value("cacheable"))),
                        nested(List.of(value("name"), value("cacheable"))))), "EXPLICIT", resolved())));
        var reverse = annotation(List.of(new AnnotationValueRecord("value", "ARRAY", "{...}",
                new ArrayAnnotationValue(List.of(nested(List.of(value("cacheable"), value("name"))),
                        nested(List.of(value("cacheable"), value("name"))))), "EXPLICIT", resolved())));

        assertThat(reverse).isEqualTo(forward);
    }

    /** Array value elements are a genuinely ordered sequence and are never reordered. */
    @Test void arrayValueElementOrderIsPreservedAndSignificant() {
        var first = new ArrayAnnotationValue(List.of(literal("a"), literal("b")));
        var second = new ArrayAnnotationValue(List.of(literal("b"), literal("a")));

        assertThat(first.elements()).containsExactly(literal("a"), literal("b"));
        assertThat(second.elements()).containsExactly(literal("b"), literal("a"));
        assertThat(second).isNotEqualTo(first);
    }

    /** A mapping cannot carry two values for one key, which is what makes the order total. */
    @Test void repeatedMemberNameIsRejectedRatherThanLeftOrderDependent() {
        assertThatThrownBy(() -> annotation(List.of(value("name"), value("name"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("repeats annotation member name: name");
        assertThatThrownBy(() -> nested(List.of(value("name"), value("name"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("repeats annotation member name: name");
    }

    /** The flattened universe recurses through nested annotations, arrays and constant wrappers. */
    @Test void flattenedUniverseReachesValuesNestedInsideArraysAndConstants() {
        var annotation = annotation(List.of(
                new AnnotationValueRecord("queries", "ARRAY", "{...}",
                        new ArrayAnnotationValue(List.of(nested(List.of(value("name"))),
                                nested(List.of(value("name"), value("cacheable"))))), "EXPLICIT", resolved()),
                new AnnotationValueRecord("wrapped", "CONSTANT", "Constants.NESTED",
                        new ConstantAnnotationValue(new SymbolReference.Local("field:1", "Constants.NESTED"),
                                nested(List.of(value("inner")))), "EXPLICIT", resolved())));

        assertThat(AnnotationMemberOrder.count(annotation.memberValues())).isEqualTo(6);
        assertThat(AnnotationMemberOrder.flatten(annotation.memberValues()))
                .extracting(AnnotationValueRecord::memberName)
                .containsExactly("queries", "name", "cacheable", "name", "wrapped", "inner");
    }

    private AnnotationFactRecord annotation(List<AnnotationValueRecord> memberValues) {
        return new AnnotationFactRecord("annotation:1", "annotation|semantic-key", "entity:1", "file:1",
                new SourceSpan("file:1", 0, 9, 0, 9, new SourcePosition(1, 0), new SourcePosition(1, 9)),
                "@Config()", resolved(), memberValues,
                List.of("JPR-ANN-001"));
    }

    private NestedAnnotationValue nested(List<AnnotationValueRecord> memberValues) {
        return new NestedAnnotationValue(new SymbolReference.Local("type:1", "Nested"), memberValues);
    }

    private AnnotationValueRecord value(String memberName) {
        return new AnnotationValueRecord(memberName, "LITERAL", "\"" + memberName + "\"",
                literal(memberName), "EXPLICIT", resolved());
    }

    private LiteralAnnotationValue literal(String canonicalValue) {
        return new LiteralAnnotationValue("STRING", canonicalValue);
    }

    private ResolutionResult<SymbolReference> resolved() {
        return ResolutionResult.resolved(ResolutionStatus.RESOLVED_LOCAL,
                new SymbolReference.Local("type:1", "Config"), "Config");
    }
}
