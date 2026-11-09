package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class AuthorityResultContaminationGuardTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test void legitimateInventoryAndManifestCountsPass() {
        ObjectNode authority = JSON.createObjectNode();
        authority.putObject("service_inventory").put("service_count", 13);
        authority.putObject("source_inventory").put("source_file_count", 365);
        authority.putObject("repository_manifest").put("entry_count", 764);

        assertThatCode(() -> AuthorityResultContaminationGuard.validate(authority))
                .doesNotThrowAnyException();
    }

    @Test void directExpectedEdgesFail() {
        assertForbidden("expected_edges", JSON.createArrayNode().add("a->b"));
    }

    @Test void servicePairsFail() {
        assertForbidden("service_pairs", JSON.createArrayNode().add("a|b"));
    }

    @Test void futureEdgeCountFails() {
        assertForbidden("edge_count", JSON.getNodeFactory().numberNode(11));
        assertForbidden("exclusive_service_to_service_module_dependency_count",
                JSON.getNodeFactory().numberNode(0));
    }

    @Test void directGraphAndClusterFieldsFail() {
        assertForbidden("graph", JSON.createObjectNode());
        assertForbidden("clusters", JSON.createArrayNode());
    }

    @Test void decompositionAdapterOutputAndRankingFail() {
        assertForbidden("decomposition", JSON.createObjectNode());
        assertForbidden("adapter_outputs", JSON.createArrayNode());
        assertForbidden("ranking", JSON.createArrayNode());
    }

    @Test void futureResultEncodedAsTextFails() {
        ObjectNode authority = JSON.createObjectNode();
        authority.put("note", "this derivation will produce 11 edges");

        assertThatThrownBy(() -> AuthorityResultContaminationGuard.validate(authority))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("contamination");
    }

    @Test void base64EncodedExpectedValueFails() {
        ObjectNode authority = JSON.createObjectNode();
        String encoded = Base64.getEncoder().encodeToString(
                "expected_edges: 11".getBytes(StandardCharsets.UTF_8));
        authority.put("opaque_note", "base64:" + encoded);

        assertThatThrownBy(() -> AuthorityResultContaminationGuard.validate(authority))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("contamination");
    }

    private static void assertForbidden(String field, com.fasterxml.jackson.databind.JsonNode value) {
        ObjectNode authority = JSON.createObjectNode();
        authority.set(field, value);
        assertThatThrownBy(() -> AuthorityResultContaminationGuard.validate(authority))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("contamination");
    }
}
