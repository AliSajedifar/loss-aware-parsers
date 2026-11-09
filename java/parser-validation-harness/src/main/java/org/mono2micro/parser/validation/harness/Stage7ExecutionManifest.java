package org.mono2micro.parser.validation.harness;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.mono2micro.parser.contract.M2mCanonical;
import org.mono2micro.parser.frontend.FrontendArtifact;
import org.mono2micro.parser.frontend.FrontendDescriptor;

/** A sealed description of exactly one candidate/fixture/variant/repetition execution cell. */
public record Stage7ExecutionManifest(
        String manifestVersion,
        String authoritySha256,
        String candidateLabel,
        String providerId,
        String frontendVersion,
        String descriptorHash,
        List<FrontendArtifact> candidateArtifacts,
        String fixtureId,
        String fixtureRoot,
        String variantId,
        int repetition,
        String executionId,
        Map<String, String> executionControls,
        long timeoutMillis,
        String scientificInputHash,
        String manifestHash) {

    public Stage7ExecutionManifest {
        manifestVersion = requireText(manifestVersion, "manifestVersion");
        if (!"stage-7-execution-v1".equals(manifestVersion))
            throw new IllegalArgumentException("Unsupported execution manifest version: " + manifestVersion);
        authoritySha256 = requireSha256(authoritySha256, "authoritySha256");
        candidateLabel = requireText(candidateLabel, "candidateLabel");
        if (!candidateLabel.matches("[A-Z][A-Z0-9_-]*"))
            throw new IllegalArgumentException("candidateLabel must be a neutral uppercase label");
        providerId = requireText(providerId, "providerId");
        frontendVersion = requirePinnedVersion(frontendVersion);
        descriptorHash = requireSha256(descriptorHash, "descriptorHash");
        candidateArtifacts = Objects.requireNonNull(candidateArtifacts, "candidateArtifacts").stream()
                .distinct().sorted().toList();
        if (candidateArtifacts.isEmpty())
            throw new IllegalArgumentException("candidateArtifacts must contain the checksum-bound provider classpath");
        fixtureId = requireText(fixtureId, "fixtureId");
        fixtureRoot = requireText(fixtureRoot, "fixtureRoot");
        variantId = requireText(variantId, "variantId");
        if (repetition < 1) throw new IllegalArgumentException("repetition must be positive");
        executionId = requireText(executionId, "executionId");
        if (!executionId.startsWith("execution:"))
            throw new IllegalArgumentException("executionId must use the execution: namespace");
        executionControls = sortedStrings(executionControls);
        requireExecutionControls(executionControls);
        if (timeoutMillis < 1) throw new IllegalArgumentException("timeoutMillis must be positive");
        String expectedScientific = calculateScientificInputHash(authoritySha256, fixtureId, fixtureRoot,
                variantId, executionControls);
        if (!expectedScientific.equals(scientificInputHash))
            throw new IllegalArgumentException("scientificInputHash does not match the controlled inputs");
        String expectedManifest = calculateManifestHash(manifestVersion, authoritySha256, candidateLabel,
                providerId, frontendVersion, descriptorHash, candidateArtifacts, fixtureId, fixtureRoot,
                variantId, repetition, executionId, executionControls, timeoutMillis, scientificInputHash);
        if (!expectedManifest.equals(manifestHash))
            throw new IllegalArgumentException("Execution manifest integrity hash mismatch");
    }

    public static Stage7ExecutionManifest create(
            String authoritySha256, String candidateLabel, FrontendDescriptor descriptor,
            String fixtureId, String fixtureRoot, String variantId, int repetition, String executionId,
            Map<String, String> executionControls, long timeoutMillis) {
        Objects.requireNonNull(descriptor, "descriptor");
        String version = "stage-7-execution-v1";
        Map<String, String> controls = sortedStrings(executionControls);
        String scientific = calculateScientificInputHash(authoritySha256, fixtureId, fixtureRoot, variantId,
                controls);
        String integrity = calculateManifestHash(version, authoritySha256, candidateLabel,
                descriptor.providerId(), descriptor.frontendVersion(), descriptor.descriptorHash(),
                descriptor.artifacts(), fixtureId, fixtureRoot, variantId, repetition, executionId,
                controls, timeoutMillis, scientific);
        return new Stage7ExecutionManifest(version, authoritySha256, candidateLabel, descriptor.providerId(),
                descriptor.frontendVersion(), descriptor.descriptorHash(), descriptor.artifacts(), fixtureId,
                fixtureRoot, variantId, repetition, executionId, controls, timeoutMillis, scientific, integrity);
    }

    public String cellKey() {
        return String.join("/", providerId, frontendVersion, descriptorHash, fixtureId, variantId);
    }

    private static String calculateScientificInputHash(String authoritySha256, String fixtureId,
                                                       String fixtureRoot, String variantId,
                                                       Map<String, String> controls) {
        String body = String.join("|",
                M2mCanonical.segment("authority", requireSha256(authoritySha256, "authoritySha256")),
                M2mCanonical.segment("fixture", requireText(fixtureId, "fixtureId")),
                M2mCanonical.segment("fixtureRoot", requireText(fixtureRoot, "fixtureRoot")),
                M2mCanonical.segment("variant", requireText(variantId, "variantId")),
                M2mCanonical.segment("controls", M2mCanonical.map(sortedStrings(controls))));
        return M2mCanonical.hash("m2m-stage-7-scientific-input-v1", body);
    }

    private static String calculateManifestHash(
            String version, String authoritySha256, String candidateLabel, String providerId,
            String frontendVersion, String descriptorHash, List<FrontendArtifact> artifacts,
            String fixtureId, String fixtureRoot, String variantId, int repetition, String executionId,
            Map<String, String> controls, long timeoutMillis, String scientificInputHash) {
        String body = String.join("|",
                M2mCanonical.segment("version", version),
                M2mCanonical.segment("authority", authoritySha256),
                M2mCanonical.segment("candidate", candidateLabel),
                M2mCanonical.segment("provider", providerId),
                M2mCanonical.segment("frontendVersion", frontendVersion),
                M2mCanonical.segment("descriptor", descriptorHash),
                M2mCanonical.segment("artifacts", M2mCanonical.list(artifacts.stream().sorted()
                        .map(FrontendArtifact::configurationValue).toList())),
                M2mCanonical.segment("fixture", fixtureId),
                M2mCanonical.segment("fixtureRoot", fixtureRoot),
                M2mCanonical.segment("variant", variantId),
                M2mCanonical.segment("repetition", Integer.toString(repetition)),
                M2mCanonical.segment("execution", executionId),
                M2mCanonical.segment("controls", M2mCanonical.map(sortedStrings(controls))),
                M2mCanonical.segment("timeoutMillis", Long.toString(timeoutMillis)),
                M2mCanonical.segment("scientificInput", scientificInputHash));
        return M2mCanonical.hash("m2m-stage-7-execution-manifest-v1", body);
    }

    private static Map<String, String> sortedStrings(Map<String, String> values) {
        TreeMap<String, String> sorted = new TreeMap<>();
        Objects.requireNonNull(values, "executionControls").forEach((key, value) ->
                sorted.put(requireText(key, "execution control key"),
                        requireText(value, "execution control value")));
        return Map.copyOf(sorted);
    }

    private static void requireExecutionControls(Map<String, String> controls) {
        List<String> required = List.of("filesystemEncoding", "locale", "parallelism", "processIsolation",
                "resourcePolicy", "timezone");
        if (!controls.keySet().containsAll(required))
            throw new IllegalArgumentException("Execution controls must include " + required);
        if (!"FRESH_PROCESS_PER_CELL".equals(controls.get("processIsolation")))
            throw new IllegalArgumentException("Every execution cell must use FRESH_PROCESS_PER_CELL");
        if (!"SERIAL_SINGLE_THREAD".equals(controls.get("parallelism")))
            throw new IllegalArgumentException("Every execution cell must use SERIAL_SINGLE_THREAD");
        if (!"UTF-8".equalsIgnoreCase(controls.get("filesystemEncoding")))
            throw new IllegalArgumentException("Stage 7 execution requires UTF-8 filesystem encoding");
        java.util.Locale locale = java.util.Locale.forLanguageTag(controls.get("locale"));
        if (locale.getLanguage().isBlank()) throw new IllegalArgumentException("Invalid execution locale");
        try {
            java.time.ZoneId.of(controls.get("timezone"));
        } catch (java.time.DateTimeException invalid) {
            throw new IllegalArgumentException("Invalid execution timezone", invalid);
        }
    }

    private static String requirePinnedVersion(String value) {
        value = requireText(value, "frontendVersion");
        if (value.contains("[") || value.contains("]") || value.contains("(") || value.contains(",")
                || value.contains("+") || value.equalsIgnoreCase("latest"))
            throw new IllegalArgumentException("frontendVersion must be exact, not a range or floating version");
        return value;
    }

    private static String requireSha256(String value, String label) {
        value = requireText(value, label);
        if (!value.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException(label + " must be a lowercase SHA-256 value");
        return value;
    }

    private static String requireText(String value, String label) {
        Objects.requireNonNull(value, label);
        if (value.isBlank()) throw new IllegalArgumentException(label + " must not be blank");
        return value;
    }
}
