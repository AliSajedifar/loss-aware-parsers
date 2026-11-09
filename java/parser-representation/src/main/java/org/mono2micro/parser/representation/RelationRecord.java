package org.mono2micro.parser.representation;

import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import java.util.List;

public record RelationRecord(String id, String semanticKey, String kind, String sourceId,
                             SymbolReference targetReference, String siteId,
                             Integer occurrenceIndex, String evidenceChannel,
                             ResolutionResult<SymbolReference> declaredTarget,
                             List<String> requirementRefs) implements Comparable<RelationRecord> {
    public RelationRecord {
        if (id == null || semanticKey == null || kind == null || sourceId == null || targetReference == null)
            throw new IllegalArgumentException("Relation fields are required");
        if (!java.util.Set.of("DECLARES_TYPE", "DECLARES_EXECUTABLE", "DECLARES_FIELD", "INVOKES_DECLARED")
                .contains(kind)) throw new IllegalArgumentException("Unsupported P0 relation kind: " + kind);
        if ((siteId == null) != (occurrenceIndex == null))
            throw new IllegalArgumentException("siteId and occurrenceIndex must be present together");
        if (occurrenceIndex != null && occurrenceIndex < 0)
            throw new IllegalArgumentException("occurrenceIndex must be non-negative");
        if ("INVOKES_DECLARED".equals(kind) && (siteId == null || declaredTarget == null))
            throw new IllegalArgumentException("INVOKES_DECLARED requires site and declared-target resolution");
        if (!"INVOKES_DECLARED".equals(kind) && (siteId != null || declaredTarget != null))
            throw new IllegalArgumentException("Declaration relations cannot claim invocation evidence");
        if (evidenceChannel == null || evidenceChannel.isBlank())
            throw new IllegalArgumentException("evidenceChannel is required");
        requirementRefs = requirementRefs.stream().distinct().sorted().toList();
    }
    @Override public int compareTo(RelationRecord other) { return id.compareTo(other.id); }
}
