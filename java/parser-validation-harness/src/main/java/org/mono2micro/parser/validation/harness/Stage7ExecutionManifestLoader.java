package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.mono2micro.parser.frontend.FrontendArtifact;

/** Closed-field reader and create-once writer for sealed Stage 7 cell manifests. */
public final class Stage7ExecutionManifestLoader {
    private static final Set<String> FIELDS = Set.of("manifestVersion", "authoritySha256", "candidateLabel",
            "providerId", "frontendVersion", "descriptorHash", "candidateArtifacts", "fixtureId",
            "fixtureRoot", "variantId", "repetition", "executionId", "executionControls", "timeoutMillis",
            "scientificInputHash", "manifestHash");
    private static final Set<String> ARTIFACT_FIELDS = Set.of("coordinate", "sha256");
    private final ObjectMapper yaml = new ObjectMapper(new YAMLFactory());
    private final ObjectMapper json = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    public Stage7ExecutionManifest load(Path path) throws IOException {
        JsonNode node = yaml.readTree(Files.readAllBytes(path));
        requireObject(node, FIELDS, "execution manifest");
        var artifacts = new ArrayList<FrontendArtifact>();
        if (!node.path("candidateArtifacts").isArray())
            throw new IllegalArgumentException("candidateArtifacts must be an array");
        for (JsonNode artifact : node.path("candidateArtifacts")) {
            requireObject(artifact, ARTIFACT_FIELDS, "candidate artifact");
            artifacts.add(new FrontendArtifact(text(artifact, "coordinate"), text(artifact, "sha256")));
        }
        TreeMap<String, String> controls = new TreeMap<>();
        JsonNode controlNode = node.path("executionControls");
        if (!controlNode.isObject()) throw new IllegalArgumentException("executionControls must be an object");
        controlNode.fields().forEachRemaining(entry -> controls.put(entry.getKey(), entry.getValue().asText()));
        return new Stage7ExecutionManifest(text(node, "manifestVersion"), text(node, "authoritySha256"),
                text(node, "candidateLabel"), text(node, "providerId"), text(node, "frontendVersion"),
                text(node, "descriptorHash"), artifacts, text(node, "fixtureId"), text(node, "fixtureRoot"),
                text(node, "variantId"), node.path("repetition").asInt(), text(node, "executionId"), controls,
                node.path("timeoutMillis").asLong(), text(node, "scientificInputHash"),
                text(node, "manifestHash"));
    }

    public void writeNew(Path path, Stage7ExecutionManifest manifest) throws IOException {
        byte[] bytes = json.writerWithDefaultPrettyPrinter().writeValueAsBytes(manifest);
        Path parent = path.toAbsolutePath().normalize().getParent();
        if (parent != null) Files.createDirectories(parent);
        Files.write(path, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    private void requireObject(JsonNode node, Set<String> fields, String label) {
        if (!node.isObject()) throw new IllegalArgumentException(label + " must be an object");
        Set<String> actual = new java.util.HashSet<>();
        node.fieldNames().forEachRemaining(actual::add);
        if (!actual.equals(fields)) {
            Set<String> missing = new java.util.HashSet<>(fields);
            missing.removeAll(actual);
            Set<String> unknown = new java.util.HashSet<>(actual);
            unknown.removeAll(fields);
            throw new IllegalArgumentException(label + " fields mismatch; missing=" + missing + ", unknown=" + unknown);
        }
    }

    private String text(JsonNode node, String field) {
        String value = node.path(field).asText();
        if (value.isBlank()) throw new IllegalArgumentException(field + " is required");
        return value;
    }
}
