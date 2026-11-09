package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTParser;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.ClassInstanceCreation;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.CreationReference;
import org.eclipse.jdt.core.dom.EnumDeclaration;
import org.eclipse.jdt.core.dom.IMethodBinding;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.MethodInvocation;
import org.eclipse.jdt.core.dom.RecordDeclaration;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Executes the symmetric exact-alias contract against real Eclipse JDT bindings. A declaration site
 * and every cross-unit use site of the same declaration must present intersecting exact alias sets,
 * and a use site of one declaration must never intersect another declaration's set.
 */
class JdtCrossUnitAliasSymmetryTest {
    private static final String SCOPE = "analysis:cross-unit-alias-symmetry";

    private static final String DECLARATIONS = """
            package p;

            public class Primary<T> {
                Primary() { }
                Primary(int size) { }
                static class Nested { }
                class Inner { }
                static String hit() { return "x"; }
            }

            class Implicit { }
            class Secondary { Secondary(String tag) { } }
            record Data(String value) { }
            enum Choice { ONE }
            """;

    private static final String USE = """
            package p;

            final class Use {
                Object explicitSameArity() { return new Primary<String>(); }
                Object explicitOverload() { return new Primary<String>(1); }
                Object nestedImplicit() { return new Primary.Nested(); }
                Object innerImplicit(Primary<String> outer) { return outer.new Inner(); }
                Object crossUnitImplicitDefault() { return new Implicit(); }
                Object crossUnitExplicit() { return new Secondary("x"); }
                Object recordCanonical() { return new Data("x"); }
                java.util.function.Supplier<Object> constructorReference() { return Primary::new; }
                java.util.function.Supplier<Object> implicitReference() { return Implicit::new; }
                String call() { return Primary.hit(); }
                String accessor() { return new Data("x").value(); }
                Object external() { return new java.util.ArrayList<String>(); }
            }
            """;

    @TempDir Path root;

    private Map<String, List<String>> declarationAliases;
    private Map<String, List<String>> useAliases;

    private void analyze() throws Exception {
        Path pkg = root.resolve("p");
        Files.createDirectories(pkg);
        Files.write(pkg.resolve("Primary.java"), DECLARATIONS.getBytes(StandardCharsets.UTF_8));
        Files.write(pkg.resolve("Use.java"), USE.getBytes(StandardCharsets.UTF_8));

        Map<String, List<String>> declarations = new LinkedHashMap<>();
        parse("p/Primary.java", DECLARATIONS).accept(new ASTVisitor() {
            @Override public boolean visit(TypeDeclaration node) { type(node.resolveBinding()); return true; }
            @Override public boolean visit(RecordDeclaration node) { type(node.resolveBinding()); return true; }
            @Override public boolean visit(EnumDeclaration node) { type(node.resolveBinding()); return true; }
            private void type(ITypeBinding binding) {
                if (binding == null) return;
                for (IMethodBinding method : binding.getDeclaredMethods()) {
                    String label = binding.getName() + (method.isConstructor() ? ".<init>/" : "." + method.getName() + "/")
                            + method.getParameterTypes().length;
                    declarations.put(label, JdtResolutionMapper.exactLocalReferenceIds(SCOPE, method));
                }
            }
        });

        Map<String, List<String>> uses = new LinkedHashMap<>();
        parse("p/Use.java", USE).accept(new ASTVisitor() {
            @Override public boolean visit(ClassInstanceCreation node) {
                record(node.getType() + "/" + node.arguments().size(),
                        node.resolveConstructorBinding());
                return true;
            }
            @Override public boolean visit(CreationReference node) {
                record(node.getType() + "::new", node.resolveMethodBinding()); return true;
            }
            @Override public boolean visit(MethodInvocation node) {
                record("call:" + node.getName(), node.resolveMethodBinding()); return true;
            }
            private void record(String label, IMethodBinding binding) {
                if (binding == null) return;
                uses.put(label, JdtResolutionMapper.exactLocalReferenceIds(SCOPE, binding));
            }
        });

        declarationAliases = Map.copyOf(declarations);
        useAliases = Map.copyOf(uses);
    }

    @Test void everyCrossUnitUseSiteJoinsExactlyOneDeclarationAliasSet() throws Exception {
        analyze();
        Map<String, String> expected = Map.ofEntries(
                Map.entry("Primary<String>/0", "Primary.<init>/0"),
                Map.entry("Primary<String>/1", "Primary.<init>/1"),
                Map.entry("Primary.Nested/0", "Nested.<init>/0"),
                Map.entry("Inner/0", "Inner.<init>/0"),
                Map.entry("Implicit/0", "Implicit.<init>/0"),
                Map.entry("Secondary/1", "Secondary.<init>/1"),
                Map.entry("Data/1", "Data.<init>/1"),
                Map.entry("Primary::new", "Primary.<init>/0"),
                Map.entry("Implicit::new", "Implicit.<init>/0"),
                Map.entry("call:hit", "Primary.hit/0"),
                Map.entry("call:value", "Data.value/0"));

        List<String> checked = new ArrayList<>();
        for (Map.Entry<String, String> pair : expected.entrySet()) {
            List<String> use = useAliases.get(pair.getKey());
            List<String> declaration = declarationAliases.get(pair.getValue());
            assertThat(declaration).as("declaration " + pair.getValue()).isNotNull().isNotEmpty();
            assertThat(use).as("use " + pair.getKey()).isNotNull().isNotEmpty();
            assertThat(declaration).as("join " + pair.getKey() + " -> " + pair.getValue())
                    .containsAnyElementsOf(use);
            checked.add(pair.getKey());
        }
        assertThat(checked).hasSize(expected.size());
    }

    @Test void aUseSiteAliasNeverIntersectsAnUnrelatedDeclaration() throws Exception {
        analyze();
        List<String> implicitUse = useAliases.get("Implicit/0");
        assertThat(implicitUse).isNotEmpty();
        declarationAliases.forEach((label, aliases) -> {
            if (label.equals("Implicit.<init>/0")) return;
            assertThat(aliases).as("unrelated declaration " + label)
                    .doesNotContainAnyElementsOf(implicitUse);
        });
    }

    @Test void overloadedConstructorsNeverShareAnExactAlias() throws Exception {
        analyze();
        assertThat(declarationAliases.get("Primary.<init>/0"))
                .doesNotContainAnyElementsOf(declarationAliases.get("Primary.<init>/1"));
        assertThat(useAliases.get("Primary<String>/0")).isNotEmpty();
    }

    @Test void anExternalConstructorPresentsNoLocalDeclarationJoin() throws Exception {
        analyze();
        List<String> external = useAliases.get("java.util.ArrayList<String>/0");
        assertThat(external).isNotNull().isNotEmpty();
        declarationAliases.forEach((label, aliases) -> assertThat(aliases)
                .as("declaration " + label).doesNotContainAnyElementsOf(external));
    }

    @Test void noExactAliasIdentifiesTwoDeclarations() throws Exception {
        analyze();
        Map<String, String> owners = new LinkedHashMap<>();
        declarationAliases.forEach((label, aliases) -> aliases.forEach(alias -> {
            String previous = owners.putIfAbsent(alias, label);
            assertThat(previous).as("alias " + alias + " shared by " + previous + " and " + label)
                    .isNull();
        }));
        assertThat(owners).isNotEmpty();
    }

    private CompilationUnit parse(String unitName, String text) {
        ASTParser parser = ASTParser.newParser(AST.getJLSLatest());
        parser.setKind(ASTParser.K_COMPILATION_UNIT);
        parser.setSource(text.toCharArray());
        parser.setUnitName(unitName);
        Map<String, String> options = JavaCore.getOptions();
        JavaCore.setComplianceOptions("21", options);
        parser.setCompilerOptions(options);
        parser.setEnvironment(new String[0], new String[] {root.toString()},
                new String[] {StandardCharsets.UTF_8.name()}, true);
        parser.setResolveBindings(true);
        parser.setBindingsRecovery(true);
        return (CompilationUnit) parser.createAST(null);
    }
}
