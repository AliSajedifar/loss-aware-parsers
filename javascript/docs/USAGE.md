# Using JsParser from a source checkout

## Setup and recommended route

Follow the complete [README installation and quickstart](../README.md#installation-and-build) in PowerShell 7. The ordinary route is:

```text
npm ci in worker + Maven compile/dependency:build-classpath
  -> run-bounded.ps1 -Prepare (bind selected files to a request)
  -> run-bounded.ps1 -Package (Java + Node, validation, publication)
  -> run-bounded.ps1 -Package -PackageAction verify-package
```

Do not run npm in the analyzed application. Its package scripts, build tools, configuration loaders, tests, seeds, and servers are never needed for this route. Python and Git are unnecessary. The separate worker npm package is the parser's dependency installation.

Use JDK 21 on `PATH` (`java` and `javac`), Maven, PowerShell 7, and exactly Node 24.21.0. The worker checks `process.version`; `worker/package.json` also declares that exact engine. npm itself has no exact engine requirement in this project; the tested npm is 11.19.0. Babel's broader engine ranges do not override the worker check. Maven has no wrapper or project-wide minimum-version enforcer; 3.9.12 is the tested version. Maven uses `release=21`, not an executable fat-JAR build.

The files needed to run from a checkout are `pom.xml`, `src/main/java/`, `src/main/resources/contracts/`, freshly compiled `target/classes/`, the generated runtime classpath and its Maven JARs, `worker/package*.json`, `worker/src/`, installed `worker/node_modules/`, `scripts/`, and `tools/package-storage.ps1`. Tests additionally need `src/test/`. Source distributions must also retain `LICENSE`, `THIRD_PARTY_NOTICES_EN.md` and `THIRD_PARTY_NOTICES/`, including the version-specific Bootstrap fixture license. The reusable configuration and example are under `configs/` and `examples/`. No evidence tree or research source repository is required. Schemas are copied by Maven into classes, but the current source-checkout producer also reads/hashes source resource paths; keep the source closure. A plain `java -jar` command is not supported by this build.

## Own-project preparation

Use the [README own-project workflow](../README.md#running-on-your-own-project) for the complete path setup and commands. It reuses the same prepare/produce/verify sequence as the example, with a different source directory, copied configuration and fresh run name. The configuration is JSON data; no target configuration loader or package script executes.

Preparation reads the selected actual files, produces the existing `PROJECT_ROOTS_R9` format, and prints `PROJECT_REQUEST_PREPARED`. It generates absolute `input_root` and a canonical inventory SHA-256 through the same Java discovery used at execution. It does not copy or execute source. Production rediscovers membership and rejects changed bytes/membership. Keep source stable between preparation and execution. After changes, create a new request and output; do not edit an old hash or recovery binding.

The request must be outside the selected source roots. Also keep output, scratch, and configuration outside those roots so generated data cannot enter the inventory. All **CLI path arguments** are relative to the caller's PowerShell location, even with `-WorkingDirectory`; internal resources are relative to `-Project`. JSON logical paths are forward-slash paths relative to `input_root`, not to the JSON file. Prepared requests store an absolute source root, so relocating source requires preparation again. The existing publication policy requires output below the parser checkout on local NTFS, with regular paths and no link aliases. This route does not relax that restriction.

### Selection and contexts

Discovery acquires regular files under `roots` and enforces caps before semantic admission. It skips traversal into exactly `node_modules`, `.git`, `.m2`, `.runtime`, `.cache`, and `.yarn`, and skips links/nonregular entries. `.env`, `.env.*`, and names ending in `.zip` are unacquired. Decisions are recorded in the inventory ledger. There is no automatic `vendor`, `generated`, `dist`, or `test` exclusion. `exclude` patterns affect semantic admission, not acquisition, hashing, or byte limits; acquired excluded files can still disclose their bytes.

Admitted extensions are `.js`, `.mjs`, `.cjs`, `.jsx`, `.vue`, `.ejs`, `.pug`, `.dust`, and `.html`; positively declared executable entries can also be admitted. `package.json`, `jsconfig.json`, `.eslintrc.js`, `*.config.js`, and `*.config.mjs` are configuration inputs. Other acquired files remain resolution-only/data/asset records. Unsupported source does not become supported by renaming a profile. Decode failures, parse failures, partial containers, and explicit exclusions remain visible. An input with no successful entities ends with a failure record and no published native package.

`package.json` files define discovered package/workspace units; the nearest acquired package supplies `type` and dependency declarations. Manifest-only units remain in the context catalog. Workspaces outside selected/acquired roots are recorded as unacquired, not installed automatically. Profile selection takes the longest matching `root`; `memberships` can add explicit contexts for matching paths. Folder names alone do not assign browser/server/test context. No package or bundler configuration is executed.

For `.js`, absent `goal` means nearest package `type: module` selects `MODULE`, otherwise `COMMONJS`. `.mjs` always selects `MODULE`, `.cjs` always `COMMONJS`. Use explicit `SCRIPT` for ordinary browser scripts. JSX defaults true for `.jsx`, false otherwise, unless the selected profile supplies `jsx`. The sample explicitly uses `SERVER`/`PRODUCTION`; adjust `realm` and `purpose` for browser, tooling, or tests. Supported template hosts derive server script contexts and, except Pug, literal browser-script contexts. Vue admission is bounded to ordinary inline JavaScript scripts; setup/external/typed scripts and broader template interpretation are not general framework support.

Ordinary full-source input is separate from `SOURCE_VIEWS_V1`. `SourceViewPrepare` implements existing hash-bound restricted views and their dedicated schema/custody rules. `-Prepare` intentionally accepts only ordinary `PROJECT_ROOTS_R9`, without frozen custody or restricted-view fields. A historical PetClinic selector is not a general profile. See [source-view identity and custody](../src/main/resources/contracts/source-view-v1/SOURCE_VIEW_IDENTITY_AND_CUSTODY_V1_EN.md).

## Configuration reference

The configuration template is the existing request format with two derived fields omitted. No extra configuration layer is introduced. Requiredness below describes this ordinary route.

| Location / purpose | Requiredness and default | Values / path basis / precedence | Effect |
|---|---|---|---|
| Request `route` | Required | `PROJECT_ROOTS_R9` | Intake contract |
| `repository_key`, `revision` | Required; no invented default | Strings; key begins `bounded-collection:`; revision is a user label, not necessarily Git | Snapshot identity |
| `input_root`, `content_manifest_sha256` | Generated by preparation | Absolute source directory and canonical hash; preparation replaces supplied values with current metadata | Source binding |
| `roots` | Required nonempty array | Relative directories; `.` means full selected root; no parent escape | Discovery scope |
| `profiles[].root` | Required in each optional profile | Longest matching relative root wins; duplicate profile roots fail | Profile selection |
| `goal` | Optional | `MODULE`, `COMMONJS`, `SCRIPT`; extension overrides profile, then package type, then CommonJS | Syntax/resolution |
| `jsx` | Optional boolean | Profile overrides `.jsx` extension default | Syntax |
| `realm` | Optional | `BROWSER`, `SERVER`, `TOOLING`, `UNKNOWN`; absent: CommonJS -> server, other goals -> browser, with template-specific derivation | Context identity |
| `purpose` | Optional | `PRODUCTION` default; also `TEST`, `TOOLING`, `CONFIGURATION`, `EXAMPLE`, `UNKNOWN`; recognized configuration inputs use `CONFIGURATION` | Context/scope |
| `memberships` | Optional empty array | `{ "pattern": "test/**", "profile": { ... } }`; adds contexts, does not replace base profile; duplicate identical context fails | Context membership |
| `exclude` | Optional empty array | Logical path globs: `*` excludes `/`, `**` includes `/`; literal other characters; matched against whole path | Admission only |
| `extensions`, `directory_index` in profile | Optional | CommonJS defaults `[".js", ".cjs", ".json"]` and true; ESM defaults `[]` and false. These control module lookup, not discovery | Resolution |
| `aliases` | Optional empty array | Ordered `{match_kind: EXACT or PREFIX, pattern, replacements: [logical inventory paths]}`; first match wins | Resolution |
| `literal_configurations` | Optional empty array | Logical configuration paths; only entirely literal supported exports are read | Resolution evidence |
| `adopt_jsconfig` | Optional false | Boolean; adopts supported static `baseUrl`/`paths` from acquired nearest-package `jsconfig.json` | Resolution |
| `configuration_evidence` | Optional empty array | Descriptive strings marking present unexecuted configuration; not executable instructions | Explicit limitations |
| `source_provenance` | Optional; `UNKNOWN` origin/ownership | Ordered pattern declarations with supported origin/ownership and reason; first match wins. Do not assert first-party ownership from a directory name | Scope evidence |
| CLI `-Project`, `-Output` | Required except `-Help` | Caller-relative checkout and new request/attempt path; output parent must exist | Resources/output |
| `-InputManifest` | Required for user work; legacy default `oracle` | Caller-relative configuration for prepare, prepared request for production; existing bundle for advanced estimate (see below) | Input selection |
| `-Prepare`, `-SourceRoot` | Prepare switch plus required source directory | Mutually exclusive with `-Package`/`-Coupling`; source root relative to caller | Preparation |
| `-Package`, `-PackageAction` | Recommended package switch; action defaults `produce` | `produce`, `checkpoint`, `resume`, `validate`, `verify-package`, `recover`; `estimate` is an advanced developer operation with a separate input contract below | Lifecycle |
| `-NodeExecutable` | Optional | For worker-dependent actions: explicit executable, then checkout `.runtime/node-v24.21.0-win-x64/node.exe`, then `PATH` node; exact version checked. Preparation and package readback do not need Node | Runtime/binding |
| Runtime classpath | Build-generated | `target/runtime-classpath.txt` from the current Maven build | Runtime |
| `-WorkingDirectory`, `-ScratchDirectory` | Optional | Working directory defaults checkout; scratch defaults JVM temp. Supplied directories must exist; caller-relative | Operational paths |
| `-JavaHeapMiB`, `-NodeHeapMiB`, `-JobMiB` | Optional: 768, 512, 2048 | Integer MiB; Java/Node 64–65536, job 256–131072 | Heap/owned-job caps |
| `-ProgressDiagnosticMs` (`-StallMs`) | Optional: 300000 | Integer 1000–2147483646 ms; observation interval, no total deadline | Progress diagnosis |
| `-ResourceProfile` | Optional; no file | Caller-relative JSON object of lowercase underscore keys and positive integer values | Operational controls |
| `-RecoveryDirectory`, `-RetryCause` | Recovery requires explicit directory; retry cause has a historical descriptive default | Caller-relative snapshot path; supply a truthful retry cause for authorized recovery | Recovery |

Alias precedence is **explicit profile array order**, then adopted literal bundler aliases, CommonJS `_moduleAliases`, then explicitly adopted jsconfig. Within each derived tier, exact matches precede longest prefixes, with lexical tie breaks. Missing/dynamic configuration remains unexecuted evidence; it does not silently fall back to running a loader. Dependency external rules use `dependencies`, `peerDependencies`, and `optionalDependencies`; installation/version custody is not inferred from these declarations.

Resource JSON properties are appended as JVM `jsparser.resources.<key>` properties **after** launcher properties, so matching profile keys override earlier Java-visible values. They do not change the OS job cap, launcher observation interval, or JVM `-Xmx`; those remain the CLI values. Keep `node_old_space_mib`, `owned_job_bytes`, and `launcher_ms` consistent if supplied in a resource file. This is the existing forwarding order, not a conventional config/environment precedence. Injection variables `JAVA_TOOL_OPTIONS`, `JDK_JAVA_OPTIONS`, `_JAVA_OPTIONS`, `NODE_OPTIONS`, `NODE_PATH`, and `CLASSPATH` are cleared for the launcher process; do not use them for configuration. The documented `pwsh -File` invocation confines that change to its child shell.

### Resource controls and run records

`ResourceLimits` enforces positive integers, generally up to the Java integer bound for counts and up to 9007199254740991 for byte controls. Ordinary defaults include:

| Resource-profile key | Default | Meaning |
|---|---:|---|
| `input_file_bytes` / `input_collection_bytes` | 524288 / 4194304 | Per acquired file / entire acquired collection |
| `input_entries` / `input_depth` | 4096 / 32 | Traversal entries (including directories) / depth |
| `manifest_bytes` | 1048576 | Request/worker manifest bound |
| `worker_batch_units` | 128 | Maximum units per worker batch |
| `record_bytes` / `handoff_bytes` | 16777216 / 268435456 | Worker record / handoff bounds |
| `log_bytes` / `worker_phase_ms` | 1048576 / 120000 | Worker log byte bound / diagnostic silence interval in ms |
| `artifact_bytes` / `package_bytes` | 268435456 / 1073741824 | Native member / package disk envelope |
| `checkpoint_metadata_bytes` | 1048576 | Checkpoint metadata bound |
| `graph_cache_pages` | Absent: disk-backed graph disabled | Supplying a positive page count enables existing spill storage (configured fallback 2048) |
| `graph_cache_bytes` | min(134217728, Java max heap / 8) | Estimated resident graph cache bound when enabled |
| `graph_spill_bytes` / `graph_location` | 34359738368 / 1 | Spill disk bound / 1 = checkout jobs, 2 = JVM temp subdirectory |

No automatic retry, repeated-run campaign, or downstream invocation is part of the recommended route. Existing BelowNormal priority, two active Java processors, owned Windows job limits, bounded logs, GC-health checks, and sustained host-pressure guards remain enabled. Silence alone is diagnostic, not a kill deadline. A controlled stop may leave unvalidated recovery evidence; it does not imply a published result. Large inputs are not qualified by the tiny examples.

The worker creates private transport jobs below `<checkout>/jobs/`, regardless of scratch. `-ScratchDirectory` sets JVM temporary storage; `-WorkingDirectory` controls relative GC log placement. The output's adjacent `.command.json`, `.profile.json`, `.resources.json`, `.log`, and `.work.tsv` capture invocation, selected resource settings, measurements, diagnostics, and latest progress. Readback gets unique action-suffixed sidecars. Retain these with the prepared request/configuration. Package execution/telemetry and source-evidence binding descriptors retain effective scientific configuration, inventory, runtime/producer bindings, and operational limits. These records serve different purposes; do not add nested phase timings together.

## Native output and inspection

```text
<attempt>/
  package/
    package-index.json
    semantic/bundle.json
    semantic/static-semantics.json
    evidence/source-evidence.json
    evidence/path-scope.json
    evidence/coverage-loss.json
    validation/semantic-integrity.json
    run/execution.json
    run/telemetry.json
  publication-receipt.json
```

Additional lifecycle files outside `package/` retain checkpoint, gate, storage-qualification, and input binding information. The eight role paths and versions come from `PackageRoles`. `package-index.json` locates them via `artifacts` with role, relative path, length, and SHA-256. The external receipt binds the index and published members after the no-clobber publication boundary; it is not a ninth indexed semantic role.

`semantic/bundle.json` is canonical. `static-semantics.json` is exactly its **extensions array**, not an invented object wrapper. Source-evidence, path-scope, and coverage-loss overlap the bundle and binding descriptors; they are projections, not additional independent facts. The validation report records obligations, and run files describe the attempt rather than new source semantics.

For a cheap metadata listing:

```powershell
$Index = Get-Content -Raw -LiteralPath (Join-Path $Output 'package\package-index.json') | ConvertFrom-Json
$Index.artifacts | Select-Object role, path, byte_length
```

The README's size-guarded inspection loads a small whole bundle. `verify-package` reads and revalidates all indexed artifacts, native facts, exact projections, storage, and receipt; it can be expensive. `validate` also reads and validates package contents but does not require the publication receipt, so use `verify-package` for published results. Neither reparses current source. A metadata listing establishes neither integrity nor semantic success.

### Reading facts correctly

- Join `entities.id` to `executables.entity_id` (and corresponding type/field details); parameters are ordered executable details, not another declaration census. Use `file_id`, `context_id`, owner IDs, and original spans to relate them to source.
- Each `SOURCE_SEMANTICS` extension payload identifies `source_file_id` and holds parse units, scopes, bindings, declarations, references, occurrences, and structural relations. The `CONTEXT_CATALOG` payload holds contexts, syntax/resolver profiles, memberships, dependencies, external/excluded symbols, and evidence. Memberships connect files and parse units to contexts; context IDs connect to build units/profiles.
- Reference/resolution records use typed local/external targets, candidate arrays, completeness, cause codes, and evidence refs. Preserve `UNRESOLVED`, `AMBIGUOUS`, `RECOVERED_PARTIAL`, `RESOLVED_EXTERNAL`, and `RESOLVED_PROJECT_EXCLUDED` distinctions. Do not infer a target from a spelling alone.
- Canonical `invocation_sites` have overlapping mirrors/relations in extensions. Count a chosen fact by its identity once. A resolved `declared_target` describes a static declaration; `runtime_dispatch: UNKNOWN` remains unknown.
- Stable IDs are defined by semantic keys, snapshot inventory, contexts/profiles, and relevant implementation bindings. Changing bytes, selected roots, package/alias data, revision labels, or producer/runtime artifacts can change IDs and recovery compatibility. Same file text alone is not an identity guarantee. See [identity keys](../src/main/resources/contracts/rc1/IDENTITY_KEYS_RC1_EN.json) and [schema](../src/main/resources/contracts/rc1/javascript-bundle-0.1.0-rc1.schema.json).
- Spans use end-exclusive original-byte boundaries, decoded UTF-8 positions, and line/column coordinates from the strict BOM-aware decoder (one-based lines, zero-based scalar columns). Node positions and virtual container offsets use UTF-16 units; these are not interchangeable with byte offsets. Source maps distinguish copied source from synthetic template text and may project several original slices. Use the coordinate/map definitions, especially with BOMs, CRLF, or non-BMP characters.

`DEGRADED` is an explicit loss/completeness classification, not a failed integrity check. The mode includes diagnostics, non-`PARSED_FULL` inventory entries, partial containers, and nonexact coverage families. In the module example, the acquired `package.json` is deliberately not parsed as JavaScript: it records `JS-NATIVE-NOT-ATTEMPTED` and explicit incomplete families. Unresolved static questions may also retain `JS-STATIC-TARGET-UNKNOWN` diagnostics. Inspect `coverage-loss.json` and diagnostics rather than expecting every inventory entry to be a program or every static question to resolve.

### Lifecycle and disclosure

An unvalidated recovery snapshot (`FROZEN_NATIVE_GRAPH_VALIDATION_PENDING` or `RESOLVED_GRAPH_FINALIZATION_PENDING`) is private intermediate state, not consumer output. A complete checkpoint closes the `COMPLETE_NATIVE_SEMANTIC_STAGE` and can support exact compatible packaging resume. A `stage/` directory is still unpublished. A published package has all roles and a matching external receipt; readback reports `PUBLISHED_VERIFIED`. `resume` is only for the supported closed stage, not arbitrary spills, incomplete roles, or an already published package. `recover` requires the compatible snapshot, current input/build binding, explicit retry cause, and existing bounded graph configuration.

Ordinary bundles contain acquired original bytes as base64, decoded text, comments, paths, and source evidence. Excluding a file from semantic parsing does not redact its acquired bytes. Worker transport jobs retain private source copies. Restricted source views use their separate custody contract and selected original ranges; they are not automatically applied to ordinary projects. Review output before sharing it.

## Advanced developer operation: estimate

Use the prepare/produce/verify-package sequence above for ordinary work. `estimate` measures serialized byte lengths of the first five role projections from an existing closed native bundle. It reads the entire bundle, reads binding descriptors, constructs projections, and serializes each to a counting sink. `parse_calls=0` means no parser/Node worker is launched; it does not mean metadata-only access or low cost on a large bundle. It does not validate a publication receipt or estimate the three operational roles, and it is not a substitute for `verify-package`.

Its `-InputManifest` is the **bundle JSON**, with the matching unmodified `input-bindings.json` immediately beside it. Normal publication stores the bundle at `<attempt>/package/semantic/bundle.json` and bindings at `<attempt>/input-bindings.json`, so passing that native bundle path directly does not satisfy the contract. The loader resolves the adjacent filename relative to the bundle path; projection code uses the descriptors as data and does not rebase or open source paths from them. Do not manufacture bindings or edit a published package.

After successful readback, keep `$Parser`, `$Launcher`, `$Output`, and `$Scratch` from the example. This recipe makes a fresh private staging directory and verifies both copies are unchanged. `$Output` remains the published attempt, while the estimate has a new destination. CLI paths still use the caller's location.

```powershell
$EstimateStage = Join-Path $Scratch ('estimate-input-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $EstimateStage -ErrorAction Stop | Out-Null
$BundleSource = Join-Path $Output 'package\semantic\bundle.json'
$BindingsSource = Join-Path $Output 'input-bindings.json'
$EstimateBundle = Join-Path $EstimateStage 'bundle.json'
$EstimateBindings = Join-Path $EstimateStage 'input-bindings.json'
Copy-Item -LiteralPath $BundleSource -Destination $EstimateBundle -ErrorAction Stop
Copy-Item -LiteralPath $BindingsSource -Destination $EstimateBindings -ErrorAction Stop
if ((Get-FileHash -LiteralPath $BundleSource).Hash -ne (Get-FileHash -LiteralPath $EstimateBundle).Hash -or
    (Get-FileHash -LiteralPath $BindingsSource).Hash -ne (Get-FileHash -LiteralPath $EstimateBindings).Hash) {
    throw 'Estimate staging copy changed bytes'
}
$EstimateOutput = Join-Path $EstimateStage 'estimate-result' # Must not already exist.
pwsh -NoProfile -File $Launcher -Project $Parser -Package -PackageAction estimate `
    -InputManifest $EstimateBundle -Output $EstimateOutput `
    -WorkingDirectory $Scratch -ScratchDirectory $Scratch
if ($LASTEXITCODE -ne 0) { throw 'Estimate failed' }
Get-Content -Raw -LiteralPath (Join-Path $EstimateOutput 'estimate.json') | ConvertFrom-Json
```

Expect five `roles`, their `estimated_bytes`, `first_five_projection_bytes`, `source_bundle_bytes`, cap values, and `parse_calls: 0`. Missing adjacent bindings cause an input file error; use the matching pair from the same attempt. An existing destination is rejected by directory creation; use a new staging directory. These are estimates of the supplied graph's projections, not a promise about a later run's final sizes.

## Errors and remedies

| Observation | Meaning and remedy |
|---|---|
| Missing `Project`/`Output`, missing source/config/request path | Command fails; supply the explicit path. No fixture fallback is used for an invalid explicit input. Use `-Help`. |
| Runtime classpath or compiled host missing | Run the README Maven command. Moving a local repository requires regenerating the classpath. |
| Wrong Node version / missing worker dependencies | Select exactly 24.21.0 with `-NodeExecutable`; run that installation's `npm ci` in `worker`. |
| `CHECKPOINT_BINDING_CHANGED`, `RECOVERY_INCOMPATIBLE_BINDING_OR_VERSION` | Current source, configuration, build or runtime no longer matches the saved state. Rebuild as needed, prepare a fresh request and use a new attempt; do not alter old binding hashes or receipts. |
| `PROJECT_SOURCE_BINDING_MISMATCH` | Source membership/bytes changed. Prepare a new request and choose a new output. |
| `UNKNOWN_POLICY_FIELD`, `DUPLICATE_ROOT_PROFILE`, invalid syntax profile | Correct the data against the table; do not add unsupported CLI/config guesses. |
| `SOURCE_FILE_CAP`, `PROJECT_BYTE_CAP`, `DISCOVERY_ENTRY_CAP` | Review actual acquired scope and measured resource need; explicitly configure supported limits for both preparation and execution. Exclusions do not bypass acquisition caps. |
| `Output already exists` / missing output parent | Create the parent and select a new attempt path. Never overwrite a delivered result. |
| `OUTPUT_NOT_PROJECT_OWNED`, link/storage errors | Use regular local NTFS paths below the checkout. Do not disable checks or alter old package permissions. |
| `NATIVE_PARSE_FAILED` / `NATIVE_PARSE_NOT_ATTEMPTED` | Inspect retained inventory and diagnostics; no successful package is claimed. |
| Resource/job limit or sustained host-pressure stop | Inspect the adjacent `.resources.json` and `.log`, available RAM/disk, and explicit resource settings. Change supported limits only after reviewing the cause, then choose a fresh attempt. A stopped run is not a successful publication. |
| `Bounded parser exited ...` | Read the adjacent log/resources sidecars for the underlying Java, validation, resource, or storage failure. The launcher exits nonzero. |
| Dependency host cannot resolve / download fails | Check network access to configured Maven repositories and npm registry. An offline cache build proves less than fresh installation. |

## Platform and dependency verification

The tested baseline is Windows 11 on local NTFS, Temurin JDK 21.0.12+8, Maven 3.9.12, PowerShell 7.6.9, Node 24.21.0, and npm 11.19.0. Exact Node 24.21.0 is enforced. Other listed versions describe the tested baseline rather than exact-version guards.

Dependency installation has been verified with initially empty npm and Maven compile/runtime caches, and with existing third-party caches. Regression tests used existing caches; fresh Surefire/provider acquisition and SDK installation were not tested. SDKs and runtimes are external prerequisites and are not shipped. Node 24.22.1 was explicitly rejected; other Node 24 releases are not substitutes for 24.21.0.

Linux, macOS, WSL, Windows PowerShell 5.1 as the launcher, large-corpus performance, and full scientific qualification are not established by the small Windows onboarding checks. Historical subject campaigns, packages, and custody helpers are outside this public workflow.

## License and source distribution

Project-owned parser material uses [Apache-2.0](../LICENSE). Keep [third-party notices](../THIRD_PARTY_NOTICES_EN.md) and their referenced license files with a source distribution. Dependency and fixture terms remain component-specific.
