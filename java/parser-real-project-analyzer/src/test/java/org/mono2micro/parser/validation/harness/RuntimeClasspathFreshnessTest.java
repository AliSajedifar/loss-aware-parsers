package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Element;

/** Required membership comes from declared runtime dependencies, never from files found in lib. */
class RuntimeClasspathFreshnessTest {
    @Tag("packaged-runtime")
    @Test void everyCopiedReactorArtifactMatchesTheModuleOutputBesideIt() throws Exception {
        Path module = Path.of("").toAbsolutePath().normalize();
        Path reactor = module.getParent();
        var models = new LinkedHashMap<String, Model>();
        Element parent = pom(reactor.resolve("pom.xml"));
        String version = text(parent, "version");
        for (Element entry : children(child(parent, "modules"), "module")) {
            Path directory = reactor.resolve(entry.getTextContent().strip());
            Element model = pom(directory.resolve("pom.xml"));
            models.put(text(model, "artifactId"), new Model(directory, model));
        }
        Set<String> required = new LinkedHashSet<>();
        collect("parser-real-project-analyzer", models, required);
        required.remove("parser-real-project-analyzer");
        assertThat(required).as("declared reactor runtime closure").isNotEmpty();
        Map<String, Path> expected = new LinkedHashMap<>();
        for (String artifact : required) {
            String jar = artifact + "-" + version + ".jar";
            expected.put(jar, models.get(artifact).directory().resolve("target").resolve(jar));
        }
        Set<String> allReactorJars = new LinkedHashSet<>();
        models.keySet().forEach(id -> allReactorJars.add(id + "-" + version + ".jar"));
        verify(module.resolve("target/lib"), expected, allReactorJars);
    }

    @Test void absentMissingAndStaleRuntimeCannotPass(@TempDir Path root) throws Exception {
        Path built = Files.createDirectory(root.resolve("built"));
        Path a = Files.writeString(built.resolve("a.jar"), "alpha");
        Path b = Files.writeString(built.resolve("b.jar"), "bravo");
        Map<String, Path> expected = Map.of("a.jar", a, "b.jar", b);
        Set<String> reactor = Set.of("a.jar", "b.jar", "extra.jar");
        Path lib = root.resolve("lib");
        assertThatThrownBy(() -> verify(lib, expected, reactor)).isInstanceOf(AssertionError.class)
                .hasMessageContaining("runtime library");
        Files.createDirectory(lib);
        Files.copy(a, lib.resolve("a.jar"));
        assertThatThrownBy(() -> verify(lib, expected, reactor)).isInstanceOf(AssertionError.class)
                .hasMessageContaining("b.jar");
        Files.copy(b, lib.resolve("b.jar"));
        verify(lib, expected, reactor);
        Files.writeString(lib.resolve("b.jar"), "stale");
        assertThatThrownBy(() -> verify(lib, expected, reactor)).isInstanceOf(AssertionError.class)
                .hasMessageContaining("b.jar");
        Files.copy(b, lib.resolve("b.jar"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Files.writeString(lib.resolve("extra.jar"), "extra");
        assertThatThrownBy(() -> verify(lib, expected, reactor)).isInstanceOf(AssertionError.class)
                .hasMessageContaining("extra.jar");
    }

    private static void verify(Path lib, Map<String, Path> expected, Set<String> allReactorJars)
            throws Exception {
        assertThat(lib).as("required packaged runtime library").isDirectory();
        Set<String> observed = new LinkedHashSet<>();
        try (var files = Files.list(lib)) {
            files.filter(Files::isRegularFile).map(p -> p.getFileName().toString())
                    .filter(allReactorJars::contains).forEach(observed::add);
        }
        assertThat(observed).as("exact required reactor runtime membership")
                .containsExactlyInAnyOrderElementsOf(expected.keySet());
        for (var artifact : expected.entrySet()) {
            assertThat(artifact.getValue()).as("reactor output for %s", artifact.getKey()).isRegularFile();
            assertThat(Files.mismatch(lib.resolve(artifact.getKey()), artifact.getValue()))
                    .as("stale reactor artifact %s", artifact.getKey()).isEqualTo(-1L);
        }
    }

    private static void collect(String id, Map<String, Model> models, Set<String> required) {
        if (!required.add(id)) return;
        Model model = models.get(id);
        assertThat(model).as("declared reactor dependency %s", id).isNotNull();
        Element dependencies = child(model.xml(), "dependencies");
        if (dependencies == null) return;
        for (Element dependency : children(dependencies, "dependency")) {
            if (!text(dependency, "groupId").equals("org.mono2micro")) continue;
            String scope = text(dependency, "scope");
            if (scope.equals("test") || scope.equals("provided")) continue;
            // Fail closed if the simple current graph acquires model features needing effective-model resolution.
            assertThat(text(dependency, "optional")).as("optional reactor dependency needs graph support").isEmpty();
            assertThat(child(dependency, "exclusions")).as("reactor exclusions need graph support").isNull();
            assertThat(text(dependency, "classifier")).as("classified reactor dependency needs graph support").isEmpty();
            collect(text(dependency, "artifactId"), models, required);
        }
    }

    private static Element pom(Path path) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        return factory.newDocumentBuilder().parse(path.toFile()).getDocumentElement();
    }
    private static List<Element> children(Element parent, String name) {
        var result = new ArrayList<Element>();
        for (var node = parent.getFirstChild(); node != null; node = node.getNextSibling())
            if (node instanceof Element element && element.getTagName().equals(name)) result.add(element);
        return result;
    }
    private static Element child(Element parent, String name) {
        return children(parent, name).stream().findFirst().orElse(null);
    }
    private static String text(Element parent, String name) {
        Element element = child(parent, name);
        return element == null ? "" : element.getTextContent().strip();
    }
    private record Model(Path directory, Element xml) { }
}
