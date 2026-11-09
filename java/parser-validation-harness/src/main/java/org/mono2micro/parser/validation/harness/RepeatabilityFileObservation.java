package org.mono2micro.parser.validation.harness;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * One candidate-local raw observation whose canonical bytes stay in their published file.
 *
 * <p>{@link RepeatabilityObservation} copies the canonical bytes on construction and again on
 * every read, which is sound for fixture-sized bundles and impossible for a bundle of hundreds of
 * megabytes: the comparison alone would retain several copies of every repetition. This form
 * carries the file instead, verifies the declared result hash by streaming it, and lets
 * {@link RepeatabilityAnalyzer} compare repetitions byte for byte without loading either one.
 */
public record RepeatabilityFileObservation(String candidateLabel, String providerId,
                                           String frontendVersion, String descriptorHash,
                                           String implementationConfigurationHash, String fixtureId,
                                           String variantId, String executionId, Path canonicalFile,
                                           long byteLength, String resultHash,
                                           String validatedSha256) {
    public RepeatabilityFileObservation {
        require(candidateLabel); require(providerId); require(frontendVersion); require(fixtureId);
        require(variantId); require(executionId);
        requireSha(descriptorHash); requireSha(implementationConfigurationHash); requireSha(resultHash);
        requireSha(validatedSha256);
        if (canonicalFile == null || !Files.isRegularFile(canonicalFile))
            throw new IllegalArgumentException("Canonical bundle file is required: " + canonicalFile);
        try {
            if (Files.size(canonicalFile) != byteLength)
                throw new IllegalArgumentException("Canonical bundle length differs: " + canonicalFile);
            if (!validatedSha256.equals(resultHash))
                throw new IllegalArgumentException("resultHash does not match candidate-local canonical bytes");
        } catch (IOException exception) {
            throw new IllegalArgumentException("Canonical bundle could not be read: " + canonicalFile,
                    exception);
        }
    }

    public String cellKey() {
        return String.join("/", candidateLabel, providerId, frontendVersion, descriptorHash,
                implementationConfigurationHash, fixtureId, variantId);
    }

    private static void requireSha(String value) {
        require(value);
        if (!value.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("SHA-256 required");
    }

    private static void require(String value) {
        if (value == null || value.isBlank())
            throw new IllegalArgumentException("Repeatability fields are required");
    }
}
