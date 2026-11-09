package org.mono2micro.parser.validation.harness;

import java.util.List;

public record FixtureComparisonReport(String fixtureId, OracleComparisonStatus status,
                                      List<FixtureDifference> differences) {
    public FixtureComparisonReport { differences = List.copyOf(differences); }
    /** True only for approved, hash-bound, closed-world agreement. */
    public boolean accepted() { return status == OracleComparisonStatus.ACCEPTED; }
}
