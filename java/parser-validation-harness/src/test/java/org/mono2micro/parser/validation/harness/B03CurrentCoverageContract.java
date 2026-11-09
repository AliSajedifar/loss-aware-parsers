package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Keeps the frozen Stage 3 facts intact and specifies the one later loss-policy change exactly. */
final class B03CurrentCoverageContract {
    private B03CurrentCoverageContract() { }

    static void assertCurrentBundle(LoadedSyntheticFixture fixture, JsonNode actual) {
        // This source-owned anonymous type is independently pinned by B03's source span [156,171)
        // and owner/ordinal assertions. Its synthetic fixture supplies no constructor binding.
        String key = "type:418120d5a353ee8448abe5fc9a85efa9b114c8217af7c1b7bc198eaa1fd294d0#<init>";
        ObjectNode expected = JsonNodeFactory.instance.objectNode();
        fixture.expectedFactDrafts().values().forEach(document -> document.path("facts").fields()
                .forEachRemaining(family -> expected.set(family.getKey(), family.getValue().deepCopy())));
        var coverage = (ObjectNode) expected.path("coverage");
        var events = java.util.stream.StreamSupport.stream(coverage.path("events").spliterator(), false)
                .filter(e -> key.equals(e.path("candidate").path("source_key").asText())).toList();
        assertThat(events).hasSize(1);
        var event = (ObjectNode) events.getFirst();
        assertThat(event.path("terminal_state").asText()).isEqualTo("SKIPPED_BY_POLICY");
        assertThat(event.path("cause_code").asText()).isEqualTo("ANONYMOUS_CONSTRUCTOR_POLICY");
        event.put("terminal_state", "DROPPED_EXPLICIT");
        event.put("cause_code", "ANONYMOUS_CONSTRUCTOR_NOT_MATERIALIZED");
        var buckets = (ObjectNode) coverage.path("terminal_buckets");
        assertThat(buckets.remove("ENTITY/entity.declaration/SKIPPED_BY_POLICY").asInt()).isEqualTo(1);
        buckets.put("ENTITY/entity.declaration/DROPPED_EXPLICIT", 1);
        // Use the established closed-world identity/multiset and implementation-hash contract.
        // No families, records, owners, spans, diagnostics or counters are omitted.
        var comparison = new FixtureExpectationComparator().compareProjected(fixture,
                fixture.variantId(), expected, actual);
        assertThat(comparison.differences()).isEmpty();
        assertThat(comparison.status()).isEqualTo(OracleComparisonStatus.ACCEPTED);
        fixture.oracleSnapshot().assertUnchanged();
    }
}
