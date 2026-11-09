package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mono2micro.parser.contract.RequirementCatalog;
import org.mono2micro.parser.coverage.CoverageInvariantException;
import org.mono2micro.parser.coverage.CoverageLedger;
import org.mono2micro.parser.diagnostics.DiagnosticCode;
import org.mono2micro.parser.extraction.StandardExtractor;

class NullAnchorJdtRegressionTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void parameterWithNestedAnnotationDefaultKeepsExactResolutionEvidence(boolean missing) {
        String text = """
                import java.lang.annotation.*;
                @interface ArraySchema { String schema() default ""; }
                @Target(ElementType.PARAMETER)
                @interface Parameter { boolean hidden() default false; ArraySchema array() default @ArraySchema; }
                class Sample { void update(@Parameter(hidden = true) String token) {} }
                """;
        withUnit(text, (unit, resolver) -> {
            var coverage = new CoverageLedger();
            // Keep a real nested-default AST. A controlled unavailable binding exercises the
            // null base-anchor/cause path even though this local annotation now resolves.
            org.mono2micro.parser.frontend.SemanticResolver selected = query -> {
                var resolved = resolver.resolve(query);
                if (missing && query.semanticOperation().equals("ANNOTATION_VALUE")
                        && "ArraySchema".equals(resolved.descriptor()))
                    return org.mono2micro.parser.contract.resolution.ResolutionResult.unresolved(
                            resolved.descriptor(), "DECLARATION_NOT_FOUND");
                return resolved;
            };
            var result = new StandardExtractor().extract(unit, selected, coverage);
            assertThat(result.independentOccurrenceAssurance().passes()).isTrue();
            assertThat(coverage.freeze().silentLossCount()).isZero();
            var array = result.javaAnnotationOccurrences().stream()
                    .filter(a -> "PARAMETER".equals(a.targetKind()))
                    .flatMap(a -> a.memberValues().stream()).filter(v -> "array".equals(v.memberName()))
                    .findFirst().orElseThrow();
            assertThat(array.origin()).isEqualTo("DEFAULT");
            if (!missing) {
                assertThat(array.resolution().status())
                        .isEqualTo(org.mono2micro.parser.contract.resolution.ResolutionStatus.RESOLVED_LOCAL);
                assertThat(array.resolution().descriptor()).isEqualTo("ArraySchema");
                assertThat(array.resolution().diagnosticIds()).isEmpty();
                return null;
            }
            assertThat(array.resolution().status())
                    .isEqualTo(org.mono2micro.parser.contract.resolution.ResolutionStatus.UNRESOLVED);
            assertThat(array.resolution().causeCode()).isEqualTo("DECLARATION_NOT_FOUND");
            assertThat(result.diagnostics()).filteredOn(d -> array.resolution().diagnosticIds()
                    .contains(d.diagnosticId()))
                    .isNotEmpty().allSatisfy(d -> {
                        assertThat(d.code()).isEqualTo(DiagnosticCode.SYMBOL_UNRESOLVED);
                        assertThat(d.relatedFactIds()).containsExactly(unit.sourceId());
                        assertThat(d.location()).isNotNull();
                        assertThat(d.parameters().get("descriptor")).doesNotContain("null#value");
                    });
            return null;
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "record Sample(java.lang.String value) { public String value() { return value; } }",
            "import java.util.List; record Sample(java.util.List<String> value) { public List<String> value() { return value; } }",
            "record Sample(java.lang.String[] value) { public String[] value() { return value; } }"
    })
    void erNpr001EquivalentSpellingStillFailsClosed(String text) {
        withUnit(text, (unit, resolver) -> {
            var source = org.mono2micro.parser.source.SourceDocument.decode(unit.sourceId(),
                    text.getBytes(java.nio.charset.StandardCharsets.UTF_8), "UTF-8");
            var census = IndependentJdtOccurrenceCensus.parse("subject:er-npr-001", source, 21);
            assertThat(census.occurrences())
                    .anyMatch(o -> "RECORD_ACCESSOR".equals(o.syntheticKind()));
            var independentlyReparsed = new org.mono2micro.parser.frontend.ParsedUnit(unit.sourceId(),
                    unit.packageName(), unit.status(), unit.declarations(), unit.invocations(),
                    unit.annotations(), unit.comments(), unit.diagnostics(), unit.nativeCandidateCounts(),
                    unit.normalizationDrops(), unit.lexicalFacts(), unit.javaStaticSemantics(), census,
                    unit.localReferenceDeclarationTokens());
            assertThatThrownBy(() -> new StandardExtractor().extract(
                    independentlyReparsed, resolver, new CoverageLedger()))
                    .isInstanceOf(CoverageInvariantException.class)
                    .hasMessageContaining("Independent Java occurrence census mismatch")
                    .hasMessageContaining("RECORD_ACCESSOR");
            return null;
        });
    }

    private <T> T withUnit(String text, org.mono2micro.parser.frontend.ParsedUnitAction<T> action) {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:anchor-regression", ".", List.of("src/main/java"), List.of());
        var request = JdtTestSupport.source(build, "file:anchor-regression", text);
        var context = JdtTestSupport.context(provider, List.of(build), List.of(request), Set.of(),
                "DECLARED_TARGETS", RequirementCatalog.P1.stream().sorted().toList());
        var prior = context.analysisRequest();
        var scientific = prior.scientificConfiguration();
        var configured = new org.mono2micro.parser.contract.ScientificConfiguration(
                scientific.schemaVersion(), scientific.identitySchemeVersion(), scientific.scopeManifestHash(),
                scientific.requestedMode(), scientific.resolutionProfile(), scientific.defaultSourceEncoding(),
                scientific.baselineRequirements(), scientific.profileRequirements(), scientific.enabledExtensions(),
                List.of("JAVA_TEN_SUBJECT_VALIDATED_PROFILE_V1"));
        context = new org.mono2micro.parser.frontend.FrontendRunContext(context.projectModel(),
                context.sourceInputs(), new org.mono2micro.parser.contract.AnalysisRequest(
                prior.repositorySnapshotRef(), configured, prior.implementationConfiguration(),
                prior.semanticEnvironment()), context.executionControls());
        try (var session = provider.open(context)) {
            return session.withParsedUnit(request, action);
        }
    }
}
