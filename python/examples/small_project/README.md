# Small project example

Follow the [root quickstart](../../README.md#quickstart). These source files are
inert input; do not run their functions or tests for Parser setup.
`provider-context.json` uses the existing provider-context format with the
default single logical root. It is example configuration, not a global profile.

Source facts to check before inspecting output:

- `pricing.py` owns `subtotal` and `Receipt`; `Receipt` owns `total`, which calls
  `subtotal`.
- `checkout.py` imports `subtotal` from `pricing`, and `checkout` calls it across
  files. Its `notify(amount)` call uses an unknown parameter.
- `test_pricing.py` imports/calls the same helper. Its TEST role admits native
  analysis while excluding it from the optional APPLICATION module projection.

Verified readback: three parsed files, four CALL sites, two import items, eight
relation questions, `VALID`, and `COMPLETE_WITHIN_WP3_SCOPE`. Direct `subtotal`
calls resolve locally; `notify(amount)` stays `UNRESOLVED` with an unknown
remainder. Import provider/member questions are not additional authored calls.
No degraded-publication flag is needed.

To inspect more rows, continue with the quickstart's variables:

```powershell
& $Py -I -B (Join-Path $Root 'scripts\read_package.py') --input $Package --limit 100
if ($LASTEXITCODE -ne 0) { throw 'Reader validation failed.' }
```

Compare source hashes, lengths, and decoded bytes against the actual files, then
join relation target IDs to `entities[].id`. The
[reader procedure](../../docs/usage/USAGE.md#native-output-and-independent-reader)
shows the real API return shape. No fixed package hash is promised across
runtime descriptors or legitimate operational changes.
