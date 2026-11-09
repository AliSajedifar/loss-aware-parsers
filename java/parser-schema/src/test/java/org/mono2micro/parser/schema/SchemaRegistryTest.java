package org.mono2micro.parser.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

class SchemaRegistryTest {
    @Test void lockedResourcesMatch() {
        assertThatCode(() -> new SchemaRegistry().verifyLock()).doesNotThrowAnyException();
    }

    @Test void exposesSchemaTwoOneAsCurrentWhileRetainingPriorSchemas() throws Exception {
        SchemaRegistry registry = new SchemaRegistry();

        assertThat(SchemaRegistry.VERSION).isEqualTo("2.1");
        assertThat(SchemaRegistry.SUPPORTED_VERSIONS).containsExactlyInAnyOrder("1.0", "2.0", "2.1");
        try (var schemaOne = registry.openRootSchema("1.0");
             var schemaTwo = registry.openRootSchema("2.0");
             var schemaTwoOne = registry.openRootSchema("2.1")) {
            assertThat(schemaOne.readAllBytes()).isNotEmpty();
            assertThat(schemaTwo.readAllBytes()).isNotEmpty();
            assertThat(schemaTwoOne.readAllBytes()).isNotEmpty();
        }
    }

    @Test void priorSchemasAreByteLockedAndOnlyTwoOneCarriesStageThreeAdditions() throws Exception {
        SchemaRegistry registry = new SchemaRegistry();
        byte[] one;
        byte[] two;
        byte[] twoOne;
        try (var stream = registry.openRootSchema("1.0")) { one = stream.readAllBytes(); }
        try (var stream = registry.openRootSchema("2.0")) { two = stream.readAllBytes(); }
        try (var stream = registry.openRootSchema("2.1")) { twoOne = stream.readAllBytes(); }

        assertThat(sha256(one)).isEqualTo("b023252f086befe544a48066127ee1493069a4016221bff997eda2a9ae814907");
        assertThat(sha256(two)).isEqualTo("d87d55dbf606d50a3416fca394575e4b39abcf09667f9411795fd1b1260ee522");
        assertThat(sha256(twoOne)).isEqualTo("00e1d75fcb1d4a9b90d382203aa81f82de18d4eee45b7862564d327e5ddb363a");
        assertThat(new String(one)).doesNotContain("SKIPPED_BY_POLICY", "BUILD_EXECUTION", "scope_root_id");
        assertThat(new String(two)).doesNotContain("SKIPPED_BY_POLICY", "BUILD_EXECUTION", "scope_root_id");
        assertThat(new String(twoOne)).contains("SKIPPED_BY_POLICY", "BUILD_EXECUTION", "scope_root_id");
    }

    private String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
