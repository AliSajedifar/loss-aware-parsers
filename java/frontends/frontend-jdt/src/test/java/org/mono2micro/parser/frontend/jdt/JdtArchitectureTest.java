package org.mono2micro.parser.frontend.jdt;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ArrayList;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.FileVisitResult;
import java.nio.file.attribute.BasicFileAttributes;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;

class JdtArchitectureTest {
    @Test void adapterUsesNoJdtInternalApi() {
        var classes = new ClassFileImporter().importPackages("org.mono2micro.parser.frontend.jdt");
        noClasses().that().resideInAPackage("org.mono2micro.parser.frontend.jdt..")
                .should().dependOnClassesThat().resideInAnyPackage("org.eclipse.jdt.internal..")
                .check(classes);
    }

    @Test void jdtDependencyAndFixtureBoundariesStayIsolated() throws IOException {
        Path root = repositoryRoot();
        Path adapter = root.resolve("frontends/frontend-jdt").normalize();
        assertNoLeakingPoms(root, adapter);
        try (var files = Files.walk(adapter.resolve("src/main/java"))) {
            String productionSource = files.filter(path -> path.toString().endsWith(".java"))
                    .map(JdtArchitectureTest::read).reduce("", (left, right) -> left + "\n" + right);
            assertSourceBoundary(productionSource);
        }
    }

    private static void assertSourceBoundary(String productionSource) {
        assertThat(productionSource).doesNotContain("org.eclipse.jdt.internal")
                    .doesNotContain("fixtures/").doesNotContain("fixtures\\")
                    .doesNotContain("/oracle/").doesNotContain("\\oracle\\");
    }

    private static void assertNoLeakingPoms(Path root, Path adapter) throws IOException {
        var leaking = acceptedPoms(root).stream().filter(path -> !path.startsWith(adapter))
                .filter(path -> read(path).contains("org.eclipse.jdt")).toList();
        assertThat(leaking).as("JDT dependencies outside frontend-jdt").isEmpty();
    }

    private static List<Path> acceptedPoms(Path root) throws IOException {
        List<Path> result = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attrs) {
                return directory.equals(root) || insideReactor(root.relativize(directory))
                        ? FileVisitResult.CONTINUE : FileVisitResult.SKIP_SUBTREE;
            }
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (file.getFileName().toString().equals("pom.xml") && insideReactor(root.relativize(file)))
                    result.add(file);
                return FileVisitResult.CONTINUE;
            }
        });
        return List.copyOf(result);
    }

    @Test void prunedTraversalKeepsVisibleNestedPomsAndIndependentSourceGuards(@TempDir Path root)
            throws IOException {
        for (String relative : List.of("pom.xml", "visible/nested/pom.xml", ".cache/deep/pom.xml",
                "module/target/deep/pom.xml", "frontends/frontend-jdt/pom.xml")) {
            Path file = root.resolve(relative);
            Files.createDirectories(file.getParent());
            Files.writeString(file, relative.startsWith("visible") ? "neutral" : "org.eclipse.jdt");
        }
        Files.writeString(root.resolve("pom.xml"), "neutral");
        try (var old = Files.walk(root)) {
            assertThat(acceptedPoms(root)).containsExactlyInAnyOrderElementsOf(old
                    .filter(path -> path.getFileName().toString().equals("pom.xml"))
                    .filter(path -> insideReactor(root.relativize(path))).toList());
        }
        Path adapter = root.resolve("frontends/frontend-jdt");
        assertNoLeakingPoms(root, adapter);
        Files.writeString(root.resolve("visible/nested/pom.xml"), "org.eclipse.jdt");
        assertThatThrownBy(() -> assertNoLeakingPoms(root, adapter)).isInstanceOf(AssertionError.class)
                .hasMessageContaining("visible");
        for (String token : List.of("org.eclipse.jdt.internal", "fixtures/", "fixtures\\", "/oracle/", "\\oracle\\"))
            assertThatThrownBy(() -> assertSourceBoundary(token)).isInstanceOf(AssertionError.class);
    }

    /**
     * The boundary applies to modules this reactor builds. Build output and tooling caches such as
     * detached worktrees are not reactor modules, so a copy of the adapter left inside one must not
     * be reported as a dependency leak.
     */
    private static boolean insideReactor(Path path) {
        for (Path segment : path) {
            String name = segment.toString();
            if (name.startsWith(".") || "target".equals(name)) return false;
        }
        return true;
    }

    private static Path repositoryRoot() {
        Path current = Path.of("").toAbsolutePath().normalize();
        while (current != null && !Files.isRegularFile(current.resolve("mvnw.cmd"))) current = current.getParent();
        if (current == null) throw new IllegalStateException("Unable to locate repository root");
        return current;
    }

    private static String read(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to read " + path, exception);
        }
    }
}
