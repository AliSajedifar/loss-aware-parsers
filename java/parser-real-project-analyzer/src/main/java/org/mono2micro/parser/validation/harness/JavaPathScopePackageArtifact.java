package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.Set;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.intake.JavaPathScopeLedger;

/** Sealed package attachment for the complete Git-derived Java path universe. */
final class JavaPathScopePackageArtifact {
    static final String FILE_NAME = "java-path-scope-ledger.json";
    static final String VERSION = "java-path-scope-package-v1";
    private static final ObjectMapper JSON = new ObjectMapper(
            com.fasterxml.jackson.core.JsonFactory.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    private JavaPathScopePackageArtifact() { }

    static Published write(Path outputDirectory, String analysisId, String authoritySha256,
                           String sourceInventorySha256, String canonicalBundleSha256,
                           JavaPathScopeLedger ledger) throws Exception {
        if (ledger == null || !ledger.conserved()
                || ledger.discoveredJavaPaths() != ledger.entries().size())
            throw new IllegalArgumentException("Java path scope ledger is not conserved");
        Artifact artifact = new Artifact(VERSION, analysisId, authoritySha256,
                sourceInventorySha256, canonicalBundleSha256, ledger);
        Path file = outputDirectory.resolve(FILE_NAME);
        Files.write(file, JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(artifact),
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        Artifact observed = read(file);
        if (!artifact.equals(observed))
            throw new IllegalArgumentException("Java path scope artifact readback differs");
        return new Published(file, Hashing.sha256HexOfFile(file), ledger.ledgerSha256(),
                ledger.discoveredJavaPaths());
    }

    static Artifact read(Path file) throws Exception {
        Path path = file.toAbsolutePath().normalize();
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path))
            throw new IllegalArgumentException("Java path scope artifact is absent or linked: " + path);
        var node = JSON.readTree(Files.readAllBytes(path));
        Set<String> fields = new HashSet<>();
        node.fieldNames().forEachRemaining(fields::add);
        if (!fields.equals(Set.of("artifact_version", "analysis_id", "authority_sha256",
                "source_inventory_sha256", "canonical_bundle_sha256", "ledger")))
            throw new IllegalArgumentException("Java path scope artifact fields differ: " + fields);
        return JSON.treeToValue(node, Artifact.class);
    }

    record Artifact(String artifactVersion, String analysisId, String authoritySha256,
                    String sourceInventorySha256, String canonicalBundleSha256,
                    JavaPathScopeLedger ledger) {
        Artifact {
            require(VERSION.equals(artifactVersion), "Scope artifact version differs");
            require(text(analysisId), "Scope artifact analysis ID is absent");
            require(sha(authoritySha256), "Scope artifact authority hash is invalid");
            require(sha(sourceInventorySha256), "Scope artifact source inventory hash is invalid");
            require(sha(canonicalBundleSha256), "Scope artifact canonical bundle hash is invalid");
            require(ledger != null && ledger.conserved(), "Scope artifact ledger is not conserved");
        }
    }

    record Published(Path path, String artifactSha256, String ledgerSha256,
                     long discoveredJavaPaths) { }

    private static boolean text(String value) { return value != null && !value.isBlank(); }
    private static boolean sha(String value) { return value != null && value.matches("[0-9a-f]{64}"); }
    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }
}
