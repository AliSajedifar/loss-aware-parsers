package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.dom.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mono2micro.parser.contract.RequirementCatalog;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.frontend.AnnotationValueCandidate;
import org.mono2micro.parser.frontend.NativeEvidenceSink;
import org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate;

class AnnotationMemberProjectionRegressionTest {
    private static final String DECLARATION = """
            @interface LogPerformance {
                String title() default "binding title";
                boolean logInput() default false;
                String extra() default "binding default";
            }
            class Sample {
            """;

    @ParameterizedTest
    @ValueSource(strings = {"title = \"register user\", logInput = true", "title = \"list users\""})
    void annR1NonNullEmptyPairsPreserveFaithfulAuthoredMembers(String arguments) throws Exception {
        Fixture f = fixture(arguments);
        var result = invoke(f, List.of());
        assertThat(result).extracting(AnnotationValueCandidate::memberName)
                .containsExactlyElementsOf(arguments.contains("logInput") ? List.of("logInput", "title") : List.of("title"));
        assertExplicit(f, result);
        var title = member(result, "title");
        assertThat(title.normalizedValue()).isEqualTo(new NormalizedAnnotationValueCandidate.Literal(
                "STRING", arguments.contains("register") ? "register user" : "list users"));
        if (arguments.contains("logInput"))
            assertThat(member(result, "logInput").normalizedValue())
                    .isEqualTo(new NormalizedAnnotationValueCandidate.Literal("BOOLEAN", "true"));
        result.forEach(v -> assertThat(resolution(f, v).status()).isEqualTo(ResolutionStatus.UNRESOLVED));
    }

    @Test void annR2PartialNonEmptyPairsKeepMissingSourceAndReportedEvidence() throws Exception {
        Fixture f = fixture("title = \"register user\", logInput = true");
        AtomicInteger methodReads = new AtomicInteger();
        var result = invoke(f, List.of(spyPair(pair(f, "title"), methodReads)));
        assertThat(result).extracting(AnnotationValueCandidate::memberName).containsExactly("logInput", "title");
        assertExplicit(f, result);
        assertThat(methodReads.get()).isPositive();
        assertRetainedBinding(f, member(result, "title"));
        assertThat(resolution(f, member(result, "logInput")).status()).isEqualTo(ResolutionStatus.UNRESOLVED);
    }

    @Test void annR3OverlapUsesSourceOnceAndRetainsPairEvidence() throws Exception {
        Fixture f = fixture("title = \"register user\", logInput = true");
        AtomicInteger methodReads = new AtomicInteger();
        var result = invoke(f, List.of(spyPair(pair(f, "title"), methodReads), pair(f, "logInput")));
        assertThat(result).extracting(AnnotationValueCandidate::memberName).containsExactly("logInput", "title");
        assertExplicit(f, result);
        assertThat(methodReads.get()).isPositive();
        assertThat(member(result, "title").normalizedValue())
                .isEqualTo(new NormalizedAnnotationValueCandidate.Literal("STRING", "register user"));
        result.forEach(v -> assertRetainedBinding(f, v));
    }

    @Test void annR4NullBindingRetainsSourceSpansAndUnavailableBindingState() throws Exception {
        Fixture f = fixture("title = \"list users\", logInput = true");
        var result = call(f, null);
        assertThat(result).extracting(AnnotationValueCandidate::memberName).containsExactly("logInput", "title");
        assertExplicit(f, result);
        result.forEach(v -> {
            assertThat(resolution(f, v).status()).isEqualTo(ResolutionStatus.UNRESOLVED);
            assertThat(resolution(f, v).target()).isNull();
            assertThat(resolution(f, v).causeCode()).isNotBlank();
        });
    }

    @Test void annR5BindingOnlyDefaultKeepsValueEvidenceAndHasNoSourceSpan() throws Exception {
        Fixture f = fixture("title = \"register user\"");
        AtomicInteger methodReads = new AtomicInteger();
        var result = invoke(f, List.of(pair(f, "title"), spyPair(pair(f, "extra"), methodReads)));
        assertThat(result).extracting(AnnotationValueCandidate::memberName).containsExactly("extra", "title");
        var value = member(result, "extra");
        assertThat(value.origin()).isEqualTo("DEFAULT");
        assertThat(value.rawExpression()).isNull();
        assertThat(value.memberSpan()).isNull();
        assertThat(value.valueSpan()).isNull();
        assertThat(value.normalizedValue()).isEqualTo(new NormalizedAnnotationValueCandidate.Literal("STRING", "binding default"));
        assertRetainedBinding(f, value);
        assertThat(methodReads.get()).isPositive();
        assertExplicit(f, List.of(member(result, "title")));
        // The unreported logInput default must not be invented.
        assertThat(result).noneMatch(v -> v.memberName().equals("logInput"));
    }

    @Test void annR6CanonicalOutputIsIndependentOfSourceAndBindingOrder() throws Exception {
        Fixture a = fixture("title = \"register user\", logInput = true");
        Fixture b = fixture("logInput = true, title = \"register user\"");
        var first = invoke(a, List.of(pair(a, "title"), pair(a, "extra"), pair(a, "logInput")));
        var second = invoke(b, List.of(pair(b, "logInput"), pair(b, "extra"), pair(b, "title")));
        assertThat(first).extracting(AnnotationValueCandidate::memberName).containsExactly("extra", "logInput", "title");
        assertThat(first).usingRecursiveComparison().ignoringFields("memberSpan", "valueSpan", "resolutionToken")
                .isEqualTo(second);
        assertExplicit(a, first.stream().filter(v -> v.origin().equals("EXPLICIT")).toList());
        assertExplicit(b, second.stream().filter(v -> v.origin().equals("EXPLICIT")).toList());
    }

    private static Fixture fixture(String arguments) {
        String text = DECLARATION + "@LogPerformance(" + arguments + ") void run() {}\n}";
        var parser = ASTParser.newParser(AST.getJLSLatest());
        parser.setSource(text.toCharArray());
        parser.setKind(ASTParser.K_COMPILATION_UNIT);
        parser.setUnitName("Sample.java");
        parser.setEnvironment(new String[0], new String[0], null, true);
        var options = JavaCore.getOptions();
        JavaCore.setComplianceOptions("21", options);
        parser.setCompilerOptions(options);
        parser.setResolveBindings(true);
        parser.setBindingsRecovery(true);
        var ast = (CompilationUnit) parser.createAST(null);
        List<NormalAnnotation> annotations = new ArrayList<>();
        ast.accept(new ASTVisitor() {
            @Override public boolean visit(NormalAnnotation node) { annotations.add(node); return true; }
        });
        assertThat(annotations).hasSize(1);
        var syntax = annotations.getFirst();
        var binding = syntax.resolveAnnotationBinding();
        assertThat(binding).isNotNull();
        var build = JdtTestSupport.build("unit:member-projection", ".", List.of("src"), List.of());
        var request = JdtTestSupport.source(build, "file:member-projection", text);
        var mapper = new JdtUnitMapper(request, ast, true, RequirementCatalog.P1.stream().sorted().toList(),
                NativeEvidenceSink.discarding(), "scope:member-projection", Set.of(), Map.of(), JdtPlatformReleaseSymbols.current());
        var baseline = mapper.map();
        return new Fixture(text, syntax, binding, mapper, baseline);
    }

    private static IMemberValuePairBinding pair(Fixture f, String name) {
        return Arrays.stream(f.binding().getAllMemberValuePairs()).filter(p -> p.getName().equals(name)).findFirst().orElseThrow();
    }

    private static IMemberValuePairBinding spyPair(IMemberValuePairBinding original, AtomicInteger methodReads) {
        return (IMemberValuePairBinding) Proxy.newProxyInstance(IMemberValuePairBinding.class.getClassLoader(),
                new Class<?>[]{IMemberValuePairBinding.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getMethodBinding")) methodReads.incrementAndGet();
                    try { return method.invoke(original, args); }
                    catch (InvocationTargetException e) { throw e.getCause(); }
                });
    }

    private static List<AnnotationValueCandidate> invoke(Fixture f, List<IMemberValuePairBinding> pairs) throws Exception {
        AtomicInteger reads = new AtomicInteger();
        var binding = (IAnnotationBinding) Proxy.newProxyInstance(IAnnotationBinding.class.getClassLoader(),
                new Class<?>[]{IAnnotationBinding.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getAllMemberValuePairs")) {
                        reads.incrementAndGet(); return pairs.toArray(IMemberValuePairBinding[]::new);
                    }
                    try { return method.invoke(f.binding(), args); }
                    catch (InvocationTargetException e) { throw e.getCause(); }
                });
        var result = call(f, binding);
        assertThat(reads.get()).isEqualTo(1);
        return result;
    }

    @SuppressWarnings("unchecked")
    private static List<AnnotationValueCandidate> call(Fixture f, IAnnotationBinding binding) throws Exception {
        // Reflection confines controlled incomplete pair lists to tests without a production seam.
        var method = JdtUnitMapper.class.getDeclaredMethod("annotationValues", Annotation.class, IAnnotationBinding.class);
        method.setAccessible(true);
        try { return (List<AnnotationValueCandidate>) method.invoke(f.mapper(), f.syntax(), binding); }
        catch (InvocationTargetException e) { throw new AssertionError(e.getCause()); }
    }

    @SuppressWarnings("unchecked")
    private static ResolutionResult<SymbolReference> resolution(Fixture f, AnnotationValueCandidate value) {
        try {
            var field = JdtUnitMapper.class.getDeclaredField("resolutions");
            field.setAccessible(true);
            return ((Map<Long, ResolutionResult<SymbolReference>>) field.get(f.mapper())).get(value.resolutionToken());
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    private static AnnotationValueCandidate member(List<AnnotationValueCandidate> values, String name) {
        return values.stream().filter(v -> v.memberName().equals(name)).findFirst().orElseThrow();
    }

    private static void assertRetainedBinding(Fixture f, AnnotationValueCandidate value) {
        var original = member(f.baseline().unit().annotations().getFirst().memberValues(), value.memberName());
        // Raw mapper source-binding method references precede run-level localization.
        var expected = f.baseline().resolutions().get(original.resolutionToken());
        assertThat(expected.status()).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL);
        assertThat(expected.nativeEvidenceReference()).isNotBlank();
        assertThat(resolution(f, value)).isEqualTo(expected);
    }

    private static void assertExplicit(Fixture f, List<AnnotationValueCandidate> values) {
        values.forEach(v -> {
            assertThat(v.origin()).isEqualTo("EXPLICIT");
            assertThat(v.sourceKind()).isEqualTo("LITERAL");
            assertThat(v.memberSpan()).isNotNull();
            assertThat(v.valueSpan()).isNotNull();
            assertThat(f.text().substring((int) v.memberSpan().startUtf8Byte(), (int) v.memberSpan().endUtf8Byte())).isEqualTo(v.memberName());
            assertThat(f.text().substring((int) v.valueSpan().startUtf8Byte(), (int) v.valueSpan().endUtf8Byte())).isEqualTo(v.rawExpression());
            assertThat(v.syntheticMemberAnchor()).isNull();
        });
    }

    private record Fixture(String text, NormalAnnotation syntax, IAnnotationBinding binding, JdtUnitMapper mapper, JdtMappedUnit baseline) { }
}
