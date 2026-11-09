package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.assertThat;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.RequirementCatalog;
import org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate;

class AnnotationProjectionBoundaryTest {
    @Test void baseDropsDoNotRemoveParameterOrNestedArrayAnnotationValues() {
        String text = "@interface Mark { String value(); int rank() default 7; } "
                + "@interface Marks { Mark[] value(); } "
                + "@Marks({@Mark(\"first\"), @Mark(\"second\")}) "
                + "class Use { void run(@Mark(\"parameter\") String value) {} }";
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:projection-boundary", ".", List.of("src"), List.of());
        var request = JdtTestSupport.source(build, "file:projection-boundary", text);
        var context = JdtTestSupport.context(provider, List.of(build), List.of(request), Set.of(),
                "DECLARED_TARGETS", RequirementCatalog.P1.stream().sorted().toList());
        try (var session = provider.open(context)) {
            var observation = JdtTestSupport.parse(session, request);
            var unit = observation.unit();
            assertThat(unit.annotations()).hasSize(1);
            assertThat(unit.normalizationDrops()).hasSize(3).allSatisfy(drop ->
                    assertThat(drop.causeCode()).isEqualTo("NO_NEUTRAL_DECLARATION_TARGET"));
            var array = (NormalizedAnnotationValueCandidate.Array)
                    unit.annotations().getFirst().memberValues().getFirst().normalizedValue();
            assertThat(array.elements()).hasSize(2);
            for (int i = 0; i < 2; i++) {
                var nested = (NormalizedAnnotationValueCandidate.NestedAnnotation) array.elements().get(i);
                assertThat(nested.memberValues()).extracting("memberName").containsExactly("rank", "value");
                assertThat(nested.memberValues().getFirst().origin()).isEqualTo("DEFAULT");
                var value = nested.memberValues().get(1);
                assertThat(value.origin()).isEqualTo("EXPLICIT");
                assertThat(value.normalizedValue()).isEqualTo(new NormalizedAnnotationValueCandidate.Literal(
                        "STRING", i == 0 ? "first" : "second"));
                assertThat(request.source().slice(value.valueSpan())).isEqualTo(value.rawExpression());
            }
            var parameters = unit.javaStaticSemantics().annotations();
            assertThat(parameters).hasSize(1);
            assertThat(parameters.getFirst().targetKind()).isEqualTo("PARAMETER");
            assertThat(request.source().slice(parameters.getFirst().span())).isEqualTo("@Mark(\"parameter\")");
            assertThat(parameters.getFirst().memberValues()).extracting("memberName").containsExactly("rank", "value");
            var nestedOccurrences = unit.javaStaticSemantics().annotationOccurrences().stream()
                    .filter(value -> "NESTED_ANNOTATION".equals(value.exactKind())).toList();
            assertThat(nestedOccurrences).hasSize(2).allSatisfy(value ->
                    assertThat(request.source().slice(value.span())).startsWith("@Mark("));
        }
    }
}
