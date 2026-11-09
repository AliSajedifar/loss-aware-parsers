package org.mono2micro.parser.frontend;

import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

public record FrontendCapabilities(String providerId, String version,
                                   Map<FrontendCapability, CapabilityClaim> claims) {
    public FrontendCapabilities {
        requireText(providerId, "providerId");
        requireText(version, "version");
        EnumMap<FrontendCapability, CapabilityClaim> complete = new EnumMap<>(FrontendCapability.class);
        complete.putAll(Objects.requireNonNull(claims, "claims"));
        if (complete.size() != FrontendCapability.values().length)
            throw new IllegalArgumentException("Every FrontendCapability requires an explicit claim");
        for (FrontendCapability capability : FrontendCapability.values())
            if (!complete.containsKey(capability) || complete.get(capability).capability() != capability)
                throw new IllegalArgumentException("Missing or mismatched capability claim: " + capability);
        claims = Map.copyOf(complete);
    }

    public Map<FrontendCapability, CapabilityStatus> capabilities() {
        EnumMap<FrontendCapability, CapabilityStatus> statuses = new EnumMap<>(FrontendCapability.class);
        claims.forEach((capability, claim) -> statuses.put(capability, claim.status()));
        return Map.copyOf(statuses);
    }

    public CapabilityClaim claim(FrontendCapability capability) {
        return claims.get(Objects.requireNonNull(capability, "capability"));
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
    }
}
