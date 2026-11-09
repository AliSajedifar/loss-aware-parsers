# GoParser development

Read [README](../README.md) for the user route and [Usage](USAGE.md) for configuration. Development stops at native output. Go extracts semantic facts; Java assigns final IDs, serializes and validates them; Python and Bash coordinate these stages.

## Modules and principal entry points

| Stage | Files and responsibilities |
|---|---|
| User orchestration | `scripts/run_project.py`: resolve user roots, record invocation, select Linux/WSL, invoke the existing stages, map VALID/PARTIAL to exit 3 |
| Go environment | `scripts/go-env.sh`, `prepare-go.sh`, `extract.sh`: fixed toolchain/context, explicit online dependency preparation, offline source execution |
| CLI | `extractor/cmd/go-extract/main.go`: flags, role decoding, `extract.Run` |
| Inventory and semantic load | `extractor/internal/extract/load.go`: `inventoryWithContents`, `treeDigest`, `Run`; repository bytes/modes, one `packages.Load` universe, input context and final inventory recheck |
| Discovery and origin binding | `origins.go`: `discoverOrigins` invokes metadata-only `go list -e -deps -json -mod=readonly -buildvcs=false ./...`; SDK/dependency fingerprints in `fingerprint.go` |
| Source association | `sources.go`: map loader AST/file-set identities back to inventoried physical bytes; retain failed/unmapped evidence |
| Roles/context | `roles.go`: `ReadRoleOverrides`, `roleFor`; `context.go`: repository containment, fixed environment, cgo compiler binding |
| Extraction | `declarations.go`: `declareObject`, `callable`, `declarations`; `occurrences.go`: `application`, `occurrences`; `generics.go`, `source_forms.go`, `native_repairs.go` supply additional source-backed mechanisms |
| Evidence accounting | `inventory.go`: `observe`, `finishInventory`; `diagnostics.go` and `inference_check.go`: required-evidence loss and independent obligations |
| Key ingredients / transport | `model.go` and source-key helpers in `load.go`; `facts.go`: `streamFacts`, `publishFacts`, exclusive writes and final completion |
| Java entry | `assembler/src/main/java/org/mono2micro/goparser/Main.java`: assemble, validate, validate-file |
| Assembly | `Assembler.java`: `assemble`, `allocate`, `rewrite`, `validateBundle`; consumed facts hash/count/final-LF binding, ID allocation, reference joins, sorted serialization, exact-byte validation and completion |
| Native validation | `Validator.java`: `input`, `report`, `reportParsed` and discriminator-specific checks; `NativeKeys.java`, `Json.java` define key/JSON handling |
| Identity | Retained `org/mono2micro/parser/identity` and `contract` Java packages; `SemanticKey`, `IdentityService`, `Hashing`, `M2mCanonical` |

Go sends logical `{kind,ingredients}` keys and references to keys. Java alone allocates final native IDs. Metadata discovery does not construct a second semantic type universe. Dependency bodies are not emitted. Serialization and validation are mandatory stages, not optional writer modes.

`assembler/pom.xml` declares the Java dependency graph and plugin versions. The verified helper uses actual JARs in `.deps/java` (or `GOPARSER_JAVA_DEPS`), not a manual classpath. Production Java files include the retained donor classes; [donor attribution](donor-sources.json) preserves their historical sources. No external donor checkout or resource-copy step is needed by current production code.

Go source is under `extractor/`, Java source/tests under `assembler/src/`, launchers under `scripts/`, the reusable role example under `configs/`, Python unit tests under `tests/python/`, and source fixtures/expectations under `tests/fixtures/` and `tests/expected/`. The tiny working example is `tests/fixtures/positive`. Research campaigns and historical outputs are not part of this module.

## Three different source/build identities

Run from the checkout in PowerShell:

```powershell
python scripts/source_digest.py extractor --selection go-production-source-v2
$Provenance = python scripts/source_digest.py extractor --selection go-production-source-v2 | ConvertFrom-Json
$Producer = $Provenance.production_sha256
```

The first command prints **JSON**, with `selection`, `production_sha256`, `test_selection` and `test_sha256`. Pass only the `production_sha256` value to low-level extraction. `run_project.py` and `run_fixture.py` select that field directly from `go_provenance`.

- `go-production-source-v2` hashes relative paths and bytes for production `.go`, `go.mod`, `go.sum` and listed build-affecting native source/object suffixes, excluding `_test.go`. A directory named `test` is not excluded. Add future embedded/generated non-Go build inputs to `GO_EXTRA_INPUTS`, even if their names look test-related.
- `go-test-source-v1` independently binds `_test.go` files in operational receipts. A test-only edit need not change native producer identity. The legacy unversioned selection remains available for historical comparison; it is not the current Go producer selection.
- Java `verified_build` binds the retained production Java source digest, actual pinned JAR hashes and Javac version. Its build key selects an immutable UUID-suffixed build directory under `assembler/target/verified/`. Reuse also rehashes the actual class set. Source/JAR changes or altered classes force a new build. Tests compile separately; the native assembler revision is the Java production-source digest, not the receipt hash.

The Go producer source digest is not proof of executable freshness on its own. `extract.sh` executes `go run` from the current parser module and prepared locked graph; Java has its own verified-build mechanism. Neither source digest is a historical Git commit.

Changing only launchers/docs does not change these production source hashes. Source comments and license notices inside Java files do change the Java source binding, so rebuild through the normal verified helper after such edits. Do not relabel historical receipts, copy previous IDs into new output, or regenerate scientific expectations just because operational code changed. A legitimate extraction/input/producer change may intentionally change context-bound IDs.

## Focused development checks

Use the configured PowerShell session from README:

```powershell
python scripts/verified_java.py build
python scripts/verified_java.py test
python -m unittest discover -s tests/python -p test_run_project.py
python -m unittest discover -s tests/python -p test_source_digest.py
```

`test` compiles and invokes `org.mono2micro.goparser.CoreSelfTest`. Its 63 checks include malformed transport, identity/reference/owner/source validation and negative semantic-state cases. It is a synthetic Java harness, not proof of Go extraction. `mvn test` does not run that standalone harness.

For launcher changes touching existing runner behavior, select the relevant small Python tests:

```powershell
python -m unittest discover -s tests/python -p test_run_fixture.py
python -m unittest discover -s tests/python -p test_owned_process.py
python -m unittest discover -s tests/python -p test_verified_java_cli.py
python -m unittest discover -s tests/python -p test_java_ps1.py
```

`test_java_ps1.py` runs each available Windows PowerShell/PowerShell engine with a recording Python helper to check literal caller-relative paths, new destinations, argument forwarding, nonzero exits and location/environment preservation. It skips when Windows PowerShell execution is unavailable. For a wrapper change, also assemble retained, source-bound tiny facts into a new destination and validate through `java.ps1` with real Python/JDK and prepared JARs; a recording helper alone does not verify Java execution.

The retained real build and process probes exercise byte freshness and owned-process timeouts:

```powershell
python scripts/test_verified_java.py
python scripts/test_owned_process.py @WslOptions
```

They create disposable checks below `runs/`; `GOPARSER_JAVA_DEPS` selects the prepared JARs for the build probe. Remove only your generated check directories when finished.

Additional source-derived validator checks remain available in `check_real_negatives.py`, `check_repair_validator.py`, `check_diagnostic_refs.py` and `check_homebox_validation.py`. They accept newly extracted fixture bundles, not research selections. Their source fixtures and oracles are shipped, including the compact `homebox-losses` witness; this is synthetic test source, not a benchmark checkout. Select these when the corresponding validator mechanism changes; a full campaign is not required for launcher edits.

For Go work, open Bash with the configured selection and runtime/cache variables using `wsl @Wsl env @GoEnv bash`. Change to the Linux parser path stored in `$LinuxParser` in your PowerShell session. From that checkout, run:

```bash
source scripts/go-env.sh
export GOPROXY=off GOSUMDB=off
cd extractor
go test -mod=readonly ./internal/extract
# Or select the affected mechanism:
go test -mod=readonly ./internal/extract -run '^TestRoleOverrides$'
```

The package tests use source fixtures, including `tests/fixtures/member-metadata/store.go`; retain those when making a source-only test copy. No prepared subject output is needed. Formatting is a separate deliberate edit/check, not a setup side effect.

Run one focused fixture through the same generic route and external runtime/cache settings as the README, then apply its source oracle:

```powershell
$FixtureRun = Join-Path $Storage ('runs/fixture-' + [guid]::NewGuid().ToString('N'))
python "$Parser/scripts/run_project.py" "$Parser/tests/fixtures/positive" $FixtureRun --repository fixture:positive --revision fixture-v1 @Runtime
if ($LASTEXITCODE -ne 0) { throw 'Positive fixture analysis failed' }
python "$Parser/scripts/assert_fixture.py" positive "$FixtureRun/native"
if ($LASTEXITCODE -ne 0) { throw 'Positive fixture source oracle failed' }
```

The optional `run_fixture.py` tool provides fixture-specific repeat/replay checks. It requires `--distribution` and accepts `--wsl-user`, but has no Go SDK/cache CLI overrides: those must already be available in the selected Linux environment. The generic command above directly accepts the README's external runtime/cache choices. In the fixture tool, `--check-bundle` reopens the envelope, `--check-reassembly` checks exact Java replay, and `--repeat 2` checks extraction determinism. Use those only when their mechanisms change. `--skip-build` is deprecated and does not bypass verified builds.

For generic runner/status changes, `test_run_project.py` covers stage short-circuiting, PARTIAL/timeout propagation, root/output separation and forwarding of paths with spaces. Verify a real small source run too: mocks are not source-to-native evidence. The retained `partial` fixture contains an unresolved `Missing(1)` application and must remain VALID/PARTIAL; see `scripts/assert_fixture.py` for its source-derived assertions.

## A practical extension walkthrough

For a focused change to existing CALL classification:

1. Start at `occurrences.go: application`. It receives an `ast.CallExpr`, looks up `TypesInfo`, and distinguishes `CONVERSION`, `CALL` and `UNCLASSIFIED_APPLICATION`. `calleeObject` and `objectRef` establish real declaration/boundary evidence; function-value calls retain dynamic targets. Interface calls retain the interface declaration while dispatch remains UNKNOWN.
2. Identify the emitted `occurrence` record and its key discriminator/slot. A classification change changes the logical key and native ID. Fields such as `binding`, `dispatch`, `classification_basis` and diagnostic links are governed by the current [contract](design/CONSUMER_CONTRACT_AND_METHOD_EN.md), not an unconstrained payload. If the proposal needs an incompatible field/discriminator, handle contract/version compatibility explicitly before treating it as accepted output.
3. Use a focused source fixture. Existing `classification` distinguishes `T(1)`, `G(1)` and `f(1)`; `positive` checks both `Local()` and `r.Run()`; `partial` preserves `Missing(1)` without inventing call/type meaning. Add only the smallest relevant source witness for the proposed behavior.
4. Assert source spans, owner, kind and exact target against independently written expectations. `assert_fixture.py` checks the two-call count and intended declarations for `positive`; `tests/expected/positive.json` supplies the source-derived ledger. A wrong target can still point to a valid existing ID, so reference validation alone is insufficient. Keep a negative assertion that substitutes a wrong existing target, plus an omission control that removes a site even if a counter is lowered to match. Preserve the partial witness's unavailable fields/diagnostics.
5. Check `inventory.go` accounting and `inference_check.go` obligations. The retained `TestInferredObligationSurvivesJointCounterOmission` is an example of an independent omission check. Do not merely make writer and validator agree on the same omission.
6. Execute the relevant Go units and source fixture through extraction, verified Java assembly and the independent oracle. Inspect native diagnostics and completion; reopen the four-file bundle when changing its boundary. Never turn unsupported input into an apparent success by deleting it or changing expectations to match current output.

For Java-only identity/serialization/validation edits, reassembling retained **explicitly selected** facts into a new output can be sufficient, followed by the applicable source oracle and negative validation cases. Use `python scripts/verified_java.py assemble` and `validate`; avoid a stale/manual classpath. Extraction-changing edits require Go execution on relevant source. A Java writer change alone does not require corpus extraction.

## Work boundaries and compatibility

Keep the authoritative native contract linked. Its historical design-status notes are distinct from current execution evidence. Public formats currently remain `go-facts-v1`, `go-native-v1`, `go-id-v1`. The generic runner and explicit runtime/cache overrides do not extend Go semantic coverage, identity algorithms, schemas or the supported loading context.

No Adapter, method projection, matrix, partition, evaluation, shared runtime or universal IR belongs to this workflow. Select checks for the mechanism you change; a full fixture or research campaign is not required for documentation or launcher work.

## Licensing changes

Project-controlled source, tests and documentation, including the retained donor material, are covered by [Apache-2.0](../LICENSE). Preserve [donor attribution](donor-sources.json), historical origin hashes and modification notices. Keep fixture/source-coordinate witness bytes unchanged when adding general documentation. Rebuild and bind current source normally if an in-source notice changes a producer digest; never relabel historical output.
