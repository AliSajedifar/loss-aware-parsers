package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.frontend.DeclarationKind;

class JdtProjectIsolationTest {
    @Test void platformSymbolsMatchEveryLanguageLevelInTheValidatedProfile() {
        var provider = new JdtFrontendProvider();
        List<Integer> levels = List.of(8, 11, 15, 17, 21);
        var reactor = JdtTestSupport.build("unit:validated-profile-releases", ".",
                levels.stream().map(level -> "java" + level + "/src/main/java").toList(),
                List.of());
        String source = "package sample; class Use { void run() { "
                + "\"\".isBlank(); \"%s\".formatted(\"x\"); "
                + "java.util.random.RandomGenerator.getDefault(); "
                + "Thread.startVirtualThread(() -> {}); } }";
        List<org.mono2micro.parser.frontend.ParseRequest> requests = levels.stream()
                .map(level -> JdtTestSupport.source(reactor, "file:java" + level, source))
                .toList();
        Map<String, String> ownership = new java.util.TreeMap<>();
        Map<String, List<String>> dependencies = new java.util.TreeMap<>();
        Map<String, List<String>> classpaths = new java.util.TreeMap<>();
        Map<String, Integer> languageLevels = new java.util.TreeMap<>();
        for (int index = 0; index < levels.size(); index++) {
            String module = "module:java" + levels.get(index);
            ownership.put(requests.get(index).source().fileId(), module);
            dependencies.put(module, List.of());
            classpaths.put(module, List.of());
            languageLevels.put(module, levels.get(index));
        }
        var context = JdtTestSupport.context(provider, List.of(reactor), requests, Set.of(),
                "DECLARED_TARGETS", List.of(), ownership, dependencies, classpaths,
                languageLevels, Map.of());

        try (var session = provider.open(context)) {
            assertAvailability(session, requests.get(0), Map.of(
                    "isBlank", false, "formatted", false,
                    "getDefault", false, "startVirtualThread", false));
            assertAvailability(session, requests.get(1), Map.of(
                    "isBlank", true, "formatted", false,
                    "getDefault", false, "startVirtualThread", false));
            assertAvailability(session, requests.get(2), Map.of(
                    "isBlank", true, "formatted", true,
                    "getDefault", false, "startVirtualThread", false));
            assertAvailability(session, requests.get(3), Map.of(
                    "isBlank", true, "formatted", true,
                    "getDefault", true, "startVirtualThread", false));
            assertAvailability(session, requests.get(4), Map.of(
                    "isBlank", true, "formatted", true,
                    "getDefault", true, "startVirtualThread", true));
        }
    }

    @Test void platformSymbolsFollowTheExactSemanticModuleLanguageLevel() {
        var provider = new JdtFrontendProvider();
        var reactor = JdtTestSupport.build("unit:mixed-release", ".",
                List.of("legacy/src/main/java", "modern/src/main/java"), List.of());
        String source = "package sample; class Use { Object run() { boolean blank = \"\".isBlank(); "
                + "return java.net.http.HttpClient.newHttpClient(); } }";
        var legacy = JdtTestSupport.source(reactor, "file:legacy-release", source);
        var modern = JdtTestSupport.source(reactor, "file:modern-release", source);
        Map<String, String> ownership = Map.of(
                legacy.source().fileId(), "module:legacy",
                modern.source().fileId(), "module:modern");
        Map<String, List<String>> dependencies = Map.of(
                "module:legacy", List.of(), "module:modern", List.of());
        Map<String, List<String>> classpaths = Map.of(
                "module:legacy", List.of(), "module:modern", List.of());
        var context = JdtTestSupport.context(provider, List.of(reactor), List.of(legacy, modern), Set.of(),
                "DECLARED_TARGETS", List.of(), ownership, dependencies, classpaths,
                Map.of("module:legacy", 8, "module:modern", 17), Map.of());

        try (var session = provider.open(context)) {
            assertThat(resolution(JdtTestSupport.parse(session, legacy), "newHttpClient").status())
                    .isIn(ResolutionStatus.UNRESOLVED, ResolutionStatus.RECOVERED_PARTIAL);
            assertThat(resolution(JdtTestSupport.parse(session, legacy), "isBlank").status())
                    .isIn(ResolutionStatus.UNRESOLVED, ResolutionStatus.RECOVERED_PARTIAL);
            assertThat(resolution(JdtTestSupport.parse(session, modern), "newHttpClient").status())
                    .isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL);
            assertThat(resolution(JdtTestSupport.parse(session, modern), "isBlank").status())
                    .isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL);
        }
    }

    @Test void externalSymbolIdentityUsesTheSealedArtifactCoordinateAndHash() throws Exception {
        Path temporary = Path.of("target", "external-origin-fixture-" + System.nanoTime());
        Files.createDirectories(temporary);
        Path alphaJar = externalJar(temporary, "alpha", "alpha");
        Path betaJar = externalJar(temporary, "beta", "beta");
        String alphaOrigin = "example:alpha:1.0@sha256:" + "a".repeat(64);
        String betaOrigin = "example:beta:1.0@sha256:" + "b".repeat(64);
        var provider = new JdtFrontendProvider();
        var reactor = JdtTestSupport.build("unit:artifact-origins", ".",
                List.of("alpha/src/main/java", "beta/src/main/java"), List.of());
        String source = "package sample; class Use { String run() { "
                + "return new collision.External().origin(); } }";
        var alpha = JdtTestSupport.source(reactor, "file:alpha-origin", source);
        var beta = JdtTestSupport.source(reactor, "file:beta-origin", source);
        Map<String, String> ownership = Map.of(
                alpha.source().fileId(), "module:alpha",
                beta.source().fileId(), "module:beta");
        Map<String, List<String>> dependencies = Map.of(
                "module:alpha", List.of(), "module:beta", List.of());
        Map<String, List<String>> classpaths = Map.of(
                "module:alpha", List.of(alphaJar.toString()),
                "module:beta", List.of(betaJar.toString()));
        var context = JdtTestSupport.context(provider, List.of(reactor), List.of(alpha, beta), Set.of(),
                "DECLARED_TARGETS", List.of(), ownership, dependencies, classpaths,
                Map.of("module:alpha", 17, "module:beta", 17),
                Map.of(alphaJar.toString(), alphaOrigin, betaJar.toString(), betaOrigin));

        try (var session = provider.open(context)) {
            var alphaTarget = (SymbolReference.External) resolution(
                    JdtTestSupport.parse(session, alpha), "origin").target();
            var betaTarget = (SymbolReference.External) resolution(
                    JdtTestSupport.parse(session, beta), "origin").target();
            assertThat(alphaTarget.origin()).isEqualTo(alphaOrigin);
            assertThat(betaTarget.origin()).isEqualTo(betaOrigin);
            assertThat(alphaTarget.externalId()).isNotEqualTo(betaTarget.externalId());
        }
    }

    @Test void mavenReactorScopesSourcesDependenciesAndExternalClasspaths() throws Exception {
        Path temporary = Path.of("target", "maven-isolation-fixture-" + System.nanoTime());
        Files.createDirectories(temporary);
        Path externalJar = externalJar(temporary);
        var provider = new JdtFrontendProvider();
        var reactor = JdtTestSupport.build("unit:maven-reactor", ".",
                List.of("module-a/src/main/java", "module-b/src/main/java",
                        "module-c/src/main/java"), List.of());
        var eventA = mavenFixtureSource(reactor, "file:maven-event-a",
                "module-a/src/main/java/collision/Event.java");
        var ownConsumer = mavenFixtureSource(reactor, "file:maven-own-consumer",
                "module-a/src/main/java/collision/OwnConsumer.java");
        var eventB = mavenFixtureSource(reactor, "file:maven-event-b",
                "module-b/src/main/java/collision/Event.java");
        var siblingConsumer = mavenFixtureSource(reactor, "file:maven-sibling-consumer",
                "module-b/src/main/java/collision/SiblingConsumer.java");
        var dependencyConsumer = mavenFixtureSource(reactor, "file:maven-dependency-consumer",
                "module-c/src/main/java/collision/DependencyConsumer.java");
        Map<String, String> ownership = Map.of(
                eventA.source().fileId(), "module:a",
                ownConsumer.source().fileId(), "module:a",
                eventB.source().fileId(), "module:b",
                siblingConsumer.source().fileId(), "module:b",
                dependencyConsumer.source().fileId(), "module:c");
        Map<String, List<String>> dependencies = Map.of(
                "module:a", List.of(), "module:b", List.of(),
                "module:c", List.of("module:a", "module:b"));
        Map<String, List<String>> classpaths = Map.of(
                "module:a", List.of(externalJar.toString()),
                "module:b", List.of(), "module:c", List.of());
        // The artifact is admissible only under its exact content-addressed identity. A classpath
        // entry with no sealed origin is not attribution evidence and must not become external.
        String externalOrigin = "artifact:" + externalJar.getFileName() + "@sha256:"
                + org.mono2micro.parser.contract.Hashing.sha256HexOfFile(externalJar);
        var context = JdtTestSupport.context(provider, List.of(reactor),
                List.of(eventA, ownConsumer, eventB, siblingConsumer, dependencyConsumer), Set.of(),
                "DECLARED_TARGETS", List.of(), ownership, dependencies, classpaths,
                Map.of("module:a", 21, "module:b", 21, "module:c", 21),
                Map.of(externalJar.toAbsolutePath().normalize().toString(), externalOrigin));

        try (var session = provider.open(context)) {
            var own = JdtTestSupport.parse(session, ownConsumer);
            assertThat(resolution(own, "Event").descriptor())
                    .isEqualTo("collision.Event.<init>(String,String,String)");
            assertThat(resolution(own, "value1").descriptor())
                    .isEqualTo("collision.Event.value1()");
            assertThat(resolution(own, "hit").status())
                    .isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL);
            assertThat(resolution(own, "hit").target())
                    .isInstanceOfSatisfying(SymbolReference.External.class, target ->
                            assertThat(target.origin()).isEqualTo(externalOrigin));

            var sibling = JdtTestSupport.parse(session, siblingConsumer);
            assertThat(resolution(sibling, "hit").status())
                    .isIn(ResolutionStatus.UNRESOLVED, ResolutionStatus.RECOVERED_PARTIAL);

            var dependency = JdtTestSupport.parse(session, dependencyConsumer);
            assertThat(resolution(dependency, "Event").status())
                    .isEqualTo(ResolutionStatus.AMBIGUOUS);
            assertThat(resolution(dependency, "Event").target()).isNull();
        }
    }

    @Test void gradleReactorUsesCanonicalModuleVisibilityForDuplicateQualifiedTypes()
            throws Exception {
        var provider = new JdtFrontendProvider();
        var reactor = JdtTestSupport.build("unit:gradle-reactor", ".",
                List.of("module-a/src/main/java", "module-b/src/main/java",
                        "ambiguous-consumer/src/main/java"), List.of());
        var eventA = fixtureSource(reactor, "file:event-a",
                "module-a/src/main/java/collision/Event.java");
        var consumerA = fixtureSource(reactor, "file:consumer-a",
                "module-a/src/main/java/collision/Consumer.java");
        var eventB = fixtureSource(reactor, "file:event-b",
                "module-b/src/main/java/collision/Event.java");
        var ambiguousConsumer = fixtureSource(reactor, "file:ambiguous-consumer",
                "ambiguous-consumer/src/main/java/collision/AmbiguousConsumer.java");
        Map<String, String> ownership = Map.of(
                eventA.source().fileId(), "module:a",
                consumerA.source().fileId(), "module:a",
                eventB.source().fileId(), "module:b",
                ambiguousConsumer.source().fileId(), "module:consumer");
        Map<String, List<String>> dependencies = Map.of(
                "module:a", List.of(), "module:b", List.of(),
                "module:consumer", List.of("module:a", "module:b"));
        var context = JdtTestSupport.context(provider, List.of(reactor),
                List.of(eventA, consumerA, eventB, ambiguousConsumer), Set.of(),
                "DECLARED_TARGETS", List.of(), ownership, dependencies);

        try (var session = provider.open(context)) {
            var local = JdtTestSupport.parse(session, consumerA);
            var constructor = resolution(local, "Event");
            var accessor = resolution(local, "value1");
            var jdkCall = resolution(local, "nanoTime");
            var libraryCall = resolution(local, "trim");

            assertThat(constructor.descriptor())
                    .isEqualTo("collision.Event.<init>(String,String,String)")
                    .isNotEqualTo("collision.Event.<init>(java.lang.String)");
            assertThat(constructor.status()).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL);
            assertThat(constructor.target()).isInstanceOf(
                    org.mono2micro.parser.contract.resolution.SymbolReference.External.class);
            assertThat(((org.mono2micro.parser.contract.resolution.SymbolReference.External)
                    constructor.target()).descriptor())
                    .isEqualTo("collision.Event.<init>(String,String,String)");
            assertThat(constructor.declaringTypeReference()).isInstanceOf(
                    org.mono2micro.parser.contract.resolution.SymbolReference.External.class);
            assertThat(accessor.status()).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL);
            assertThat(accessor.target()).isInstanceOf(
                    org.mono2micro.parser.contract.resolution.SymbolReference.External.class);
            assertThat(accessor.declaringTypeReference()).isInstanceOf(
                    org.mono2micro.parser.contract.resolution.SymbolReference.External.class);
            assertThat(accessor.descriptor()).isEqualTo("collision.Event.value1()");
            assertThat(jdkCall.status()).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL);
            assertThat(libraryCall.status()).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL);
            assertThat(local.unit().diagnostics()).noneSatisfy(diagnostic ->
                    assertThat(diagnostic.code()).isEqualTo(
                            org.mono2micro.parser.diagnostics.DiagnosticCode.SYMBOL_UNRESOLVED));
            var construction = local.unit().javaStaticSemantics().structuralRelations().stream()
                    .filter(value -> "CONSTRUCTS_TYPE".equals(value.kind())
                            && "Event".equals(value.requestedTarget()))
                    .findFirst().orElseThrow();
            assertThat(construction.targetResolution().status())
                    .isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL);
            assertThat(construction.targetResolution().target())
                    .isInstanceOfSatisfying(SymbolReference.External.class, target -> {
                        assertThat(target.descriptor()).isEqualTo("collision.Event");
                        assertThat(target.externalId()).matches("external:[0-9a-f]{64}");
                        assertThat(target.origin())
                                .matches("jdt-source-binding@sha256:[0-9a-f]{64}");
                    });
            assertThat(construction.targetResolution().diagnosticIds()).isEmpty();

            var ambiguous = JdtTestSupport.parse(session, ambiguousConsumer);
            var ambiguousConstructor = resolution(ambiguous, "Event");
            assertThat(ambiguousConstructor.status()).isEqualTo(ResolutionStatus.AMBIGUOUS);
            assertThat(ambiguousConstructor.target()).isNull();
        }
    }

    @Test void duplicateFqnsRemainScopedToTheirBuildUnits() {
        var provider = new JdtFrontendProvider();
        var lib = JdtTestSupport.build("unit:lib", "modules/lib",
                List.of("modules/lib/src/main/java"), List.of());
        var alt = JdtTestSupport.build("unit:alt", "modules/alt",
                List.of("modules/alt/src/main/java"), List.of());
        var libSource = JdtTestSupport.source(lib, "file:lib-shared",
                "package dup; class Shared { String owner() { return \"lib\"; } } "
                        + "class LibUse { String run() { return new Shared().owner(); } }");
        var altSource = JdtTestSupport.source(alt, "file:alt-shared",
                "package dup; class Shared { String owner() { return \"alt\"; } } "
                        + "class AltUse { String run() { return new Shared().owner(); } }");
        var context = JdtTestSupport.context(provider, List.of(lib, alt), List.of(libSource, altSource),
                Set.of(), "DECLARED_TARGETS", List.of());

        try (var session = provider.open(context)) {
            var libObservation = JdtTestSupport.parse(session, libSource);
            var altObservation = JdtTestSupport.parse(session, altSource);
            assertThat(libObservation.unit().declarations()).filteredOn(value ->
                    value.kind() == DeclarationKind.CLASS && value.simpleName().equals("Shared")).hasSize(1);
            assertThat(altObservation.unit().declarations()).filteredOn(value ->
                    value.kind() == DeclarationKind.CLASS && value.simpleName().equals("Shared")).hasSize(1);
            assertThat(libObservation.resolutions().values()).allSatisfy(value ->
                    assertThat(value.status()).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL));
            assertThat(altObservation.resolutions().values()).allSatisfy(value ->
                    assertThat(value.status()).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL));
            assertThat(libObservation.resolutions().values()).allSatisfy(value ->
                    assertThat(value.target()).isInstanceOfSatisfying(
                            SymbolReference.External.class, target -> {
                                assertThat(target.origin())
                                        .matches("jdt-source-binding@sha256:[0-9a-f]{64}");
                                assertThat(libObservation.unit().localReferenceDeclarationTokens())
                                        .containsKey(target.externalId());
                            }));
            assertThat(altObservation.resolutions().values()).allSatisfy(value ->
                    assertThat(value.target()).isInstanceOfSatisfying(
                            SymbolReference.External.class, target -> {
                                assertThat(target.origin())
                                        .matches("jdt-source-binding@sha256:[0-9a-f]{64}");
                                assertThat(altObservation.unit().localReferenceDeclarationTokens())
                                        .containsKey(target.externalId());
                            }));
        }
    }

    @Test void dependencyEdgesExposeOnlyDeclaredBuildUnits() {
        var provider = new JdtFrontendProvider();
        var library = JdtTestSupport.build("unit:library", "modules/library",
                List.of("modules/library/src/main/java"), List.of());
        var unrelated = JdtTestSupport.build("unit:unrelated", "modules/unrelated",
                List.of("modules/unrelated/src/main/java"), List.of());
        var app = JdtTestSupport.build("unit:app", "modules/app",
                List.of("modules/app/src/main/java"), List.of("unit:app->unit:library"));
        var librarySource = JdtTestSupport.source(library, "file:library",
                "package api; public class Target { public static void hit() {} }");
        var unrelatedSource = JdtTestSupport.source(unrelated, "file:unrelated",
                "package hidden; public class Hidden { public static void hit() {} }");
        var appSource = JdtTestSupport.source(app, "file:app",
                "package app; class Use { void run() { api.Target.hit(); hidden.Hidden.hit(); } }");
        var context = JdtTestSupport.context(provider, List.of(library, unrelated, app),
                List.of(librarySource, unrelatedSource, appSource), Set.of("unit:app->unit:library"),
                "DECLARED_TARGETS", List.of());

        try (var session = provider.open(context)) {
            var observation = JdtTestSupport.parse(session, appSource);
            assertThat(observation.unit().invocations()).anySatisfy(invocation -> {
                if (invocation.lexicalDescriptor().contains("api.Target.hit"))
                    assertThat(observation.resolutions().get(invocation.token()).status())
                            .isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL);
            });
            assertThat(observation.unit().invocations()).anySatisfy(invocation -> {
                if (invocation.lexicalDescriptor().contains("hidden.Hidden.hit"))
                    assertThat(observation.resolutions().get(invocation.token()).status())
                            .isIn(ResolutionStatus.UNRESOLVED, ResolutionStatus.RECOVERED_PARTIAL);
            });
        }
    }

    @Test void visibleCrossUnitBindingRetainsExternalEvidenceUntilRunLevelLocalization() {
        var provider = new JdtFrontendProvider();
        var library = JdtTestSupport.build("unit:signature-library", "modules/signature-library",
                List.of("modules/signature-library/src/main/java"), List.of());
        var app = JdtTestSupport.build("unit:signature-app", "modules/signature-app",
                List.of("modules/signature-app/src/main/java"),
                List.of("unit:signature-app->unit:signature-library"));
        var librarySource = JdtTestSupport.source(library, "file:signature-library",
                "package api; import java.util.List; public class Target { "
                        + "public void accept(List<String> values) {} }");
        var appSource = JdtTestSupport.source(app, "file:signature-app",
                "package app; class Use { void run(api.Target target, java.util.List<String> values) { "
                        + "target.accept(values); } }");
        var context = JdtTestSupport.context(provider, List.of(library, app),
                List.of(appSource, librarySource), Set.of("unit:signature-app->unit:signature-library"),
                "DECLARED_TARGETS", List.of());

        try (var session = provider.open(context)) {
            var observation = JdtTestSupport.parse(session, appSource);
            var invocation = observation.unit().invocations().stream()
                    .filter(value -> value.lexicalName().equals("accept")).findFirst().orElseThrow();
            var resolution = observation.resolutions().get(invocation.token());

            assertThat(resolution.status()).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL);
            assertThat(resolution.descriptor()).isEqualTo("api.Target.accept(List<String>)");
            assertThat(((org.mono2micro.parser.contract.resolution.SymbolReference.External) resolution.target())
                    .descriptor()).isEqualTo("api.Target.accept(List<String>)");
        }
    }

    private org.mono2micro.parser.frontend.ParseRequest fixtureSource(
            org.mono2micro.parser.project.BuildUnit build, String fileId, String path)
            throws IOException {
        try (var input = getClass().getResourceAsStream("/gradle-semantic-isolation/" + path)) {
            if (input == null) throw new IOException("Missing Gradle isolation fixture: " + path);
            return JdtTestSupport.source(build, fileId,
                    new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private org.mono2micro.parser.frontend.ParseRequest mavenFixtureSource(
            org.mono2micro.parser.project.BuildUnit build, String fileId, String path)
            throws IOException {
        try (var input = getClass().getResourceAsStream("/maven-semantic-isolation/" + path)) {
            if (input == null) throw new IOException("Missing Maven isolation fixture: " + path);
            return JdtTestSupport.source(build, fileId,
                    new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static Path externalJar(Path temporary) throws Exception {
        Path source = temporary.resolve("external/only/Available.java");
        Path classes = temporary.resolve("classes");
        Files.createDirectories(source.getParent());
        Files.createDirectories(classes);
        Files.writeString(source,
                "package external.only; public final class Available { "
                        + "public static void hit() { } }", StandardCharsets.UTF_8);
        var compiler = ToolProvider.getSystemJavaCompiler();
        assertThat(compiler).isNotNull();
        assertThat(compiler.run(null, null, null, "-d", classes.toString(), source.toString()))
                .isZero();
        Path jar = temporary.resolve("module-a-only.jar");
        try (var output = new JarOutputStream(Files.newOutputStream(jar));
             var files = Files.walk(classes)) {
            for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                String entry = classes.relativize(file).toString().replace('\\', '/');
                output.putNextEntry(new JarEntry(entry));
                Files.copy(file, output);
                output.closeEntry();
            }
        }
        return jar;
    }

    private static Path externalJar(Path temporary, String artifact, String value) throws Exception {
        Path source = temporary.resolve(artifact + "/source/collision/External.java");
        Path classes = temporary.resolve(artifact + "/classes");
        Files.createDirectories(source.getParent());
        Files.createDirectories(classes);
        Files.writeString(source,
                "package collision; public final class External { public String origin() { return \""
                        + value + "\"; } }", StandardCharsets.UTF_8);
        var compiler = ToolProvider.getSystemJavaCompiler();
        assertThat(compiler).isNotNull();
        assertThat(compiler.run(null, null, null, "-d", classes.toString(), source.toString()))
                .isZero();
        Path jar = temporary.resolve(artifact + ".jar");
        try (var output = new JarOutputStream(Files.newOutputStream(jar));
             var files = Files.walk(classes)) {
            for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                String entry = classes.relativize(file).toString().replace('\\', '/');
                output.putNextEntry(new JarEntry(entry));
                Files.copy(file, output);
                output.closeEntry();
            }
        }
        return jar;
    }

    private org.mono2micro.parser.contract.resolution.ResolutionResult<
            org.mono2micro.parser.contract.resolution.SymbolReference> resolution(
            JdtTestSupport.Observation observation, String lexicalName) {
        var invocation = observation.unit().invocations().stream()
                .filter(value -> value.lexicalName().equals(lexicalName)).findFirst().orElseThrow();
        return observation.resolutions().get(invocation.token());
    }

    private void assertAvailability(
            org.mono2micro.parser.frontend.ParserFrontendSession session,
            org.mono2micro.parser.frontend.ParseRequest request,
            Map<String, Boolean> expected) {
        var observation = JdtTestSupport.parse(session, request);
        expected.forEach((name, available) -> {
            ResolutionStatus status = resolution(observation, name).status();
            if (available) {
                assertThat(status).as(name).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL);
            } else {
                assertThat(status).as(name)
                        .isIn(ResolutionStatus.UNRESOLVED, ResolutionStatus.RECOVERED_PARTIAL);
            }
        });
    }
}
