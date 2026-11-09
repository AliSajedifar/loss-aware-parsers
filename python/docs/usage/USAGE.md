# PythonParser usage and native contract

This is the current user/configuration authority for maintained 0.4.10. Start
with the [README setup and quickstart](../../README.md). All paths to Parser
assets are relative to the Python module, not the enclosing Git repository.

## Own-project procedure

Continue with `$Root` and `$Py` from README setup. The following explicit-file
route asks for the actual selected population. Enter a blank path to finish.
Select local providers and package initializers as needed; no discovery or
automatic dependency acquisition occurs. It is safe to invoke this from a
different working directory because checkout/source paths are explicit.
Use a stable repository identity such as `team:billing-service` across repeated
captures of the same project. Choose a new run name each time. Each entered
logical path is relative to the selected source root, uses `/`, and names one
`.py` or `.pyi` file; entering a directory or glob does not select its contents.
The optional provider-context prompt accepts a full path to a JSON file, or a
blank answer for the default single root `.`. For a `src/` layout, see
[provider roots](#roots-precedence-and-unavailable-providers) before capturing.

```powershell
$SourceRoot = (Resolve-Path -LiteralPath (Read-Host 'Full path to your source directory')).Path
$Repository = Read-Host 'Stable repository identity, for example team:billing-service'
$RunName = Read-Host 'New simple run name under wp1_artifacts'
if ($RunName -notmatch '^[A-Za-z0-9][A-Za-z0-9_-]*$') { throw 'Use letters, digits, underscores or hyphens.' }
$Run = Join-Path $Root (Join-Path 'wp1_artifacts' $RunName)
if (Test-Path -LiteralPath $Run) { throw 'Choose a new Run name.' }
New-Item -ItemType Directory -Path $Run | Out-Null
$Request = Join-Path $Run 'source.capture.json'
$Package = Join-Path $Run 'native-package'
$SelectedFiles = @()
while ($true) {
    $LogicalPath = Read-Host 'Source-root-relative path using forward slashes (blank to finish)'
    if ([string]::IsNullOrWhiteSpace($LogicalPath)) { break }
    $Role = Read-Host 'Role: APPLICATION, TEST, CONFIGURATION, MANAGEMENT, MIGRATION, GENERATED, RESOLUTION_ONLY'
    $SelectedFiles += @('--file', $Role, $LogicalPath)
}
if ($SelectedFiles.Count -eq 0) { throw 'Select at least one source file.' }
$ContextArgs = @()
$ProviderContext = Read-Host 'Full path to provider-context JSON (blank for default root)'
if (-not [string]::IsNullOrWhiteSpace($ProviderContext)) {
    $ContextArgs = @('--provider-context', (Resolve-Path -LiteralPath $ProviderContext).Path)
}
& $Py -I -B (Join-Path $Root 'scripts\prepare_capture.py') `
  --source-root $SourceRoot --repository $Repository @SelectedFiles @ContextArgs --output $Request
if ($LASTEXITCODE -ne 0) { throw 'Capture preparation failed.' }
& $Py -I -B (Join-Path $Root 'wp1.py') --input $Request --output $Package `
  --allow-degraded > (Join-Path $Run 'publication.json')
if ($LASTEXITCODE -ne 0) { throw 'Parser execution failed.' }
& $Py -I -B (Join-Path $Root 'scripts\read_package.py') --input $Package
if ($LASTEXITCODE -ne 0) { throw 'Reader validation failed.' }
Write-Host "Request: $Request"
Write-Host "Package directory: $Package"
```

This own-project command deliberately accepts **valid incomplete** scope with
`--allow-degraded`; inspect `scope`, `analysis.limitations`, parse dispositions,
and relation causes. Omit that flag to require complete selected scope before
final publication. Unknown targets can occur even within complete scope.

The wrapper reads only the named files, retains their raw bytes/newlines, and
does not rewrite or execute source. It rejects unsafe logical paths, duplicate
or case/Unicode-normalized collisions, physical file aliases, missing/nonregular
files, and links/reparse points along selected paths. It checks byte capacities
before bounded reads and detects observed changes during reads. Keep selected
inputs stable while capturing; this is not a transactional filesystem snapshot.
Explicit selection is not a claim to have discovered an entire repository.
Do not include environments, outputs, secrets, or unrelated workspace files.

### Reusing a saved request

The generated request contains actual source bytes, not a directory reference,
fixture name, or expected answer list. It can be analyzed again without its
original source directory or Git. Save the request and invocation/run record;
use a new package destination. Rerun preparation with a new request name when
working-tree bytes change. Changing the physical directory alone does not
change the stable repository/logical-path identities.
Unselected files stay absent, even if selected code imports them. A saved
request never monitors the working tree or follows subsequent edits.

## Request and configuration reference

Captured requests are UTF-8 JSON objects. Duplicate JSON keys, invalid base64,
invalid scalar values, and fields outside the accepted key sets are rejected.
Preparation builds this existing request; users do not base64-encode manually.
The executable authorities are [request routing and validation](../../src/m2m_python_parser/cli.py),
[context and native schema validation](../../src/m2m_python_parser/common.py),
and the [preparation helper](../../scripts/prepare_capture.py).

| Field | Required/default | Meaning |
|---|---|---|
| `repository` | Required nonempty string | User-supplied stable identity, independent of filesystem path and timestamp |
| `files` | Required nonempty array | Explicit input population within capacity |
| `files[].path` | Required | Safe relative logical `.py`/`.pyi` path with `/` separators |
| `files[].role` | Required | One of the seven roles below |
| `files[].bytes_base64` | Required | Strict base64 of original bytes; file rows have exactly these three keys |
| `provider_context` | `{"roots":["."],"precedence":"ORDERED","unavailable":[]}` | Logical import universe |
| `framework_context` | `{"catalog":"django-3.2-static-v1","apps":[]}` | Bounded interpretation metadata; no framework execution |
| `source_view` | Absent or `{}` normalizes to whole-file interpretation | Explicit original-byte subtree exclusions |
| `capacity` | Current `Capacity()` values | All capacity keys must be supplied together when overriding |

Request JSON rejects `null` and floating-point values, including inside optional
objects. Internal Python API `None` defaults are not JSON request values. Unknown
object fields do not become configuration extensions.

The seven roles are `APPLICATION`, `TEST`, `CONFIGURATION`, `MANAGEMENT`,
`MIGRATION`, `GENERATED`, and `RESOLUTION_ONLY`. All selected files remain
attributable native input, with their actual parse disposition. Admission does
not assert successful parsing, completeness, or APPLICATION projection
eligibility. The optional MODULE projection selects APPLICATION runtime
evidence; native packages preserve other roles. `.pyi` files are not assigned
a role automatically by explicit capture; choose RESOLUTION_ONLY when intended.

### Roots, precedence, and unavailable providers

Logical source paths cannot be absolute, contain `\`, `:`, empty/`.`/`..`
components or control characters, and must end in `.py` or `.pyi`. Repository
identity is not a filesystem locator. Provider roots are logical prefixes,
not directories to discover or Python `sys.path` entries on the host.

`provider_context` has exactly `roots`, `precedence`, and `unavailable`.
There are 1–64 unique roots. `.` means the logical repository root; other roots
use safe relative slash-separated components. Every captured path must match
a root; the **longest matching prefix** owns it. Module names are relative to
that prefix; `__init__.py` represents its package.

`ORDERED` checks roots in the declared order, and an unavailable preferred
provider blocks an unjustified fallback. `UNKNOWN` retains alternatives when
root order is not established. Do not select `ORDERED` to manufacture certainty.
The default is a single `.` root. In a typical `src/` layout, choose `["src"]`
and retain paths such as `src/billing/service.py` in the input.

An `unavailable` array has at most 64 unique `(root,module)` records, each with
exactly `root`, dotted-identifier `module`, and `cause`:
`UNREADABLE_CAPTURE`, `UNSUPPORTED_CAPTURE`, or `EXCLUDED_CAPTURE`. The root
must be declared. This records an unavailable provider without inventing bytes.
It does not make a required `--file` read failure optional. Missing unlisted
providers stay unknown; installed target libraries are not searched.

For example, save this existing-format object as a UTF-8 JSON file and supply
its path with `--provider-context`:

```json
{"roots":["src","stubs"],"precedence":"UNKNOWN","unavailable":[{"root":"stubs","module":"external_api","cause":"UNREADABLE_CAPTURE"}]}
```

The bundled [provider-context.json](../../examples/small_project/provider-context.json)
uses the default provider root. Configure the source population and context
explicitly for each new project.

### Framework context and source views

Framework context has exactly `catalog` and `apps`. The only selected catalog
is `django-3.2-static-v1`. At most 64 distinct app records contain `name`
(dotted identifiers) and `label` (identifier), for example
`{"catalog":"django-3.2-static-v1","apps":[{"name":"project.ledger","label":"ledger"}]}`.
The default app list is empty. Source AppConfig evidence is interpreted by the
native framework stage; settings and registries are never executed. Catalog
recognition does not imply that an absent ordinary source provider was resolved.
This is not full Django, Flask, SQLAlchemy, or general ORM support.

A nonempty source view has exactly:

- `policy`: `ORIGINAL_UTF8_COMPLETE_SUBTREE_EXCLUSIONS_V1`.
- `exposure`: `RAW_CUSTODY_NOT_FEATURE_PERMISSION_V1`.
- `authorities`: up to 64 sorted, unique records of `path`, original `sha256`,
  and positive `byte_length`. These are custody links, not authorization signatures.
- `files`: up to 4096 sorted, unique records of `path`, original `sha256`,
  positive `byte_length`, and a nonempty `exclusions` array. Every file must be
  captured and successfully parsed; its byte identity must match.

Each exclusion has exactly `span: [start,end]`, `kind: "STATEMENT"` or
`"DEFINITION"`, nonempty `rule`, and nonempty `reason` (each at most 1024
characters). Ranges are nonoverlapping, ordered, within original byte bounds,
and must match one supported complete AST subtree, including decorators for a
definition. There are at most 16384 exclusions overall. At least one authority
is required when exclusions exist. Paths must not collide under case folding.
`common.source_view` validates metadata; `source_view.apply` checks original
bytes and syntax alignment. Preparation reuses both. Do not approximate ranges
using character offsets or edit the source to force a match.

Views are supported for captured and raw-Git inputs. Prepared-snapshot requests
reject `source_view`; do not remove exclusions to get that route to accept them.
Whole-file raw custody survives exclusion, but raw bytes or an enclosing span
are **not permission to expose excluded content as downstream features**.
Consumers must respect the source-view boundary and admitted segments.

### CLI options and path interpretation

| Command/option | Behavior/default |
|---|---|
| `prepare_capture.py --source-root --repository --file ROLE PATH --output` | Required explicit physical root, stable identity, repeated files, and new request filename |
| `--provider-context`, `--framework-context`, `--source-view`, `--capacity` | Each reads one existing-format JSON object; absent means the request default |
| `wp1.py --input --output` | Required request file and new output destination; no source-directory shorthand |
| `--allow-degraded` | Default false; permits valid incomplete scope to publish |
| `--prepare-snapshot`, `--inventory-snapshot` | Alternative preparation/inventory operations, not publication; cannot combine |
| `--debug-analyze`, `--semantic-witness` | Mutually exclusive non-release JSON outputs; incompatible with preparation/inventory |
| `--fact-id` | Repeatable debug-only relation/site selection, default none |
| `--summary-limit` | Debug fact limit, integer 0–1000, default 12 |
| `read_package.py --input --limit` | Package directory, rows per family 0–1000, default 12; validation is always full |

All relative CLI filesystem paths resolve against the **calling process's
working directory**, including context JSON paths, input/output, source-root,
and reader input. Selected logical file paths alone resolve under source-root.
They are not relative to the context/request JSON file. `wp1.py` discovers its
trusted `src` and artifact boundary from its own checkout location.

Raw-Git `object_store` must be absolute. Snapshot `tree_proof`, prepared
`inventory`, and `raw_directory` locators use ordinary caller-relative paths
if not absolute; preparation emits absolute inventory/raw paths. Moving such a
prepared directory requires updating its request locators while preserving
verified inventory/bytes. Do not edit its proof to disguise changed input.

There is no CLI merge of context fields and no Parser config environment
override. The request supplies semantic metadata/capacity; command flags choose
the operation and publication policy. An internal explicit caller capacity
must equal a request's declared capacity. Git executable lookup uses `PATH`
(`shutil.which('git')`), with no `--git-executable` option. Pip's own installation
configuration is separate from Parser configuration.

### Capacity

[capacity.py](../../src/m2m_python_parser/capacity.py) is the live authority.
These are current defaults **and ceilings**, not historical fixture limits.
An explicit capacity object must contain every key below, with strictly
positive integer values no larger than the ceiling (booleans are rejected).

| Key | Default/ceiling | Unit/use |
|---|---:|---|
| `files` | 10000 | Selected source files |
| `source_bytes` | 134217728 | Total original source bytes (128 MiB) |
| `file_bytes` | 8388608 | Bytes per source / default Git object bound (8 MiB) |
| `request_bytes` | 16777216 | Entire encoded JSON request (16 MiB) |
| `tree_bytes` | 33554432 | Raw tree-proof work bound (32 MiB); saved inventory/proof file admission allows four times this |
| `tree_entries` | 200000 | Enumerated tree entries |
| `package_bytes` | 536870912 | Serialized bundle / each receiving member (512 MiB) |
| `git_batch_objects` | 256 | Objects per body-read batch |
| `git_timeout_seconds` | 60 | Timeout for each Git subprocess |
| `solver_iterations` | 256 | Bounded propagation rounds per phase |
| `export_names` | 65536 | Enumerated export-name work bound |

Base64 expansion and JSON overhead count toward `request_bytes`, so a capture
may hit its 16 MiB request bound before its decoded source bound. Other fixed
bounds include provider/view populations and parsed AST analysis depth 200.
Byte/count/envelope failures reject the request or publication. Solver/export
work limits retain explicit uncertainty/incomplete scope; consult causes.
An overly deep parsed AST is marked UNSUPPORTED while retaining bytes. These
are not OS-enforced memory limits or a whole-process deadline. Git stdout is
captured and then checked; the timeout is per subprocess.

## Publication and failure behavior

`cli._output_path` restricts outputs to a descendant of this checkout's
`wp1_artifacts/`, excluding the artifact root itself. Nested new package names
are allowed. Paths through links/junctions and external destinations are
rejected. The destination must not exist, even if empty. Requests may be saved
elsewhere; the preparation wrapper requires an existing output parent and
creates the request exclusively without overwriting it.

Publication creates a sibling `.wp1-pending-*` staging directory, audits the
serialized bundle and final envelope, then uses Windows no-replace directory
rename on the same filesystem. Failed/interrupted staging remains non-final.
Do not treat it as a package or automatically delete/retry it. Inspect the
failure and choose a new destination. `--allow-degraded` cannot repair malformed
input, bypass validation, or qualify scientific completeness. Git intake
failures can leave an exclusive `<destination>.git-failure.json` inventory.
Malformed request fields/types are rejected during mode preflight with
`FAILED:` and exit 1, before Git/source work or output creation. A Git failure
inventory describes an attempted object intake, not malformed-request success.

## Native output and independent reader

| Member | Purpose |
|---|---|
| `semantic-bundle.json` | Canonical native source records, declarations, sites, assessments, diagnostics, interpretation and coverage |
| `validation-report.json` | Producer-time serialized audit bound to bundle hash, schema/runtime/validator and scope |
| `manifest.json` | Exact three-member envelope; lengths and hashes for bundle/report |

The active schema is [common.SCHEMA](../../src/m2m_python_parser/common.py), with
`_DETAIL_SCHEMAS`, guards, identity recipes, and reference/source checks in the
same file. No separately installed schema resource is required. `analysis.optional_capabilities` and
interpretation policy constants describe current selections.

### Readback in a fresh process

The root quickstart's reader command uses only trusted Parser `src`, imported
explicitly despite `-I`. For direct API use, the actual return value is
`(bundle, current_report)`. With `$Root`, `$Py`, and `$Package` already defined:

```powershell
@'
from pathlib import Path
import base64
import hashlib
import json
import sys

trusted_src, package = map(Path, sys.argv[1:])
sys.path.insert(0, str(trusted_src))
from m2m_python_parser.common import read_neutral_package

bundle, report = read_neutral_package(package)
print(json.dumps(report, indent=2))
for source in bundle['source_files']:
    raw = base64.b64decode(source['bytes_base64'], validate=True)
    assert hashlib.sha256(raw).hexdigest() == source['sha256']
    print(source['path'], source['role'], source['parse_status'], source['sha256'])
entities = {row['id']: row for row in bundle['entities']}
for relation in bundle['relations']:
    if relation['question'] == 'CALLABLE_DECLARATION':
        target = entities.get(relation.get('target', {}).get('id'))
        print(relation['site']['text'], relation['status'], target['name'] if target else None)
print('Parser imports:', sorted(n for n in sys.modules if n.startswith('m2m_python_parser')))
'@ | & $Py -I -B - (Join-Path $Root 'src') $Package
if ($LASTEXITCODE -ne 0) { throw 'Independent reader failed.' }
```

The reader validates exact membership/regularity, canonical JSON, lengths and
hashes, supported descriptors, schema, identities, references, spans, and
source/request joins. It performs fresh validation; it does not trust the
stored report's status. Checking internal bytes against their own stored hashes
is not independent source verification: compare them with your separately
retained original input when making that additional claim.

Without separately supplied expectations, `independent_input_inventory` and
`independent_source_census` return `NOT_SUPPLIED`. The producer's independent
inventory/census (which shares CPython AST with the mapper) is not an
independently supplied receiving oracle. Do not relabel its stored PASS.

For independent distribution, copy exactly `__init__.py`, `common.py`, and
`capacity.py` into a directory named `m2m_python_parser`, install the declared
dependency closure in the selected qualified environment, and pass the parent
of that directory as `trusted_src` in the snippet. No frontend, scripts, tests,
Adapter, target source, sibling parser, or external schema file is needed by
the API. The thin CLI wrapper is optional convenience, outside that closure.
A closure-only process must load only these three Parser modules.

### Meaning, ownership, coordinates, and uncertainty

- MODULE is a physical source module; TYPE is a source class; EXECUTABLE is a
  source function/method/lambda; PARAMETER is an owned source parameter with
  kind/order evidence. An evidenced TYPE constructor target is still a TYPE,
  not an invented constructor EXECUTABLE.
- File identity binds repository identity, logical path, and original-byte
  hash. Declaration identity adds native kind/span. Written site identity is
  physical source evidence. Assessment IDs additionally bind interpretation/
  provider context and question. Changing context can change assessments while
  retaining physical declarations/sites.
- Spans are zero-based original-byte offsets `[start,end)` with exclusive end.
  Frontend line numbers are one-based, AST columns zero-based UTF-8 byte
  columns. Token character columns are converted to UTF-8 byte offsets.
  UTF-8 BOM and CRLF/CR/LF bytes are preserved; no newline-normalized source is
  exported. Accepted source encodings are UTF-8/UTF-8-sig; other detected
  encodings remain attributable UNSUPPORTED input.
- Declaration ownership and evaluation ownership differ. Header defaults,
  decorators, bases, annotations, and comprehension expressions have explicit
  evaluation roles. A method belongs to its class, while some header
  expressions evaluate in an enclosing scope. Comprehensions do not invent
  public executables. Annotation bytes are not a complete typed signature;
  missing annotations mean neither Any nor no-return nor zero arguments.
- Written CALL, IMPORT, and BASE sites anchor source. Relations answer
  `CALLABLE_DECLARATION`, `IMPORT_TARGET`, `BASE_DECLARATION`, or
  `MODEL_RELATION_TARGET` questions. Provider/member/submodule import questions,
  enumerated star names, and multiple candidate targets are not extra authored
  calls. Coverage site counts and relation/request counts measure different things.
- `RESOLVED_LOCAL`, `RESOLVED_EXTERNAL`, and `RESOLVED_PROJECT_EXCLUDED` express
  a single target within the selected interpretation. `RECOVERED_PARTIAL`
  retains a singleton candidate with an unknown remainder; `AMBIGUOUS` retains
  multiple candidates. `UNRESOLVED` has no known target. Always read
  `completeness`, `unknown_remainder`, `cause`, and route metadata together.
  A singleton partial candidate does not establish exact runtime dispatch.
- Unsupported frontend input uses `parse_status=UNSUPPORTED`; failed parsing
  uses FAILED. Unsupported semantic contexts can use `NOT_ATTEMPTED` and an
  explicit cause. `NOT_APPLICABLE` records a question that does not apply.
  Optional fact families marked `NOT_SELECTED` are not missing negative facts.
  There is no single universal enum named EXACT or UNSUPPORTED for every family.

`VALID` means the serialized package passed structural/source-bound checks.
`DEGRADED` means selected scope has explicit limitations. Both can hold at once.
Conversely, COMPLETE_WITHIN_WP3_SCOPE can contain unresolved dynamic calls.
The flow-insensitive bounded member policy does not select exact runtime
dispatch, constructor-return instance provenance, or `super` interpretation.
Dynamic effects, unavailable providers, decorators, deferred annotation/type
semantics, and work limits retain uncertainty. No full structured signature or
general framework/ORM execution model is exported.

### Compatibility and downstream coordination

The current reader explicitly accepts the declared 0.4.6, 0.4.7, 0.4.8, 0.4.9,
and 0.4.10 producer descriptors under `m2m-common-semantic-1.1`,
`python-dependencies-v1`, and `wp3-bounded-relationships-git-v1`. This finite
dispatch is not arbitrary backward/forward compatibility or migration of WP1/
WP2 formats. Exact historical schema/rule descriptor checks remain in common.
Both producer and reader enforce the qualified host independently.

Coordinate/schema/identity changes, producer/reader policy changes, new target
address kinds, source-view exposure changes, and changes in uncertainty or role/
projection meaning require downstream coordination and affected compatibility
checks. Documentation/orchestration changes update relevant file bindings
without inventing a semantic policy bump. Python native units and schemas are
not interchangeable with Java, JavaScript, or Go; validity and repeatability do
not establish scientific accuracy.

## Advanced Git and prepared-snapshot routes

These routes are separate from the Git-free captured-byte quickstart.
They require an already available local object store
and a Git executable supporting the isolation switches. No fetch/clone/target
execution is performed.

### Pin once and make a raw-Git request

Raw Git reads selected committed objects, not working-tree edits. From an
existing local repository, resolve a revision once and save its full commit
and tree OIDs in the request. Reuse those OIDs; do not store a floating branch
as immutable input. The object store is the absolute `.git` directory or bare
repository directory, not the working tree or a worktree `.git` pointer file.

After README setup, choose a new `$Run`, `$Request`, and `$Package` as in the
quickstart and collect `$SelectedFiles` with the own-project loop. Then:

```powershell
$ObjectStore = (Resolve-Path -LiteralPath (Read-Host 'Absolute local Git object-store directory')).Path
$Git = (Get-Command git -ErrorAction Stop).Source
$Revision = Read-Host 'Existing local revision to pin once'
$Commit = (& $Git --no-replace-objects --no-lazy-fetch --git-dir=$ObjectStore rev-parse --verify ($Revision + '^{commit}')).Trim()
if ($LASTEXITCODE -ne 0) { throw 'Revision unavailable.' }
$Tree = (& $Git --no-replace-objects --no-lazy-fetch --git-dir=$ObjectStore rev-parse --verify ($Commit + '^{tree}')).Trim()
if ($LASTEXITCODE -ne 0) { throw 'Tree unavailable.' }
$GitFiles = @()
for ($Index = 0; $Index -lt $SelectedFiles.Count; $Index += 3) {
    $GitFiles += @{ role = $SelectedFiles[$Index + 1]; path = $SelectedFiles[$Index + 2] }
}
$GitRequest = @{
    repository = $Repository
    provider_context = @{ roots = @('.'); precedence = 'ORDERED'; unavailable = @() }
    git = @{ object_store = $ObjectStore; commit = $Commit; tree = $Tree; files = $GitFiles }
}
if (Test-Path -LiteralPath $Request) { throw 'Choose a new request filename.' }
[IO.File]::WriteAllText($Request, ($GitRequest | ConvertTo-Json -Depth 12), [Text.UTF8Encoding]::new($false))
& $Py -I -B (Join-Path $Root 'wp1.py') --input $Request --output $Package --allow-degraded
if ($LASTEXITCODE -ne 0) { throw 'Raw-Git publication failed.' }
```

Adjust provider roots intentionally for the target layout. Top-level raw-Git
fields are `repository`, `git`, and the same four optional context/capacity
fields as capture. `git` has exactly `object_store`, `commit`, `tree`, `files`.
Commit/tree must be full lowercase 40- or 64-hex OIDs of equal length, and the
commit must identify that tree. Each file requires `path` and `role`; optional
`blob_id`, `sha256`, and `byte_length` are integrity assertions against actual
objects. Only regular modes 100644/100755 are selected. Missing entries,
symlinks/gitlinks, unavailable objects, and mismatches fail intake with a
requested-file inventory; no partial source parsing is substituted.

Git is selected from PATH once per `GitReader`. Production object reads strip
`GIT_*` environment redirection, disable global/system config, replacement
objects, lazy fetching, prompts and optional locks, and use explicit read-only
object operations. Object-store local config is not modified. The snippet's
revision-selection commands are ordinary local Git commands; the Parser's
stronger isolation applies to subsequent verified intake.

### Prepared snapshots and inventory

Inventory requires a `snapshot` object containing `object_store`, `commit`,
and `tree`; the preparation descriptor below is also accepted. Inventory does
not require the preparation-only `repository` and `capacity` fields. Optional
descriptor fields must still have their declared types. Preparation requires
the complete shape below; an absent field is not an empty/default selection.

Snapshot preparation enumerates the full pinned tree and applies the existing
policy `authored-python-full-snapshot-v2-tests-module`; it is not the explicit
file capture wrapper. Preparation requires exactly `repository`, `snapshot`,
and a complete `capacity` object. Use `Capacity().record()` to obtain current
defaults, rather than copying an old fixture's limits.

`snapshot` requires `object_store`, `commit`, `tree`, `roots`,
`exclude_prefixes`, and `policy`, with optional `tree_proof` pointing to a saved
inventory proof. For the pinned `$GitRequest` above, construct:

```powershell
$CapacityJson = & $Py -I -B -c 'import sys,json; sys.path.insert(0,sys.argv[1]); from m2m_python_parser.capacity import Capacity; print(json.dumps(Capacity().record()))' (Join-Path $Root 'src')
if ($LASTEXITCODE -ne 0) { throw 'Capacity inspection failed.' }
$SnapshotRequest = Join-Path $Run 'snapshot-input.json'
$Snapshot = @{
    repository = $Repository
    capacity = ($CapacityJson | ConvertFrom-Json)
    snapshot = @{ object_store = $ObjectStore; commit = $Commit; tree = $Tree;
        roots = @('.'); exclude_prefixes = @(); policy = 'authored-python-full-snapshot-v2-tests-module' }
}
if (Test-Path -LiteralPath $SnapshotRequest) { throw 'Choose a new snapshot request filename.' }
[IO.File]::WriteAllText($SnapshotRequest, ($Snapshot | ConvertTo-Json -Depth 12), [Text.UTF8Encoding]::new($false))
$Inventory = Join-Path $Run 'tree-inventory'
& $Py -I -B (Join-Path $Root 'wp1.py') --input $SnapshotRequest --output $Inventory --inventory-snapshot
if ($LASTEXITCODE -ne 0) { throw 'Tree inventory failed.' }
$Snapshot.snapshot.tree_proof = Join-Path $Inventory 'tree-proof.json'
$PreparedInput = Join-Path $Run 'snapshot-with-proof.json'
if (Test-Path -LiteralPath $PreparedInput) { throw 'Choose a new proof request filename.' }
[IO.File]::WriteAllText($PreparedInput, ($Snapshot | ConvertTo-Json -Depth 12), [Text.UTF8Encoding]::new($false))
$Prepared = Join-Path $Run 'prepared-source'
& $Py -I -B (Join-Path $Root 'wp1.py') --input $PreparedInput --output $Prepared --prepare-snapshot
if ($LASTEXITCODE -ne 0) { throw 'Snapshot preparation failed.' }
$PreparedPackage = Join-Path $Run 'prepared-native-package'
& $Py -I -B (Join-Path $Root 'wp1.py') --input (Join-Path $Prepared 'request.json') --output $PreparedPackage --allow-degraded
if ($LASTEXITCODE -ne 0) { throw 'Prepared publication failed.' }
& $Py -I -B (Join-Path $Root 'scripts\read_package.py') --input $PreparedPackage
if ($LASTEXITCODE -ne 0) { throw 'Prepared readback failed.' }
```

Inspect and deliberately configure `roots` and `exclude_prefixes` before this
full-tree route. Inventory saves raw commit/tree proof, tree entries, and costs
without reading source blobs. Preparation verifies that proof (or enumerates
it itself when `tree_proof` is absent), writes a presemantic disposition
inventory, captures admitted blobs, and emits `inventory.json`, `raw/`, and
`request.json`. The latter has exactly `repository`, `capacity`, and
`prepared_snapshot`; its descriptor has `inventory`, `inventory_sha256`, and
`raw_directory`. Later loading requires these frozen proofs/bytes, not Git.

The current disposition policy records nonregular/unsafe/non-Python entries,
excludes `.git`, `.venv`, `venv`, `env`, `.env`, `.envs`, `__pycache__`,
`node_modules`, `vendor`, `vendored`, `third_party`, `third-party`, `.tox`, `.nox`,
components starting `.env`, and filenames `secrets.py`/`secrets_local.py`.
These component checks are case-insensitive. Explicit exclusion prefixes are
case-sensitive exact-or-descendant matches. This is a finite policy, not a
guarantee that every possible secret/environment name will be recognized.

Among admitted Python files, `.pyi` is RESOLUTION_ONLY; migrations are MIGRATION;
test/fixture patterns are TEST; management patterns are MANAGEMENT; settings/
configuration patterns are CONFIGURATION; otherwise APPLICATION. A recognized
generated marker in the first 512 bytes changes APPLICATION to GENERATED.
See [snapshot.disposition/prepare](../../src/m2m_python_parser/snapshot.py) for
the exact ordered patterns. Seed roots do not exclude all other authored
Python: preparation can add `.` fallback for admitted files outside them, with
UNKNOWN precedence. Use exclusion prefixes deliberately and inspect inventory.

Loading re-verifies commit/tree/blob hashes, full tree population, dispositions,
roles and context proof, and then recomputes source analysis. Current context
policy is `SOURCE_APPCONFIG_PROOF_AT_ANALYSIS_V2`; incompatible old prepared
context requires regeneration, not silent acceptance. Prepared views are
unsupported. Captured working-tree bytes never receive fabricated Git provenance.

## Setup and failure diagnostics

| Symptom | Meaning/action |
|---|---|
| Qualified-policy error | Select CPython 3.14.2 final, 64-bit GIL; do not relax the guard |
| `existing jsonschema with Draft202012Validator is required` | Install declared dependencies into the selected environment; help success is insufficient |
| Pip DNS/network failure | Supply permitted network access or an approved exact wheel source; this does not prove the version is unavailable |
| Invalid request/unknown fields/base64 | Fix the declared JSON shape; prefer preparation to hand-encoding |
| Invalid provider/framework context | Use the exact fields, roots, and values below the configuration reference; select a JSON object with the corresponding preparation option |
| Missing/unreadable/linked source or collision | Correct the explicit selection; no silent skipping/following links |
| Unsupported encoding/syntax | Original bytes remain inventoried with UNSUPPORTED/FAILED disposition; inspect before accepting degraded output |
| Invalid view/hash/subtree | Reconcile original-byte identity and full-subtree ranges; do not drop exclusions silently |
| Existing destination | Choose a new name; no clobber/automatic cleanup |
| Incomplete scope rejected at publication | Inspect dispositions and limitations; use a new destination with `--allow-degraded` only when valid incomplete evidence is acceptable |
| Missing Git/provider objects | Supply the already selected local objects/provider declarations; no automatic fetch or invented fallback |
| Git fixture `fatal: '$GIT_DIR' too big` | Run the checks in a new short-path module copy with a short fresh scratch name under its `wp1_artifacts`; the failure remains a failure, and arbitrary long paths are unsupported |
| Capacity/work limit | Inspect the exact bound/cause; explicit capacities can be lowered, not exceed ceilings |

If the host's temporary directory is unavailable, select a new task-owned
directory before creating a new environment. This changes only the current
PowerShell process's temporary-file location; do not alter denied directories
or ACLs:

```powershell
$InstallTemp = Join-Path $Root 'wp1_artifacts\my-install-temp'
if (Test-Path -LiteralPath $InstallTemp) { throw 'Choose a new InstallTemp.' }
New-Item -ItemType Directory -Path $InstallTemp | Out-Null
$env:TEMP = $InstallTemp
$env:TMP = $InstallTemp
```

For a permitted offline install, obtain **all** wheels matching the existing
pins, hashes and platform from an approved source. With `$Py` the new
environment's interpreter and `$Root` defined by setup:

```powershell
$Wheelhouse = (Resolve-Path -LiteralPath (Read-Host 'Approved directory containing every pinned wheel')).Path
& $Py -I -B -m pip install --no-index --find-links $Wheelhouse -r (Join-Path $Root 'requirements-wp1.txt')
if ($LASTEXITCODE -ne 0) { throw 'Offline dependency installation failed.' }
& $Py -I -B -m pip check
if ($LASTEXITCODE -ne 0) { throw 'Dependency consistency check failed.' }
```

Offline installation requires the complete exact wheel set. A partial cache
is insufficient. Check installation exit status and `pip check` before
execution. No build step or published-package installation is required.
