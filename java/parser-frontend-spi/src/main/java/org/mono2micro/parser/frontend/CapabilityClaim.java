package org.mono2micro.parser.frontend;

import java.util.Objects;

/** One explicit, evidence-bearing claim under one immutable frontend configuration. */
public record CapabilityClaim(
        FrontendCapability capability,
        CapabilityStatus status,
        String reason,
        String evidenceReference,
        String configurationBinding) {

    public CapabilityClaim {
        Objects.requireNonNull(capability, "capability");
        Objects.requireNonNull(status, "status");
        reason = requireText(reason, "reason");
        evidenceReference = requireText(evidenceReference, "evidenceReference");
        configurationBinding = requireSha256(configurationBinding, "configurationBinding");
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }

    private static String requireSha256(String value, String name) {
        value = requireText(value, name);
        if (!value.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException(name + " must be a lowercase SHA-256 value");
        return value;
    }
}
