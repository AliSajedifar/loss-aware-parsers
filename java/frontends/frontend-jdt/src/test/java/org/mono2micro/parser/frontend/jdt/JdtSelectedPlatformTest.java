package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.dom.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdtSelectedPlatformTest {
    @TempDir Path temporary;

    @Test void genuineCoreBindingsAndHostOnlyApiStayIsolatedAcrossRepeatedReleases() {
        for (int release : new int[] {8, 17, 21, 17, 8}) {
            var platform = JdtPlatformReleaseSymbols.forRelease(release);
            String[] classpath = platform.usesRunningPlatform() ? new String[0]
                    : new String[] {platform.materializeClasspath(temporary).toString()};
            var unit = parse(release, classpath, platform.usesRunningPlatform());
            Map<String, Boolean> bindings = new TreeMap<>();
            unit.accept(new ASTVisitor() {
                @Override public boolean visit(SimpleType node) {
                    if (node.toString().equals("Object") || node.toString().equals("String")) {
                        var binding = node.resolveBinding();
                        bindings.merge(node.toString(), binding != null && !binding.isRecovered()
                                && binding.getQualifiedName().equals("java.lang." + node)
                                && !binding.isFromSource(), (left, right) -> left && right);
                    }
                    if (node.toString().equals("jdk.internal.misc.Unsafe") && release < 21) {
                        var binding = node.resolveBinding();
                        assertThat(binding == null || binding.isRecovered()).isTrue();
                    }
                    return true;
                }
                @Override public boolean visit(MethodInvocation node) {
                    var binding = node.resolveMethodBinding();
                    bindings.put(node.getName().toString(), binding != null && !binding.isRecovered());
                    return true;
                }
            });
            assertThat(bindings).as("release %s", release).containsExactlyInAnyOrderEntriesOf(Map.of(
                    "Object", true, "String", true, "trim", true,
                    "isBlank", release >= 11, "startVirtualThread", release == 21));
            assertThat(platform.canonicalOrigin()).startsWith("java-se-api:" + release + "@sha256:");
        }
    }

    @Test void emptyOrIncompleteSystemLibraryStillFailsClosed() throws Exception {
        assertThatThrownBy(() -> parse(17, new String[0], false))
                .isInstanceOf(IllegalStateException.class).hasMessage("Missing system library");
        Path genuine = JdtPlatformReleaseSymbols.forRelease(17).materializeClasspath(temporary);
        Path incomplete = temporary.resolve("incomplete");
        Files.createDirectories(incomplete.resolve("java/lang"));
        Files.copy(genuine.resolve("java/lang/Object.class"), incomplete.resolve("java/lang/Object.class"));
        assertThatThrownBy(() -> parse(17, new String[] {incomplete.toString()}, false))
                .isInstanceOf(IllegalStateException.class).hasMessage("Missing system library");
    }

    @Test void cachedCoreSignatureCorruptionIsRejected() throws Exception {
        var platform = JdtPlatformReleaseSymbols.forRelease(17);
        Path root = platform.materializeClasspath(temporary);
        Files.write(root.resolve("java/lang/String.class"), new byte[] {0});
        assertThatThrownBy(() -> platform.materializeClasspath(temporary))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Cannot reuse the selected public platform signatures")
                .hasRootCauseMessage("Selected platform signature is missing or changed: java/lang/String.class");
    }

    @Test void cachedArchiveIdentityIsCheckedBeforeReuse() throws Exception {
        var platform = JdtPlatformReleaseSymbols.forRelease(17);
        Path root = platform.materializeClasspath(temporary);
        assertThat(Files.readString(root.resolve(".complete"))).contains("release=17", "archive=", "sha256=");
        assertThat(platform.materializeClasspath(temporary)).isEqualTo(root);
        Files.writeString(root.resolve(".complete"), "release=21");
        assertThatThrownBy(() -> platform.materializeClasspath(temporary))
                .isInstanceOf(IllegalStateException.class).hasRootCauseMessage("Selected platform cache identity mismatch");
    }

    @Test void runtimeUsesOneJdtCoreProvider() throws Exception {
        var loader = ASTParser.class.getClassLoader();
        assertThat(Collections.list(loader.getResources("org/eclipse/jdt/core/dom/ASTParser.class"))).hasSize(1);
        assertThat(Collections.list(loader.getResources("org/eclipse/jdt/core/dom/AST.class"))).hasSize(1);
        assertThat(ASTParser.class.getProtectionDomain().getCodeSource().getLocation())
                .isEqualTo(AST.class.getProtectionDomain().getCodeSource().getLocation());
        // Core and ECJ share packages. Loading both must not create a signed/unsigned split.
        for (Class<?> type : new Class<?>[] {JavaCore.class,
                org.eclipse.jdt.core.compiler.CharOperation.class,
                org.eclipse.jdt.core.compiler.IScanner.class,
                org.eclipse.jdt.core.compiler.batch.BatchCompiler.class}) {
            assertThat(Class.forName(type.getName()).getProtectionDomain().getCodeSource().getLocation())
                    .isEqualTo(ASTParser.class.getProtectionDomain().getCodeSource().getLocation());
            assertThat(Collections.list(loader.getResources(type.getName().replace('.', '/') + ".class")))
                    .hasSize(1);
        }
    }

    private static CompilationUnit parse(int release, String[] classpath, boolean hostPlatform) {
        var options = new HashMap<String, String>();
        JavaCore.setComplianceOptions(release == 8 ? "1.8" : Integer.toString(release), options);
        options.put(JavaCore.COMPILER_RELEASE, JavaCore.ENABLED);
        options.put(JavaCore.COMPILER_DOC_COMMENT_SUPPORT, JavaCore.ENABLED);
        options.put(JavaCore.COMPILER_PB_ENABLE_PREVIEW_FEATURES, JavaCore.DISABLED);
        var parser = ASTParser.newParser(AST.getJLSLatest());
        parser.setKind(ASTParser.K_COMPILATION_UNIT);
        parser.setUnitName("Probe.java");
        parser.setSource(("class Probe { Object value; String run(String s){return s.trim();} "
                + "boolean blank(){return \"\".isBlank();} void modern(){Thread.startVirtualThread(()->{});} "
                + "jdk.internal.misc.Unsafe unsafe; }").toCharArray());
        parser.setCompilerOptions(options);
        parser.setEnvironment(classpath, new String[0], new String[0], hostPlatform);
        parser.setResolveBindings(true);
        parser.setBindingsRecovery(true);
        parser.setStatementsRecovery(true);
        parser.setForceProblemDetection(true);
        return (CompilationUnit) parser.createAST(null);
    }
}
