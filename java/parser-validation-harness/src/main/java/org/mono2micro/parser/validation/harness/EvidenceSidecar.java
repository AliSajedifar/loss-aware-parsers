package org.mono2micro.parser.validation.harness;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.mono2micro.parser.contract.M2mCanonical;
import org.mono2micro.parser.frontend.FrontendArtifact;
import org.mono2micro.parser.frontend.FrontendDescriptor;

/** Integrity-bound operational/native evidence, deliberately outside RepresentationBundle and Schema 2.1. */
public record EvidenceSidecar(
        String sidecarVersion,
        String analysisId,
        String executionId,
        String candidateLabel,
        String providerId,
        String descriptorHash,
        List<FrontendArtifact> artifacts,
        List<EvidenceRecord> records,
        List<EvidenceLink> links,
        Map<String, Long> timingsMillis,
        Map<String, Long> memoryBytes,
        Map<String, String> executionInformation,
        List<EvidenceFailure> failures,
        String integrityHash) {

    public EvidenceSidecar {
        sidecarVersion = requireText(sidecarVersion, "sidecarVersion");
        if (!"stage-7-evidence-v1".equals(sidecarVersion))
            throw new IllegalArgumentException("Unsupported evidence sidecar version");
        analysisId = requireText(analysisId, "analysisId");
        executionId = requireText(executionId, "executionId");
        candidateLabel = requireText(candidateLabel, "candidateLabel");
        providerId = requireText(providerId, "providerId");
        descriptorHash = requireSha256(descriptorHash, "descriptorHash");
        artifacts = Objects.requireNonNull(artifacts, "artifacts").stream().distinct().sorted().toList();
        records = Objects.requireNonNull(records, "records").stream().distinct().sorted().toList();
        if (records.stream().map(EvidenceRecord::reference).distinct().count() != records.size())
            throw new IllegalArgumentException("Duplicate sidecar evidence reference");
        links = Objects.requireNonNull(links, "links").stream().distinct().sorted().toList();
        timingsMillis = nonNegativeLongMap(timingsMillis, "timing");
        memoryBytes = nonNegativeLongMap(memoryBytes, "memory");
        executionInformation = stringMap(executionInformation);
        failures = Objects.requireNonNull(failures, "failures").stream().distinct().sorted().toList();
        validateBidirectionalClosure(records, links);
        String expected = calculate(sidecarVersion, analysisId, executionId, candidateLabel, providerId,
                descriptorHash, artifacts, records, links, timingsMillis, memoryBytes, executionInformation,
                failures);
        if (!expected.equals(integrityHash))
            throw new IllegalArgumentException("Evidence sidecar integrity hash mismatch");
    }

    public static EvidenceSidecar create(
            String analysisId, String executionId, String candidateLabel, FrontendDescriptor descriptor,
            List<EvidenceRecord> records, Map<String, Long> timingsMillis, Map<String, Long> memoryBytes,
            Map<String, String> executionInformation) {
        List<EvidenceLink> links = records.stream().flatMap(record -> record.canonicalFactIds().stream()
                .map(factId -> new EvidenceLink(factId, record.reference()))).toList();
        return create(analysisId, executionId, candidateLabel, descriptor, records, links, timingsMillis,
                memoryBytes, executionInformation, List.of());
    }

    public static EvidenceSidecar create(
            String analysisId, String executionId, String candidateLabel, FrontendDescriptor descriptor,
            List<EvidenceRecord> records, List<EvidenceLink> links, Map<String, Long> timingsMillis,
            Map<String, Long> memoryBytes, Map<String, String> executionInformation,
            List<EvidenceFailure> failures) {
        Objects.requireNonNull(descriptor, "descriptor");
        String version = "stage-7-evidence-v1";
        String integrity = calculate(version, analysisId, executionId, candidateLabel, descriptor.providerId(),
                descriptor.descriptorHash(), descriptor.artifacts(), records, links, timingsMillis, memoryBytes,
                executionInformation, failures);
        return new EvidenceSidecar(version, analysisId, executionId, candidateLabel, descriptor.providerId(),
                descriptor.descriptorHash(), descriptor.artifacts(), records, links, timingsMillis, memoryBytes,
                executionInformation, failures, integrity);
    }

    public EvidenceRecord requireRecord(String reference) {
        return records.stream().filter(record -> record.reference().equals(reference)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown evidence reference: " + reference));
    }

    public void validateAgainst(FrontendDescriptor descriptor) {
        if (!providerId.equals(descriptor.providerId()) || !descriptorHash.equals(descriptor.descriptorHash())
                || !artifacts.equals(descriptor.artifacts()))
            throw new IllegalArgumentException("Sidecar provenance does not match frontend descriptor");
    }

    /** Validates the sidecar half of every canonical/native link against the canonical fact universe. */
    public void validateReferences(Set<String> canonicalFactIds) {
        Set<String> facts = Set.copyOf(Objects.requireNonNull(canonicalFactIds, "canonicalFactIds"));
        Map<String, EvidenceRecord> recordsByReference = new TreeMap<>();
        records.forEach(record -> recordsByReference.put(record.reference(), record));
        for (EvidenceLink link : links) {
            if (!facts.contains(link.canonicalFactId()))
                throw new IllegalArgumentException("Sidecar references missing canonical fact: "
                        + link.canonicalFactId());
            if (!recordsByReference.containsKey(link.evidenceReference()))
                throw new IllegalArgumentException("Unknown evidence reference: " + link.evidenceReference());
        }
    }

    private static void validateBidirectionalClosure(List<EvidenceRecord> records, List<EvidenceLink> links) {
        Map<String, EvidenceRecord> byReference = new TreeMap<>();
        records.forEach(record -> byReference.put(record.reference(), record));
        Set<EvidenceLink> declared = new HashSet<>(links);
        for (EvidenceLink link : links) {
            EvidenceRecord record = byReference.get(link.evidenceReference());
            if (record == null)
                throw new IllegalArgumentException("Evidence link references a missing sidecar record");
            if (!record.canonicalFactIds().contains(link.canonicalFactId()))
                throw new IllegalArgumentException("Evidence link is absent from the record's reverse references");
        }
        for (EvidenceRecord record : records) {
            for (String factId : record.canonicalFactIds()) {
                if (!declared.contains(new EvidenceLink(factId, record.reference())))
                    throw new IllegalArgumentException("Evidence record is missing its forward canonical link");
            }
        }
    }

    private static String calculate(String version, String analysisId, String executionId, String candidateLabel,
                                    String providerId, String descriptorHash, List<FrontendArtifact> artifacts,
                                    List<EvidenceRecord> records, List<EvidenceLink> links,
                                    Map<String, Long> timings, Map<String, Long> memory,
                                    Map<String, String> executionInformation, List<EvidenceFailure> failures) {
        List<String> artifactValues = artifacts.stream().sorted().map(FrontendArtifact::configurationValue).toList();
        List<String> recordValues = records.stream().sorted().map(EvidenceRecord::canonicalValue).toList();
        List<String> linkValues = links.stream().sorted().map(EvidenceLink::canonicalValue).toList();
        List<String> failureValues = failures.stream().sorted().map(EvidenceFailure::canonicalValue).toList();
        String body = String.join("|",
                M2mCanonical.segment("version", requireText(version, "sidecarVersion")),
                M2mCanonical.segment("analysis", requireText(analysisId, "analysisId")),
                M2mCanonical.segment("execution", requireText(executionId, "executionId")),
                M2mCanonical.segment("candidate", requireText(candidateLabel, "candidateLabel")),
                M2mCanonical.segment("provider", requireText(providerId, "providerId")),
                M2mCanonical.segment("descriptor", requireSha256(descriptorHash, "descriptorHash")),
                M2mCanonical.segment("artifacts", M2mCanonical.list(artifactValues)),
                M2mCanonical.segment("records", M2mCanonical.list(recordValues)),
                M2mCanonical.segment("links", M2mCanonical.list(linkValues)),
                M2mCanonical.segment("timings", M2mCanonical.map(longStrings(timings))),
                M2mCanonical.segment("memory", M2mCanonical.map(longStrings(memory))),
                M2mCanonical.segment("executionInformation", M2mCanonical.map(executionInformation)),
                M2mCanonical.segment("failures", M2mCanonical.list(failureValues)));
        return M2mCanonical.hash("m2m-stage-7-evidence-sidecar-v1", body);
    }

    private static Map<String, Long> nonNegativeLongMap(Map<String, Long> values, String label) {
        TreeMap<String, Long> sorted = new TreeMap<>();
        Objects.requireNonNull(values, label + " values").forEach((key, value) -> {
            requireText(key, label + " key");
            if (value == null || value < 0) throw new IllegalArgumentException(label + " values must be non-negative");
            sorted.put(key, value);
        });
        return Map.copyOf(sorted);
    }

    private static Map<String, String> stringMap(Map<String, String> values) {
        TreeMap<String, String> sorted = new TreeMap<>();
        Objects.requireNonNull(values, "executionInformation").forEach((key, value) ->
                sorted.put(requireText(key, "execution information key"),
                        requireText(value, "execution information value")));
        return Map.copyOf(sorted);
    }

    private static Map<String, String> longStrings(Map<String, Long> values) {
        TreeMap<String, String> result = new TreeMap<>();
        values.forEach((key, value) -> result.put(key, Long.toString(value)));
        return result;
    }

    private static String requireSha256(String value, String name) {
        value = requireText(value, name);
        if (!value.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException(name + " must be a lowercase SHA-256 value");
        return value;
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }
}
