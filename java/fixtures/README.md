# Synthetic fixture suite

Fixture inputs, expected facts, review state, and empirical execution status are separate artifacts.

- `TECHNICALLY_PREPARED_FOR_ORACLE_AUTHORING` means controlled project/variant inputs, a technical hash manifest,
  pending expected-fact template, and pending review record exist. It does not mean expected facts are correct.
- `PARTIAL` means part of the technical path executes but required scientific expected facts remain incomplete.
- `DEFINITION_SCAFFOLD` means only a scenario boundary exists.
- `FROZEN` is reserved for independently authored/reviewed expected facts with recorded hashes. No fixture currently
  has this status.

The CLI `demo` is separate from this suite. The data-driven harness loads B03's real checked-in manifest, bytes,
FixtureFrontend input, and expected-fact drafts. FixtureFrontend is a test double; its output cannot establish parser
validity and cannot define an oracle.

## Manifest shape

`fixture.yaml` declares `build_units` as structured entries (`path`, `build_system`, `source_roots`, optional
`frontend_inputs`). A multi-unit fixture must declare `frontend_inputs` per build unit; a single-unit fixture may
rely on the `fake/frontend-input[-variant].yaml` convention. The generic loader/executor iterates every applicable
build unit and source root, so no fixture needs bespoke execution code.

Variant manifests declare **input conditions** (`active_build_units`, `excluded_build_units`,
`missing_build_units`, `resolution_environment`, `removed_roots`) and **execution policy**
(`resolution_requested`, `resolution_profile`, `requested_mode`, `schema_version`). A variant must never declare an
expected scientific outcome such as a resolution state; that is the independent oracle author's adjudication.

Expected-fact documents use `authoring_status`, `closed_world` and a family-keyed `facts` object. The closed-world
family manifest (`required_families`) lives in `oracle/review.yaml`, which is where the comparator reads it. Files
under `fake/` are controlled implementation inputs, never oracle evidence.

## Source-root semantics

`removed_roots` is the **single authoritative** per-variant root operator: the analysed root set is
`declared_roots − removed_roots`, where the declared roots are the build unit's `source_roots` in
`fixture.yaml`. `included_roots` is **not** part of the variant contract and must not be declared
(ADR-0005 D7); the loader rejects it as an unknown field rather than silently ignoring it.

A removed or otherwise unavailable root **remains in the run's scope manifest** with
`inclusion_state: UNRESOLVED`, and its files are accounted in the `scope_unresolved` bucket of
`discovered = in_scope + excluded + scope_unresolved`. It is never dropped from scope accounting
(specification §7, §16; ADR-0005 D10). Each such file remains a `scope.file` candidate terminalised
`CLASSIFIED_FAILURE` with cause `ROOT_UNRESOLVED`, but it is outside the `file.parse`, entity and
relation candidate universes. This is distinct from a build unit declared in
`excluded_build_units`, whose roots remain in the manifest as `EXCLUDED`, and from one declared in
`missing_build_units`, which is absent from the manifest because the run has no evidence it exists.

## Synthetic fixture provenance protocol (CA-1)

This is the normative controlled-input namespace for every synthetic fixture. It is implemented by
`FixtureProvenance` and ratified by ADR-0005 D5. Encoding is UTF-8, `LF` is `U+000A`, the path
separator is `/`, and every `content_hash` is the lowercase-hex SHA-256 of a file's original bytes.

```
repository_key       = "synthetic-fixture:" + fixture_id
revision             = "fixture-version:" + fixture_version
submodule_state_hash = SHA-256("fixture-no-submodules")
                     = 1e2c92b9bd7e9975b001ab206c39b1d45bfc47e543327fd361187ab5e74d8f1d

content_manifest_hash, single-source fixture
  = SHA-256( fixture_id + LF + content_hash )

content_manifest_hash, multi-source fixture
  = SHA-256( fixture_id + concat over ascending relative_path of
             ( LF + relative_path + "=" + content_hash ) )
```

`relative_path` is repository-relative within the fixture; ordering is ascending over `relative_path`;
a duplicate path is a fatal fixture error. The manifest describes the fixture's **declared controlled
source inventory** — every source reachable from the declared build-unit source roots — independent of
variant and independent of which files a given run analyses. That is what keeps a multi-unit fixture's
snapshot, build-unit, root and file identities variant-invariant.

## Oracle expectation units and lifecycle

An expected-fact document may carry a selector naming the run it describes:

```yaml
expectation_unit:
  fixture_id: B01
  variant_id: removed-dependency
```

One variant produces exactly one run-level bundle (ADR-0005 D8), so there is no build-unit or
source-file selector. A document without `expectation_unit` applies to the fixture's
`default_variant`; `fixture_id` is a fail-loud cross-check, not a selection dimension. Expected-family
uniqueness is keyed on (expectation_unit, family), so the same family may be authored for two
variants.

`required_families` in `review.yaml` may be a map keyed by `variant_id`; a single list means
"identical for every required variant". A required variant that produces no analysis bundle — B06's
`mutation-suite` is the only current case — is declared `NOT_AN_ANALYSIS_RUN` and is exempt from
expected-package completeness. A fixture is closed-world eligible only when every required, non-exempt
variant has a complete package.

Authoring state and review state are independent axes (ADR-0005 D11). `authoring_status` moves
`PENDING_INDEPENDENT_AUTHORING` → `AUTHORING_IN_PROGRESS` → `AUTHORING_COMPLETE` (or
`AUTHORING_BLOCKED`); `review_status` moves `PENDING_INDEPENDENT_REVIEW` → `REVIEW_IN_PROGRESS` →
`CHANGES_REQUESTED` / `APPROVED` → `FROZEN`. `scientific_facts_authored` is a fact about the artifact,
not a review verdict. Any change to an expected document resets `review_status` and clears both
reviewed-hash maps. `implementation_output_may_update_oracle` is `false` in every state.

Normal verification never writes `fixtures/**/oracle/**`. The harness has no oracle writer, captures SHA-256 for every
oracle input, and verifies those hashes after comparisons. Pending expected facts return `PENDING_EXPECTATIONS`, not
a conformance pass. Independent authors must derive expected facts from the controlled source/protocol, record review
hashes, and obtain reviewer approval outside the implementation-under-test workflow.
