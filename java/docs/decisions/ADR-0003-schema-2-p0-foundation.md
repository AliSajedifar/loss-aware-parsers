# ADR-0003: Introduce Schema 2.0 for the P0 foundation

Status: Accepted for implementation; empirical acceptance remains pending.

## Context

The locked Schema 1.0 bundle omitted required logical record families from specification Sections 18-19 and
Appendix C. Adding repository/build/scope provenance, typed Java type and executable facts, exact source content,
per-site resolution, annotation/lexical/comment facts, and closed event-level coverage makes previously optional or
absent data mandatory. That is an incompatible wire change under the project's versioning rules.

## Decision

- Preserve the locked `1.0/bundle.schema.json` resource and legacy read validation.
- Make `2.0/bundle.schema.json` the current writer contract.
- Lock both resources and the schema index by SHA-256.
- Require Schema 2.0 bundles to carry the P0/B01-B06 provenance and invariant-bearing families documented in the
  Phase 2 implementation report.
- Keep parser-native objects and operational execution fields outside both canonical schemas.

## Consequences

Schema 1.0 artifacts remain readable, but new domain bundles are emitted as 2.0. This decision establishes a
tool-independent contract only; it does not validate FixtureFrontend as a parser, approve an oracle, execute a
candidate comparison, or select a production frontend.
