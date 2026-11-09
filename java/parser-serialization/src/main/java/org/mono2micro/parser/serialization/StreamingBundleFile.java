package org.mono2micro.parser.serialization;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Bounded operational index produced by streaming canonical readback. */
public record StreamingBundleFile(
        long byteLength, String sha256, String schemaVersion, String analysisId,
        String achievedMode, String implementationConfigurationHash,
        long observedCandidates, long terminalCandidates, long silentLossCount,
        List<SourceFile> sourceFiles, Set<String> confirmedFactIds,
        Map<String, Set<String>> nativeEvidenceReferences) {
    public StreamingBundleFile {
        if (byteLength < 0 || sha256 == null || !sha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Streaming file integrity is invalid");
        }
        sourceFiles = List.copyOf(sourceFiles);
        confirmedFactIds = Set.copyOf(confirmedFactIds);
        nativeEvidenceReferences = Map.copyOf(nativeEvidenceReferences);
    }

    public record SourceFile(String id, String path, String originalHash, long originalByteLength) {
        public SourceFile {
            if (id == null || path == null || originalHash == null || originalByteLength < 0) {
                throw new IllegalArgumentException("Streaming source-file index is invalid");
            }
        }
    }
}
