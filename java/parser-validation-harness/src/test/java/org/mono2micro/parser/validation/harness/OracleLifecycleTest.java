package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OracleLifecycleTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test void authoredFactsDoNotImplyReviewApproval() {
        ObjectNode expected = completeExpected();
        ObjectNode review = pendingReview();
        review.put("scientific_facts_authored", true);

        assertThat(OracleLifecycle.validate(review, Map.of("expected.yaml", expected))).isEmpty();
    }

    @Test void frozenRequiresPriorApprovalTransitionReviewerAndBothBindings() {
        assertThat(OracleLifecycle.validReviewTransition(OracleLifecycle.ReviewStatus.APPROVED,
                OracleLifecycle.ReviewStatus.FROZEN, false)).isTrue();
        assertThat(OracleLifecycle.validReviewTransition(OracleLifecycle.ReviewStatus.REVIEW_IN_PROGRESS,
                OracleLifecycle.ReviewStatus.FROZEN, false)).isFalse();

        ObjectNode frozen = pendingReview();
        frozen.put("review_status", "FROZEN");
        frozen.put("reviewer", "reviewer-1");
        frozen.put("scientific_facts_authored", true);
        assertThat(OracleLifecycle.validate(frozen, Map.of("expected.yaml", completeExpected())))
                .contains("FROZEN_REQUIRES_BOTH_HASH_BINDINGS");
        frozen.putObject("reviewed_expected_hashes").put("expected.yaml", "a".repeat(64));
        frozen.putObject("reviewed_input_hashes").put("input", "b".repeat(64));
        assertThat(OracleLifecycle.validate(frozen, Map.of("expected.yaml", completeExpected()))).isEmpty();
    }

    @Test void expectedChangesResetReviewAndClearBindings() {
        ObjectNode stale = pendingReview();
        stale.put("review_status", "APPROVED");
        stale.putObject("reviewed_expected_hashes").put("expected.yaml", "a".repeat(64));
        assertThat(OracleLifecycle.validateExpectedDocumentChange(stale))
                .contains("EXPECTED_CHANGE_MUST_RESET_REVIEW", "EXPECTED_CHANGE_MUST_CLEAR_HASH_BINDINGS");

        assertThat(OracleLifecycle.validateExpectedDocumentChange(pendingReview())).isEmpty();
        assertThat(OracleLifecycle.validReviewTransition(OracleLifecycle.ReviewStatus.APPROVED,
                OracleLifecycle.ReviewStatus.PENDING_INDEPENDENT_REVIEW, true)).isTrue();
    }

    private ObjectNode completeExpected() {
        ObjectNode value = mapper.createObjectNode();
        value.put("authoring_status", "AUTHORING_COMPLETE");
        value.put("closed_world", true);
        value.putObject("facts").putArray("entities");
        return value;
    }

    private ObjectNode pendingReview() {
        ObjectNode value = mapper.createObjectNode();
        value.put("review_status", "PENDING_INDEPENDENT_REVIEW");
        value.put("reviewer", "unassigned");
        value.put("implementation_output_may_update_oracle", false);
        value.put("scientific_facts_authored", false);
        return value;
    }
}
