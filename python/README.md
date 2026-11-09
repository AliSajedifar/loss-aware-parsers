# PythonParser

PythonParser analyzes selected Python source files without importing or running
them. It records declarations, imports, calls, and bounded dependency evidence
in a validated three-file JSON package. Relations include uncertainty when the
source does not establish a target; they are not all exact runtime graph edges.

The normal workflow is **select files → capture their bytes → analyze → read
and validate the package**. A captured request is a JSON file containing the
selected original source bytes and their analysis context. `wp1.py --input`
takes that JSON file, not a directory. Git and the analyzed project's installed
dependencies are unnecessary for this route.

## Requirements and tested environments

- Producer and reader enforce **CPython 3.14.2 final, 64-bit, GIL-enabled**.
  Other versions, implementations, prereleases, and free-threaded builds are
  rejected. Compiler/timestamp text is recorded, not compared as an exact pin.
- Final publication is selected only for **Windows**. PowerShell was exercised;
  Linux/macOS publication is not supported by the current boundary.
- [requirements-wp1.txt](requirements-wp1.txt) pins and hashes the dependency
  closure, including `jsonschema==4.26.0`. Code requires
  `Draft202012Validator`; exact library patch-version equality is not an
  additional receiving gate.
- The target project's Python/framework version is separate from the Parser
  host. Installing its requirements, settings, Flask, Django, or SQLAlchemy
  is unnecessary for static capture.

Verified setup: Windows 11, CPython 3.14.2 final (64-bit GIL), PowerShell 7.6.9,
and all five pinned dependencies installed with hash enforcement and `pip check`.
Git 2.54.0.windows.1 was tested for the advanced Git routes and their checks.
PowerShell/Git versions describe the tested environment; the exact Python
restriction above is enforced in code.

## Installation from a source checkout

Obtain this source checkout through your normal project distribution. There is
no local build backend or verified published package install command. Install
dependencies into a new environment; execute the trusted checkout directly.

Open PowerShell and run the next two blocks in order in the same session.
**You may start in any directory**; no `cd` or environment activation is needed.
When prompted, enter the full path to the Python module directory containing
this README, `wp1.py`, and `src`. In a shared checkout, select its `python`
child, not the enclosing repository root. Also enter the full path to the
supported base `python.exe`. `py -0p` can help locate installations but does
not validate one. The new `.venv-user` directory belongs to this module; edit
that name first if it already exists.

```powershell
$ErrorActionPreference = 'Stop'
$Root = (Resolve-Path -LiteralPath (Read-Host 'Full path to the Python module directory')).Path
$BasePython = (Resolve-Path -LiteralPath (Read-Host 'Full path to CPython 3.14.2 python.exe')).Path
$EnvDir = Join-Path $Root '.venv-user'
if (Test-Path -LiteralPath $EnvDir) { throw 'Choose a new EnvDir; do not replace an existing environment.' }

& $BasePython -I -B -c 'import sys; sys.path.insert(0, sys.argv[1]); from m2m_python_parser.common import require_runtime; print(require_runtime())' (Join-Path $Root 'src')
if ($LASTEXITCODE -ne 0) { throw 'The selected interpreter does not satisfy the Parser runtime guard.' }

& $BasePython -I -B -m venv $EnvDir
if ($LASTEXITCODE -ne 0) { throw 'Virtual-environment creation failed.' }
$Py = Join-Path $EnvDir 'Scripts\python.exe'
& $Py -I -B -m pip install -r (Join-Path $Root 'requirements-wp1.txt')
if ($LASTEXITCODE -ne 0) { throw 'Parser dependency installation failed.' }
& $Py -I -B -m pip check
if ($LASTEXITCODE -ne 0) { throw 'Dependency consistency check failed.' }
& $Py -I -B (Join-Path $Root 'wp1.py') --help
if ($LASTEXITCODE -ne 0) { throw 'Parser help invocation failed.' }
```

Activation is unnecessary. Use the selected `$Py` for later commands. Help
alone does not test installed dependencies. For restricted temporary directories
or an approved local wheel source, see [setup troubleshooting](docs/usage/USAGE.md#setup-and-failure-diagnostics).
Do not substitute an incompatible Python or an existing populated environment
and call it a fresh installation.

## Quickstart

Continue in the same PowerShell session after setup. Enter a new name such as
`example-01`; use `example-02` on the next run. Every Parser output destination
must be inside this module's `wp1_artifacts` directory and must not exist.
The source directory can be elsewhere. Existing requests/packages are never
overwritten; the guard below also protects the run's diagnostic output.

```powershell
$RunName = Read-Host 'New simple example run name under wp1_artifacts'
if ($RunName -notmatch '^[A-Za-z0-9][A-Za-z0-9_-]*$') { throw 'Use letters, digits, underscores or hyphens.' }
$Run = Join-Path $Root (Join-Path 'wp1_artifacts' $RunName)
if (Test-Path -LiteralPath $Run) { throw 'Choose a new Run name.' }
New-Item -ItemType Directory -Path $Run | Out-Null
$Request = Join-Path $Run 'small-project.capture.json'
$Package = Join-Path $Run 'small-project-package'

& $Py -I -B (Join-Path $Root 'scripts\prepare_capture.py') `
  --source-root (Join-Path $Root 'examples\small_project') `
  --repository 'example:small-project' `
  --file APPLICATION pricing.py `
  --file APPLICATION checkout.py `
  --file TEST test_pricing.py `
  --provider-context (Join-Path $Root 'examples\small_project\provider-context.json') `
  --output $Request
if ($LASTEXITCODE -ne 0) { throw 'Capture preparation failed.' }

& $Py -I -B (Join-Path $Root 'wp1.py') --input $Request --output $Package `
  > (Join-Path $Run 'publication.json')
if ($LASTEXITCODE -ne 0) { throw 'Parser execution failed.' }

& $Py -I -B (Join-Path $Root 'scripts\read_package.py') --input $Package
if ($LASTEXITCODE -ne 0) { throw 'Reader validation failed.' }
Write-Host "Package directory: $Package"
```

The package directory printed above contains these files; keep them together:

| File | Purpose |
|---|---|
| `semantic-bundle.json` | Original input bytes and identities, declarations, relations, scope, and limitations |
| `validation-report.json` | Producer validation result and audit statuses |
| `manifest.json` | Required package membership, byte lengths, and hashes |

The request and `publication.json` beside that directory record captured input
and the producer's execution result. They are not additional package members.

The example selects three actual files. `pricing.py` defines `subtotal` and
`Receipt.total`; `checkout.py` imports/calls `subtotal`, then calls an
unknown `notify` parameter; `test_pricing.py` is explicitly TEST-role source.
Verified readback is `VALID`, `COMPLETE_WITHIN_WP3_SCOPE`, with three parsed
files, four authored calls, two import items, and eight assessment questions.
`notify(amount)` remains `UNRESOLVED`. No `--allow-degraded` is needed:
an unknown call within the selected rules does not itself mean incomplete scope.
See the [example notes](examples/small_project/README.md).

## Running on your own project

Use the same sequence. Change `--source-root` to your physical project directory,
`--repository` to a stable identity you choose, and repeat
`--file ROLE relative/path.py` for every selected file. Forward-slash logical
paths are relative to `--source-root`, even when invoked elsewhere. Both
`.py` and `.pyi` are admitted.

There is no directory discovery. Include needed local providers and package
initializers intentionally; unlisted files are outside the declared input.
Assign TEST, CONFIGURATION, MANAGEMENT, MIGRATION, GENERATED, or RESOLUTION_ONLY
where appropriate. Do not select secrets or environment/generated-output files
merely because they are Python. No target application or target test is run.
Capture includes uncommitted edits and freezes the bytes read at that time;
it does not monitor later changes. Prepare a new request to analyze new bytes.

Choose new request/package names. If scope is incomplete, inspect its causes
and intentionally add `--allow-degraded` when valid incomplete evidence is
acceptable. This flag does not disable validation or establish completeness.
The [own-project procedure](docs/usage/USAGE.md#own-project-procedure) defines
a complete interactive command sequence.

## Configuration

The request owns optional `provider_context`, `framework_context`,
`source_view`, and `capacity` objects. Preparation accepts corresponding
JSON-object files through `--provider-context`, `--framework-context`,
`--source-view`, and `--capacity`. See the
[configuration reference](docs/usage/USAGE.md#request-and-configuration-reference).
There is no automatic project config discovery or Parser environment-variable
override. Configure every new project explicitly.

## Understanding and validating output

`VALID` means the package passes the reader's structural and consistency checks.
`COMPLETE_WITHIN_WP3_SCOPE` means complete within the selected bounded rules,
not complete dynamic Python semantics. A valid package can have `DEGRADED`
scope; deliberate `--allow-degraded` permits that result without weakening
validation. Inspect the reported limitations and unresolved/partial relations.

`scripts/read_package.py` calls
`m2m_python_parser.common.read_neutral_package(path)` in a fresh process,
returning a recomputed report and bounded source/entity/relation rows. It checks
membership, hashes, schema, identities, references, source spans, and request
joins. A stored `VALID` label is insufficient. Without externally supplied
expectations, receiving inventory/census fields say `NOT_SUPPLIED`; producer
census `PASS` does not become independent receiving evidence.

See the [native contract and reader procedure](docs/usage/USAGE.md#native-output-and-independent-reader)
for ownership, coordinates, uncertainty, and the three-file reader closure.
For runtime, dependency, request/context, existing-output, incomplete-scope,
or Git fixture failures, use the [troubleshooting table](docs/usage/USAGE.md#setup-and-failure-diagnostics).

## Development and testing

[docs/DEVELOPMENT.md](docs/DEVELOPMENT.md) covers execution flow, extension
guidance, bindings, and exact checks. The canonical runner is
`scripts/run_wp1_checks.py`; root `run_wp1_checks.py` remains its delegate.
The public source includes the `parser-default` lane and exact focused selectors.
Research release and mixed Adapter lanes are unavailable and fail explicitly.

## Important limitations

Static candidates do not prove runtime dispatch. Member candidates remain
bounded and partial; constructor-return provenance and `super` resolution
are not selected. There is no complete structured signature export, full
Flask/SQLAlchemy/general ORM model, or cross-language schema equivalence.
`VALID` may coexist with `DEGRADED`; parsing coverage, repeatable bytes, and
package validity are not scientific accuracy. Source-view raw custody does
not grant downstream permission to use excluded content as features.

## Documentation and distribution

- [Usage, configuration, and native contract](docs/usage/USAGE.md)
- [Developer guide and public checks](docs/DEVELOPMENT.md)
- [Bounded efficiency tools](docs/usage/EFFICIENCY_TOOLS_EN.md)

Treat this directory as the Python module root, including when it is the
`python/` child of a larger repository. Module discovery uses the shipped
launcher/package paths; the enclosing Git root is not the module root.

The maintained implementation is `m2m-python-parser-0.4.10-bounded-call-provenance`
in `src/m2m_python_parser/`. Advanced pinned raw-Git and prepared-snapshot
routes are in the [usage guide](docs/usage/USAGE.md#advanced-git-and-prepared-snapshot-routes).
Adapter rendering, decomposition, metrics, and scientific artifact selection
are separate operations. This is a local source candidate; no package release
or public upload is implied.

## License

PythonParser's project-controlled original implementation, independent reader,
documentation, examples, tests, retained `profile`/`verify_archive` helpers,
and synthetic compatibility-fixture content are licensed under the
[Apache License, Version 2.0](LICENSE) (SPDX: `Apache-2.0`). Keep the module-local
license with copies of this directory. The standard appendix contains examples,
not project-specific copyright metadata.

The six compatibility fixtures retain their original serialized bytes and
historical provenance labels. Separately installed dependencies retain their
own licenses and are not bundled here. This license does not change the rights
in source supplied by users for analysis or grant rights beyond those held by
the project's contributors.
