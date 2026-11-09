package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.mono2micro.parser.contract.M2mCanonical;
import org.mono2micro.parser.frontend.NativeEvidence;
import org.mono2micro.parser.frontend.NativeEvidenceKind;

/** One content-addressed native record, optionally linked to stable canonical fact IDs. */
public record EvidenceRecord(
        String reference,
        EvidenceKind kind,
        String content,
        List<String> canonicalFactIds,
        Map<String, String> attributes,
        @JsonInclude(JsonInclude.Include.NON_NULL) String rawEvidenceVersion,
        @JsonInclude(JsonInclude.Include.NON_NULL) String identityContractVersion,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        List<EvidenceExecutionObservation> executionObservations) implements Comparable<EvidenceRecord> {

    public static final String MULTI_OBSERVATION_VERSION = "stage-7-raw-evidence-v2";

    public EvidenceRecord {
        Objects.requireNonNull(kind, "kind");
        content = requireText(content, "content");
        canonicalFactIds = Objects.requireNonNull(canonicalFactIds, "canonicalFactIds").stream()
                .map(value -> requireText(value, "canonical fact id")).distinct()
                .sorted(M2mCanonical.utf8Order()).toList();
        TreeMap<String, String> sorted = new TreeMap<>();
        Objects.requireNonNull(attributes, "attributes").forEach((key, value) ->
                sorted.put(requireText(key, "attribute key"), requireText(value, "attribute value")));
        attributes = Map.copyOf(sorted);
        boolean legacy = rawEvidenceVersion == null && identityContractVersion == null
                && executionObservations == null;
        if (!legacy) {
            if (!MULTI_OBSERVATION_VERSION.equals(rawEvidenceVersion)) {
                throw new IllegalArgumentException("Unsupported raw evidence version");
            }
            if (!NativeEvidence.IDENTITY_CONTRACT_VERSION.equals(identityContractVersion)) {
                throw new IllegalArgumentException("Multi-observation evidence requires identity contract v3");
            }
            if (attributes.keySet().stream().anyMatch(NativeEvidence::isExecutionEvidenceAttribute)) {
                throw new IllegalArgumentException("Versioned semantic attributes contain execution evidence");
            }
            executionObservations = Objects.requireNonNull(executionObservations, "executionObservations")
                    .stream().distinct().sorted().toList();
            if (executionObservations.isEmpty()) {
                throw new IllegalArgumentException("Versioned evidence requires an execution observation");
            }
        }
        String expected = legacy
                ? NativeEvidence.reference(NativeEvidenceKind.valueOf(kind.name()), content, attributes)
                : NativeEvidence.reference(NativeEvidenceKind.valueOf(kind.name()), content, attributes,
                        identityContractVersion);
        if (!expected.equals(reference))
            throw new IllegalArgumentException("Evidence reference does not match its content");
    }

    public static EvidenceRecord create(EvidenceKind kind, String content, List<String> canonicalFactIds,
                                        Map<String, String> attributes) {
        List<String> facts = List.copyOf(canonicalFactIds);
        Map<String, String> copied = Map.copyOf(attributes);
        return new EvidenceRecord(reference(kind, content, facts, copied), kind, content, facts, copied,
                null, null, null);
    }

    static EvidenceRecord createVersioned(NativeEvidence evidence) {
        Map<String, String> semantic = NativeEvidence.semanticAttributes(evidence.attributes());
        Map<String, String> execution = NativeEvidence.executionAttributes(evidence.attributes());
        if (execution.isEmpty()) {
            throw new IllegalArgumentException("Versioned evidence is missing execution attributes");
        }
        return new EvidenceRecord(evidence.reference(), EvidenceKind.valueOf(evidence.kind().name()),
                evidence.content(), evidence.canonicalFactIds(), semantic, MULTI_OBSERVATION_VERSION,
                NativeEvidence.IDENTITY_CONTRACT_VERSION,
                List.of(new EvidenceExecutionObservation(execution)));
    }

    EvidenceRecord withCanonicalFactIds(List<String> factIds) {
        return new EvidenceRecord(reference, kind, content, factIds, attributes, rawEvidenceVersion,
                identityContractVersion, executionObservations);
    }

    EvidenceRecord mergeVersioned(NativeEvidence incoming) {
        EvidenceRecord candidate = createVersioned(incoming);
        if (!reference.equals(candidate.reference) || kind != candidate.kind
                || !content.equals(candidate.content) || !attributes.equals(candidate.attributes)) {
            throw new IllegalArgumentException("Native evidence reference collision");
        }
        java.util.TreeSet<EvidenceExecutionObservation> observations =
                new java.util.TreeSet<>(executionObservations);
        observations.addAll(candidate.executionObservations);
        java.util.TreeSet<String> facts = new java.util.TreeSet<>(M2mCanonical.utf8Order());
        facts.addAll(canonicalFactIds);
        facts.addAll(candidate.canonicalFactIds);
        return new EvidenceRecord(reference, kind, content, List.copyOf(facts), attributes,
                rawEvidenceVersion, identityContractVersion, List.copyOf(observations));
    }

    String canonicalValue() {
        String legacy = String.join("|",
                M2mCanonical.segment("reference", reference),
                M2mCanonical.segment("kind", kind.name()),
                M2mCanonical.segment("content", content),
                M2mCanonical.segment("facts", M2mCanonical.list(canonicalFactIds)),
                M2mCanonical.segment("attributes", M2mCanonical.map(attributes)));
        if (rawEvidenceVersion == null) return legacy;
        return String.join("|", legacy,
                M2mCanonical.segment("rawEvidenceVersion", rawEvidenceVersion),
                M2mCanonical.segment("identityContractVersion", identityContractVersion),
                M2mCanonical.segment("executionObservations", M2mCanonical.list(
                        executionObservations.stream().map(EvidenceExecutionObservation::canonicalValue).toList())));
    }

    @Override public int compareTo(EvidenceRecord other) {
        return reference.compareTo(other.reference);
    }

    private static String reference(EvidenceKind kind, String content, List<String> factIds,
                                    Map<String, String> attributes) {
        Objects.requireNonNull(factIds, "factIds");
        return NativeEvidence.reference(NativeEvidenceKind.valueOf(kind.name()), content, attributes);
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }
}
