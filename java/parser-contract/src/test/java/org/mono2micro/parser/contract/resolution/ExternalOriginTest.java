package org.mono2micro.parser.contract.resolution;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ExternalOriginTest {
    @Test void acceptsOnlyContentAddressedOrFrozenPlatformAuthorities() {
        assertThat(ExternalOrigin.isAttributed("java.base")).isTrue();
        assertThat(ExternalOrigin.isAttributed(
                "org.example:library:1.0@sha256:" + "a".repeat(64))).isTrue();
        assertThat(ExternalOrigin.isAttributed("<unknown-origin>")).isFalse();
        assertThat(ExternalOrigin.isAttributed("library")).isFalse();
        assertThat(ExternalOrigin.isAttributed("")).isFalse();
        assertThat(ExternalOrigin.isAttributed(null)).isFalse();

        String transientBinding = "jdt-source-binding@sha256:" + "b".repeat(64);
        assertThat(ExternalOrigin.isAttributed(transientBinding)).isTrue();
        assertThat(ExternalOrigin.isTransientSourceBinding(transientBinding)).isTrue();
        assertThat(ExternalOrigin.isPublishable(transientBinding)).isFalse();
        assertThat(ExternalOrigin.isPublishable("java.base")).isTrue();
        assertThat(ExternalOrigin.isPublishable(
                "org.example:library:1.0@sha256:" + "a".repeat(64))).isTrue();
    }
}
