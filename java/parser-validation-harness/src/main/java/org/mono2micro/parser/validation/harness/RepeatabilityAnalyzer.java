package org.mono2micro.parser.validation.harness;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.mono2micro.parser.contract.Hashing;

/** Enforces that raw bytes/hashes are compared only within one candidate/version/configuration cell. */
public final class RepeatabilityAnalyzer {
    /**
     * Compares repetitions whose canonical bytes stay in their published files. The reported cell
     * key, execution identifiers, result hashes, canonical digests and the three verdicts are the
     * ones {@link #compare} produces for the same bundles; only the retention differs, because the
     * bytes are compared with a streaming file mismatch instead of an in-heap array equality.
     */
    public RepeatabilityReport compareFiles(List<RepeatabilityFileObservation> observations)
            throws IOException {
        if (observations == null || observations.size() < 2)
            throw new IllegalArgumentException("At least two fresh-process observations are required");
        String cellKey = observations.getFirst().cellKey();
        if (observations.stream().anyMatch(observation -> !cellKey.equals(observation.cellKey())))
            throw new IllegalArgumentException("Raw repeatability evidence cannot be compared across candidates, "
                    + "versions, configurations, fixtures, or variants");
        RepeatabilityFileObservation baseline = observations.getFirst();
        boolean bytesEqual = true;
        for (RepeatabilityFileObservation observation : observations) {
            if (observation == baseline) continue;
            if (Files.mismatch(baseline.canonicalFile(), observation.canonicalFile()) != -1L) {
                bytesEqual = false;
            }
        }
        boolean hashesEqual = observations.stream()
                .allMatch(value -> baseline.resultHash().equals(value.resultHash()));
        List<String> executionIds = observations.stream()
                .map(RepeatabilityFileObservation::executionId).toList();
        boolean idsDistinct = executionIds.stream().distinct().count() == observations.size();
        List<String> failures = new ArrayList<>();
        if (!bytesEqual) failures.add("CANDIDATE_LOCAL_CANONICAL_BYTES_DIFFER");
        if (!hashesEqual) failures.add("CANDIDATE_LOCAL_RESULT_HASHES_DIFFER");
        if (!idsDistinct) failures.add("EXECUTION_IDS_REUSED");
        List<String> resultHashes = observations.stream()
                .map(RepeatabilityFileObservation::resultHash).toList();
        List<String> canonicalHashes = observations.stream()
                .map(RepeatabilityFileObservation::validatedSha256).toList();
        return new RepeatabilityReport(cellKey, observations.size(), executionIds, resultHashes,
                List.copyOf(canonicalHashes), bytesEqual, hashesEqual, idsDistinct, failures);
    }

    public RepeatabilityReport compare(List<RepeatabilityObservation> observations) {
        if (observations == null || observations.size() < 2)
            throw new IllegalArgumentException("At least two fresh-process observations are required");
        String cellKey = observations.getFirst().cellKey();
        if (observations.stream().anyMatch(observation -> !cellKey.equals(observation.cellKey())))
            throw new IllegalArgumentException("Raw repeatability evidence cannot be compared across candidates, "
                    + "versions, configurations, fixtures, or variants");
        byte[] baseline = observations.getFirst().canonicalBytes();
        String baselineHash = observations.getFirst().resultHash();
        boolean bytesEqual = observations.stream().allMatch(value -> Arrays.equals(baseline,
                value.canonicalBytes()));
        boolean hashesEqual = observations.stream().allMatch(value -> baselineHash.equals(value.resultHash()));
        List<String> executionIds = observations.stream().map(RepeatabilityObservation::executionId).toList();
        boolean idsDistinct = executionIds.stream().distinct().count() == observations.size();
        List<String> failures = new ArrayList<>();
        if (!bytesEqual) failures.add("CANDIDATE_LOCAL_CANONICAL_BYTES_DIFFER");
        if (!hashesEqual) failures.add("CANDIDATE_LOCAL_RESULT_HASHES_DIFFER");
        if (!idsDistinct) failures.add("EXECUTION_IDS_REUSED");
        return new RepeatabilityReport(cellKey, observations.size(), executionIds,
                observations.stream().map(RepeatabilityObservation::resultHash).toList(),
                observations.stream().map(value -> Hashing.sha256Hex(value.canonicalBytes())).toList(),
                bytesEqual, hashesEqual, idsDistinct, failures);
    }
}
