package org.mono2micro.parser.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AnalysisIdsTest {
    @Test
    void operationalOptionsAndExecutionIdsDoNotChangeAnalysisIdentity() {
        AnalysisRequest first = request(Map.of("threads", "1"));
        AnalysisRequest second = request(Map.of("threads", "8"));

        assertThat(AnalysisIds.analysisId(first)).isEqualTo(AnalysisIds.analysisId(second));
        assertThat(AnalysisIds.newExecutionId()).isNotEqualTo(AnalysisIds.newExecutionId());
    }

    @Test
    void frontendIdentityAndArtifactsAreOperationalNotScientific() {
        AnalysisRequest first = request("fixture", "1", List.of("fixture:1"));
        AnalysisRequest second = request("other-frontend", "9", List.of("other:9", "bridge:2"));

        assertThat(AnalysisIds.analysisId(second)).isEqualTo(AnalysisIds.analysisId(first));
        assertThat(AnalysisIds.scientificConfigurationHash(second.scientificConfiguration()))
                .isEqualTo(AnalysisIds.scientificConfigurationHash(first.scientificConfiguration()));
        assertThat(AnalysisIds.semanticEnvironmentHash(second.semanticEnvironment()))
                .isEqualTo(AnalysisIds.semanticEnvironmentHash(first.semanticEnvironment()));
        assertThat(AnalysisIds.implementationConfigurationHash(second.implementationConfiguration()))
                .isNotEqualTo(AnalysisIds.implementationConfigurationHash(first.implementationConfiguration()));
    }

    private static AnalysisRequest request(Map<String, String> operational) {
        return request("fixture", "1", List.of("fixture:1"), operational);
    }

    private static AnalysisRequest request(String frontendId, String frontendVersion,
                                           List<String> frontendArtifacts) {
        return request(frontendId, frontendVersion, frontendArtifacts, Map.of());
    }

    private static AnalysisRequest request(String frontendId, String frontendVersion,
                                           List<String> frontendArtifacts, Map<String, String> operational) {
        var scientific = new ScientificConfiguration("1.0.0", "m2m-id-v1", "abc", AnalysisMode.FULL,
                "DECLARED_TARGETS", "UTF-8", RequirementCatalog.BASELINE_P0.stream().sorted().toList(),
                List.of(), List.of());
        var implementation = new ImplementationConfiguration(frontendId, frontendVersion, "manual", Map.of(),
                frontendArtifacts, operational);
        var environment = new SemanticEnvironmentManifest("Temurin", "21", "Maven 3.9.12",
                List.of(), List.of(), List.of("sourcehash"), List.of(), frontendArtifacts);
        return new AnalysisRequest("snapshot:1", scientific, implementation, environment);
    }
}
