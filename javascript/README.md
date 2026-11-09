# JsParser

JsParser analyzes JavaScript source without running the target application. A Java host reads files, a pinned Node/Babel worker extracts syntax, and the host resolves conservative relationships and validates a native JSON package. Here, **native** means JsParser's own output schema.

## Supported input and output

Analyze a directory containing JavaScript, ESM, CommonJS or JSX. Supported JavaScript regions inside Vue, EJS, Pug, Dust and HTML files are also represented, with explicit limits and missing-information records. TypeScript, Flow, decorators and arbitrary framework behavior are not universally supported.

The result contains declarations, source coordinates, relationships and evidence. Static declaration targets do not establish runtime dispatch. This is not type inference or a complete runtime call graph.

A **configuration** selects source roots and analysis settings. Preparation turns it into a **request**: JSON that binds those settings to the selected file bytes. The `-InputManifest` option takes that configuration during preparation and the generated request during analysis. A **bundle** is the main JSON result, at `<attempt>/package/semantic/bundle.json`.

## Requirements and tested environments

Use Windows with local NTFS output and PowerShell 7. The tested environment is Windows 11 x64:

| Tool | Requirement | Tested version / official acquisition page |
|---|---|---|
| JDK | Java 21; both `java` and `javac` on `PATH` | Temurin 21.0.12+8; [Temurin JDK downloads](https://adoptium.net/temurin/releases/?version=21) |
| Maven | Installed separately; no wrapper is shipped | 3.9.12; [Maven downloads](https://maven.apache.org/download.cgi) |
| PowerShell | Launcher requires 7 or later (`pwsh`) | 7.6.9; [Microsoft installation guide](https://learn.microsoft.com/en-us/powershell/scripting/install/install-powershell-on-windows) |
| Node.js | **Exactly 24.21.0**, enforced by the launcher and worker | [Official 24.21.0 archive](https://nodejs.org/en/download/archive/v24.21.0) |
| npm | Use npm from the selected Node installation | 11.19.0, included with that Node release |

Choose the Windows x64 JDK and Node packages for this tested route. Follow the vendors' installation instructions, then open a new PowerShell session so `PATH` reflects them. Windows `powershell.exe` must also remain available for the storage helper. Fresh SDK installation was not tested here.

Maven, npm and the JDK patch/build above are tested versions, not additional exact-version guards. Maven compiles with `release=21`. Node 24.22.1 is rejected; “Node 24 or later” is not sufficient. Python and Git are not parser prerequisites. Other operating systems and Windows PowerShell 5.1 as the main launcher shell are unqualified.

## Installation and build

Obtain the source files and open **PowerShell 7 in the module directory containing this README and `pom.xml`**. Run the following blocks in the same session. This setup installs the parser worker's locked dependencies and builds the Java host once per checkout; repeat it after relevant source or dependency changes.

```powershell
$ErrorActionPreference = 'Stop'
$Parser = (Get-Location).Path
if (-not (Test-Path -LiteralPath (Join-Path $Parser 'pom.xml'))) { throw 'Start in the JsParser module directory' }
$Node = (Get-Command node -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
$Npm = Join-Path (Split-Path -Parent $Node) 'npm.cmd'
if (-not (Test-Path -LiteralPath $Npm)) { throw 'Use a complete Node installation containing npm.cmd' }
if ((& $Node --version) -ne 'v24.21.0') { throw 'Select Node 24.21.0 on PATH before setup' }
java -version
javac -version
mvn -version
& $Npm --version
pwsh --version

Push-Location -LiteralPath (Join-Path $Parser 'worker')
try {
    & $Npm ci
    if ($LASTEXITCODE -ne 0) { throw 'Worker installation failed' }
} finally { Pop-Location }
mvn '-DskipTests' compile dependency:build-classpath '-DincludeScope=runtime' '-Dmdep.outputFile=target/runtime-classpath.txt'
if ($LASTEXITCODE -ne 0) { throw 'Java build failed' }
```

For a Node installation outside `PATH`, place its directory first on this session's `PATH` before the setup block. The block selects its accompanying npm, and the run below passes the selected executable explicitly. Keep `src/`, `worker/`, `scripts/` and `tools/package-storage.ps1` together. Regenerate `target/runtime-classpath.txt` after moving the checkout or Maven cache. A plain `java -jar` invocation is not provided.

## Quickstart

Continue in the setup session. This uses the shipped three-file example. Run these steps for each source snapshot you analyze. Choose a **new** `$RunName` on every run, such as `hello-02`; existing requests or results are not overwritten. `$Source` and `$Config` select the input. `$Run` contains the request and result, and `$Scratch` holds temporary working files.

```powershell
$RunName = 'hello-01'
$Source = Join-Path $Parser 'examples\hello-modules'
$Config = Join-Path $Parser 'configs\project.example.json'
$Run = Join-Path (Join-Path $Parser 'output') $RunName
$Scratch = Join-Path (Join-Path $Parser 'jobs') $RunName
New-Item -ItemType Directory -Path $Run, $Scratch -ErrorAction Stop | Out-Null
$Launcher = Join-Path $Parser 'scripts\run-bounded.ps1'
$Request = Join-Path $Run 'request.json'
$Output = Join-Path $Run 'result'
$Common = @('-NoProfile', '-File', $Launcher, '-Project', $Parser, '-WorkingDirectory', $Scratch, '-ScratchDirectory', $Scratch)

pwsh @Common -Prepare -InputManifest $Config -SourceRoot $Source -Output $Request
if ($LASTEXITCODE -ne 0) { throw 'Preparation failed' }
pwsh @Common -InputManifest $Request -Package -Output $Output -NodeExecutable $Node
if ($LASTEXITCODE -ne 0) { throw 'Analysis failed' }
pwsh @Common -InputManifest $Request -Package -PackageAction verify-package -Output $Output
if ($LASTEXITCODE -ne 0) { throw 'Package verification failed' }
```

Preparation prints `PROJECT_REQUEST_PREPARED`. Final readback must report **`PUBLISHED_VERIFIED`**. This means the local package and receipt passed validation; it does not upload or publish anything to a service.

The example can still report **`DEGRADED`**: an explicit record of incomplete analysis, not a failed integrity check. In particular, `package.json` is acquired as configuration and is not parsed as JavaScript. Inspect diagnostics and coverage before drawing conclusions.

## Running on your own project

Use the same setup and three run commands. Change the input selections and run name as follows:

1. Set `$Source` to your actual source directory, for example `'C:\work\My JavaScript project'`. It need not be a Git repository.
2. Set `$RunName` to a new name, for example `'my-project-01'`. In the quickstart block, replace the `$Source` and `$RunName` assignments and omit its `$Config` assignment. Run the remaining path/directory setup through `$Common`.
3. Before the prepare command, copy the shipped configuration into the new run directory:

```powershell
$Config = Join-Path $Run 'configuration.json'
Copy-Item -LiteralPath (Join-Path $Parser 'configs\project.example.json') -Destination $Config -ErrorAction Stop
```

Edit that copied JSON before continuing. Change `repository_key` from `bounded-collection:my-project` to a distinct name with the same prefix, and set `revision` to your local snapshot label. Neither value needs to name a Git commit. `roots: ["."]` selects the whole source directory. The sample profile uses `SERVER` / `PRODUCTION`; choose other roots, realms and purposes using the [configuration reference](docs/USAGE.md#configuration-reference).

Then run the same prepare, analysis and verify commands from the quickstart. Preparation generates the source hash; do not write it by hand. Keep source files unchanged until analysis finishes. If they change, prepare a new request with a new run name.

Keep configuration, request, output and scratch **outside the selected source roots**. Output must remain below the parser checkout on local NTFS. Relative command paths use the caller's PowerShell location; paths inside configuration use the selected source root. Exclusions affect semantic analysis and do not redact acquired source bytes. See [source selection and paths](docs/USAGE.md#own-project-preparation). Do not run the target application's npm scripts, build, server, tests or configuration loaders.

## Understanding and validating output

For the quickstart, results are under `output\hello-01\result\`:

| Path relative to `$Output` | Purpose |
|---|---|
| `package\package-index.json` | Lists the eight artifact roles, paths, byte lengths and hashes |
| `package\semantic\bundle.json` | Canonical native result: source, declarations, relationships and evidence |
| `publication-receipt.json` | Binds the completed package to its published local files |

Listing the small index is cheap. It does not validate the package:

```powershell
$Index = Get-Content -Raw -LiteralPath (Join-Path $Output 'package\package-index.json') | ConvertFrom-Json
$Index.artifacts | Select-Object role, path, byte_length
```

For the small example, load the bundle and inspect source-derived facts:

```powershell
$BundlePath = Join-Path $Output 'package\semantic\bundle.json'
if ((Get-Item -LiteralPath $BundlePath).Length -gt 10MB) { throw 'Use a streaming inspector for larger bundles' }
$Bundle = Get-Content -Raw -LiteralPath $BundlePath | ConvertFrom-Json -Depth 100
$Bundle.source_files | Select-Object id, path, parse_status, original_byte_length | Format-List
$Bundle.entities | Where-Object { $_.kind -eq 'EXECUTABLE' -and $_.name -eq 'greet' } | Select-Object name, owner_id, span | ConvertTo-Json -Depth 4
$Bundle.extensions.payload.module_occurrences | Where-Object { $_.specifier_value.text -eq './greeting.js' } | Select-Object kind, specifier_value, module_resolution | ConvertTo-Json -Depth 6
```

Expect `greeting.js`, `main.js` and `package.json`; an executable named `greet` with original byte span `[7,59)`; and the `./greeting.js` import resolved locally to the `greeting.js` file ID. The span starts at byte 7 and ends just before byte 59 in the shipped source.

`verify-package` reads and validates the complete package, its projections and receipt. It can be expensive on large artifacts. [Output interpretation](docs/USAGE.md#native-output-and-inspection) explains overlapping projections, native IDs, owners, spans and uncertainty. [Advanced estimate](docs/USAGE.md#advanced-developer-operation-estimate) also traverses bundle data; it is not a metadata listing. Ordinary output contains acquired source bytes, text, comments and paths. It is not anonymized.

## Development and limitations

Development tests are separate from the everyday quickstart. From the built module directory, the focused preparation and identity checks are:

```powershell
mvn '-Dtest=ProjectPrepareTest,CoreTest' test
if ($LASTEXITCODE -ne 0) { throw 'Focused tests failed' }
```

See [DEVELOPMENT](docs/DEVELOPMENT.md#focused-tests) for Node selection, affected controls and the complete public suite. Serialize build, test and analysis operations that share the same checkout.

Resource caps can reject large inputs; review the cause and [supported resource settings](docs/USAGE.md#resource-controls-and-run-records). Recovery requires matching source, configuration, producer and runtime bindings. An intermediate snapshot is not a verified package. Small Windows examples do not establish large-project performance, complete language coverage or scientific qualification. Downstream metrics and evaluation are separate from this parser.

## License

Project-owned parser material is licensed under the [Apache License 2.0](LICENSE) (`Apache-2.0`), as selected by the owner. Third-party components and copied fixtures retain their own terms; see [THIRD_PARTY_NOTICES_EN.md](THIRD_PARTY_NOTICES_EN.md) for scope and donor attribution. This project is not affiliated with the Apache Software Foundation.

Further details: [User guide](docs/USAGE.md) and [developer guide](docs/DEVELOPMENT.md).
