package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.mono2micro.parser.frontend.NativeEvidence;
import org.mono2micro.parser.frontend.NativeEvidenceKind;
import org.mono2micro.parser.frontend.NativeEvidenceSink;

/** Thread-safe run collector that keeps native observations outside canonical representation. */
public final class NativeEvidenceCollector implements NativeEvidenceSink {
    private final Map<String, EvidenceRecord> records = new LinkedHashMap<>();

    @Override
    public synchronized String record(NativeEvidenceKind kind, String content,
                                      List<String> canonicalFactIds, Map<String, String> attributes) {
        NativeEvidence incoming = NativeEvidence.create(kind, content, canonicalFactIds, attributes);
        EvidenceRecord previous = records.get(incoming.reference());
        boolean versioned = !NativeEvidence.executionAttributes(incoming.attributes()).isEmpty();
        if (previous == null) {
            records.put(incoming.reference(), versioned ? EvidenceRecord.createVersioned(incoming)
                    : new EvidenceRecord(incoming.reference(), EvidenceKind.valueOf(incoming.kind().name()),
                            incoming.content(), incoming.canonicalFactIds(), incoming.attributes(),
                            null, null, null));
        } else if (versioned && previous.rawEvidenceVersion() != null) {
            records.put(incoming.reference(), previous.mergeVersioned(incoming));
        } else {
            if (versioned || previous.kind() != EvidenceKind.valueOf(incoming.kind().name())
                    || !previous.content().equals(incoming.content())
                    || !previous.attributes().equals(incoming.attributes()))
                throw new IllegalArgumentException("Native evidence reference collision");
            LinkedHashSet<String> facts = new LinkedHashSet<>(previous.canonicalFactIds());
            facts.addAll(incoming.canonicalFactIds());
            records.put(incoming.reference(), previous.withCanonicalFactIds(List.copyOf(facts)));
        }
        return incoming.reference();
    }

    public synchronized void attachCanonicalReferences(JsonNode canonicalBundle) {
        Objects.requireNonNull(canonicalBundle, "canonicalBundle");
        attach(canonicalBundle, null);
    }

    /** Attaches the bounded streaming index without materializing the canonical JSON tree. */
    public synchronized void attachCanonicalReferences(Map<String, Set<String>> references) {
        Objects.requireNonNull(references, "references").forEach((reference, factIds) ->
                factIds.stream().sorted().forEach(factId -> link(reference, factId)));
    }

    /** Fact IDs already named by the frontend and therefore required during streaming readback. */
    public synchronized Set<String> requiredCanonicalFactIds() {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        records.values().forEach(record -> result.addAll(record.canonicalFactIds()));
        return Set.copyOf(result);
    }

    public synchronized List<EvidenceRecord> evidenceRecords() {
        return records.values().stream().sorted().toList();
    }

    public synchronized List<NativeEvidence> nativeRecords() {
        List<NativeEvidence> result = new ArrayList<>();
        for (EvidenceRecord record : records.values().stream().sorted().toList()) {
            if (record.rawEvidenceVersion() == null) {
                result.add(new NativeEvidence(record.reference(), NativeEvidenceKind.valueOf(record.kind().name()),
                        record.content(), record.canonicalFactIds(), record.attributes()));
                continue;
            }
            for (EvidenceExecutionObservation observation : record.executionObservations()) {
                java.util.TreeMap<String, String> raw = new java.util.TreeMap<>(record.attributes());
                raw.putAll(observation.attributes());
                result.add(new NativeEvidence(record.reference(), NativeEvidenceKind.valueOf(record.kind().name()),
                        record.content(), record.canonicalFactIds(), raw));
            }
        }
        return List.copyOf(result);
    }

    private void attach(JsonNode node, String inheritedFactId) {
        if (node.isObject()) {
            String factId = factId(node, inheritedFactId);
            JsonNode reference = node.get("native_evidence_reference");
            if (reference != null && reference.isTextual()) {
                if (factId == null)
                    throw new IllegalArgumentException("Native evidence reference has no owning canonical fact");
                link(reference.asText(), factId);
            }
            node.fields().forEachRemaining(entry -> attach(entry.getValue(), factId));
        } else if (node.isArray()) {
            node.forEach(value -> attach(value, inheritedFactId));
        }
    }

    private void link(String reference, String factId) {
        EvidenceRecord previous = records.get(reference);
        if (previous == null)
            throw new IllegalArgumentException("Canonical fact references missing native evidence: " + reference);
        LinkedHashSet<String> facts = new LinkedHashSet<>(previous.canonicalFactIds());
        facts.add(factId);
        records.put(reference, previous.withCanonicalFactIds(new ArrayList<>(facts)));
    }

    private String factId(JsonNode node, String fallback) {
        for (String field : List.of("id", "entity_id", "diagnostic_id")) {
            JsonNode value = node.get(field);
            if (value != null && value.isTextual() && !value.asText().isBlank()) return value.asText();
        }
        return fallback;
    }
}
