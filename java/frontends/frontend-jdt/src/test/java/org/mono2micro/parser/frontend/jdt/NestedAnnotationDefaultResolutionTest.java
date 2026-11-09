package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.assertThat;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.RequirementCatalog;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate;

class NestedAnnotationDefaultResolutionTest {
    @Test void defaultNestedAnnotationResolvesTheAnnotationTypeWithoutInventingSource() {
        check("@Outer", true, true);
    }

    @Test void explicitNestedAnnotationKeepsItsWrittenValueAndType() {
        check("@Outer(nested = @Inner)", false, true);
    }

    @Test void disabledResolutionDoesNotFabricateANestedTarget() {
        check("@Outer(nested = @Inner)", false, false);
    }

    private void check(String use, boolean defaultValue, boolean resolve) {
        String text = "package example; "
                + "@interface Inner { String name() default \"kept\"; } "
                + "@interface Outer { Inner nested() default @Inner; } "
                + use + " class Subject {}";
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:nested-default", ".", List.of("src"), List.of());
        var source = JdtTestSupport.source(build, "file:nested-default", text);
        var context = JdtTestSupport.context(provider, List.of(build), List.of(source), Set.of(),
                resolve ? "DECLARED_TARGETS" : "NOT_ATTEMPTED",
                RequirementCatalog.P1.stream().sorted().toList());
        try (var session = provider.open(context)) {
            var observation = JdtTestSupport.parse(session, source);
            var annotation = observation.unit().annotations().stream()
                    .filter(a -> source.source().slice(a.span()).equals(use)).findFirst().orElseThrow();
            var nested = annotation.memberValues().stream()
                    .filter(v -> v.memberName().equals("nested")).findFirst().orElseThrow();
            assertThat(nested.normalizedValue()).isInstanceOf(NormalizedAnnotationValueCandidate.NestedAnnotation.class);
            assertThat(nested.origin()).isEqualTo(defaultValue ? "DEFAULT" : "EXPLICIT");
            if (defaultValue) {
                assertThat(nested.rawExpression()).isNull();
                assertThat(nested.valueSpan()).isNull();
                assertThat(nested.memberSpan()).isNull();
            } else {
                assertThat(nested.rawExpression()).isEqualTo("@Inner");
                assertThat(nested.valueSpan()).isNotNull();
            }
            var resolution = observation.resolutions().get(nested.resolutionToken());
            if (resolve) {
                assertThat(resolution.status()).isIn(ResolutionStatus.RESOLVED_LOCAL, ResolutionStatus.RESOLVED_EXTERNAL);
                assertThat(resolution.descriptor()).isEqualTo("example.Inner");
            } else {
                assertThat(resolution.status()).isEqualTo(ResolutionStatus.NOT_ATTEMPTED);
                assertThat(resolution.target()).isNull();
            }
        }
    }
}
