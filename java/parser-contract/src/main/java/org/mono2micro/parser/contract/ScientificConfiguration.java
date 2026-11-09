package org.mono2micro.parser.contract;

import java.util.List;
import java.util.Objects;

public record ScientificConfiguration(
        String schemaVersion,
        String identitySchemeVersion,
        String scopeManifestHash,
        AnalysisMode requestedMode,
        String resolutionProfile,
        String defaultSourceEncoding,
        List<RequirementId> baselineRequirements,
        List<RequirementId> profileRequirements,
        List<String> enabledExtensions,
        List<String> activeProfiles) {

    public ScientificConfiguration(String schemaVersion, String identitySchemeVersion, String scopeManifestHash,
                                   AnalysisMode requestedMode, String resolutionProfile,
                                   String defaultSourceEncoding, List<RequirementId> baselineRequirements,
                                   List<RequirementId> profileRequirements, List<String> enabledExtensions) {
        this(schemaVersion, identitySchemeVersion, scopeManifestHash, requestedMode, resolutionProfile,
                defaultSourceEncoding, baselineRequirements, profileRequirements, enabledExtensions, List.of());
    }

    public ScientificConfiguration {
        schemaVersion = requireText(schemaVersion, "schemaVersion");
        identitySchemeVersion = requireText(identitySchemeVersion, "identitySchemeVersion");
        scopeManifestHash = requireText(scopeManifestHash, "scopeManifestHash");
        Objects.requireNonNull(requestedMode, "requestedMode");
        resolutionProfile = requireText(resolutionProfile, "resolutionProfile");
        defaultSourceEncoding = requireText(defaultSourceEncoding, "defaultSourceEncoding");
        baselineRequirements = sortedCopy(baselineRequirements);
        profileRequirements = sortedCopy(profileRequirements);
        enabledExtensions = Objects.requireNonNull(enabledExtensions, "enabledExtensions").stream()
                .map(value -> requireText(value, "extension"))
                .distinct().sorted().toList();
        activeProfiles = Objects.requireNonNull(activeProfiles, "activeProfiles").stream()
                .map(value -> requireText(value, "activeProfile"))
                .distinct().sorted().toList();
        if (!RequirementCatalog.BASELINE_P0.containsAll(baselineRequirements)) {
            throw new IllegalArgumentException("baselineRequirements contains a non-Baseline-P0 requirement");
        }
        if (!RequirementCatalog.ALL.containsAll(profileRequirements)) {
            throw new IllegalArgumentException("profileRequirements contains an unknown requirement");
        }
    }

    private static List<RequirementId> sortedCopy(List<RequirementId> values) {
        Objects.requireNonNull(values, "requirements");
        return values.stream().distinct().sorted().toList();
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
