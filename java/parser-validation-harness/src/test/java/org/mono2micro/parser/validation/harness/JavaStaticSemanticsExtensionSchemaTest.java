package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.frontend.InvocationKind;
import org.mono2micro.parser.frontend.JavaInvocationProjectionPolicy;
import org.mono2micro.parser.representation.JavaStaticSemanticsExtension;
import org.mono2micro.parser.validation.JavaStaticSemanticsSchemaContract;

class JavaStaticSemanticsExtensionSchemaTest {
    @TempDir Path temporary;
    private static final Set<String> NORMATIVE_STATES = Set.of(
            "RESOLVED_LOCAL", "RESOLVED_PROJECT_EXCLUDED", "RESOLVED_EXTERNAL",
            "RECOVERED_PARTIAL", "AMBIGUOUS", "UNRESOLVED", "NOT_ATTEMPTED",
            "NOT_APPLICABLE", "EXCLUDED", "FAILED");
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());
    private static final ObjectMapper TYPED = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    @Test void recoveredPartialValidatesUnderTheFinalSchema() throws Exception {
        ObjectNode payload = payload("RECOVERED_PARTIAL");
        assertThat(finalContract().schema().validate(payload)).isEmpty();
        assertThat(typed(payload).structuralRelations().getFirst().resolutionStatus())
                .isEqualTo("RECOVERED_PARTIAL");
    }

    @Test void recoveredFailsUnderTheFinalSchemaAndTypedContract() throws Exception {
        ObjectNode payload = payload("RECOVERED");
        assertThat(finalContract().schema().validate(payload)).isNotEmpty();
        assertThatThrownBy(() -> typed(payload))
                .hasRootCauseMessage("Unknown Java extension resolution status: RECOVERED");
    }

    @Test void everyOtherNormativeResolutionStateValidates() throws Exception {
        for (String state : NORMATIVE_STATES) {
            if ("RECOVERED_PARTIAL".equals(state)) continue;
            ObjectNode payload = payload(state);
            assertThat(finalContract().schema().validate(payload))
                    .as("JSON Schema state %s", state).isEmpty();
            assertThat(typed(payload).structuralRelations().getFirst().resolutionStatus())
                    .as("typed state %s", state).isEqualTo(state);
        }
    }

    @Test void unknownResolutionStateFails() throws Exception {
        ObjectNode payload = payload("FUTURE_RECOVERY");
        assertThat(finalContract().schema().validate(payload)).isNotEmpty();
        assertThatThrownBy(() -> typed(payload))
                .hasRootCauseMessage("Unknown Java extension resolution status: FUTURE_RECOVERY");
    }

    @Test void typedAndJsonContractsExposeTheSameExactStateSet() {
        var contract = finalContract();
        Set<String> relation = values(contract.document().at(
                "/$defs/relation/properties/resolution_status/enum"));
        Set<String> annotation = values(contract.document().at(
                "/$defs/annotation_target/properties/resolution_status/enum"));
        assertThat(relation).isEqualTo(NORMATIVE_STATES);
        assertThat(annotation).isEqualTo(NORMATIVE_STATES);
        assertThat(JavaStaticSemanticsExtension.RESOLUTION_STATUSES)
                .isEqualTo(NORMATIVE_STATES);
    }

    @Test void finalSchemaRejectsUnknownPayloadFields() {
        ObjectNode payload = payload("RESOLVED_LOCAL");
        payload.put("producer_asserted_conserved", true);
        assertThat(finalContract().schema().validate(payload)).isNotEmpty();
    }

    @Test void baseSpiAndBothActiveSchemasExposeExactInvocationVocabularies() throws Exception {
        JsonNode baseSchema = JSON.readTree(repositoryRoot().resolve(
                "parser-schema/src/main/resources/META-INF/mono2micro/schema/2.1/bundle.schema.json")
                .toFile());
        Set<String> baseKinds = values(baseSchema.at("/$defs/site/properties/kind/enum"));
        Set<String> spiKinds = java.util.Arrays.stream(InvocationKind.values())
                .map(Enum::name).collect(java.util.stream.Collectors.toUnmodifiableSet());
        Set<String> extensionKinds = values(finalContract().document().at(
                "/$defs/invocation_detail/properties/exact_kind/enum"));
        Set<String> expectedExactKinds = Set.of("METHOD_INVOCATION", "CONSTRUCTOR_INVOCATION",
                "EXPLICIT_CONSTRUCTOR_INVOCATION", "METHOD_REFERENCE", "CONSTRUCTOR_REFERENCE",
                "ENUM_CONSTANT_CONSTRUCTION");

        assertThat(spiKinds).isEqualTo(baseKinds);
        assertThat(extensionKinds).isEqualTo(expectedExactKinds);
        assertThat(extensionKinds).allMatch(JavaInvocationProjectionPolicy::isSupported);
        assertThat(extensionKinds).allSatisfy(kind ->
                assertThat(JavaInvocationProjectionPolicy.baseKind(kind).name()).isIn(baseKinds));
    }

    @Test void invocationProjectionPolicyRejectsAbsentKindsWithoutNullDereference() {
        assertThat(JavaInvocationProjectionPolicy.emitsDeclaredCall(null)).isFalse();
        assertThat(JavaInvocationProjectionPolicy.isExecutableReference(null)).isFalse();
        assertThat(JavaInvocationProjectionPolicy.isSupported(null)).isFalse();
        assertThat(JavaInvocationProjectionPolicy.serviceDependencyCallEligible(
                null, null, true)).isFalse();
        assertThatThrownBy(() -> JavaInvocationProjectionPolicy.baseKind(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Java invocation exact kind is required");
    }

    @Test void schemaContractLoaderRejectsASecondJsonRoot() throws Exception {
        Path schema = repositoryRoot().resolve(JavaStaticSemanticsSchemaContract.FINAL_RELATIVE_PATH);
        byte[] firstRoot = Files.readAllBytes(schema);
        byte[] secondRoot = "\n{}\n".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] trailing = java.util.Arrays.copyOf(firstRoot, firstRoot.length + secondRoot.length);
        System.arraycopy(secondRoot, 0, trailing, firstRoot.length, secondRoot.length);
        Path copy = temporary.resolve(JavaStaticSemanticsSchemaContract.FINAL_RELATIVE_PATH);
        Files.createDirectories(copy.getParent());
        Files.write(copy, trailing);

        assertThatThrownBy(() -> JavaStaticSemanticsSchemaContract.loadFinal(
                temporary, Hashing.sha256Hex(trailing)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("trailing JSON content");
    }

    @Test void bundledFinalSchemaLoadsUnderStrictDuplicateDetection() {
        var contract = JavaStaticSemanticsSchemaContract.loadBundledFinal();
        assertThat(contract.sha256()).isEqualTo(JavaStaticSemanticsSchemaContract.FINAL_SHA256);
        assertThat(contract.contractId()).isEqualTo(
                JavaStaticSemanticsSchemaContract.FINAL_CONTRACT_ID);
    }

    @Test void schemaContractLoaderRejectsDuplicateObjectMembersEvenWhenHashMatches()
            throws Exception {
        Path schema = repositoryRoot().resolve(JavaStaticSemanticsSchemaContract.FINAL_RELATIVE_PATH);
        String source = Files.readString(schema);
        int invocation = source.indexOf("\"invocation_detail\"");
        String member = "\"semantic_key\": {\"$ref\": \"#/$defs/non_empty\"}";
        int occurrence = source.indexOf(member, invocation);
        assertThat(invocation).isNotNegative();
        assertThat(occurrence).isNotNegative();
        String duplicate = source.substring(0, occurrence) + member + ",\n        "
                + source.substring(occurrence);
        byte[] bytes = duplicate.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Path copy = temporary.resolve(JavaStaticSemanticsSchemaContract.FINAL_RELATIVE_PATH);
        Files.createDirectories(copy.getParent());
        Files.write(copy, bytes);

        assertThatThrownBy(() -> JavaStaticSemanticsSchemaContract.loadFinal(
                temporary, Hashing.sha256Hex(bytes)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Duplicate field 'semantic_key'");
    }

    private static JavaStaticSemanticsSchemaContract.LoadedContract finalContract() {
        return JavaStaticSemanticsSchemaContract.loadFinal(
                repositoryRoot(), finalSchemaSha256());
    }

    private static String finalSchemaSha256() {
        try {
            return Hashing.sha256HexOfFile(repositoryRoot().resolve(
                    JavaStaticSemanticsSchemaContract.FINAL_RELATIVE_PATH));
        } catch (Exception failure) {
            throw new IllegalStateException("Final Java extension schema is unreadable", failure);
        }
    }

    private static JavaStaticSemanticsExtension typed(ObjectNode payload) throws Exception {
        return TYPED.treeToValue(payload, JavaStaticSemanticsExtension.class);
    }

    private static List<String> validateProjection(
            JavaStaticSemanticsSchemaContract.LoadedContract contract, Path file)
            throws Exception {
        JsonNode projection = JSON.readTree(file.toFile());
        List<String> errors = new ArrayList<>();
        for (JsonNode wrapper : projection.path("extensions")) {
            JsonNode payload = wrapper.path("payload");
            contract.schema().validate(payload).forEach(error -> errors.add(error.toString()));
            if (contract.classification().equals("FINAL_SCHEMA_CONTRACT")) {
                typed((ObjectNode) payload);
            }
        }
        return errors.stream().sorted().toList();
    }

    private static Set<String> values(JsonNode array) {
        Set<String> result = new java.util.HashSet<>();
        array.forEach(value -> result.add(value.asText()));
        return Set.copyOf(result);
    }

    private static ObjectNode payload(String state) {
        ObjectNode payload = JSON.createObjectNode();
        payload.put("schema_version", "java-static-semantics-extension-v1");
        payload.put("profile_id", "JAVA_TEN_SUBJECT_VALIDATED_PROFILE_V1");
        payload.put("base_analysis_id", "analysis:neutral");
        payload.put("source_file_id", "file:neutral");
        payload.putArray("declarations");
        payload.putArray("structural_relations").add(relation(state));
        payload.putArray("annotation_targets");
        payload.putArray("invocation_details");
        payload.putArray("native_candidate_universe");
        ObjectNode provenance = payload.putObject("generated_source_provenance");
        provenance.put("contract_version", "java-generated-source-provenance-v1");
        provenance.put("generated_java_admission_policy", "NO_GENERATED_JAVA_ADMITTED");
        provenance.put("annotation_processor_execution", false);
        provenance.putArray("processor_artifacts");
        provenance.putArray("generated_source_roots");
        provenance.putArray("observed_generated_java_paths");
        provenance.put("observed_generated_java_count", 0);
        provenance.putArray("expected_unmaterialized_targets");
        provenance.put("expected_unmaterialized_generated_member_count", 0);
        provenance.put("completeness_state", "COMPLETE_NO_PROCESSORS_DECLARED");
        provenance.put("provenance_sha256", "0".repeat(64));
        ArrayNode coverage = payload.putArray("coverage_families");
        ObjectNode family = coverage.addObject();
        family.put("family", "relation.GENERAL_TYPE_REFERENCE");
        family.put("observed_native", 1);
        family.put("emitted", 1);
        family.put("dropped_explicit", 0);
        family.put("skipped_by_policy", 0);
        family.put("unresolved_terminal", 0);
        family.put("ambiguous_terminal", 0);
        family.put("external_terminal", 0);
        family.put("unsupported_terminal", 0);
        family.put("unobservable", 0);
        family.put("terminal_count", 1);
        family.put("silent_loss", 0);
        payload.putArray("requirement_refs").add("JPR-REL-004").add("JPR-REP-002");
        return payload;
    }

    private static ObjectNode relation(String state) {
        ObjectNode relation = JSON.createObjectNode();
        relation.put("id", "relation:neutral");
        relation.put("semantic_key", "m2m-id-v1|neutral");
        relation.put("kind", "GENERAL_TYPE_REFERENCE");
        relation.put("source_declaration_id", "type:neutral");
        relation.put("requested_target", "p.Maybe");
        relation.put("resolution_status", state);
        if (Set.of("RESOLVED_LOCAL", "RESOLVED_PROJECT_EXCLUDED", "RESOLVED_EXTERNAL",
                "RECOVERED_PARTIAL").contains(state)) {
            relation.put("resolved_target", "type:partial-evidence");
        }
        ObjectNode span = relation.putObject("span");
        span.put("file_id", "file:neutral");
        span.put("start_utf8_byte", 0);
        span.put("end_utf8_byte", 1);
        span.put("start_original_byte", 0);
        span.put("end_original_byte", 1);
        ObjectNode start = span.putObject("start_position");
        start.put("line", 1); start.put("column", 0);
        ObjectNode end = span.putObject("end_position");
        end.put("line", 1); end.put("column", 1);
        relation.put("exact_source_slice", "M");
        relation.put("terminal", "EMITTED");
        relation.putArray("diagnostic_ids");
        relation.putArray("requirement_refs").add("JPR-REL-004").add("JPR-RES-001");
        return relation;
    }

    private static Path repositoryRoot() {
        Path cursor = Path.of("").toAbsolutePath().normalize();
        while (cursor != null) {
            if (Files.isRegularFile(cursor.resolve("pom.xml"))
                    && Files.isDirectory(cursor.resolve("parser-schema/src/main/resources"))) return cursor;
            cursor = cursor.getParent();
        }
        throw new IllegalStateException("Repository root is unavailable");
    }
}
