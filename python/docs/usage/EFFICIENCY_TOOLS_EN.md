# Bounded Parser efficiency tools

Use [README](../../README.md) for the exact runtime and dependency setup, and
the [developer guide](../DEVELOPMENT.md) for public checks and execution bindings.
`$Root` denotes this Python module, not an enclosing Git repository.

## Inert mechanism probe

The retained probe observes one small multi-file fixture and memoized lookup
work. It does not run target programs or a scientific benchmark. Choose a new
output directory:

```powershell
$Probe = Join-Path $Root 'wp1_artifacts\my-efficiency-probe'
& $Py -I -B (Join-Path $Root 'scripts\efficiency_probe.py') $Probe
if ($LASTEXITCODE -ne 0) { throw 'Mechanism probe failed.' }
```

The probe uses `tests/fixtures/wp3_sources.json` and writes observations and a
fixture bundle. Warm-reader timings have no threshold and uncontrolled OS
cache effects. They do not establish general performance or semantic accuracy.

Production, executable check support, and documentation/configuration bindings
remain separate. New executions bind current file bytes; focused success is
not a full-lane gate. Research delivery and mixed Adapter lanes are omitted.

## Diagnostic and repeatability modes

`wp1.py --input REQUEST --output NEW_JSON_PATH --debug-analyze` uses the same
guarded intake, independent expectations, solver and canonical serialization.
`--fact-id` selects relation/site IDs and `--summary-limit` bounds returned facts.
Its envelope is NON_RELEASE and NOT_VALIDATED, with digest, counts and selected
facts. It does not create the three-member package and receiving readers reject
it. Counters never enter canonical semantic bytes.

`wp1.py --input REQUEST --output NEW_JSON_PATH --semantic-witness` produces only
a NON_RELEASE/NOT_VALIDATED digest/length/binding witness. A future A/B workflow
runs normal A publication, then B in a fresh process with independently loaded
inputs and recomputed source expectations. Comparison requires matching request,
inventory/custody, capacities, policies, production/runtime/dependency and
expectation identity, plus semantic digest and length. The resulting claim is
SEMANTIC_BYTE_REPEATABILITY, not two full package publications. No B validation
report or manifest is fabricated.

Publication still fully audits serialized A bytes, verifies the private stage
envelope and uses Windows no-replace promotion. `reuse_publication` is an internal
same-owner release operation: it requires the successful run record and intended
binding, current production identity, current exact membership/regularity and
all member/report hashes. It labels assurance REUSED_EXACT_BYTE_VALIDATION and
rejects missing/stale/incompatible proof. It is not receiving validation.
`read_neutral_package` always performs the full receiving audit. Archive callers
may use `read_neutral_members` after safe archive transport; it independently
checks the exact three-member envelope and every semantic validation rule.

