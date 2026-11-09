package org.mono2micro.parser.validation;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.representation.JavaStaticSemanticsExtension;

/** Loads and verifies the immutable Java extension schema-contract identities. */
public final class JavaStaticSemanticsSchemaContract {
    public static final String PAYLOAD_VERSION = "java-static-semantics-extension-v1";
    public static final String HISTORICAL_RELATIVE_PATH =
            "docs/research/java-static-semantics-extension-v1.schema.json";
    public static final String FINAL_RELATIVE_PATH =
            "docs/research/java-static-semantics-extension-v1-schema-r2.json";
    public static final String HISTORICAL_CONTRACT_ID =
            "urn:mono2micro:java-static-semantics-extension:v1";
    public static final String FINAL_CONTRACT_ID =
            "urn:mono2micro:java-static-semantics-extension:v1:schema-r2";
    public static final String HISTORICAL_CLASSIFICATION =
            "HISTORICAL_REJECTED_SCHEMA_CONTRACT";
    public static final String FINAL_CLASSIFICATION = "FINAL_SCHEMA_CONTRACT";
    public static final String HISTORICAL_SHA256 =
            "c08166219980236da8fd9deff3eca1710be91721b9d5f7a67e87626653364428";
    public static final String FINAL_SHA256 =
            "b00144bd88afe8b7951862f64b37e71570b15685df21e14e02873c1870ba84ed";
    public static final String FINAL_RESOURCE =
            "/META-INF/mono2micro/contracts/java-static-semantics-extension-v1-schema-r2.json";

    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());

    private JavaStaticSemanticsSchemaContract() { }

    public static LoadedContract loadFinal(Path repositoryRoot, String expectedSha256) {
        return load(repositoryRoot, FINAL_RELATIVE_PATH, expectedSha256,
                FINAL_CONTRACT_ID, FINAL_CLASSIFICATION, true);
    }

    public static LoadedContract loadHistorical(Path repositoryRoot) {
        return load(repositoryRoot, HISTORICAL_RELATIVE_PATH, HISTORICAL_SHA256,
                HISTORICAL_CONTRACT_ID, HISTORICAL_CLASSIFICATION, false);
    }

    /** Loads the exact corrected contract embedded in a publication-capable runtime. */
    public static LoadedContract loadBundledFinal() {
        try (InputStream input = JavaStaticSemanticsSchemaContract.class
                .getResourceAsStream(FINAL_RESOURCE)) {
            if (input == null)
                throw invalid("Bundled final Java extension schema is absent");
            return validate(input.readAllBytes(),
                    Path.of(FINAL_RESOURCE.substring(1)), FINAL_RELATIVE_PATH, FINAL_SHA256,
                    FINAL_CONTRACT_ID, FINAL_CLASSIFICATION, true);
        } catch (IllegalArgumentException failure) {
            throw failure;
        } catch (Exception failure) {
            throw invalid("Bundled final Java extension schema could not be loaded: "
                    + failure.getMessage(), failure);
        }
    }

    /** Additive type-parameter contract; the historical r2 contract and loader remain immutable. */
    public static LoadedContract loadBundledTypeParameters() {
        String resource = "/META-INF/mono2micro/contracts/java-static-semantics-extension-v1-schema-r3.json";
        try (InputStream input = JavaStaticSemanticsSchemaContract.class.getResourceAsStream(resource)) {
            if (input == null) throw invalid("Bundled type-parameter schema is absent");
            return validate(input.readAllBytes(), Path.of(resource.substring(1)),
                    "docs/research/java-static-semantics-extension-v1-schema-r3.json",
                    "008d24b2f123491d204650e24f507c296b2f72b4c40b17e8ce2edc39c80a5757", "urn:mono2micro:java-static-semantics-extension:v1:schema-r3",
                    "SOURCE_LOCAL_TYPE_PARAMETER_SCHEMA_CONTRACT", true);
        } catch (Exception failure) { throw invalid("Type-parameter schema could not be loaded", failure); }
    }

    private static LoadedContract load(
            Path repositoryRoot, String relativePath, String expectedSha256,
            String expectedContractId, String classification, boolean finalContract) {
        try {
            if (expectedSha256 == null || !expectedSha256.matches("[0-9a-f]{64}")) {
                throw invalid("Expected Java extension schema SHA-256 is required");
            }
            Path root = repositoryRoot.toAbsolutePath().normalize();
            Path path = root.resolve(relativePath.replace('/', java.io.File.separatorChar))
                    .toAbsolutePath().normalize();
            if (!path.startsWith(root)
                    || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(path)) {
                throw invalid("Java extension schema path is absent, linked, or escapes root: " + path);
            }
            return validate(Files.readAllBytes(path), path, relativePath, expectedSha256,
                    expectedContractId, classification, finalContract);
        } catch (IllegalArgumentException failure) {
            throw failure;
        } catch (Exception failure) {
            throw invalid("Java extension schema contract could not be loaded: "
                    + failure.getMessage(), failure);
        }
    }

    private static LoadedContract validate(
            byte[] bytes, Path path, String relativePath, String expectedSha256,
            String expectedContractId, String classification, boolean finalContract)
            throws Exception {
        String actualSha256 = Hashing.sha256Hex(bytes);
        if (!expectedSha256.equals(actualSha256))
            throw invalid("Java extension schema hash substitution detected");
        JsonNode contract;
        try (InputStream input = new ByteArrayInputStream(bytes);
             JsonParser parser = JSON.getFactory().createParser(input)) {
            contract = JSON.readTree(parser);
            if (parser.nextToken() != null)
                throw invalid("Java extension schema has trailing JSON content");
        }
        if (contract == null || !contract.isObject()
                || !expectedContractId.equals(contract.path("$id").asText())
                || !PAYLOAD_VERSION.equals(contract.at(
                        "/properties/schema_version/const").asText()))
            throw invalid("Java extension schema identity differs");
        Set<String> relation = enumValues(contract.at(
                "/$defs/relation/properties/resolution_status/enum"));
        Set<String> annotation = enumValues(contract.at(
                "/$defs/annotation_target/properties/resolution_status/enum"));
        if (!relation.equals(annotation))
            throw invalid("Java extension schema resolution enums differ by record family");
        if (finalContract) {
            if (!relation.equals(JavaStaticSemanticsExtension.RESOLUTION_STATUSES)
                    || relation.contains("RECOVERED"))
                throw invalid("Final Java extension schema resolution vocabulary differs");
        } else if (!relation.contains("RECOVERED")
                || relation.contains("RECOVERED_PARTIAL")) {
            throw invalid("Historical Java extension schema no longer reproduces the defect");
        }
        Schema schema;
        try (InputStream input = new ByteArrayInputStream(bytes)) {
            schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                    .getSchema(input);
        }
        return new LoadedContract(path, relativePath, actualSha256,
                expectedContractId, classification, schema, contract);
    }

    private static Set<String> enumValues(JsonNode values) {
        if (values == null || !values.isArray() || values.isEmpty()) {
            throw invalid("Java extension schema resolution enum is absent");
        }
        Set<String> result = new HashSet<>();
        values.forEach(value -> {
            if (!value.isTextual() || value.textValue().isBlank()
                    || !result.add(value.textValue())) {
                throw invalid("Java extension schema resolution enum is malformed");
            }
        });
        return Set.copyOf(result);
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }

    private static IllegalArgumentException invalid(String message, Throwable cause) {
        return new IllegalArgumentException(message, cause);
    }

    public record LoadedContract(
            Path path, String relativePath, String sha256, String contractId,
            String classification, Schema schema, JsonNode document) { }
}
