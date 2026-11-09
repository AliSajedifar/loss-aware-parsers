# Reviewed public regression fixtures

This is the exact fixture-only subset of `oracle-v2-approved-20260905-01a070f4`.
The six fixtures, authored expected facts, review records and controlled reference inputs are
unchanged. Original attribution is in each `oracle/review.yaml` and the supplied approval/index.
`PublicOracleFixtures` checks the five original approval/content pins and the complete fixture
member inventory against the original index before execution. No expected facts are regenerated.
The original index describes the larger historical publication; its non-fixture members are not
part of this test distribution. Publication-wide custody/replay tests and preparation tools are
omitted. This test helper does not replace or relax any production package validator.
