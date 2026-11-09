package org.mono2micro.parser.contract;

import java.util.UUID;

import static org.mono2micro.parser.contract.M2mCanonical.hash;
import static org.mono2micro.parser.contract.M2mCanonical.list;
import static org.mono2micro.parser.contract.M2mCanonical.map;
import static org.mono2micro.parser.contract.M2mCanonical.segment;

public final class AnalysisIds {
    private AnalysisIds() {}

    public static String analysisId(AnalysisRequest request) {
        String body = String.join("|",
                segment("snapshot", request.repositorySnapshotRef()),
                segment("scientificConfig", scientificConfigurationHash(request.scientificConfiguration())),
                segment("semanticEnvironment", semanticEnvironmentHash(request.semanticEnvironment())));
        return "analysis:" + hash("m2m-analysis-id-v1", body);
    }

    public static String newExecutionId() {
        return "execution:" + UUID.randomUUID();
    }

    public static String scientificConfigurationHash(ScientificConfiguration value) {
        return hash("m2m-scientific-config-v1", scientific(value));
    }

    public static String implementationConfigurationHash(ImplementationConfiguration value) {
        return hash("m2m-implementation-config-v1", implementationSemantics(value));
    }

    public static String semanticEnvironmentHash(SemanticEnvironmentManifest value) {
        return hash("m2m-semantic-environment-v1", environment(value));
    }

    private static String scientific(ScientificConfiguration value) {
        return String.join("|",
                segment("schema", value.schemaVersion()),
                segment("identity", value.identitySchemeVersion()),
                segment("scopeManifest", value.scopeManifestHash()),
                segment("requestedMode", value.requestedMode().name()),
                segment("resolutionProfile", value.resolutionProfile()),
                segment("defaultEncoding", value.defaultSourceEncoding()),
                segment("baselineRequirements", list(value.baselineRequirements())),
                segment("profileRequirements", list(value.profileRequirements())),
                segment("activeProfiles", list(value.activeProfiles())),
                segment("enabledExtensions", list(value.enabledExtensions())));
    }

    private static String implementationSemantics(ImplementationConfiguration value) {
        return String.join("|",
                segment("frontend", value.frontendId()),
                segment("frontendVersion", value.frontendVersion()),
                segment("loader", value.projectLoaderId()),
                segment("semanticOptions", map(value.semanticOptions())),
                segment("frontendArtifacts", list(value.frontendArtifacts())));
    }

    private static String environment(SemanticEnvironmentManifest value) {
        return String.join("|",
                segment("jdkDistribution", value.jdkDistribution()),
                segment("jdkVersion", value.jdkVersion()),
                segment("buildTool", value.buildToolVersion()),
                segment("classpath", list(value.orderedClasspath())),
                segment("modulePath", list(value.orderedModulePath())),
                segment("sources", list(value.sourceHashes())),
                segment("generated", list(value.generatedOutputHashes())));
    }
}
