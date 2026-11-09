package org.mono2micro.parser.validation.harness;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;

class ArchitectureBoundaryTest {
    @Test void coreModulesDoNotDependOnFrontendSpiOrVendorImplementations() {
        var classes = new ClassFileImporter().importPackages("org.mono2micro.parser");
        coreBoundary().check(classes);
    }

    private static com.tngtech.archunit.lang.ArchRule coreBoundary() {
        return noClasses().that().resideInAnyPackage(
                        "org.mono2micro.parser.contract..",
                        "org.mono2micro.parser.source..",
                        "org.mono2micro.parser.diagnostics..",
                        "org.mono2micro.parser.coverage..",
                        "org.mono2micro.parser.scope..",
                        "org.mono2micro.parser.repository..",
                        "org.mono2micro.parser.project..",
                        "org.mono2micro.parser.identity..",
                        "org.mono2micro.parser.schema..",
                        "org.mono2micro.parser.representation..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "org.mono2micro.parser.frontend..", "com.github.javaparser..", "org.eclipse.jdt..",
                        "spoon..", "org.openrewrite..", "com.sun.tools.javac..");
    }
    @Test void strongerRuleRejectsNestedRepresentationVendorAndSpiDependencies(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        for (String destination : java.util.List.of("org.eclipse.jdt.fake", "org.mono2micro.parser.frontend.fake")) {
            java.nio.file.Path target = root.resolve(destination.replace('.', '/')).resolve("Target.java");
            java.nio.file.Files.createDirectories(target.getParent());
            java.nio.file.Files.writeString(target, "package " + destination + "; public class Target {}");
            java.nio.file.Path source = root.resolve("Probe.java");
            java.nio.file.Files.writeString(source, "package org.mono2micro.parser.representation.nested; "
                    + "public class Probe { " + destination + ".Target value; }");
            org.assertj.core.api.Assertions.assertThat(javax.tools.ToolProvider.getSystemJavaCompiler()
                    .run(null, null, null, "-classpath", root.toString(), "-d", root.toString(), target.toString(), source.toString())).isZero();
            var imported = new ClassFileImporter().importPath(root);
            org.assertj.core.api.Assertions.assertThat(coreBoundary().evaluate(imported).hasViolation()).isTrue();
        }
        java.nio.file.Path source = root.resolve("Probe.java");
        java.nio.file.Files.writeString(source, "package org.mono2micro.parser.representation.nested; "
                + "public class Probe { String value; }");
        org.assertj.core.api.Assertions.assertThat(javax.tools.ToolProvider.getSystemJavaCompiler()
                .run(null, null, null, "-classpath", root.toString(), "-d", root.toString(), source.toString())).isZero();
        coreBoundary().check(new ClassFileImporter().importPath(root));
    }
}
