package org.mono2micro.parser.contract;

import java.util.Map;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;

public record ImplementationConfiguration(
        String frontendId,
        String frontendVersion,
        String projectLoaderId,
        Map<String, String> semanticOptions,
        List<String> frontendArtifacts,
        Map<String, String> operationalOptions) {

    public ImplementationConfiguration(String frontendId, String frontendVersion, String projectLoaderId,
                                       Map<String, String> semanticOptions,
                                       Map<String, String> operationalOptions) {
        this(frontendId, frontendVersion, projectLoaderId, semanticOptions, List.of(), operationalOptions);
    }

    public ImplementationConfiguration {
        frontendId = requireText(frontendId, "frontendId");
        frontendVersion = requireText(frontendVersion, "frontendVersion");
        projectLoaderId = requireText(projectLoaderId, "projectLoaderId");
        semanticOptions = sortedMap(semanticOptions);
        frontendArtifacts = Objects.requireNonNull(frontendArtifacts, "frontendArtifacts").stream()
                .map(value -> requireText(value, "frontend artifact")).distinct()
                .sorted(M2mCanonical.utf8Order()).toList();
        operationalOptions = sortedMap(operationalOptions);
    }

    private static Map<String, String> sortedMap(Map<String, String> values) {
        Objects.requireNonNull(values, "options");
        TreeMap<String, String> copy = new TreeMap<>();
        values.forEach((key, value) -> copy.put(requireText(key, "option key"),
                requireText(value, "option value")));
        return Map.copyOf(copy);
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }
}
