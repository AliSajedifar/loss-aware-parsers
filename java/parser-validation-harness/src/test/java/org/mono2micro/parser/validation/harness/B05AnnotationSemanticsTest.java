package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.representation.ArrayAnnotationValue;
import org.mono2micro.parser.representation.ClassLiteralAnnotationValue;
import org.mono2micro.parser.representation.ConstantAnnotationValue;
import org.mono2micro.parser.representation.EnumAnnotationValue;
import org.mono2micro.parser.representation.LiteralAnnotationValue;
import org.mono2micro.parser.representation.NestedAnnotationValue;
import org.mono2micro.parser.serialization.BundleSerializer;
import org.mono2micro.parser.contract.AnalysisMode;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.contract.resolution.SymbolReference;

class B05AnnotationSemanticsTest {
    private final Path fixture = Path.of("..", "fixtures", "B05-annotations")
            .toAbsolutePath().normalize();

    @Test void resolvedVariantPreservesEveryTypedValueCategoryAndTrueDefaultOrigin() throws Exception {
        var loaded = new SyntheticFixtureLoader().loadVariant(fixture, "semantically-resolved");
        var completed = new SyntheticFixtureExecutor().execute(loaded);
        var annotation = completed.bundle().annotationFacts().getFirst();
        Map<String, org.mono2micro.parser.representation.AnnotationValueRecord> values = annotation.memberValues()
                .stream().collect(Collectors.toMap(value -> value.memberName(), Function.identity()));

        assertThat(values).hasSize(6);
        assertThat(values.get("number").normalizedValue()).isInstanceOf(ConstantAnnotationValue.class);
        assertThat(values.get("names").normalizedValue()).isInstanceOf(ArrayAnnotationValue.class);
        assertThat(values.get("mode").normalizedValue()).isInstanceOf(EnumAnnotationValue.class);
        assertThat(values.get("number").resolution().target()).isEqualTo(
                ((ConstantAnnotationValue) values.get("number").normalizedValue()).constantReference());
        assertThat(values.get("mode").resolution().target()).isEqualTo(
                ((EnumAnnotationValue) values.get("mode").normalizedValue()).enumType());
        assertThat(values.get("type").normalizedValue()).isInstanceOf(ClassLiteralAnnotationValue.class);
        assertThat(values.get("nested").normalizedValue()).isInstanceOf(NestedAnnotationValue.class);
        assertThat(values.get("defaulted").normalizedValue()).isInstanceOf(LiteralAnnotationValue.class);
        assertThat(values.get("defaulted").origin()).isEqualTo("DEFAULT");
        assertThat(values.get("defaulted").rawExpression()).isNull();
        assertThat(values.get("number").rawExpression()).isEqualTo("Constants.NUMBER");
        assertThat(values.get("type").resolution().status()).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL);
        assertThat(values.get("type").resolution().target())
                .isEqualTo(((ClassLiteralAnnotationValue) values.get("type").normalizedValue()).typeReference())
                .isInstanceOfSatisfying(SymbolReference.External.class, reference -> {
                    assertThat(reference.descriptor()).isEqualTo("java.lang.String");
                    assertThat(reference.origin()).isEqualTo("java.base");
                });
        assertThat(annotation.exactSourceSlice()).startsWith("@Config(").contains("@Nested(\"inside\")");

        var parsed = new BundleSerializer().readValidated(completed.serialized().bytes());
        assertThat(parsed.path("annotation_facts").get(0).path("member_values")).hasSize(6);
        assertThat(parsed.path("annotation_facts").get(0).path("member_values").toString())
                .doesNotContain("\"raw_expression\":null");
        loaded.oracleSnapshot().assertUnchanged();
    }

    @Test void baselineRequirementsAndActiveProfilesRemainSeparate() throws Exception {
        var completed = new SyntheticFixtureExecutor().execute(
                new SyntheticFixtureLoader().loadVariant(fixture, "semantically-resolved"));

        assertThat(completed.bundle().analysis().activeRequirements()).contains("JPR-ANN-001");
        assertThat(completed.bundle().analysis().activeProfiles()).isEmpty();
    }

    @Test void syntacticVariantDoesNotBorrowResolvedSemanticTargets() throws Exception {
        var completed = new SyntheticFixtureExecutor().execute(
                new SyntheticFixtureLoader().loadVariant(fixture, "syntactic"));
        var annotation = completed.bundle().annotationFacts().getFirst();

        assertThat(completed.bundle().analysis().achievedMode()).isEqualTo(AnalysisMode.DEGRADED);
        assertThat(annotation.annotationType().status()).isEqualTo(ResolutionStatus.NOT_ATTEMPTED);
        assertThat(annotation.memberValues()).filteredOn(value -> value.memberName().equals("number"))
                .singleElement().satisfies(value ->
                        assertThat(value.resolution().status()).isEqualTo(ResolutionStatus.NOT_ATTEMPTED));
        assertThat(annotation.memberValues()).filteredOn(value -> value.memberName().equals("defaulted"))
                .isEmpty();
    }
}
