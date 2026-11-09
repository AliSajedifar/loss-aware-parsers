package org.mono2micro.parser.intake;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PilotAuthorityValidatorTest {
    @TempDir Path temporary;

    @Test
    void validatesSealAndDetectsTampering() throws Exception {
        PilotAuthorityValidator validator = new PilotAuthorityValidator();
        Path authority = temporary.resolve("authority.yaml");
        Files.writeString(authority, base("alpha", ""));
        String hash = validator.payloadHash(authority);
        Files.writeString(authority, base("alpha", hash));

        assertThat(validator.validate(authority).valid()).isTrue();
        Files.writeString(authority, base("beta", hash));
        assertThat(validator.validate(authority).errors()).contains("authority seal hash mismatch");
    }

    @Test
    void canonicalAuthorityHashIgnoresMappingOrderButNotPlaceholders() throws Exception {
        PilotAuthorityValidator validator = new PilotAuthorityValidator();
        Path first = temporary.resolve("first.yaml");
        Path second = temporary.resolve("second.yaml");
        Files.writeString(first, "status: SEALED_EXECUTABLE\na: 1\nb: 2\nexecution_gate: {decision: ALLOW, blockers: []}\n");
        Files.writeString(second, "b: 2\nexecution_gate: {blockers: [], decision: ALLOW}\na: 1\nstatus: SEALED_EXECUTABLE\n");
        assertThat(validator.payloadHash(second)).isEqualTo(validator.payloadHash(first));

        String hash = validator.payloadHash(first);
        Files.writeString(first, "status: SEALED_EXECUTABLE\nvalue: REQUIRED_BEFORE_EXECUTION\n"
                + "execution_gate: {decision: ALLOW, blockers: []}\nauthority_seal: {payload_sha256: " + hash + "}\n");
        assertThat(validator.validate(first).valid()).isFalse();
        assertThat(validator.validate(first).errors()).anyMatch(value -> value.contains("Unresolved placeholder"));
    }

    private String base(String value, String hash) {
        return "status: SEALED_EXECUTABLE\nvalue: " + value
                + "\nexecution_gate:\n  decision: ALLOW\n  blockers: []\nauthority_seal:\n  payload_sha256: \""
                + hash + "\"\n";
    }
}
