# PythonParser development

Use [README](../README.md) for setup and the recommended user path, and
[USAGE](usage/USAGE.md) for configuration/native contracts. Development does
not require target dependencies or execution. Preserve the `src/` layout and
`m2m_python_parser` namespace. Current source/build identity is separate from
the analyzed project identity and any historical execution receipt.

For a first contribution, follow README setup, run the focused check below,
then use the execution map to locate the existing rule and its fixture. The
public checks are self-contained; reading research campaign history is not a
prerequisite. Licensing scope is in [README](../README.md#license); preserve
the module-local [LICENSE](../LICENSE), existing attributions, and byte-sensitive
fixture payloads when making documentation-only changes.

## Execution map

| Stage | Current authority/responsibility |
|---|---|
| Source launcher | [wp1.py](../wp1.py) adds its own trusted `src`, then calls `cli.main` |
| User preparation | [scripts/prepare_capture.py](../scripts/prepare_capture.py) reads explicit original files, checks paths/links/capacity, calls existing request/admission/view validators, and writes captured JSON exclusively |
| CLI/request routing | [cli.py](../src/m2m_python_parser/cli.py): `_load_request`, `_capture_request`, `load_capture`, `main`; capacity and exact request shapes precede capture/raw-Git/prepared dispatch |
| Captured admission | [intake.py](../src/m2m_python_parser/intake.py): `capture`, ROLES, original-byte inventory, strict encoding/AST admission and byte/token coordinates |
| Git | [git_intake.py](../src/m2m_python_parser/git_intake.py): `GitReader`, `load_git`; explicit local commit/tree/selected blobs, isolated read-only subprocesses |
| Snapshot | [snapshot.py](../src/m2m_python_parser/snapshot.py): `inventory_tree`, `prepare`, `disposition`, `load_prepared`; full raw tree proof and frozen source bytes, then revalidation |
| Source views | [source_view.py](../src/m2m_python_parser/source_view.py): `apply`, original-byte complete-subtree matching and selected AST view |
| Scope/ownership | [scopes.py](../src/m2m_python_parser/scopes.py): `ScopeIndex`, `parameters`, `declaration_id`, `census_owners`; private lexical scopes, parameter kinds, declaration/evaluation ownership |
| Resolution | [native.py](../src/m2m_python_parser/native.py): `analyze`, `NativeIndex.module`, `get_export`, `solve`; bounded aliases, imports/exports, call/base/member candidates |
| Framework/guards | [catalog.py](../src/m2m_python_parser/catalog.py), [relationships.py](../src/m2m_python_parser/relationships.py): catalog provenance, TYPE_CHECKING interpretation, source AppConfig/model evidence and relation components |
| Census | `native.independent_expectations`, supported by scope census: obligations from admitted source before mapper emission; shares AST, not a runtime oracle |
| Common authority | [common.py](../src/m2m_python_parser/common.py): SCHEMA, detail schemas, IDs, guards, source/reference/request joins, `read_neutral_package`, optional MODULE projection |
| Capacity | [capacity.py](../src/m2m_python_parser/capacity.py): immutable `Capacity`, all-key validation/ceilings |
| Publication | `cli.publish`, `_output_path`, `_verify_staged_publication`: serialized audit, final envelope, Windows no-replace promotion; failed stages survive |
| Execution bindings | [evidence.py](../src/m2m_python_parser/evidence.py): `production_binding`, `run_binding`, publication reuse and semantic witness comparison |
| User readback | [scripts/read_package.py](../scripts/read_package.py): thin common-reader call and bounded display, without frontend imports |

Normal publication captures the current production binding, loads request
bytes/context, runs native analysis and independent expectations, validates
serialized output, verifies the envelope, promotes the stage, and checks the
production binding again. Operational counters/timings are outside deterministic
semantic bytes. Inventory/preparation are separate CLI operations; neither is
a validated native package.

The active schema lives in `common.SCHEMA`; no runtime schema JSON file is
opened. Capabilities/interpretation are described by common policy constants,
the analysis descriptor and `optional_capabilities`, plus actual native rules.
Historical exported capability/schema JSON and selected report files remain
historical artifacts, not resources required for ordinary execution.

## Check runner and lanes

The canonical entry is `scripts/run_wp1_checks.py`; root `run_wp1_checks.py`
delegates and forwards arguments/exit status. Both locate the checkout from
`__file__`. Child-process checks use `sys.executable`, so choose `$Py`
explicitly as in README; they do not select `.venv-wp1` internally.
The producer launcher and two user wrappers explicitly emit UTF-8 stdout/stderr
so redirected JSON and diagnostics retain Unicode paths/names on Windows.

```powershell
& $Py -I -B (Join-Path $Root 'scripts\run_wp1_checks.py') --help
if ($LASTEXITCODE -ne 0) { throw 'Canonical runner help failed.' }
& $Py -I -B (Join-Path $Root 'run_wp1_checks.py') --help
if ($LASTEXITCODE -ne 0) { throw 'Root delegate help failed.' }
& $Py -I -B (Join-Path $Root 'scripts\run_wp1_checks.py') --parser-only --lane parser-default `
  test_onboarding.OnboardingChecks.test_explicit_capture_preserves_bytes_and_no_clobber
if ($LASTEXITCODE -ne 0) { throw 'Focused check failed.' }
```

`tests/check_support.py` owns `CLASSES`, `declared_ids`, fixture/check/delivery
bindings and release gates. The runner reads allowed test declarations as
inert AST before importing selected modules. Exact fully qualified method
selectors give FOCUSED evidence; unknown/duplicate selectors fail early.
Without selectors it runs the full declared lane, not just a smoke test.

- `parser-default` omits optional saved-source sample checks. Some full-lane
  Git/snapshot checks use small inert Git fixtures and require Git; this is
  separate from the Git-free captured quickstart.
- `parser-release`, `--real-sample-manifest`, and `--historical-mixed` belong
  to omitted research workflows and fail explicitly before fixture loading.
  The public lane is not the historical release qualification.
- `--git-fixture-request` supplies an existing inert Git fixture request;
  `--scratch-root` chooses a new directory under this checkout's
  `wp1_artifacts`; otherwise a unique directory is selected.
- `--detailed` retains rich passing observations. Failures retain traces.

`check-results.json` records declared/collected/executed IDs, runtime, file and
fixture identities before/after, loaded modules, drift, outcomes, and skips.
FOCUSED success is not a full release gate, scientific accuracy result, or
authorization to adopt a candidate. Re-run affected checks after executable
changes; do not restamp old results with new file hashes.

## Debug and witness modes

Using a real `$Request` from preparation and a new `$Run` from README:

```powershell
$Debug = Join-Path $Run 'debug-analysis.json'
& $Py -I -B (Join-Path $Root 'wp1.py') --input $Request --output $Debug --debug-analyze --summary-limit 12
if ($LASTEXITCODE -ne 0) { throw 'Diagnostic analysis failed.' }
$Witness = Join-Path $Run 'semantic-witness.json'
& $Py -I -B (Join-Path $Root 'wp1.py') --input $Request --output $Witness --semantic-witness
if ($LASTEXITCODE -ne 0) { throw 'Witness analysis failed.' }
```

Both use real intake/analysis and mark output NON_RELEASE/NOT_VALIDATED with
`deliverable_package=false`. They cannot be read as the three-member package.
Debug `--fact-id` can select known relation/site IDs; unknown IDs fail. The
semantic witness carries digest/length and exact input/build/context binding;
`evidence.compare_witness` requires the corresponding successful publication
and matching binding. Repeatability is not two full package publications or
semantic correctness. Never label a witness or producer reuse receipt as fresh
receiving validation.

## Preserve the independent reader

The distributable leaf is exactly:

```text
m2m_python_parser/__init__.py
m2m_python_parser/common.py
m2m_python_parser/capacity.py
```

It needs standard libraries plus the declared JSON Schema dependency closure.
`common`/`capacity` must not import CLI, intake, scopes, native analysis, tests,
scripts, Adapter, targets, or siblings. The active schema is embedded in common.
Test it in a fresh `-I -B` process with only the closure's parent explicitly
inserted into `sys.path`. `PYTHONPATH` is ignored under `-I`. The returned pair
is `(bundle, current_report)`; no optional graph projection is required.

Keep finite producer/version dispatch and historical descriptor verification.
A current validator still returns NOT_SUPPLIED inventory/census when receiving
expectations were not independently provided. Do not smuggle producer census
or serialized PASS labels into those inputs.

## Bindings and change impact

`evidence.production_binding()` dynamically reads/hashes every top-level
`src/m2m_python_parser/*.py`, root `wp1.py`, `requirements-wp1.txt`, and the
two operational commands `scripts/prepare_capture.py` and
`scripts/read_package.py`. It also binds runtime/validator/schema identity.
There is no generated hash file to hand-edit. License/documentation-only edits
leave production and check bindings unchanged; the delivery binding records
changed documentation. Keep implementation/schema/policy IDs tied to their
actual contracts, and inventory the shipped license separately.

`check_support.check_binding()` reads/hashes allowlisted test modules, both
runner paths, check support, generic archive/profile support, the bounded
efficiency probe and Parser input support, plus `tests/fixtures/wp*_sources.json`. Adding a test module
requires registering its class in `CLASSES`; that also makes it part of the
binding. `delivery_binding()` separately binds the shipped user/developer
guides, example guide and provider configuration, requiring each to exist. Documentation changes must not be hidden by
rewriting historical receipts. A new run automatically captures current bytes.

If a new executable/resource truly belongs to the runtime/check closure,
extend the relevant existing file list, run affected checks, and create new
execution records. Do not make runtime binding depend on historical deliveries,
selected scientific payloads, author directories, or test fixtures. Update
distributable-source file lists when the closure changes; the onboarding route
requires all 13 current production modules, the root launcher and requirements,
and both new operational scripts. The example is optional demonstration data.

Use `check_support.IMPACT`/`impact_actions` when relevant: prose changes affect metadata/transport;
tests/orchestration affect checks; validator changes need guard checks and
affected saved-byte validation; publication changes need boundary checks;
native/custody/interpretation changes need semantic witnesses and affected
production verification. Do not run extraction merely because prose or an
operational file changed. No semantic policy identifier was bumped for this
source export. Changed test registrations/support produce a new check binding;
public documentation edits produce a new metadata binding. No historical
receipt is relabeled as current evidence.

## Practical extension walkthrough: bounded import/provider lookup

Suppose a supported source import form needs an additional bounded lookup rule.
First establish the actual authored site and expected provider from a small
source fixture, including an unavailable/ambiguous case. Follow the existing
flow through `NativeIndex.module` (declared roots, package/namespace parents,
precedence, missing-provider blockers) and `get_export` (provider slots,
explicit exports, source-less namespace/direct-submodule alternatives).

1. Add the narrow rule where that existing path owns the decision. Reuse
   `Value` joins, unknown causes, source-purpose provenance, and existing
   iteration/export bounds. Do not add a second resolver, import target code,
   infer a provider from installed packages, or turn unknown into exact.
2. Extend a nearby inert fixture in `tests/fixtures/wp2_sources.json` or an
   appropriate current source fixture, then an assertion in
   `tests/test_wp2_native.py` (or the source-view test when that boundary is
   affected). Assert target identity, ownership, question/site counts, and
   retained uncertainty, including the counterexample. Do not only assert a
   changed output hash or a passing status.
3. Reconcile `independent_expectations`/star inventory with the authored
   question population. Update common request/reference validation only if
   the contract actually changes; do not relax it merely to accept new output.
   Preserve original-byte anchors and view exclusions. The common leaf must
   remain independent of the frontend.
4. Run affected selectors with the same explicit interpreter and fresh scratch.
   Evaluate schema, identity, status/cause, source-view exposure, and downstream
   address/units impact before updating semantic policy IDs. If behavior
   changes, use the supported binding/verification mechanisms and coordinate
   downstream consumption; do not adopt Core/PetClinic results incidentally.

This is guidance for extending an existing path, not a plugin API.

## Public source checks

Run the focused public-path selection with a new `$CheckRun`. `$Root` is this
Python module, and `$Py` is the qualified interpreter chosen in README setup.

```powershell
$CheckRun = Join-Path $Root 'wp1_artifacts\my-public-checks'
& $Py -I -B (Join-Path $Root 'scripts\run_wp1_checks.py') --parser-only --lane parser-default `
  --scratch-root $CheckRun `
  test_wp1_core.CoreChecks.test_package_no_clobber_corruption_and_interruption `
  test_wp2_native.NativeChecks.test_representative_cli_package_and_external_readback `
  test_efficiency.EfficiencyChecks.test_lane_bindings_and_impact `
  test_efficiency.EfficiencyChecks.test_runner_selection_and_archive_stream `
  test_onboarding.OnboardingChecks.test_explicit_capture_preserves_bytes_and_no_clobber `
  test_onboarding.OnboardingChecks.test_invalid_selections_and_context_fail_without_output `
  test_onboarding.OnboardingChecks.test_link_rejection_precedes_file_open `
  test_source_view.SourceViewChecks.test_selectors_fail_before_semantic_index
if ($LASTEXITCODE -ne 0) { throw 'Focused public checks failed.' }
```

All parser regression classes remain registered, including bounded provenance,
namespaces, ownership/coordinates, compatibility, corruption/no-clobber and
source-view checks. All six `wp*_sources.json` fixtures retain their original
bytes, including small packages needed by compatibility checks.

Only the saved-subject `ParserSampleChecks` class, its dedicated assertion
helper, Adapter integration, and research campaign entry points are omitted.
The generic `profile` and `verify_archive` functions formerly used by a
campaign are retained unchanged in `tests/archive_support.py`; the runner/
archive regression uses these directly. Its campaign-only invocation assertion
is omitted, while archive corruption/unsafe-name and focused-gate rejection
assertions remain. `real_input_support` retains synthetic Git and subprocess
support, with its unused Adapter launcher removed.

The root runner delegate and canonical runner both use the selected interpreter.
For a small Git transport check, select
`test_parser_delivery.ParserGitChecks.test_real_git_parser_integrity`.
This creates only a task-owned synthetic bare store under the check run.
Never initialize Git in this module to satisfy a test.
On Windows, use a short checkout path and short scratch name under that
checkout's `wp1_artifacts` for these synthetic stores. If installed Git reports
`fatal: '$GIT_DIR' too big`, the fixture preserves the failure and adds this
remedy. Use a new short-path copy and a fresh scratch destination; paths with
spaces can work. Observed failing/passing path lengths are not universal limits,
and this workaround does not establish long-path support. No global Git or
registry setting change is required. This restriction does not add a Git
dependency to captured-source preparation or publication.

Full `parser-default` execution is available by omitting selectors. A focused
run remains FOCUSED even when every selected method passes; it cannot satisfy
the full-lane gate. Full-lane checks retain source/fixture drift and zero-skip
requirements. Neither public check mode constitutes scientific qualification.
