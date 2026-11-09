package org.mono2micro.parser.representation;

import java.util.List;

public record SemanticEnvironmentRecord(
        String environmentHash,
        String jdkDistribution,
        String jdkVersion,
        String buildToolVersion,
        List<String> orderedClasspath,
        List<String> orderedModulePath,
        List<String> sourceHashes,
        List<String> generatedOutputHashes,
        List<String> frontendArtifacts) {

    public SemanticEnvironmentRecord {
        requireText(environmentHash, "environmentHash");
        requireText(jdkDistribution, "jdkDistribution");
        requireText(jdkVersion, "jdkVersion");
        requireText(buildToolVersion, "buildToolVersion");
        orderedClasspath = List.copyOf(orderedClasspath);
        orderedModulePath = List.copyOf(orderedModulePath);
        sourceHashes = sourceHashes.stream().distinct().sorted().toList();
        generatedOutputHashes = generatedOutputHashes.stream().distinct().sorted().toList();
        frontendArtifacts = frontendArtifacts.stream().distinct().sorted().toList();
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
    }
}
