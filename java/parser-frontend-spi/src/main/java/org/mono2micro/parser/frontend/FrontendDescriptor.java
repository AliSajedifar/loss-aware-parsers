package org.mono2micro.parser.frontend;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.mono2micro.parser.contract.ImplementationConfiguration;
import org.mono2micro.parser.contract.M2mCanonical;

/**
 * The single authoritative identity, provenance, option, and capability description of a frontend.
 * Scientific configuration is deliberately absent.
 */
public record FrontendDescriptor(
        String providerId,
        String frontendVersion,
        String loaderId,
        List<Integer> supportedJavaVersions,
        List<FrontendArtifact> artifacts,
        Map<String, String> semanticOptions,
        Map<String, String> operationalOptions,
        Map<FrontendCapability, CapabilityClaim> capabilityClaims) {

    public FrontendDescriptor {
        providerId = requireText(providerId, "providerId");
        frontendVersion = requireText(frontendVersion, "frontendVersion");
        loaderId = requireText(loaderId, "loaderId");
        supportedJavaVersions = Objects.requireNonNull(supportedJavaVersions, "supportedJavaVersions").stream()
                .map(version -> Objects.requireNonNull(version, "supported Java version"))
                .distinct().sorted().toList();
        if (supportedJavaVersions.isEmpty() || supportedJavaVersions.stream().anyMatch(value -> value < 8))
            throw new IllegalArgumentException("supportedJavaVersions must contain explicit Java levels >= 8");
        artifacts = Objects.requireNonNull(artifacts, "artifacts").stream().distinct().sorted().toList();
        if (artifacts.isEmpty()) throw new IllegalArgumentException("At least one checksum-bound artifact is required");
        semanticOptions = sortedOptions(semanticOptions);
        operationalOptions = sortedOptions(operationalOptions);

        EnumMap<FrontendCapability, CapabilityClaim> complete = new EnumMap<>(FrontendCapability.class);
        Objects.requireNonNull(capabilityClaims, "capabilityClaims").forEach((capability, claim) -> {
            Objects.requireNonNull(capability, "capability key");
            Objects.requireNonNull(claim, "capability claim");
            if (claim.capability() != capability)
                throw new IllegalArgumentException("Capability claim key does not match claim: " + capability);
            if (complete.put(capability, claim) != null)
                throw new IllegalArgumentException("Duplicate capability claim: " + capability);
        });
        if (complete.size() != FrontendCapability.values().length)
            throw new IllegalArgumentException("Every FrontendCapability requires an explicit claim");
        String binding = configurationBinding(providerId, frontendVersion, loaderId, supportedJavaVersions,
                artifacts, semanticOptions, operationalOptions);
        complete.forEach((capability, claim) -> {
            if (!binding.equals(claim.configurationBinding()))
                throw new IllegalArgumentException("Capability claim is bound to another configuration: " + capability);
        });
        capabilityClaims = Map.copyOf(complete);
    }

    public String configurationBinding() {
        return configurationBinding(providerId, frontendVersion, loaderId, supportedJavaVersions, artifacts,
                semanticOptions, operationalOptions);
    }

    public String descriptorHash() {
        TreeMap<String, String> claims = new TreeMap<>();
        for (FrontendCapability capability : FrontendCapability.values()) {
            CapabilityClaim claim = capabilityClaims.get(capability);
            claims.put(capability.name(), String.join("|",
                    M2mCanonical.segment("status", claim.status().name()),
                    M2mCanonical.segment("reason", claim.reason()),
                    M2mCanonical.segment("evidence", claim.evidenceReference()),
                    M2mCanonical.segment("configuration", claim.configurationBinding())));
        }
        String body = String.join("|",
                M2mCanonical.segment("configuration", configurationBinding()),
                M2mCanonical.segment("capabilities", M2mCanonical.map(claims)));
        return M2mCanonical.hash("m2m-frontend-descriptor-v1", body);
    }

    public FrontendCapabilities capabilities() {
        return new FrontendCapabilities(providerId, frontendVersion, capabilityClaims);
    }

    /** The implementation configuration is never separately authored. */
    public ImplementationConfiguration implementationConfiguration() {
        return new ImplementationConfiguration(providerId, frontendVersion, loaderId, semanticOptions,
                artifacts.stream().map(FrontendArtifact::configurationValue).toList(), operationalOptions);
    }

    public static String configurationBinding(
            String providerId,
            String frontendVersion,
            String loaderId,
            List<Integer> supportedJavaVersions,
            List<FrontendArtifact> artifacts,
            Map<String, String> semanticOptions,
            Map<String, String> operationalOptions) {
        List<String> javaVersions = Objects.requireNonNull(supportedJavaVersions, "supportedJavaVersions").stream()
                .map(String::valueOf).distinct().sorted().toList();
        List<String> artifactValues = Objects.requireNonNull(artifacts, "artifacts").stream()
                .sorted().map(FrontendArtifact::configurationValue).toList();
        String body = String.join("|",
                M2mCanonical.segment("provider", requireText(providerId, "providerId")),
                M2mCanonical.segment("frontendVersion", requireText(frontendVersion, "frontendVersion")),
                M2mCanonical.segment("loader", requireText(loaderId, "loaderId")),
                M2mCanonical.segment("javaVersions", M2mCanonical.list(javaVersions)),
                M2mCanonical.segment("artifacts", M2mCanonical.list(artifactValues)),
                M2mCanonical.segment("semanticOptions", M2mCanonical.map(sortedOptions(semanticOptions))),
                M2mCanonical.segment("operationalOptions", M2mCanonical.map(sortedOptions(operationalOptions))));
        return M2mCanonical.hash("m2m-frontend-configuration-v1", body);
    }

    private static Map<String, String> sortedOptions(Map<String, String> options) {
        Objects.requireNonNull(options, "options");
        TreeMap<String, String> sorted = new TreeMap<>();
        options.forEach((key, value) -> sorted.put(requireText(key, "option key"),
                requireText(value, "option value")));
        return Map.copyOf(sorted);
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }
}
