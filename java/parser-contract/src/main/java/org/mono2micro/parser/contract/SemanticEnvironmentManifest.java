package org.mono2micro.parser.contract;

import java.util.List;
import java.util.Objects;

public record SemanticEnvironmentManifest(
        String jdkDistribution,
        String jdkVersion,
        String buildToolVersion,
        List<String> orderedClasspath,
        List<String> orderedModulePath,
        List<String> sourceHashes,
        List<String> generatedOutputHashes,
        List<String> frontendArtifacts) {

    public SemanticEnvironmentManifest {
        jdkDistribution = requireText(jdkDistribution, "jdkDistribution");
        jdkVersion = requireText(jdkVersion, "jdkVersion");
        buildToolVersion = requireText(buildToolVersion, "buildToolVersion");
        orderedClasspath = immutable(orderedClasspath);
        orderedModulePath = immutable(orderedModulePath);
        sourceHashes = sorted(sourceHashes);
        generatedOutputHashes = sorted(generatedOutputHashes);
        frontendArtifacts = sorted(frontendArtifacts);
    }

    private static List<String> immutable(List<String> values) {
        Objects.requireNonNull(values, "values");
        return values.stream().map(value -> requireText(value, "value")).toList();
    }

    private static List<String> sorted(List<String> values) {
        return immutable(values).stream().distinct().sorted().toList();
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }
}

