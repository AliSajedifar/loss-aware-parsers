package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Canonical ADR-0005 authoring and independent-review lifecycle checks. */
public final class OracleLifecycle {
    private OracleLifecycle() { }

    public enum AuthoringStatus {
        PENDING_INDEPENDENT_AUTHORING, AUTHORING_IN_PROGRESS, AUTHORING_COMPLETE, AUTHORING_BLOCKED
    }

    public enum ReviewStatus {
        PENDING_INDEPENDENT_REVIEW, REVIEW_IN_PROGRESS, CHANGES_REQUESTED, APPROVED, FROZEN
    }

    public static List<String> validate(JsonNode review, Map<String, JsonNode> expectedDocuments) {
        List<String> violations = new ArrayList<>();
        if (review.path("implementation_output_may_update_oracle").asBoolean(true))
            violations.add("IMPLEMENTATION_ORACLE_UPDATE_MUST_BE_FALSE");

        boolean authoredFacts = expectedDocuments.values().stream().anyMatch(OracleLifecycle::hasAuthoredFacts);
        if (review.path("scientific_facts_authored").asBoolean(false) != authoredFacts)
            violations.add("SCIENTIFIC_FACTS_AUTHORED_MISMATCH");

        boolean everyCompleteAndClosed = !expectedDocuments.isEmpty();
        for (Map.Entry<String, JsonNode> entry : expectedDocuments.entrySet()) {
            String value = entry.getValue().path("authoring_status").asText();
            try {
                AuthoringStatus.valueOf(value);
            } catch (IllegalArgumentException exception) {
                violations.add("INVALID_AUTHORING_STATUS:" + entry.getKey());
            }
            everyCompleteAndClosed &= AuthoringStatus.AUTHORING_COMPLETE.name().equals(value)
                    && entry.getValue().path("closed_world").asBoolean(false);
        }

        ReviewStatus status;
        try {
            status = ReviewStatus.valueOf(review.path("review_status").asText());
        } catch (IllegalArgumentException exception) {
            violations.add("INVALID_REVIEW_STATUS");
            return List.copyOf(violations);
        }
        boolean assigned = !review.path("reviewer").asText().isBlank()
                && !"unassigned".equalsIgnoreCase(review.path("reviewer").asText());
        boolean expectedHashes = nonEmptyObject(review.path("reviewed_expected_hashes"));
        boolean inputHashes = nonEmptyObject(review.path("reviewed_input_hashes"));

        if (status == ReviewStatus.PENDING_INDEPENDENT_REVIEW) {
            if (assigned) violations.add("PENDING_REVIEW_REQUIRES_UNASSIGNED_REVIEWER");
            if (expectedHashes || inputHashes) violations.add("PENDING_REVIEW_REQUIRES_CLEARED_HASH_BINDINGS");
        }
        if (Set.of(ReviewStatus.REVIEW_IN_PROGRESS, ReviewStatus.CHANGES_REQUESTED,
                ReviewStatus.APPROVED, ReviewStatus.FROZEN).contains(status) && !assigned)
            violations.add("ACTIVE_REVIEW_REQUIRES_ASSIGNED_REVIEWER");
        if (Set.of(ReviewStatus.APPROVED, ReviewStatus.FROZEN).contains(status)
                && !everyCompleteAndClosed)
            violations.add("APPROVAL_REQUIRES_COMPLETE_CLOSED_EXPECTATIONS");
        if (status == ReviewStatus.FROZEN && (!expectedHashes || !inputHashes))
            violations.add("FROZEN_REQUIRES_BOTH_HASH_BINDINGS");
        return List.copyOf(violations);
    }

    public static boolean validAuthoringTransition(AuthoringStatus from, AuthoringStatus to) {
        if (from == to) return true;
        return switch (from) {
            case PENDING_INDEPENDENT_AUTHORING -> Set.of(AuthoringStatus.AUTHORING_IN_PROGRESS,
                    AuthoringStatus.AUTHORING_BLOCKED).contains(to);
            case AUTHORING_IN_PROGRESS -> Set.of(AuthoringStatus.AUTHORING_COMPLETE,
                    AuthoringStatus.AUTHORING_BLOCKED).contains(to);
            case AUTHORING_BLOCKED -> to == AuthoringStatus.AUTHORING_IN_PROGRESS;
            case AUTHORING_COMPLETE -> to == AuthoringStatus.AUTHORING_IN_PROGRESS;
        };
    }

    public static boolean validReviewTransition(ReviewStatus from, ReviewStatus to,
                                                boolean expectedDocumentChanged) {
        if (expectedDocumentChanged) return to == ReviewStatus.PENDING_INDEPENDENT_REVIEW;
        if (from == to) return true;
        return switch (from) {
            case PENDING_INDEPENDENT_REVIEW -> to == ReviewStatus.REVIEW_IN_PROGRESS;
            case REVIEW_IN_PROGRESS -> Set.of(ReviewStatus.CHANGES_REQUESTED, ReviewStatus.APPROVED).contains(to);
            case CHANGES_REQUESTED -> to == ReviewStatus.PENDING_INDEPENDENT_REVIEW;
            case APPROVED -> to == ReviewStatus.FROZEN;
            case FROZEN -> false;
        };
    }

    /** Expected-document changes always invalidate review and both reviewer-owned bindings. */
    public static List<String> validateExpectedDocumentChange(JsonNode afterReview) {
        List<String> violations = new ArrayList<>();
        if (!ReviewStatus.PENDING_INDEPENDENT_REVIEW.name().equals(afterReview.path("review_status").asText()))
            violations.add("EXPECTED_CHANGE_MUST_RESET_REVIEW");
        if (nonEmptyObject(afterReview.path("reviewed_expected_hashes"))
                || nonEmptyObject(afterReview.path("reviewed_input_hashes")))
            violations.add("EXPECTED_CHANGE_MUST_CLEAR_HASH_BINDINGS");
        if (afterReview.path("implementation_output_may_update_oracle").asBoolean(true))
            violations.add("IMPLEMENTATION_ORACLE_UPDATE_MUST_BE_FALSE");
        return List.copyOf(violations);
    }

    private static boolean hasAuthoredFacts(JsonNode document) {
        JsonNode facts = document.path("facts");
        return facts.isObject() && facts.size() > 0;
    }

    private static boolean nonEmptyObject(JsonNode value) { return value.isObject() && value.size() > 0; }
}
