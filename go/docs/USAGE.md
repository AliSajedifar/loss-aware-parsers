# GoParser usage and configuration

Start with the [README quickstart](../README.md#quickstart). It uses the generic `scripts/run_project.py` route and the source in `tests/fixtures/positive`. The fixture runner is a focused development tool; use the generic runner for your own project.

## Runtimes and roots

The recommended route runs PowerShell, Python, Java/Javac and Maven on Windows, and Bash, Python 3 and Go in an existing WSL Linux/amd64 distribution. Windows Java uses a semicolon classpath; Linux Java uses a colon. `verified_java.py` constructs it with `os.pathsep`; do not paste a classpath across systems. Windows executables are not assumed available inside Linux.

Obtain Python from [Python.org](https://www.python.org/downloads/), a **JDK 21** from [Temurin's official installation sources](https://adoptium.net/installation/), and Maven from [Apache's installation page](https://maven.apache.org/install.html). Select Java 21 explicitly, not an installer's current default release. The exact Go Linux/amd64 SDK comes from [Go's official releases](https://go.dev/dl/). `setup-go.ps1` reads official release metadata over HTTPS and checks the archive's published SHA-256 and size before extraction. It refuses to overwrite an SDK without a valid installed-binary receipt. Runtime installation can require separate permissions; none is performed implicitly during analysis.

Go **1.27.1** and unmodified `golang.org/x/tools v0.50.0` are enforced in `extract.Run`; Linux/amd64 is enforced too. `go.mod` pins `x/mod v0.41.0` and `x/sync v0.23.0`. Java compilation targets release 21, and the wrapper checks Java/Javac major 21. Patch compatibility beyond the tested 21.0.12 is not separately established. Python has no repository version gate; tested versions are Windows 3.13.11 and WSL 3.12.3, not an asserted minimum. Maven 3.9.12 was exercised for dependency acquisition; a broader range has not been tested.

Keep these roots distinct:

| Root | Meaning |
|---|---|
| Parser checkout | This README, `scripts`, `extractor`, `assembler`; discovered from each script's location |
| Parser Go module | `extractor/`; extractor build dependencies, unrelated to target dependencies |
| Parser Java component | `assembler/`; retained Java source and `pom.xml` |
| Target repository | Complete inventory root; contains the selected module; **not the parser checkout** |
| Target Go module | Directory containing the selected `go.mod`; may be `backend/` within a larger repository |
| SDK and caches | External toolchain, Go module/build caches, Java JAR directory and Maven repository |
| New output | A separate tree for one attempt, never within the target repository |

The extractor inventories **all** files under the target repository except directories named `.git`. A repository root containing SDKs, outputs, dependencies, large binaries or a runtime disk will inventory those too. The runner rejects an inventory containing the parser checkout and rejects overlapping repository/output trees; it is not a general filesystem exclusion engine. Choose a narrowly appropriate source repository and keep runtime/cache/output storage outside it.

## Preparation and build

Follow the PowerShell environment selection and online commands in [README quickstart](../README.md#quickstart). `$Parser` is an absolute Windows checkout path; `$LinuxParser` is its `wslpath -a` conversion in the selected distribution. `$Wsl` records the distribution, an optional account, and `--exec`; `$WslOptions` holds the corresponding Python runner options. `$GoEnv` supplies the selected Linux SDK/caches for preparation, and `$Runtime` forwards the same choices to analysis. `$Storage` is an external Windows cache/output directory. Direct execution preserves argument boundaries and Windows backslashes without the default Linux shell interpreting them. Every WSL command in that session uses this same selection. Do not use a Windows drive path as a Linux module/cache path.

`setup-go.ps1 -Distribution NAME [-WslUser NAME]` installs/validates a checkout-local SDK under `.tools/go1.27.1/go`. Distribution is mandatory; omitted user means that distribution's default account. Existing unrelated SDKs and disks are not altered. To reuse another installed SDK, use `GOPARSER_GOROOT` during Bash preparation and `--go-root` during runner execution, as below.

### Parser dependencies

The README Maven command resolves the BOM and runtime dependency graph from `assembler/pom.xml` into `$Storage/java`, selected through `GOPARSER_JAVA_DEPS`. Without that override, the Java helper looks in the parser module's `.deps/java`. Required names are `jackson-core-2.22.0.jar`, `jackson-databind-2.22.0.jar` and `jackson-annotations-2.22.jar`. The BOM version is 2.22.0; annotations deliberately has a different version spelling. Do not rename arbitrary JARs to satisfy these filenames.

Maven is an acquisition tool here. `verified_java.py build` compiles all retained production Java source with Javac, hashes source/JAR inputs, and checks actual class bytes before reuse. It does not need `assembler/target/classes`, the original Java donor, historical ZIPs or preexisting receipts. Current production source needs no external classpath resources beyond the pinned JARs. `mvn test` does not run `CoreSelfTest`; the manifest main class does not make `java -jar` a complete dependency-inclusive runtime.

`prepare-go.sh` without arguments prepares the parser's own Go module. It runs `go list -deps -mod=readonly -buildvcs=false ./...` with the official Go proxy and checksum database enabled. It prepares the active build graph, not every platform/test dependency. Missing committed sums are errors to resolve in dependency maintenance. No `go mod tidy`, module upgrade or broad test suite is part of setup.

### Target dependencies

Run `prepare-go.sh MODULE_ROOT 0` for a non-cgo target or `prepare-go.sh MODULE_ROOT 1` for its required cgo context. `MODULE_ROOT` is a Linux path; the second argument defaults to `0`. This prepares the target's graph separately from the extractor graph. Keep the target's manifests/checksums, required `go:embed` assets and permitted replacement modules present. Setup does not generate missing application assets, invoke `go generate`, or start an application/database.

Preparation is online. Analysis is offline: the launcher and Go context disable proxy/checksum-server access, lock the toolchain locally, disable workspaces, and load with `-mod=readonly -buildvcs=false`. Checksum-server disabling is internal to this offline stage; **do not disable checksum protections for acquisition**. An absent dependency must be prepared explicitly; analysis does not retry online or substitute a toolchain.

## Source intake and provenance

The generic runner requires `--repository` and `--revision`. Both are caller declarations. It does not run Git or assert that a label is a commit, clean tree, or remote identity. A non-Git directory and a dirty working copy are supported; use honest labels such as `local:inventory-service` and `working-copy-2026-11-08`. When using an actual commit as the revision, verify the target's Git state yourself and disclose dirty changes. Never use a source digest as a historical commit SHA.

The extractor binds inventoried repository paths, bytes, modes, module metadata, toolchain, dependencies and configuration in `input.json`, and rechecks repository inventory at the end of extraction. This distinguishes changed source even with the same caller label. It does not attest the caller's repository/revision claims or discover repository history. Absolute cache/output locations and timings are not scientific identity ingredients.

For a module under `backend/`, pass the enclosing repository using `--repository-root` and the actual `backend` path as the positional module root. Native source paths remain repository-relative (`backend/dispatch.go`, for example), and `input.module.root` is `backend`. With no `--repository-root`, the module itself is inventoried and `input.module.root` is `.`. Directory links are resolved for containment; arbitrary symlinked source arrangements are not promised.

### Scope actually implemented

| Input feature | Current behavior |
|---|---|
| Packages | Fixed `./...` relative to the selected module; no package selector CLI; nested modules are not automatically selected |
| Tests | `Tests=false`; `_test.go` remains inventory evidence, marked `EXCLUDED_TEST`; active ordinary `.go` test helpers can still be loaded |
| Generated files | Active loader-required generated source is analyzed; standard generated headers set origin, not exclusion |
| Tools/maintenance/examples | Active source remains analyzed; roles can describe it but do not alter package selection |
| Tags/platform | Fixed Linux/amd64, empty extra tags, `GOAMD64=v1`, no experiments; caller `GOFLAGS` cannot add tags |
| cgo | Default false; explicit `--cgo` preserves a true context and binds the existing compiler; no fallback if missing |
| Vendor | No vendor execution mode: forced `-mod=readonly`; vendor files can be inventoried but are not a promised semantic selection |
| Workspace | `GOWORK=off`; no multi-module workspace CLI |
| Local replacement | Discovered replacement directories must be inside the supplied repository root and are fingerprinted; dependency bodies are boundary evidence, not emitted local declarations |
| Outside-root/version replacements | `discoverOrigins` applies the same under-root requirement to replacements; arrangements resolving into an external module cache can fail. No automatic staging or rewrite |
| Assets | Keep loader-required assets present, including generated/embed inputs; no generation step is inferred |
| Strict source allowlist | Not part of `run_project.py`. Role overrides and `./...` are not an admission boundary |

## Configuration reference

There is no general project configuration file or implicit subject-profile lookup. CLI arguments control the generic runner; role JSON is the existing extractor format. Paths supplied to the runner resolve against the **caller working directory**, before it changes working directory for stages. Parser resources resolve from the script's checkout.

### Project runner

| Item | Required/default; allowed values | Effect and example |
|---|---|---|
| `module_root` | Required path to directory containing `go.mod` | Analysis scope; `./service/backend` |
| `output` | Required **new** path, separate from repository | Operational output only; `./new-analysis` |
| `--repository-root` | Optional, module root by default | Inventory/identity affecting; `./service` |
| `--repository` | Required nonempty identity string | Caller-declared identity; `local:inventory-service` |
| `--revision` | Required nonempty label | Caller-declared revision, identity affecting; `snapshot-01` |
| `--roles` | Optional existing JSON path, no overrides by default | File contents affect context identity; `./service-roles.json` |
| `--cgo` | Optional switch, false by default | Analysis/identity affecting; pair with target preparation `1` |
| `--distribution` | Required on Windows, omitted on Linux | Operational WSL selection; an actual name from `wsl --list --verbose` |
| `--wsl-user` | Optional; WSL distribution default when omitted | Operational account selection; requires `--distribution`; use your installed account |
| `--go-root` | Optional absolute **Linux** path | Overrides `GOPARSER_GOROOT`; `/opt/go1.27.1/go`; SDK bytes affect context |
| `--go-mod-cache` | Optional absolute Linux path | Overrides `GOMODCACHE`; `/home/me/goparser-cache/modules`; path operational, dependency bytes bound |
| `--go-build-cache` | Optional absolute Linux path | Overrides `GOCACHE`; `/home/me/goparser-cache/build`; operational |
| `--timeout` | Positive integer seconds, `1800` per extraction/assembly stage | Operational deadline, not total invocation deadline; `600` |
| `--java-heap` | Positive integer plus lowercase `m` or `g`, `2g` | Maximum heap, not measured peak memory; `512m` |

The stage deadline does not cover initial path conversion or verified Java build selection. Existing owned-process supervision terminates the owned stage on timeout; a WSL outer wait allows 15 extra seconds for teardown. Build and runtime failures retain logs; use a new destination when retrying.

### Runtime and cache controls

`go-env.sh` selects the SDK in this order: `GOPARSER_GOROOT`, then an existing `GOROOT`, then checkout `.tools/go1.27.1/go` when present, otherwise `go` on Linux PATH. An explicit SDK's `bin` is prepended to PATH. A wrong version fails instead of falling back. Use absolute paths for SDK/cache settings.

| Environment | Default and precedence | Effect |
|---|---|---|
| `GOPATH` | Existing nonempty value, otherwise `CHECKOUT/.deps/go` | Operational workspace/cache base |
| `GOMODCACHE` | Existing nonempty value, otherwise `$GOPATH/pkg/mod`; runner `--go-mod-cache` wins | Dependency location; loaded bytes are bound |
| `GOCACHE` | Existing nonempty value, otherwise `CHECKOUT/.deps/go-build`; runner override wins | Compilation cache |
| `GOPARSER_JAVA_DEPS` | `CHECKOUT/.deps/java`; explicit value resolves from the host caller's working directory | JAR location on the Java/Python side; filenames and bytes checked |
| `PATH`, `JAVA_HOME` | Host-installed JDK/Maven selection; `java`/`javac` resolved on PATH | Actual Javac version bound; Java 21 checked; Maven may use JAVA_HOME |
| `CC`, `CGO_CFLAGS`, `CGO_CPPFLAGS`, `CGO_CXXFLAGS`, `CGO_LDFLAGS`, `PKG_CONFIG` | Go toolchain defaults/environment | Relevant only with cgo; compiler binding records effective settings. `CC=gcc` is a single executable, not a composite command |
| `GOTOOLCHAIN`, `GOWORK`, `GOENV` | Launcher forces `local`, `off`, `off` | No automatic toolchain/workspace/user Go config substitution |
| `GOOS`, `GOARCH`, `CGO_ENABLED` | Launcher forces `linux`, `amd64`, `0`; explicit extraction cgo flag controls target loading | Analysis context; changing host environment does not select a new target |
| `GOFLAGS`, `GOEXPERIMENT`, `GODEBUG`, `GOAMD64`, `GOPACKAGESDRIVER` | Launcher forces empty, empty, empty, `v1`, `off` | Fixed controlled load context |
| `GOPROXY`, `GOSUMDB` | Preparation forces `https://proxy.golang.org`, `sum.golang.org`; extraction forces `off`, `off` | Explicit online acquisition versus offline analysis |

PowerShell environment variables are not assumed to propagate to WSL. The README uses `wsl @Wsl env @GoEnv` for preparation and `@Runtime` for analysis so the same explicit SDK/module/build-cache paths reach Linux. Keep the configured PowerShell session open:

```powershell
wsl @Wsl env @GoEnv bash "$LinuxParser/scripts/prepare-go.sh"
if ($LASTEXITCODE -ne 0) { throw 'Go dependency preparation failed' }
```

Use the same `@GoEnv` when preparing a target module. If changing storage or SDK locations, update the initial configuration block before deriving `$GoEnv` and `$Runtime`. Keep caches outside the target repository. The runner records explicit overrides and converted paths in `execution.json`; effective scientific inputs are in `facts/input.json`, copied verbatim to native output.

### Role JSON

Optional example, for a repository that contains `tools/`:

```json
[
  {"path":"tools","role":"TOOL","reason":"Developer maintenance commands kept in the source inventory."}
]
```

Use `--roles ./roles.json`. Entries are `{path,role,reason}`; unknown fields, trailing content, duplicate paths, blank reasons, absolute/noncanonical paths, `..`, backslashes and colons reject. Paths use `/`, are relative to the **repository**, and match either the exact path or its descendants. Longest path match wins. Input entries are sorted by path; order does not create another precedence layer. There is no glob syntax or existence check for a role path.

Allowed roles: `PRODUCTION`, `TEST`, `TOOL`, `EXAMPLE`, `MAINTENANCE`, `TEMPLATE`, `ASSET`, `CONFIG`, `UNKNOWN`. Defaults are `PRODUCTION` for `.go`, `TEST` for `_test.go`, and `CONFIG` for other files, subject to override. Generated origin is independent of role. A `TEMPLATE` or `TEST` role does not prevent semantic loading of active source.

[The reusable role example](../configs/roles.example.json) uses this format. Copy it outside the parser module and adapt paths to your repository. No subject profiles or scientific-output selectors are required.

### Low-level interfaces

`extract.sh MODULE_ROOT NEW_FACTS_DIRECTORY EXTRACTOR_SOURCE_SHA256 [CONTEXT_FLAGS...]` remains supported. Module/output and path-valued `-repository-root` / `-roles` flags (including `=value`) resolve from the caller directory. It then changes to the parser's Go module. `--help` works before toolchain setup. These actual extractor flags are defined in `extractor/cmd/go-extract/main.go`:

| Go flag | Default / meaning |
|---|---|
| `-root` | Empty, required module root |
| `-repository-root` | Empty means module root; repository inventory root |
| `-repository` | Empty, required declared repository identity |
| `-revision` | Empty, required declared revision |
| `-producer` | Empty, required 64-character source digest; use `production_sha256`, not a Git SHA |
| `-out` | Empty, required new facts directory outside repository |
| `-cgo` | `false`; Go boolean flag, e.g. `-cgo=true` |
| `-roles` | Empty means no overrides; role JSON path |

Direct Go CLI relative paths resolve from its process working directory. The shell supplies `-root`, `-out`, `-producer`; do not duplicate those in context flags. No other semantic options are exposed. The CLI checks required arguments and delegates to `extract.Run`; production producer binding is computed by orchestration, not independently re-derived inside the Go binary.

Run the Python examples below from the parser module directory, using `$Run` from the README. These are separate low-level operations; assembly/report destinations must be new.

```powershell
python scripts/verified_java.py build
python scripts/verified_java.py test
python scripts/verified_java.py assemble "$Run/facts" "$Run/reassembled-native"
python scripts/verified_java.py validate "$Run/native"
python scripts/verified_java.py validate-file "$Run/native/input.json" "$Run/native/native.json" "$Run/new-validation.json"
```

The PowerShell helper supports `build`, `test`, `assemble` and `validate` (default: `test`):

```powershell
& "$Parser/scripts/java.ps1" -Action build
& "$Parser/scripts/java.ps1" -Action test
& "$Parser/scripts/java.ps1" -Action assemble -Facts "$Run/facts" -Output "$Run/reassembled-powershell-native"
& "$Parser/scripts/java.ps1" -Action validate -Output "$Run/native"
Get-Help "$Parser/scripts/java.ps1" -Detailed
```

`$Parser` is the Go parser module directory, including when it is `go/` below a shared repository. The helper can be called from any filesystem location: `-Facts`, `-Output` and a relative `GOPARSER_JAVA_DEPS` resolve from that caller location. Quote paths containing spaces, `@` or literal brackets. Assembly requires a **new, nonexistent** output destination; do not precreate it. Absolute and parent-relative paths are accepted. The helper uses the caller's `python` command, preserves the caller's location/environment and returns the Python helper's exit status. Build/test need no Facts/Output. `validate-file` is available through Python only.

Java argument paths resolve against the caller directory. The wrapper adds the verified Java source digest for assembly and constructs the classpath. `validate-file` validates the native document, not the four-file envelope. Use new report/output paths. Build/test or low-level Java failures return nonzero; invalid CLI syntax is 2. Successful low-level extraction, assembly and bundle validation return 0 even when semantic status is PARTIAL. Only the generic orchestration applies the 0/3/124 semantic/timeout policy; the fixture runner uses its independent oracle success policy.

## Native output and status

Extraction writes `input.json`, `facts.ndjson`, `complete.json`, `telemetry.json`. Facts transport is UTF-8 NDJSON, one `{family,key,data}` record per line with final LF. Completion binds exact input/facts bytes, counts and producer status. Telemetry and stderr timings are operational, outside scientific identities.

Final native output has four contract members: `input.json`, `native.json`, `validation.json`, `complete.json`. The native document uses `go-native-v1`, `go-id-v1`, an `analysis` object and a `records` array. Assembly computes final IDs, resolves local references, validates the **serialized candidate bytes**, then publishes completion. Bundle validation reopens bytes and recomputes bindings; a saved VALID receipt is not trusted on its own. Failed attempts may retain candidates/logs without valid completion.

The six families are package, file, declaration, occurrence, relation and diagnostic. Local references are `{scope:"LOCAL",id:...}` and join records by ID. Boundary refs represent `EXTERNAL`, `OUT_OF_SCOPE`, `PREDECLARED` or `UNRESOLVED` evidence; do not invent local declarations for them. Exact and limited boundary locators preserve their distinctions.

IDs are deterministic for the same input context and key ingredients, not permanent symbols across revisions. Keys include context, source anchors, discriminator and source-defined slot. Original-source spans are half-open **UTF-8 byte** offsets `[start,end)`, not line/column or Unicode-character offsets. Decode `content_base64`, then slice bytes; display names/signatures are not replacements for source bytes. Package/type/executable/initializer ownership follows actual Go source; it does not manufacture Java-style class owners.

Known interface declaration binding can coexist with UNKNOWN runtime dispatch. No points-to/reflection target recovery is implied. Missing required static evidence instead retains diagnostic-bearing PARTIAL records. Read diagnostics and file inventories, not merely return codes or relation counts. See the [native contract](design/CONSUMER_CONTRACT_AND_METHOD_EN.md) and current `Assembler.java` / `Validator.java` for field/validation rules. The design document mentions workspace/vendor possibilities that the current CLI does not expose; its historical unexecuted examples are not verification receipts.

Transport COMPLETE, VALID structure, and semantic COMPLETE are separate. The latter is bounded to the selected context and defined static facts, not universal Go conformance, runtime completeness, downstream method support or cross-parser equivalence. Future incompatible public-contract changes require deliberate version/compatibility handling, not relabeling existing bundles.

## Troubleshooting

| Symptom | Remedy |
|---|---|
| Wrong/missing Go | Install exact Linux/amd64 1.27.1; check selected WSL account and `--go-root`. Wrong versions fail; no fallback |
| Missing Python/JDK | Verify Windows `python`, `java`, `javac` and WSL `python3`; install the documented runtimes, select their PATH entries |
| Missing pinned JARs | Run the POM-based Maven acquisition command; check `GOPARSER_JAVA_DEPS` on the Windows/Java side |
| Missing sums/cache or module lookup disabled | Prepare parser and target separately with the same cache paths/context; commit/fix target dependency metadata through its normal maintenance process |
| WSL distro/user/path failure | Inspect `wsl --list --verbose`, test `wsl -d ... -u ... -- id`, convert with that selection's `wslpath -a`; use an existing working distribution. Do not infer all WSL is broken from a missing historical disk |
| `CGO_COMPILER_UNAVAILABLE` | Install/select the target's Linux/amd64 compiler/development dependencies; `CC` must be one executable. Keep cgo enabled when required |
| Invalid roles/module | Check canonical repository-relative role paths and exact fields; module directory must contain `go.mod` and be within the repository |
| Output conflict | Choose a new separate destination; no overwrite/resume/merge behavior |
| VALID/PARTIAL / exit 3 | Read `native.json` diagnostic records, `facts/telemetry.json` and `extract.log`; repair the real source/dependency issue or record the unsupported boundary |
| Direct cgo source mapping / outside replacement | Current bounded limitation; keep evidence and report unsupported input, rather than dropping source or weakening validation |
| Timeout/heap exhaustion | Inspect retained stage logs; choose a justified `--timeout` or `--java-heap`. Heap cap is not peak memory. Java build selection has no stage timeout |
| Permission failure in Python temporary tests | Select a writable task directory through `TEMP`/`TMP`; this does not change the parser's semantics |

## All-Linux alternative (not end-to-end verified)

With Linux Python, JDK 21, Bash and the exact Go SDK installed, omit WSL options. Use `python3` for the wrappers, run `bash scripts/prepare-go.sh`, and acquire JARs with Maven into the same `.deps/java` layout. The runner uses native paths and the host classpath separator. This route follows the implementation but has not been verified end to end with Linux Java orchestration; the tested recommendation is the Windows/WSL split above.

## Tested scope

The Windows/WSL route has been exercised with the shipped tiny example, an independent non-Git module inside a repository, and valid PARTIAL output. PowerShell Java paths have been checked on Windows PowerShell 5.1 and PowerShell 7.6.9, including caller-relative paths, new destinations and literal brackets. Fresh runtime installation, all-Linux Java orchestration, macOS/native-Windows extraction and broader toolchain/Python compatibility are not established. Preparing downloaded dependencies is distinct from installing runtimes.

## Licensing and attribution

The project-controlled implementation, scripts, tests, fixtures/examples and documentation are licensed under **Apache-2.0**, with the complete official English text and its explanatory appendix in [LICENSE](../LICENSE). The owner's authorization includes all eight retained Java donor originals and adaptations listed in [donor-sources.json](donor-sources.json). This includes the original material as well as the GoParser modifications; no separate donor checkout is needed to build.

The attribution manifest retains each historical path, revision, original SHA-256 and modification description. Six donor files retain their original bytes. `IdentityKind.java` uses Go native identity prefixes; `CanonicalJsonWriter.java` separates small-value/validation buffers from bulk-file buffers while preserving canonical encoding. Those two files carry explicit modification notices. The original hashes remain provenance, not hashes of the adapted files. Existing notices are preserved; no copyright holder or year has been inferred.

The source package does not bundle SDKs, JARs or module caches. Downloaded dependencies remain under their own terms: the selected Jackson JARs include their upstream license/notice files, including notices for incorporated components, and the selected `golang.org/x` modules include their BSD license files. Keep the notices supplied with any dependencies you redistribute. The project Apache-2.0 decision does not replace them.
