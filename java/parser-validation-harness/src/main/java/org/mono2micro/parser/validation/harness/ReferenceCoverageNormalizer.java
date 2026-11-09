package org.mono2micro.parser.validation.harness;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.mono2micro.parser.coverage.CandidateKey;
import org.mono2micro.parser.coverage.CoverageDimension;
import org.mono2micro.parser.coverage.CoverageEvent;
import org.mono2micro.parser.coverage.CoverageSummary;

/** Maps ledger-internal family labels onto the frozen public coverage vocabulary. */
final class ReferenceCoverageNormalizer {
    private static final Map<String, String> DEFINITIONS = Map.ofEntries(
            Map.entry("annotation.record", "every source annotation occurrence including explicit drop outcomes"),
            Map.entry("annotation.value", "every canonical annotation value structural position"),
            Map.entry("comment.record", "every source comment occurrence"),
            Map.entry("entity.declaration", "every activated declaration candidate including explicit implicit-member policy outcomes"),
            Map.entry("file.parse", "every included source file whose parse is attempted"),
            Map.entry("lexical.identifier", "every P0 declaration identifier in the five-role lexical universe"),
            Map.entry("normalization.native-denominator", "one capability terminal when native denominators are unavailable"),
            Map.entry("relation.declaration", "one containment relation per emitted declaration"),
            Map.entry("relation.invocation", "one relation candidate per source invocation occurrence"),
            Map.entry("resolution.candidate", "every activated declared-type or declared-target resolution position"),
            Map.entry("scope.file", "every controlled source file represented in variant scope evidence"));

    CoverageSummary normalize(CoverageSummary input, boolean finalProfile) {
        List<CoverageEvent> events = input.events().stream().map(event -> new CoverageEvent(
                new CandidateKey(event.candidate().dimension(), publicKind(event.candidate().dimension(),
                        event.candidate().kind()), event.candidate().sourceKey()), event.terminalState(),
                event.causeCode(), event.diagnosticIds()))
                .filter(event -> finalProfile || !"annotation.record".equals(event.candidate().kind())
                        || event.candidate().sourceKey().contains("|drop|"))
                .toList();
        Map<String, String> definitions = new LinkedHashMap<>();
        Map<String, Boolean> checks = new LinkedHashMap<>();
        events.stream().map(event -> event.candidate().kind()).distinct().sorted().forEach(kind -> {
            String definition = DEFINITIONS.get(kind);
            if (definition == null)
                throw new IllegalArgumentException("Unregistered public coverage kind: " + kind);
            long count = events.stream().filter(event -> event.candidate().kind().equals(kind)).count();
            definitions.put(kind, finalProfile ? "count=" + count : definition);
            checks.put(kind, true);
        });
        long count = events.size();
        return new CoverageSummary(input.contractVersion(), count, count,
                CoverageSummary.terminalBucketsFor(events), input.unobservableDenominators(), input.conserved(),
                events, definitions, checks, input.silentLossCount(), input.invariantStatus(),
                input.requirementRefs());
    }

    private String publicKind(CoverageDimension dimension, String internalKind) {
        if (internalKind.contains(".")) return internalKind;
        return switch (dimension) {
            case ANNOTATION -> "annotation.value";
            case ENTITY -> "entity.declaration";
            case FILE -> "file.parse";
            case LEXICAL -> "comment".equals(internalKind) ? "comment.record" : "lexical.identifier";
            case RELATION -> "invocation".equals(internalKind)
                    ? "relation.invocation" : "relation.declaration";
            case RESOLUTION -> "resolution.candidate";
            case SCOPE -> "scope.file";
            case NORMALIZATION, VALIDATION, ADAPTER -> throw new IllegalArgumentException(
                    dimension + " coverage cannot be projected into an accepted reference result");
        };
    }
}
