package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.eclipse.jdt.core.JavaCore;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.RequirementCatalog;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.diagnostics.DiagnosticCode;
import org.mono2micro.parser.frontend.InvocationKind;
import org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate;
import org.mono2micro.parser.frontend.NativeEvidenceSink;
import org.mono2micro.parser.frontend.ParseStatus;

class JdtSemanticMappingTest {
    @Test void mapsExplicitConstructorInvocationsToCanonicalConstructorCallKind() {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:explicit-constructors", ".",
                List.of("src/main/java"), List.of());
        var request = JdtTestSupport.source(build, "file:explicit-constructors",
                "class Parent { Parent(int value) {} } "
                        + "class Child extends Parent { Child() { this(1); } Child(int value) { super(value); } }");
        var context = JdtTestSupport.context(provider, List.of(build), List.of(request), Set.of(),
                "DECLARED_TARGETS", List.of());

        try (var session = provider.open(context)) {
            var invocations = JdtTestSupport.parse(session, request).unit().invocations();
            assertThat(invocations).hasSize(2)
                    .allSatisfy(value -> assertThat(value.kind()).isEqualTo(InvocationKind.CONSTRUCTOR_CALL));
            assertThat(invocations).extracting("lexicalName").containsExactlyInAnyOrder("this", "super");
        }
    }

    @Test void independentProblemsAtOneEvidenceLocationReceiveStableDistinctIds() {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:diagnostic-identity", ".", List.of("src/main/java"), List.of(),
                java.util.Map.of(JavaCore.COMPILER_PB_UNUSED_PRIVATE_MEMBER, JavaCore.WARNING));
        var request = JdtTestSupport.source(build, "file:diagnostic-identity",
                "package p; final class Request { private final Double value; }");
        var context = JdtTestSupport.context(provider, List.of(build), List.of(request), Set.of(),
                "DECLARED_TARGETS", List.of());

        List<String> firstIds;
        try (var session = provider.open(context)) {
            var diagnostics = JdtTestSupport.parse(session, request).unit().diagnostics().stream()
                    .filter(value -> "value".equals(value.parameters().get("descriptor"))).toList();
            assertThat(diagnostics).hasSize(2);
            assertThat(diagnostics.stream().map(value -> value.location()).distinct()).hasSize(1);
            assertThat(diagnostics.stream().map(value -> value.severity()).collect(Collectors.toSet()))
                    .containsExactlyInAnyOrder(org.mono2micro.parser.diagnostics.DiagnosticSeverity.WARNING,
                            org.mono2micro.parser.diagnostics.DiagnosticSeverity.ERROR);
            assertThat(diagnostics).allSatisfy(value ->
                    assertThat(value.code()).isEqualTo(DiagnosticCode.COMPILER_DIAGNOSTIC));
            firstIds = diagnostics.stream().map(value -> value.diagnosticId()).sorted().toList();
            assertThat(firstIds).doesNotHaveDuplicates();
        }
        try (var session = provider.open(context)) {
            var repeatedIds = JdtTestSupport.parse(session, request).unit().diagnostics().stream()
                    .filter(value -> "value".equals(value.parameters().get("descriptor")))
                    .map(value -> value.diagnosticId()).sorted().toList();
            assertThat(repeatedIds).containsExactlyElementsOf(firstIds);
        }
    }

    @Test void ordinaryCompilerWarningsAreNotNormalizedAsUnresolvedSymbols() {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:diagnostic-taxonomy", ".",
                List.of("src/main/java"), List.of(), java.util.Map.of(
                        JavaCore.COMPILER_PB_DEPRECATION, JavaCore.WARNING,
                        JavaCore.COMPILER_PB_MISSING_SERIAL_VERSION, JavaCore.WARNING,
                        JavaCore.COMPILER_PB_UNUSED_PRIVATE_MEMBER, JavaCore.WARNING));
        var request = JdtTestSupport.source(build, "file:diagnostic-taxonomy",
                "package p; @Deprecated class Legacy { static void old() {} } "
                        + "final class Subject implements java.io.Serializable { "
                        + "private int unused; void run() { Legacy.old(); MissingType missing; } }");
        var context = JdtTestSupport.context(provider, List.of(build), List.of(request), Set.of(),
                "DECLARED_TARGETS", List.of());

        try (var session = provider.open(context)) {
            var diagnostics = JdtTestSupport.parse(session, request).unit().diagnostics();
            assertThat(diagnostics).filteredOn(value -> value.severity()
                            == org.mono2micro.parser.diagnostics.DiagnosticSeverity.WARNING)
                    .isNotEmpty().allSatisfy(value ->
                            assertThat(value.code()).isEqualTo(DiagnosticCode.COMPILER_DIAGNOSTIC));
            assertThat(diagnostics).anySatisfy(value -> {
                assertThat(value.severity())
                        .isEqualTo(org.mono2micro.parser.diagnostics.DiagnosticSeverity.ERROR);
                assertThat(value.code()).isEqualTo(DiagnosticCode.SYMBOL_UNRESOLVED);
            });
        }
    }

    @Test void mapsNeutralNonSuccessStatesWithoutOverstatement() {
        var requested = new JdtResolutionMapper(true, "unit:states", "file:states",
                java.util.Map.of(), NativeEvidenceSink.discarding());
        var disabled = new JdtResolutionMapper(false, "unit:states", "file:states",
                java.util.Map.of(), NativeEvidenceSink.discarding());

        assertThat(disabled.binding(null, "p.Missing.call()", "EXECUTABLE", null).status())
                .isEqualTo(ResolutionStatus.NOT_ATTEMPTED);
        assertThat(requested.binding(null, "p.Missing.call()", "EXECUTABLE", null)).satisfies(value -> {
            assertThat(value.status()).isEqualTo(ResolutionStatus.UNRESOLVED);
            assertThat(value.target()).isNull();
            assertThat(value.causeCode()).isEqualTo("DECLARATION_NOT_FOUND");
        });
        assertThat(requested.ambiguous("p.Overload.call(?)", null,
                "native-evidence:" + "0".repeat(64))).satisfies(value -> {
            assertThat(value.status()).isEqualTo(ResolutionStatus.AMBIGUOUS);
            assertThat(value.target()).isNull();
            assertThat(value.causeCode()).isEqualTo("UNENUMERATED_AMBIGUITY");
        });
        assertThat(requested.notApplicable("literal", "NO_SYMBOL_SEMANTICS")).satisfies(value -> {
            assertThat(value.status()).isEqualTo(ResolutionStatus.NOT_APPLICABLE);
            assertThat(value.attempted()).isFalse();
        });
    }

    @Test void unattributedNonPlatformBindingCannotBeReportedAsExternal() {
        var mapper = new JdtResolutionMapper(true, "unit:origin", "file:origin",
                java.util.Map.of(), NativeEvidenceSink.discarding());
        org.eclipse.jdt.core.dom.ITypeBinding binding =
                (org.eclipse.jdt.core.dom.ITypeBinding) java.lang.reflect.Proxy.newProxyInstance(
                        getClass().getClassLoader(),
                        new Class<?>[]{org.eclipse.jdt.core.dom.ITypeBinding.class},
                        (proxy, method, arguments) -> switch (method.getName()) {
                            case "getKind" -> org.eclipse.jdt.core.dom.IBinding.TYPE;
                            case "getErasure" -> proxy;
                            case "getQualifiedName", "getBinaryName" -> "third.party.Unknown";
                            case "getName" -> "Unknown";
                            case "getKey" -> "Lthird/party/Unknown;";
                            case "isEqualTo" -> proxy == arguments[0];
                            default -> method.getReturnType() == boolean.class ? false
                                    : method.getReturnType() == int.class ? 0 : null;
                        });

        assertThat(mapper.reference(binding)).isNull();
        assertThat(mapper.binding(binding, "third.party.Unknown", "TYPE", null))
                .satisfies(value -> {
                    assertThat(value.status()).isEqualTo(ResolutionStatus.UNRESOLVED);
                    assertThat(value.target()).isNull();
                    assertThat(value.causeCode()).isEqualTo("INCOMPLETE_BINDING_EVIDENCE");
                });
    }

    @Test void keepsSourceBindingsOpaqueUntilExtractionAndDistinguishesLibraryAndUnresolvedTargets() {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:resolution", ".",
                List.of("src/main/java", "src/generated/java"), List.of());
        var use = JdtTestSupport.source(build, "file:use",
                "package p; class Target { Target() {} static void hit() {} } "
                        + "class Use { void run() { Target.hit(); new Target(); System.nanoTime(); missing(); } }");
        var context = JdtTestSupport.context(provider, List.of(build), List.of(use), Set.of(),
                "DECLARED_TARGETS", List.of());

        try (var session = provider.open(context)) {
            var observation = JdtTestSupport.parse(session, use);
            assertThat(observation.unit().status()).isEqualTo(ParseStatus.PARSED_FULL);
            assertThat(observation.unit().invocations()).hasSize(4);
            assertThat(observation.unit().invocations()).allSatisfy(invocation -> {
                var resolution = observation.resolutions().get(invocation.token());
                if (invocation.lexicalName().equals("hit") || invocation.lexicalName().equals("Target")) {
                    assertThat(resolution.status()).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL);
                    assertThat(resolution.target()).isInstanceOfSatisfying(
                            SymbolReference.External.class, target -> {
                                assertThat(target.externalId()).matches("external:[0-9a-f]{64}");
                                assertThat(target.origin())
                                        .matches("jdt-source-binding@sha256:[0-9a-f]{64}");
                            });
                }
                else if (invocation.lexicalName().equals("nanoTime"))
                    assertThat(resolution.status()).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL);
                else if (invocation.lexicalName().equals("missing"))
                    assertThat(resolution.status()).isIn(ResolutionStatus.UNRESOLVED,
                            ResolutionStatus.RECOVERED_PARTIAL);
            });
        }
    }

    @Test void syntacticProfileDoesNotAttemptResolution() {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:syntactic", ".", List.of("src/main/java"), List.of());
        var request = JdtTestSupport.source(build, "file:syntactic",
                "class S { void run() { unknown(); } }");
        var context = JdtTestSupport.context(provider, List.of(build), List.of(request), Set.of(),
                "NOT_ATTEMPTED", List.of());

        try (var session = provider.open(context)) {
            var observation = JdtTestSupport.parse(session, request);
            assertThat(observation.resolutions().values())
                    .allSatisfy(value -> assertThat(value.status()).isEqualTo(ResolutionStatus.NOT_ATTEMPTED));
        }
    }

    @Test void malformedSourcePreservesRecoveryAndNormalizedDiagnostics() {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:recovery", ".", List.of("src/main/java"), List.of());
        var request = JdtTestSupport.source(build, "file:recovery",
                "class Broken { void run( { Missing value; value.call(); }");
        var context = JdtTestSupport.context(provider, List.of(build), List.of(request), Set.of(),
                "DECLARED_TARGETS", List.of());

        try (var session = provider.open(context)) {
            var observation = JdtTestSupport.parse(session, request);
            assertThat(observation.unit().status()).isIn(ParseStatus.PARSED_PARTIAL, ParseStatus.PARSED_FAILED);
            assertThat(observation.unit().diagnostics()).isNotEmpty()
                    .allSatisfy(value -> assertThat(value.code())
                            .isIn(DiagnosticCode.PARSE_FAILED, DiagnosticCode.PARSE_RECOVERED,
                                    DiagnosticCode.COMPILER_DIAGNOSTIC,
                                    DiagnosticCode.SYMBOL_AMBIGUOUS,
                                    DiagnosticCode.SYMBOL_UNRESOLVED));
            assertThat(observation.unit().diagnostics())
                    .noneSatisfy(value -> assertThat(value.parameters()).containsKey("native_message"));
        }
    }

    @Test void annotationsDefaultsCommentsAndLexicalFactsStaySeparate() {
        String text = "package ann; /** docs */ @Meta(value = \"use\") class C { "
                + "int field; void run(int parameter) { int local = parameter; } } "
                + "@interface Meta { String value() default \"default\"; int level() default 2; }";
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:annotation", ".", List.of("src/main/java"), List.of());
        var request = JdtTestSupport.source(build, "file:annotation", text);
        var context = JdtTestSupport.context(provider, List.of(build), List.of(request), Set.of(),
                "DECLARED_TARGETS", RequirementCatalog.P1.stream().sorted().toList());

        try (var session = provider.open(context)) {
            var unit = JdtTestSupport.parse(session, request).unit();
            assertThat(unit.annotations()).singleElement().satisfies(annotation -> {
                assertThat(annotation.memberValues()).hasSize(2);
                assertThat(annotation.memberValues()).anySatisfy(value -> {
                    assertThat(value.memberName()).isEqualTo("value");
                    assertThat(value.origin()).isEqualTo("EXPLICIT");
                    assertThat(value.rawExpression()).isEqualTo("\"use\"");
                    assertThat(value.normalizedValue()).isEqualTo(
                            new NormalizedAnnotationValueCandidate.Literal("STRING", "use"));
                });
                assertThat(annotation.memberValues()).anySatisfy(value -> {
                    assertThat(value.memberName()).isEqualTo("level");
                    assertThat(value.origin()).isEqualTo("DEFAULT");
                    assertThat(value.rawExpression()).isNull();
                });
            });
            assertThat(unit.comments()).singleElement().satisfies(value ->
                    assertThat(value.commentKind()).isEqualTo("JAVADOC"));
            assertThat(unit.lexicalFacts().stream().map(value -> value.role()).toList())
                    .contains("TYPE", "METHOD", "FIELD", "PARAMETER", "LOCAL");
        }
    }
}
