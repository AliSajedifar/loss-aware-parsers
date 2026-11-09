# GoParser

GoParser analyzes Go source and produces source-backed static evidence: packages, files, declarations, references, relations and diagnostics.

```text
Go source -> Go extraction -> Java assembly/validation -> native JSON bundle
```

Python and Bash coordinate the stages. Analysis does not run the target application's business code, database or generators. The endpoint is the native bundle; it is not an Adapter projection or a decomposition-method result.

## Requirements

Use **Windows PowerShell, Python and JDK with an existing WSL Linux environment for Go**. Install the runtimes first; [runtime sources and setup details](docs/USAGE.md#runtimes-and-roots) are in the usage guide.

| Component | Required or tested |
|---|---|
| Go inside WSL | Exactly **1.27.1 linux/amd64**, enforced; no automatic toolchain download |
| Windows Java/Javac | **21**, enforced; tested with Temurin 21.0.12 |
| Python | Tested Windows **3.13.11** and WSL **3.12.3**; only standard-library Python dependencies |
| Shells | This quickstart uses PowerShell **7.6.9** and Bash in Ubuntu **24.04.5**; the Java wrapper/regressions were also tested on Windows PowerShell **5.1** |
| Maven on Windows | Tested **3.9.12**; used to acquire Java dependencies, not to analyze source |
| Parser dependencies | Go `x/tools v0.50.0`, `x/mod v0.41.0`, `x/sync v0.23.0`; Jackson core/databind **2.22.0**, annotations **2.22** |
| cgo, when required by the target | Linux/amd64 C compiler and the target's development dependencies |

The supported input is one selected Go module with prepared dependencies, production packages (`./...`, tests disabled), no extra build tags and workspaces disabled. Native Windows extraction and macOS are unsupported by this context. [All-Linux orchestration](docs/USAGE.md#all-linux-alternative-not-end-to-end-verified) remains an unverified alternative.

## Quickstart

Start **Windows PowerShell in the Go parser module directory**: the directory containing this README and `scripts`, or `go/` beneath a shared repository. Use this source checkout; no public clone URL or installer package is assumed. Keep the same PowerShell session for the following blocks.

### Configure your machine once

Select an existing WSL distribution, its default account or an optional account, and the absolute **Linux** path to the installed Go directory containing `bin/go`. Select an existing **Windows** directory for caches and runs, outside the parser checkout and every target repository. These choices are reused for later analyses.

```powershell
$Parser = (Get-Location).ProviderPath
if (-not (Test-Path -LiteralPath "$Parser/scripts/run_project.py")) { throw 'Start in the Go parser module directory' }
wsl --list --verbose
$Distro = Read-Host 'Existing WSL distribution name'
$LinuxUser = Read-Host 'Linux account (leave blank for the distribution default)'
$LinuxGo = Read-Host 'Absolute Linux path to Go 1.27.1 directory containing bin/go'
$Storage = (Resolve-Path -LiteralPath (Read-Host 'Existing Windows directory for parser caches and runs')).ProviderPath
$Wsl = @('-d', $Distro)
$WslOptions = @('--distribution', $Distro)
if ($LinuxUser) { $Wsl += @('-u', $LinuxUser); $WslOptions += @('--wsl-user', $LinuxUser) }
$Wsl += '--exec'
$LinuxParser = (& wsl @Wsl wslpath -a $Parser).Trim()
if ($LASTEXITCODE -ne 0) { throw 'Parser path conversion failed' }
$LinuxStorage = (& wsl @Wsl wslpath -a $Storage).Trim()
if ($LASTEXITCODE -ne 0) { throw 'Storage path conversion failed' }
$LinuxModules = "$LinuxStorage/go-modules"
$LinuxBuild = "$LinuxStorage/go-build"
$GoEnv = @("GOPARSER_GOROOT=$LinuxGo", "GOMODCACHE=$LinuxModules", "GOCACHE=$LinuxBuild")
$Runtime = $WslOptions + @('--go-root', $LinuxGo, '--go-mod-cache', $LinuxModules, '--go-build-cache', $LinuxBuild)
$env:GOPARSER_JAVA_DEPS = Join-Path $Storage 'java'
```

All blocks below are **Windows PowerShell**. A line beginning with `wsl @Wsl` runs the specified command inside the selected Linux environment; other commands run on Windows. No persistent PATH or system setting is changed.

### Prepare parser dependencies and build

Run this when setting up a cache or changing the pinned dependency graph. Populated caches are reused. Preparation may access dependency servers; analysis runs offline.

```powershell
mvn -B -f "$Parser/assembler/pom.xml" "-Dmaven.repo.local=$Storage/maven" dependency:copy-dependencies -DincludeScope=runtime "-DoutputDirectory=$env:GOPARSER_JAVA_DEPS"
if ($LASTEXITCODE -ne 0) { throw 'Java dependency preparation failed' }
wsl @Wsl env @GoEnv bash "$LinuxParser/scripts/prepare-go.sh"
if ($LASTEXITCODE -ne 0) { throw 'Go parser dependency preparation failed' }
python "$Parser/scripts/verified_java.py" build
if ($LASTEXITCODE -ne 0) { throw 'Java build failed' }
```

The build command compiles the included Java source and verifies cached class bytes before reuse. Go extraction compiles current source with `go run -mod=readonly` using the prepared cache. There is no external donor checkout or prebuilt-parser requirement.

### Run the shipped example

The [tiny example](tests/fixtures/positive) contains `Local`, `Use` and `Runner.Run`. Prepare its **target-module** dependencies separately, then analyze its source into a new output directory:

```powershell
wsl @Wsl env @GoEnv bash "$LinuxParser/scripts/prepare-go.sh" "$LinuxParser/tests/fixtures/positive" 0
if ($LASTEXITCODE -ne 0) { throw 'Example dependency preparation failed' }
$Run = Join-Path $Storage ('runs/example-' + [guid]::NewGuid().ToString('N'))
python "$Parser/scripts/run_project.py" "$Parser/tests/fixtures/positive" $Run --repository example:tiny --revision example-source-v1 @Runtime
if ($LASTEXITCODE -ne 0) { throw "Example did not complete; inspect $Run" }
python "$Parser/scripts/verified_java.py" validate "$Run/native"
if ($LASTEXITCODE -ne 0) { throw 'Native bundle validation failed' }
Get-Content -LiteralPath "$Run/native/complete.json"
```

Expect analysis exit **0**, validation `VALID` and semantic status `COMPLETE`. Each attempt needs a new destination; existing directories are rejected without overwrite or merge. Keep `$Run` for the read-only inspection below. Setup and tests do not need to be repeated for every run.

## Inspect the output

```text
native/
  input.json
  native.json
  validation.json
  complete.json
```

| File | Meaning |
|---|---|
| `input.json` | Bound source inventory, declared repository/revision and effective analysis context |
| `native.json` | Declarations, source spans, references, relations, diagnostics and semantic status |
| `validation.json` | Validation result for the serialized native data |
| `complete.json` | Transport completion, semantic status and hashes binding the bundle members |

Intermediate `facts.ndjson` is under `$Run/facts`; it is line-oriented transport, not the final `native.json` document. Commands, stage logs and `execution.json` sit beside the facts/native directories. Keep the four native members together and validate them after copying.

In the same PowerShell session, inspect a declaration and follow call targets using Python's standard library. IDs are looked up from this output, not hardcoded:

```powershell
@'
import base64, json, pathlib, sys
rows = json.loads((pathlib.Path(sys.argv[1]) / 'native.json').read_bytes())['records']
by_id = {r['id']: r for r in rows}
local = next(r for r in rows if r['family'] == 'declaration' and r['data'].get('name') == 'Local')
print('Declaration:', local['data']['name'], local['data']['span'])
for r in rows:
    d = r['data']
    if r['family'] != 'occurrence' or d['kind'] != 'CALL':
        continue
    f = by_id[d['file']['id']]['data']
    span = d['span']
    text = base64.b64decode(f['content_base64'])[span['start']:span['end']].decode('utf-8')
    ref = d['binding']['target']
    target = by_id[ref['id']]['data']['name'] if ref['scope'] == 'LOCAL' else ref
    print(f['path'], text, '->', target, d['dispatch'])
'@ | python - "$Run/native"
```

Expect `Local() -> Local` with static declaration dispatch and `r.Run() -> Run` with UNKNOWN interface dispatch. Source spans are half-open UTF-8 **byte** offsets. A known interface declaration does not identify its concrete runtime implementation. CALL, IMPORT, ACCESS and TYPE_USE are occurrences; inspecting only relations misses references.

## Analyze your own project

Reuse the configured session above. Keep the **parser checkout**, **target repository**, selected **Go module** and **output/cache storage** distinct. The repository is the source inventory root; the selected module may be a subdirectory such as `backend/`. The output and storage must stay outside the target repository.

```powershell
$RepositoryRoot = (Resolve-Path -LiteralPath (Read-Host 'Target repository directory')).ProviderPath
$ModuleRoot = (Resolve-Path -LiteralPath (Read-Host 'Target directory containing go.mod')).ProviderPath
$RepositoryId = Read-Host 'Repository identity, for example local:inventory-service'
$Revision = Read-Host 'Actual commit or honest snapshot label, for example working-copy-01'
$LinuxModule = (& wsl @Wsl wslpath -a $ModuleRoot).Trim()
if ($LASTEXITCODE -ne 0) { throw 'Target module path conversion failed' }
wsl @Wsl env @GoEnv bash "$LinuxParser/scripts/prepare-go.sh" $LinuxModule 0
if ($LASTEXITCODE -ne 0) { throw 'Target dependency preparation failed' }
$Run = Join-Path $Storage ('runs/project-' + [guid]::NewGuid().ToString('N'))
python "$Parser/scripts/run_project.py" $ModuleRoot $Run --repository-root $RepositoryRoot --repository $RepositoryId --revision $Revision @Runtime
$AnalysisExit = $LASTEXITCODE
Write-Output "Analysis exit: $AnalysisExit; evidence: $Run"
if ($AnalysisExit -eq 0 -or $AnalysisExit -eq 3) {
    python "$Parser/scripts/verified_java.py" validate "$Run/native"
    if ($LASTEXITCODE -ne 0) { throw 'Native bundle validation failed' }
    Get-Content -LiteralPath "$Run/native/complete.json"
}
```

Git is optional. Repository/revision values are caller declarations, not Git verification; use honest labels for non-Git or dirty sources. The parser binds actual source bytes separately. For a target requiring cgo, prepare with `1` and add `--cgo` to analysis after installing its compiler/development dependencies; do not disable required cgo to conceal a failure.

Optional `--roles` uses [repository-relative role entries](configs/roles.example.json). Roles classify source; they do not exclude it from loading. No subject-specific profile is applied automatically. See [source intake](docs/USAGE.md#source-intake-and-provenance) and the [configuration reference](docs/USAGE.md#configuration-reference).

## Interpret results and failures

| Generic runner exit | Meaning and next step |
|---|---|
| `0` | VALID/COMPLETE for the selected analysis context |
| `3` | VALID/PARTIAL; useful facts and diagnostics remain. Inspect diagnostics and repair the input/dependency issue or record the unsupported boundary |
| `124` | A stage timed out; inspect stage logs and choose a justified timeout |
| Other nonzero | Setup, input or execution failure; follow [troubleshooting](docs/USAGE.md#troubleshooting) |

`VALID` describes structural/reference/bundle checks; semantic `COMPLETE` describes required static evidence under the current contract. Transport completion is a third status. Low-level assembly and bundle validation can return **0 for VALID/PARTIAL**; only the generic runner maps that semantic status to exit 3.

The parser does not recover complete runtime calls or emit dependency bodies. Direct selected `import "C"` source mapping remains unsupported. One module, fixed production-package selection and bounded dependency/type information do not establish universal Go correctness. The inventory includes every file below the target repository except `.git`; keep SDKs, caches, generated outputs and runtime disks outside it.

## Further documentation

- [Usage](docs/USAGE.md): runtimes, configuration precedence, secondary interfaces and troubleshooting.
- [Development](docs/DEVELOPMENT.md): implementation entry points, focused tests and extension workflow.
- [Native contract](docs/design/CONSUMER_CONTRACT_AND_METHOD_EN.md): IDs, records and source coordinates; [current restrictions](docs/USAGE.md#native-output-and-status) take precedence over historical design alternatives.

## License

The project-controlled implementation, scripts, tests, examples and documentation are licensed under **Apache-2.0**; see [LICENSE](LICENSE). The owner's authorization includes the eight retained Java donor originals and adaptations recorded in [donor attribution](docs/donor-sources.json). Original hashes and modification history are preserved.

Downloaded runtimes and dependencies retain their own terms. See [licensing and attribution](docs/USAGE.md#licensing-and-attribution) for scope and dependency notices.
