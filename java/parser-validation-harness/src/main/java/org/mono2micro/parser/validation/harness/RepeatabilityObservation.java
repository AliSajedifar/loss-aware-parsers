package org.mono2micro.parser.validation.harness;

import java.util.Arrays;
import org.mono2micro.parser.contract.Hashing;

/** One candidate-local raw observation; bytes are defensively copied. */
public record RepeatabilityObservation(String candidateLabel, String providerId, String frontendVersion,
                                       String descriptorHash, String implementationConfigurationHash,
                                       String fixtureId, String variantId, String executionId,
                                       byte[] canonicalBytes, String resultHash) {
    public RepeatabilityObservation {
        require(candidateLabel); require(providerId); require(frontendVersion); require(fixtureId);
        require(variantId); require(executionId); requireSha(descriptorHash); requireSha(implementationConfigurationHash);
        requireSha(resultHash);
        canonicalBytes = Arrays.copyOf(canonicalBytes, canonicalBytes.length);
        if (!Hashing.sha256Hex(canonicalBytes).equals(resultHash))
            throw new IllegalArgumentException("resultHash does not match candidate-local canonical bytes");
    }
    @Override public byte[] canonicalBytes() { return Arrays.copyOf(canonicalBytes, canonicalBytes.length); }
    public String cellKey() {
        return String.join("/", candidateLabel, providerId, frontendVersion, descriptorHash,
                implementationConfigurationHash, fixtureId, variantId);
    }
    private static void requireSha(String value) {
        require(value); if (!value.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("SHA-256 required");
    }
    private static void require(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Repeatability fields are required");
    }
}
