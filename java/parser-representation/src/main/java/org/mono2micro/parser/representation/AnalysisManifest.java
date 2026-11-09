package org.mono2micro.parser.representation;

import java.util.List;
import org.mono2micro.parser.contract.AnalysisMode;

public record AnalysisManifest(String analysisId, String schemaVersion, String identityVersion,
                               AnalysisMode requestedMode, AnalysisMode achievedMode,
                               String scientificConfigHash, String implementationConfigHash,
                               String scopeManifestHash, SemanticEnvironmentRecord semanticEnvironment,
                               List<String> activeRequirements, List<String> activeProfiles) {
    public AnalysisManifest {
        requireText(analysisId, "analysisId");
        requireText(schemaVersion, "schemaVersion");
        requireText(identityVersion, "identityVersion");
        requireText(scientificConfigHash, "scientificConfigHash");
        requireText(implementationConfigHash, "implementationConfigHash");
        requireText(scopeManifestHash, "scopeManifestHash");
        if (requestedMode == null || achievedMode == null || semanticEnvironment == null)
            throw new IllegalArgumentException("modes and semanticEnvironment are required");
        if (requestedMode == AnalysisMode.DEGRADED && achievedMode == AnalysisMode.FULL)
            throw new IllegalArgumentException("Achieved mode cannot exceed requested mode");
        activeRequirements = activeRequirements.stream().distinct().sorted().toList();
        activeProfiles = activeProfiles.stream().distinct().sorted().toList();
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
    }
}
