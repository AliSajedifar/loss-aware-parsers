# ADR-0002: Separate analysis, execution, and result identity

Status: Accepted

`analysis_id` is deterministic over scientific inputs and the semantic
environment. `execution_id` is operational and random. `result_hash` is the
SHA-256 digest of canonical uncompressed semantic JSON. Only `analysis_id`
enters canonical fact provenance.

