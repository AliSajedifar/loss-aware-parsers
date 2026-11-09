package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mono2micro.parser.contract.RequirementCatalog;
import org.mono2micro.parser.coverage.CoverageInvariantException;
import org.mono2micro.parser.coverage.CoverageLedger;
import org.mono2micro.parser.extraction.StandardExtractor;
import org.mono2micro.parser.frontend.*;

class PivotalFieldInitializerOwnerTest {
    private static final String SHA = "12ae06cd28ae60a877bca034c0f9e2569dcc77bd406af4caae87590f454074a0";

    @Test void exactCompleteZipkinFixtureClosesAndRetainsAllNineStructuralControls() throws Exception {
        String source = exactSource();
        inspect(source, unit -> {
            relation(unit, "FIELD_TYPE", 6007, 6026, "ThreadLocal<byte[]>", "FIELD:6027:6038");
            relation(unit, "GENERAL_TYPE_REFERENCE", 6007, 6018, "ThreadLocal", "TYPE:1698:1717");
            relation(unit, "GENERAL_TYPE_REFERENCE", 6019, 6023, "byte", "TYPE:1698:1717");
            relation(unit, "GENERAL_TYPE_REFERENCE", 6019, 6025, "byte[]", "TYPE:1698:1717");
            relation(unit, "GENERAL_TYPE_REFERENCE", 6052, 6071, "ThreadLocal<byte[]>",
                    "synthetic:STATIC_INITIALIZER:TYPE:1698:1717");
            relation(unit, "CONSTRUCTS_TYPE", 6052, 6071, "ThreadLocal<byte[]>",
                    "synthetic:STATIC_INITIALIZER:TYPE:1698:1717");
            relation(unit, "GENERAL_TYPE_REFERENCE", 6052, 6063, "ThreadLocal", "INITIALIZER:6048:6191");
            relation(unit, "GENERAL_TYPE_REFERENCE", 6064, 6068, "byte", "INITIALIZER:6048:6191");
            relation(unit, "GENERAL_TYPE_REFERENCE", 6064, 6070, "byte[]", "INITIALIZER:6048:6191");
        });
    }

    @Test void replacingOnlyTheThreeSourceTokensWithTheRealFieldStillFailsExactlyThreeOwners() throws Exception {
        String source = exactSource();
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:pivotal-owner", ".", List.of("src/main/java"), List.of());
        var request = JdtTestSupport.source(build, "file:pivotal-owner", source);
        try (var session = provider.open(JdtTestSupport.context(provider, List.of(build), List.of(request), Set.of(),
                "DECLARED_TARGETS", RequirementCatalog.P1.stream().sorted().toList()))) {
            session.withParsedUnit(request, (unit, resolver) -> {
                long field = unit.javaStaticSemantics().declarations().stream()
                        .filter(d -> d.kind().equals("FIELD_DETAIL") && d.name().equals("GZIP_BUFFER"))
                        .findFirst().orElseThrow().token();
                var original = unit.javaStaticSemantics();
                var selected = original.structuralRelations().stream().filter(this::exactThree).toList();
                assertThat(selected).hasSize(3);
                var relations = original.structuralRelations().stream().map(r -> exactThree(r)
                        ? new JavaStructuralRelationCandidate(r.token(), r.kind(), field, r.requestedTarget(), r.targetResolution(), r.span()) : r).toList();
                assertThat(relations).hasSameSizeAs(original.structuralRelations());
                var semantics = new JavaStaticSemanticsCandidates(original.declarations(), relations,
                        original.annotations(), original.invocations(), original.annotationDefaults(), original.annotationOccurrences());
                var mutated = new ParsedUnit(unit.sourceId(), unit.packageName(), unit.status(), unit.declarations(),
                        unit.invocations(), unit.annotations(), unit.comments(), unit.diagnostics(), unit.nativeCandidateCounts(),
                        unit.normalizationDrops(), unit.lexicalFacts(), semantics, unit.independentOccurrenceCensus());
                assertThatThrownBy(() -> new StandardExtractor().extract(mutated, resolver, new CoverageLedger(),
                        unit.sourceId(), unit.packageName())).isInstanceOf(CoverageInvariantException.class)
                        .hasMessageContaining("missing=0").hasMessageContaining("extra=0")
                        .hasMessageContaining("duplicates=0").hasMessageContaining("span=0")
                        .hasMessageContaining("owner=3").hasMessageContaining("kind=0")
                        .hasMessageContaining("6052|6063|INITIALIZER:6048:6191")
                        .hasMessageContaining("6064|6068|INITIALIZER:6048:6191")
                        .hasMessageContaining("6064|6070|INITIALIZER:6048:6191");
                return null;
            });
        }
    }

    @ParameterizedTest @ValueSource(strings = {"static ", ""})
    void directStaticAndInstanceFieldsUseTheirOwnExpressionAndKeepEveryTypeNode(String modifier) {
        String source = "class Sample { static class Box<T> {} " + modifier
                + "Box<byte[]> value = new Box<byte[]>() {}; }";
        inspect(source, unit -> assertCreation(source, unit, "new Box<byte[]>() {}", modifier.isEmpty() ? "INSTANCE" : "STATIC"));
    }

    @Test void initializedFragmentsHaveDistinctOwnersAndUninitializedFragmentKeepsItsFieldType() {
        String source = "class Sample { static class Box<T> {} static Box<byte[]> a = new Box<byte[]>() {}, "
                + "empty, b = new Box<byte[]>() { int marker; }; }";
        inspect(source, unit -> {
            assertCreation(source, unit, "new Box<byte[]>() {}", "STATIC");
            assertCreation(source, unit, "new Box<byte[]>() { int marker; }", "STATIC");
            assertThat(unit.javaStaticSemantics().declarations()).filteredOn(d -> d.kind().equals("INITIALIZER")).hasSize(2);
            var empty = declaration(unit, "FIELD_DETAIL", "empty");
            assertThat(unit.javaStaticSemantics().structuralRelations()).filteredOn(r -> r.kind().equals("FIELD_TYPE"))
                    .anySatisfy(r -> assertThat(r.sourceDeclarationToken()).isEqualTo(empty.token()));
        });
    }

    @Test void anonymousBodyReferencesRetainTheirOwnMethodAndMemberOwners() {
        String source = "class Sample { static class Box<T> {} static Box<byte[]> value = "
                + "new Box<byte[]>() { String member; String method() { String local = null; return local; } }; }";
        inspect(source, unit -> {
            assertCreation(source, unit, "new Box<byte[]>() { String member; String method() { String local = null; return local; } }", "STATIC");
            long member = declaration(unit, "FIELD_DETAIL", "member").token();
            long method = declaration(unit, "EXECUTABLE_DETAIL", "method").token();
            long local = declaration(unit, "LOCAL", "local").token();
            assertThat(at(unit, "FIELD_TYPE", source.indexOf("String member"), source.indexOf("String member") + 6).sourceDeclarationToken()).isEqualTo(member);
            assertThat(at(unit, "RETURN_TYPE", source.indexOf("String method"), source.indexOf("String method") + 6).sourceDeclarationToken()).isEqualTo(method);
            assertThat(at(unit, "GENERAL_TYPE_REFERENCE", source.indexOf("String local"), source.indexOf("String local") + 6).sourceDeclarationToken()).isEqualTo(local);
        });
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void nonanonymousAndParenthesizedInitializersKeepExistingRules(boolean wrapped) {
        String expression = wrapped ? "(new Box<byte[]>() {})" : "new Box<byte[]>()";
        String source = "class Sample { static class Box<T> {} static Box<byte[]> value = " + expression + "; }";
        inspect(source, unit -> {
            int start = source.indexOf(expression), type = source.indexOf("new Box") + 4;
            String owner = "INITIALIZER:" + start + ':' + (start + expression.length());
            relation(unit, "GENERAL_TYPE_REFERENCE", type, type + 3, "Box", owner);
            relation(unit, "GENERAL_TYPE_REFERENCE", type + 4, type + 8, "byte", owner);
            relation(unit, "GENERAL_TYPE_REFERENCE", type + 4, type + 10, "byte[]", owner);
            String rootOwner = wrapped ? "synthetic:STATIC_INITIALIZER:" + anchor(unit, declaration(unit, "TYPE_DETAIL", "Sample").token()) : owner;
            relation(unit, "GENERAL_TYPE_REFERENCE", type, type + 11, "Box<byte[]>", rootOwner);
        });
    }

    @Test void methodLocalBlockAndEnumConstructionRetainTheirExistingOwners() {
        String source = "class Sample { static class Box<T> {} "
                + "Box<byte[]> method() { Box<byte[]> local = new Box<byte[]>() {}; return new Box<byte[]>() { int x; }; } "
                + "{ Box<byte[]> block = new Box<byte[]>() { int y; }; } } "
                + "enum Choice { ONE(new Object() {}); Choice(Object arg) {} }";
        inspect(source, unit -> {
            int local = source.indexOf("new Box"), returned = source.indexOf("new Box", local + 1), block = source.indexOf("new Box", returned + 1);
            relation(unit, "GENERAL_TYPE_REFERENCE", local + 4, local + 7, "Box", anchor(unit, declaration(unit, "LOCAL", "local").token()));
            relation(unit, "GENERAL_TYPE_REFERENCE", returned + 4, returned + 7, "Box", anchor(unit, declaration(unit, "EXECUTABLE_DETAIL", "method").token()));
            relation(unit, "GENERAL_TYPE_REFERENCE", block + 4, block + 7, "Box", anchor(unit, declaration(unit, "LOCAL", "block").token()));
            relation(unit, "GENERAL_TYPE_REFERENCE", local + 4, local + 15, "Box<byte[]>", anchor(unit, declaration(unit, "EXECUTABLE_DETAIL", "method").token()));
            assertThat(anchor(unit, at(unit, "GENERAL_TYPE_REFERENCE", block + 4, block + 15).sourceDeclarationToken())).startsWith("synthetic:INSTANCE_INITIALIZER:");
            int object = source.indexOf("new Object") + 4;
            assertThat(anchor(unit, at(unit, "GENERAL_TYPE_REFERENCE", object, object + 6).sourceDeclarationToken())).startsWith("synthetic:STATIC_INITIALIZER:");
        });
    }

    @Test void legalAnnotationDefaultClassLiteralsAndArraysKeepExecutableOwners() {
        String source = "@interface Mark { Class<?> type() default String.class; Class<?>[] types() default {Integer.class, Long.class}; }";
        inspect(source, unit -> {
            for (String name : List.of("String", "Integer", "Long")) {
                int start = source.indexOf(name + ".class");
                String member = name.equals("String") ? "type" : "types";
                relation(unit, "GENERAL_TYPE_REFERENCE", start, start + name.length(), name,
                        anchor(unit, declaration(unit, "EXECUTABLE_DETAIL", member).token()));
            }
        });
    }

    @Test void annotatedDescendantUsesExistingTypeUseTokenWithoutChangingItsDeclarationOwner() {
        String source = "import java.lang.annotation.*; @Target(ElementType.TYPE_USE) @interface Mark {} "
                + "class Sample { static class Box<T> {} static Box<String> value = new Box<@Mark String>() {}; }";
        inspect(source, unit -> {
            int start = source.indexOf("@Mark String");
            var typeUse = unit.javaStaticSemantics().declarations().stream()
                    .filter(d -> d.kind().equals("TYPE_USE") && d.declarationSpan().startUtf8Byte() == start).findFirst().orElseThrow();
            assertThat(typeUse.ownerDeclarationToken()).isEqualTo(declaration(unit, "FIELD_DETAIL", "value").token());
            relation(unit, "GENERAL_TYPE_REFERENCE", start, start + "@Mark String".length(), "@Mark String", anchor(unit, typeUse.token()));
        });
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void identicalInputsRepeatStableKeysAndChangedLayoutsUseRecomputedSpans(boolean reordered) {
        String source = reordered ? "class Sample {\n int other;\n static class Box<T> {}\n static Box<byte[]> value =\n new Box<byte[]>() {};\n}"
                : "class Sample { static class Box<T> {} static Box<byte[]> value = new Box<byte[]>() {}; int other; }";
        ParsedUnit first = inspect(source, unit -> assertCreation(source, unit, "new Box<byte[]>() {}", "STATIC"));
        ParsedUnit second = inspect(source, unit -> assertCreation(source, unit, "new Box<byte[]>() {}", "STATIC"));
        assertThat(keys(first)).containsExactlyElementsOf(keys(second));
        assertThat(first.independentOccurrenceCensus().occurrences().stream()
                .map(o -> o.stableKey(first.independentOccurrenceCensus().subjectId(), first.sourceId())).sorted().toList())
                .containsExactlyElementsOf(second.independentOccurrenceCensus().occurrences().stream()
                        .map(o -> o.stableKey(second.independentOccurrenceCensus().subjectId(), second.sourceId())).sorted().toList());
    }

    private ParsedUnit inspect(String source, Consumer<ParsedUnit> assertions) {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:pivotal-owner", ".", List.of("src/main/java"), List.of());
        var request = JdtTestSupport.source(build, "file:pivotal-owner", source);
        try (var session = provider.open(JdtTestSupport.context(provider, List.of(build), List.of(request), Set.of(),
                "DECLARED_TARGETS", RequirementCatalog.P1.stream().sorted().toList()))) {
            return session.withParsedUnit(request, (unit, resolver) -> {
                assertions.accept(unit);
                var assurance = new StandardExtractor().extract(unit, resolver, new CoverageLedger(), unit.sourceId(), unit.packageName())
                        .independentOccurrenceAssurance();
                assertThat(assurance.passes()).isTrue();
                assertThat(assurance.censusOccurrences()).isPositive().isEqualTo(assurance.terminalOccurrences());
                assertThat(keys(unit)).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(
                        unit.independentOccurrenceCensus().occurrences().stream().filter(o -> o.family().equals("structural_relation"))
                                .map(o -> o.exactKind() + "|" + o.occurrenceSpan().startUtf8Byte() + "|" + o.occurrenceSpan().endUtf8Byte() + "|" + o.ownerAnchor()).toList());
                return unit;
            });
        }
    }

    private void assertCreation(String source, ParsedUnit unit, String expression, String kind) {
        int start = source.indexOf(expression), type = start + 4;
        String owner = "INITIALIZER:" + start + ':' + (start + expression.length());
        relation(unit, "GENERAL_TYPE_REFERENCE", type, type + 3, "Box", owner);
        relation(unit, "GENERAL_TYPE_REFERENCE", type + 4, type + 8, "byte", owner);
        relation(unit, "GENERAL_TYPE_REFERENCE", type + 4, type + 10, "byte[]", owner);
        String caller = "synthetic:" + kind + "_INITIALIZER:" + anchor(unit, declaration(unit, "TYPE_DETAIL", "Sample").token());
        relation(unit, "GENERAL_TYPE_REFERENCE", type, type + 11, "Box<byte[]>", caller);
        relation(unit, "CONSTRUCTS_TYPE", type, type + 11, "Box<byte[]>", caller);
    }

    private void relation(ParsedUnit unit, String kind, long start, long end, String slice, String owner) {
        var relation = at(unit, kind, start, end);
        assertThat(relation.requestedTarget()).isEqualTo(slice);
        assertThat(anchor(unit, relation.sourceDeclarationToken())).isEqualTo(owner);
    }

    private static JavaStructuralRelationCandidate at(ParsedUnit unit, String kind, long start, long end) {
        var found = unit.javaStaticSemantics().structuralRelations().stream().filter(r -> r.kind().equals(kind)
                && r.span().startUtf8Byte() == start && r.span().endUtf8Byte() == end).toList();
        assertThat(found).as("%s [%d,%d)", kind, start, end).hasSize(1);
        return found.getFirst();
    }

    private boolean exactThree(JavaStructuralRelationCandidate r) {
        return r.kind().equals("GENERAL_TYPE_REFERENCE") && Set.of("6052:6063", "6064:6068", "6064:6070")
                .contains(r.span().startUtf8Byte() + ":" + r.span().endUtf8Byte());
    }

    private static JavaDeclarationSemanticsCandidate declaration(ParsedUnit unit, String kind, String name) {
        return unit.javaStaticSemantics().declarations().stream().filter(d -> d.kind().equals(kind) && d.name().equals(name)).findFirst().orElseThrow();
    }

    private static String anchor(ParsedUnit unit, long token) {
        var d = unit.javaStaticSemantics().declarations().stream().filter(v -> v.token() == token).findFirst().orElseThrow();
        if (d.implicit() && d.name().endsWith("_initializer")) return "synthetic:"
                + (d.name().equals("$static_initializer") ? "STATIC" : "INSTANCE") + "_INITIALIZER:" + anchor(unit, d.ownerDeclarationToken());
        String kind = switch (d.kind()) { case "TYPE_DETAIL" -> "TYPE"; case "EXECUTABLE_DETAIL" -> "EXECUTABLE"; case "FIELD_DETAIL" -> "FIELD"; default -> d.kind(); };
        if (d.kind().equals("TYPE_DETAIL") && d.baseDeclarationToken() != null && unit.declarations().stream()
                .anyMatch(v -> v.token() == d.baseDeclarationToken() && "ANONYMOUS".equals(v.nestingKind()))) kind = "ANONYMOUS_TYPE";
        var span = d.nameSpan() == null ? d.declarationSpan() : d.nameSpan();
        return kind + ':' + span.startUtf8Byte() + ':' + span.endUtf8Byte();
    }

    private static List<String> keys(ParsedUnit unit) {
        return unit.javaStaticSemantics().structuralRelations().stream().map(r -> r.kind() + "|" + r.span().startUtf8Byte()
                + "|" + r.span().endUtf8Byte() + "|" + anchor(unit, r.sourceDeclarationToken())).sorted().toList();
    }

    private static String exactSource() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        while (!Files.isDirectory(root.resolve("fixtures/pivotal-field-initializer-owner"))) root = root.getParent();
        byte[] bytes = Files.readAllBytes(root.resolve("fixtures/pivotal-field-initializer-owner/ZipkinHttpCollector.java.txt"));
        assertThat(bytes).hasSize(6630);
        assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))).isEqualTo(SHA);
        String source = new String(bytes, StandardCharsets.UTF_8);
        assertThat(source.replace("\r\n", "")).doesNotContain("\n", "\r");
        return source;
    }
}
