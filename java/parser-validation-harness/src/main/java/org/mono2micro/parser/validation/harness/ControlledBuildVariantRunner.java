package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;
import javax.xml.parsers.DocumentBuilderFactory;

/** Executes B04's controlled build/configuration paths without providing scientific expected facts. */
public final class ControlledBuildVariantRunner {
    private final ObjectMapper yaml = new ObjectMapper(new YAMLFactory());

    public TechnicalBuildResult run(Path fixtureRoot, String variantId) throws IOException {
        Path root = fixtureRoot.toAbsolutePath().normalize();
        JsonNode fixture = read(root.resolve("fixture.yaml"));
        if (!contains(fixture.path("required_variants"), variantId))
            throw new IllegalArgumentException("Unknown required variant: " + variantId);
        JsonNode variant = read(root.resolve("variants").resolve(variantId + ".yaml"));
        validateFields(variant, Set.of("variant_version", "id", "descriptor", "discovery", "build_model",
                "source_discovery_must_continue", "project_model_origin", "build_execution_attempted",
                "build_execution", "manual_model", "resolution_environment"));
        if (!variantId.equals(text(variant, "id"))) throw new IllegalArgumentException("Variant id mismatch");
        Path descriptor = safeResolve(root, text(variant, "descriptor"));
        boolean discovered = Files.isRegularFile(descriptor);
        boolean modelReconstructed = discovered && validMavenDescriptor(descriptor);
        if (!discovered) return new TechnicalBuildResult(false, false, false, false, false, List.of("DESCRIPTOR_MISSING"));

        if (!variant.path("manual_model").isMissingNode()) {
            JsonNode manual = variant.path("manual_model");
            validateFields(manual, Set.of("language_level", "source_roots"));
            boolean rootsExist = true;
            for (JsonNode value : manual.path("source_roots")) rootsExist &= Files.isDirectory(safeResolve(root, value.asText()));
            return new TechnicalBuildResult(true, rootsExist, false, false, rootsExist,
                    rootsExist ? List.of("MANUAL_MODEL_APPLIED") : List.of("MANUAL_MODEL_ROOT_MISSING"));
        }

        JsonNode execution = variant.path("build_execution");
        validateFields(execution, Set.of("kind", "source", "release"));
        if (!"JAVAC_CONFIGURATION_PROBE".equals(text(execution, "kind")))
            throw new IllegalArgumentException("Unsupported controlled build probe");
        Path source = safeResolve(root, text(execution, "source"));
        if (!Files.isRegularFile(source))
            return new TechnicalBuildResult(true, modelReconstructed, true, false, false, List.of("SOURCE_MISSING"));
        return compile(modelReconstructed, source, text(execution, "release"));
    }

    private TechnicalBuildResult compile(boolean modelReconstructed, Path source, String release) throws IOException {
        var compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) throw new IllegalStateException("A JDK compiler is required for the B04 probe");
        Path output = Files.createTempDirectory("m2m-b04-build-");
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        boolean success;
        try (var manager = compiler.getStandardFileManager(diagnostics, java.util.Locale.ROOT,
                java.nio.charset.StandardCharsets.UTF_8)) {
            var units = manager.getJavaFileObjects(source.toFile());
            success = compiler.getTask(null, manager, diagnostics,
                    List.of("-proc:none", "--release", release, "-d", output.toString()), null, units).call();
        } catch (IllegalArgumentException configurationFailure) {
            success = false;
            diagnostics = null;
        } finally {
            deleteTemporaryTree(output);
        }
        List<String> codes = new ArrayList<>();
        if (diagnostics != null) diagnostics.getDiagnostics().forEach(value -> codes.add(value.getCode()));
        if (!success && codes.isEmpty()) codes.add("INVALID_COMPILER_CONFIGURATION");
        return new TechnicalBuildResult(true, modelReconstructed, true, success, true, codes);
    }

    private boolean validMavenDescriptor(Path descriptor) {
        try {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            var document = factory.newDocumentBuilder().parse(descriptor.toFile());
            return "project".equals(document.getDocumentElement().getLocalName())
                    || "project".equals(document.getDocumentElement().getNodeName());
        } catch (Exception exception) {
            return false;
        }
    }

    private void deleteTemporaryTree(Path output) throws IOException {
        Path checked = output.toAbsolutePath().normalize();
        if (!checked.getFileName().toString().startsWith("m2m-b04-build-"))
            throw new IllegalStateException("Refusing to remove unexpected build output path");
        try (var paths = Files.walk(checked)) {
            for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        }
    }

    private void validateFields(JsonNode node, Set<String> allowed) {
        if (!node.isObject()) throw new IllegalArgumentException("Variant section must be an object");
        node.fieldNames().forEachRemaining(field -> {
            if (!allowed.contains(field)) throw new IllegalArgumentException("Unknown variant field: " + field);
        });
    }

    private JsonNode read(Path path) throws IOException {
        if (!Files.isRegularFile(path)) throw new IllegalArgumentException("Missing controlled input: " + path);
        return yaml.readTree(Files.readAllBytes(path));
    }

    private Path safeResolve(Path root, String relative) {
        Path value = root.resolve(relative).normalize();
        if (!value.startsWith(root)) throw new IllegalArgumentException("Path escapes fixture root");
        return value;
    }

    private boolean contains(JsonNode array, String value) {
        for (JsonNode item : array) if (value.equals(item.asText())) return true;
        return false;
    }

    private String text(JsonNode node, String name) {
        String value = node.path(name).asText();
        if (value.isBlank()) throw new IllegalArgumentException(name + " is required");
        return value;
    }

    public record TechnicalBuildResult(boolean discoveryComplete, boolean buildModelComplete,
                                       boolean buildExecutionAttempted, boolean buildExecutionSucceeded,
                                       boolean semanticFallbackAvailable, List<String> evidenceCodes) {
        public TechnicalBuildResult { evidenceCodes = List.copyOf(evidenceCodes); }
    }
}
