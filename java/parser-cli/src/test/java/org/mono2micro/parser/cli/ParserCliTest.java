package org.mono2micro.parser.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mono2micro.parser.serialization.BundleSerializer;

class ParserCliTest {
    @TempDir java.nio.file.Path directory;

    @Test void helpDoesNotAnalyzeAndUnsupportedProjectArgumentsFail() throws Exception {
        var output = new java.io.ByteArrayOutputStream();
        var original = System.out;
        try (var capture = new java.io.PrintStream(output)) {
            System.setOut(capture);
            ParserCli.main(new String[]{"--help"});
        } finally { System.setOut(original); }
        assertThat(output.toString(java.nio.charset.StandardCharsets.UTF_8))
                .contains("fixed fixture", "scripts/run_validated_analysis.py").doesNotContain("result_hash=");
        var absent = directory.resolve("must-not-exist.json");
        assertThatThrownBy(() -> ParserCli.main(new String[]{"analyze", absent.toString(), "project"}))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Usage:");
        assertThat(Files.exists(absent)).isFalse();
        assertThatThrownBy(() -> ParserCli.main(new String[]{"analyze", "--project"}))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test void demoIsByteDeterministicAndStructurallyValid() throws Exception {
        var first = directory.resolve("first.json");
        var second = directory.resolve("second.json");
        ParserCli.main(new String[]{"demo", first.toString()});
        ParserCli.main(new String[]{"demo", second.toString()});
        byte[] firstBytes = Files.readAllBytes(first);
        assertThat(firstBytes).isEqualTo(Files.readAllBytes(second));
        assertThat(firstBytes[firstBytes.length - 1]).isNotEqualTo((byte) '\n');
        var json = new BundleSerializer().readValidated(firstBytes);
        assertThat(json.at("/analysis/achieved_mode").textValue()).isEqualTo("DEGRADED");
        assertThat(json.at("/diagnostics/0/code").textValue()).isEqualTo("M2M-MODE-DOWNGRADED");
        assertThat(json.at("/analysis/schema_version").textValue()).isEqualTo("2.1");
        assertThat(json.at("/coverage/observed_candidates").longValue()).isEqualTo(10);
        var invocation = java.util.stream.StreamSupport.stream(json.path("relations").spliterator(), false)
                .filter(relation -> "INVOKES_DECLARED".equals(relation.path("kind").asText()))
                .findFirst().orElseThrow();
        assertThat(invocation.path("declared_target").path("status").textValue()).isEqualTo("UNRESOLVED");

        var mutated = json.deepCopy();
        var mutatedInvocation = java.util.stream.StreamSupport.stream(mutated.path("relations").spliterator(), false)
                .filter(relation -> "INVOKES_DECLARED".equals(relation.path("kind").asText()))
                .findFirst().orElseThrow();
        ((ObjectNode) mutatedInvocation).put("source_id",
                "type:" + "0".repeat(64));
        assertThatThrownBy(() -> new BundleSerializer().readValidated(new ObjectMapper().writeValueAsBytes(mutated)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Dangling Relation source");
    }
}
