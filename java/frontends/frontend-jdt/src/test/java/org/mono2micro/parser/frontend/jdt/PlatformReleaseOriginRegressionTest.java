package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.contract.resolution.SymbolReference;

class PlatformReleaseOriginRegressionTest {
    @Test void inheritedReleaseMemberUsesItsActualDeclarationAndKeepsReceiver() {
        var observation = parse("package sample; class Use extends java.util.Properties { "
                + "boolean run(Object key) { return this.containsKey(key); } }");
        var resolution = call(observation, "containsKey");
        assertThat(resolution.status()).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL);
        assertThat(resolution.descriptor()).isEqualTo("java.util.Hashtable.containsKey(java.lang.Object)");
        assertThat(((SymbolReference.External) resolution.declaringTypeReference()).descriptor()).isEqualTo("java.util.Hashtable");
        assertThat(((SymbolReference.External) resolution.receiverTypeReference()).descriptor()).isEqualTo("sample.Use");
        assertThat(resolution.target()).isInstanceOfSatisfying(SymbolReference.External.class,
                target -> assertThat(target.origin()).isEqualTo(JdtPlatformReleaseSymbols.forRelease(8).canonicalOrigin()));
        var direct = call(parse("package sample; class Use { boolean run(java.util.Hashtable<?,?> table, "
                + "Object key) { return table.containsKey(key); } }"), "containsKey");
        assertThat(resolution.target()).isEqualTo(direct.target());
        assertThat(resolution.diagnosticIds()).isEmpty();
    }

    @Test void platformOriginsIncludeNonJavaNamespacesAndPrimitiveArrays() {
        var observation = parse("package sample; import javax.naming.InitialContext; class Use { char[] chars; int[][] matrix; "
                + "void run() throws Exception { new InitialContext().lookup(\"x\"); "
                + "javax.xml.parsers.DocumentBuilderFactory.newInstance(); } }");
        for (String name : List.of("InitialContext", "lookup", "newInstance")) {
            var resolution = call(observation, name);
            assertThat(resolution.status()).as(name).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL);
            assertThat(resolution.target()).isInstanceOfSatisfying(SymbolReference.External.class,
                    target -> assertThat(target.origin()).isEqualTo(JdtPlatformReleaseSymbols.forRelease(8).canonicalOrigin()));
        }
        assertThat(observation.resolutions().values()).filteredOn(r ->
                List.of("char[]", "int[][]").contains(r.descriptor())).isNotEmpty()
                .allSatisfy(r -> assertThat(r.status()).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL));
    }

    @Test void sourceArrayTypeUsesTheElementDeclarationAlias() {
        var observation = parse("package sample; class Item {} class Use { Item[] items; Item[][] grid; }");
        assertThat(observation.unit().declarations()).filteredOn(d -> d.declaredTypeSyntax() != null)
                .extracting("declaredTypeSyntax").containsExactlyInAnyOrder("Item[]", "Item[][]");
        var arrays = observation.resolutions().values().stream()
                .filter(r -> "sample.Item".equals(r.descriptor())).toList();
        assertThat(arrays).hasSizeGreaterThanOrEqualTo(2).allSatisfy(r -> {
            assertThat(r.status()).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL);
            assertThat(((SymbolReference.External) r.target()).descriptor()).isEqualTo(r.descriptor());
            assertThat(r.target()).isInstanceOfSatisfying(SymbolReference.External.class,
                    target -> assertThat(observation.unit().localReferenceDeclarationTokens()).containsKey(target.externalId()));
        });
        assertThat(arrays.stream().map(r -> r.target()).distinct().toList()).hasSize(1);
    }

    @Test void absentOverloadsAndShadowedNamesAreNotPromotedToPlatformTargets() {
        var observation = parse("package sample; class Properties { boolean containsKey(String key) { return true; } } "
                + "class Use { void run(Properties props) { props.containsKey(\"x\"); \"\".isBlank(); "
                + "\"a\".indexOf(97); \"a\".indexOf(\"a\"); missing.Unknown.hit(); } }");
        assertThat(call(observation, "isBlank").status()).isEqualTo(ResolutionStatus.UNRESOLVED);
        // The selected release signatures never expose the later member to JDT.
        assertThat(call(observation, "isBlank").causeCode()).isEqualTo("DECLARATION_NOT_FOUND");
        assertThat(call(observation, "hit").status()).isIn(ResolutionStatus.UNRESOLVED, ResolutionStatus.RECOVERED_PARTIAL);
        assertThat(call(observation, "containsKey").target()).isInstanceOfSatisfying(SymbolReference.External.class,
                target -> assertThat(target.origin()).startsWith("jdt-source-binding@sha256:"));
        var overloads = observation.unit().invocations().stream().filter(i -> i.lexicalName().equals("indexOf"))
                .map(i -> observation.resolutions().get(i.token())).toList();
        assertThat(overloads).hasSize(2).allSatisfy(r -> assertThat(r.status()).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL));
        assertThat(overloads.stream().map(r -> r.target()).distinct().toList()).hasSize(2);
    }

    private static JdtTestSupport.Observation parse(String text) {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:release-regression", ".", List.of("src/main/java"), List.of());
        var source = JdtTestSupport.source(build, "file:release-regression", text);
        var context = JdtTestSupport.context(provider, List.of(build), List.of(source), Set.of(),
                "DECLARED_TARGETS", org.mono2micro.parser.contract.RequirementCatalog.P1.stream().sorted().toList(), Map.of(source.source().fileId(), "module:app"),
                Map.of("module:app", List.of()), Map.of("module:app", List.of()), Map.of("module:app", 8), Map.of());
        try (var session = provider.open(context)) { return JdtTestSupport.parse(session, source); }
    }

    private static org.mono2micro.parser.contract.resolution.ResolutionResult<SymbolReference> call(
            JdtTestSupport.Observation observation, String name) {
        return observation.resolutions().get(observation.unit().invocations().stream()
                .filter(i -> i.lexicalName().equals(name)).findFirst().orElseThrow().token());
    }
}
