# Mono2Micro Java Parser

## What this parser does

Analyzes Java source with Eclipse JDT and publishes a validated native representation of declarations, owners, source occurrences, declared calls and references. Maven builds the Java modules; small Python scripts prepare and launch the existing Java analyzer. The recommended route stops at `VALIDATED_ANALYSIS_PACKAGE`.

## Supported input and output

The onboarding route accepts a **clean Git checkout of one Maven project using source release 17 or 21**, a root `pom.xml`, explicit source roots and available compile dependencies. It produces a create-once analysis directory containing `analysis-package.json`, `run-1/canonical-bundle.json`, a second repetition, validation evidence, native sidecars and `SHA256SUMS`. Java extensions are embedded in the canonical bundle.

The JDT adapter declares source levels 8–21; this is not a claim of complete Java semantics or qualification of every source/build profile. The example uses release 21; the same tiny preparation/analysis/native-readback route also passes with release 17 on the JDK 21 analyzer host. Older API views use the actual selected `ct.sym` signatures through the [maintained JDT compatibility integration](frontends/frontend-jdt/jdt-standalone/README.md). Prepared Gradle and mixed-build inputs have separate contracts; they are not a source-directory quickstart. See the [user guide](docs/real-project-analysis.md).

## Requirements and supported environments

- A JDK 21 installation, including `lib/ct.sym`, for the analyzer. The reactor selects a `[21,22)` compiler toolchain and enforces a Maven-host Java version of at least 21.
- Maven 3.9.x: the reactor enforces `[3.9.0,4.0.0)`. The included wrapper pins 3.9.12. For subject metadata, retain the original binary ZIP matching the explicitly selected Maven installation.
- Python 3.11 or later (`hashlib.file_digest`); standard library only. No pip packages or Conda environment are required.
- Git on PATH, including working `git submodule status`, for clean subject identity.
- Writable temporary, preparation and output-parent directories. Public Maven dependencies must be reachable during initial setup, or already cached for an explicitly offline run.

Windows 11/PowerShell is the exercised route. The 8 November 2026 installation audit successfully downloaded fresh dependencies and exercised the wrapper; later builds can reuse that cache. Tested versions and environmental restrictions are recorded in the user guide. Other operating systems have not been verified by this onboarding check.

## Installation and build

Obtain a source checkout. No public clone URL or binary release is assumed here. Open PowerShell and select the Java module directory inside that checkout and your installed tools:

```powershell
$ProjectRoot = (Resolve-Path (Read-Host 'Java module directory (github-parsers/java)')).Path
Set-Location -LiteralPath $ProjectRoot
$Work = Join-Path $ProjectRoot 'target/onboarding'
$Java = (Get-Command java.exe).Source
$JavaHome = Split-Path (Split-Path $Java -Parent) -Parent
$Maven = (Get-Command mvn.cmd).Source
$MetadataMaven = $Maven
# Enter the original binary ZIP matching MetadataMaven, not a repacked installation.
$MavenZip = (Resolve-Path (Read-Host 'Matching Maven binary ZIP path')).Path
$BuildRepository = Join-Path $Work 'build-maven-repository'
$Repository = Join-Path $Work 'metadata-maven-repository'
$Temporary = Join-Path $Work 'tmp'
New-Item -ItemType Directory -Force -Path $Work,$BuildRepository,$Repository,$Temporary | Out-Null
$env:JAVA_HOME = $JavaHome
$env:TEMP = $env:TMP = $env:TMPDIR = $Temporary
& $Maven -B -pl parser-real-project-analyzer -am -DskipTests "-Dmaven.repo.local=$BuildRepository" "-Djava.io.tmpdir=$Temporary" package
if ($LASTEXITCODE -ne 0) { throw 'Parser build failed' }
```

`package` compiles the required upstream modules, copies runtime dependencies into `parser-real-project-analyzer/target/lib/`, packages schemas/catalogs and creates the thin analyzer JAR. `-DskipTests` skips execution, not test compilation. No `install`, old installed project SNAPSHOTs, historical runtime or sibling research repository is needed. Use separate build and subject-metadata repositories so metadata bindings stay stable. The [setup notes](docs/real-project-analysis.md#setup-and-tool-selection) explain offline cache reuse and wrapper selection.

## Quickstart

Continue in the same PowerShell session. Make a disposable copy of the small example and give that copy its own Git snapshot. These commands initialize and commit **only the new example directory**; do not use them in an existing user repository.

```powershell
$Subject = Join-Path $Work 'minimal subject'
if (Test-Path -LiteralPath $Subject) { throw 'Choose a new example directory' }
Copy-Item -LiteralPath "$ProjectRoot/examples/minimal-java" -Destination $Subject -Recurse
git -C "$Subject" init -q
git -C "$Subject" -c core.autocrlf=false add -- pom.xml src
git -C "$Subject" -c user.name='Parser example' -c user.email='example@invalid' -c commit.gpgsign=false commit -q -m 'Disposable source example'
if ($LASTEXITCODE -ne 0) { throw 'Example snapshot failed' }
$Revision = git -C "$Subject" rev-parse HEAD
$Prepared = Join-Path $Work 'minimal prepared'
$Output = Join-Path $Work 'minimal output'
python -B scripts/prepare_analysis.py --java "$Java" --subject-java-home "$JavaHome" --maven "$MetadataMaven" --maven-distribution "$MavenZip" --maven-repository "$Repository" --repository "$Subject" --repository-key 'example/minimal-java' --commit "$Revision" --prepare-dir "$Prepared" --output "$Output" --temporary-directory "$Temporary" --witness configs/examples/minimal-java-witness.json
if ($LASTEXITCODE -ne 0) { throw 'Preparation failed' }
python -B scripts/run_validated_analysis.py "$Prepared/launch.json" "$Work/minimal receipt.json"
if ($LASTEXITCODE -ne 0) { throw 'Analysis failed; inspect receipt and logs' }
python -B scripts/validate_analysis.py "$Prepared/launch.json"
if ($LASTEXITCODE -ne 0) { throw 'Native readback failed' }
```

Preparation evaluates Maven metadata and resolves dependencies; it does not compile or run the subject. Analysis replays metadata offline and performs **two** serial fresh-JVM repetitions. Success means the receipt says `PASS_SEMANTIC_CHECKPOINT_AND_WITNESS`, the package descriptor says `PASS`, and readback prints `VALID_NATIVE_PACKAGE`. The source witness is `OrderService.total()` calling `OrderRepository.count()` at `repository.count()`.

The output is `$Output`; inspect it without invoking any downstream tool:

```powershell
$Bundle = Get-Content -Raw -LiteralPath "$Output/run-1/canonical-bundle.json" | ConvertFrom-Json
$Bundle.analysis | Select-Object schema_version,requested_mode,achieved_mode
$Bundle.source_files | Select-Object path,original_hash
$Bundle.invocation_sites | Select-Object exact_source_slice,caller_id,declared_target
$Bundle.diagnostics | Select-Object code,severity,parameters,related_fact_ids
```

## Running on your own project

Follow [own-project preparation](docs/real-project-analysis.md#your-own-project): choose a clean checkout and revision, source roots, Maven/JDK inputs, a five-field cross-file witness and new preparation/output paths. The preparation command derives hashes, writes the existing SubjectAuthority format and emits `launch.json`. You do not hand-author machine-specific pins. A dirty or unversioned directory is not accepted by this route.

## Configuration

See the [configuration tables](docs/real-project-analysis.md#configuration-and-path-rules) for actual defaults, units, path bases and derived values. To change a subject, output path, runtime or semantic input, prepare a new configuration. There is no generic environment/CLI override of sealed authority fields.

## Understanding and validating output

Use `scripts/validate_analysis.py` with the prepared launch config. It calls the native Java package-integrity and bundle schema/semantic readers, then repeats the source witness check. `FULL`, `DEGRADED` and per-file `PARSED_FULL` mean different things; see [native output](docs/real-project-analysis.md#native-output-and-meaning). Validation establishes consistency and coverage accounting, not complete static resolution or runtime behavior.

## Development and testing

Use the [developer guide](docs/DEVELOPMENT.md) for complete strict Java selections, focused tests and a type-parameter extension walkthrough. The selected-release regression classes remain in the complete default selection; the developer guide explains the compatibility boundary and its controls. A build with skipped or ignored tests is not a passing suite. Launcher guard tests:

```powershell
python -B -m unittest discover -s scripts/tests -p 'test_*.py' -v
```

The separate `parser-cli` still has a fixture-backed `demo`; `analyze` is a labeled compatibility alias for that same fixture. Its help never analyzes. Neither command accepts a user project. Its `validate` reads a bundle, whereas the recommended readback also checks package integrity.

## Important limitations

Tiny Maven projects with source/API releases 17 and 21 have passed preparation, analysis and native readback on a JDK 21 host. This closes the earlier release17 `Missing system library` defect for that demonstrated scope; it does not qualify every declared release or build profile. This quickstart does not cover arbitrary multi-module/Gradle preparation, annotation-processor execution, application startup or framework/runtime behavior. Missing external dependencies can prevent metadata preparation; the specialized incomplete-classpath contract is not an automatic fallback. No resolution or mode checks are disabled for onboarding. Fresh engineering outputs do not requalify retained scientific datasets.

## Documentation and license

- [User guide](docs/real-project-analysis.md): setup, preparation, configuration, output and troubleshooting.
- [Developer guide](docs/DEVELOPMENT.md): retained modules, public tests and resource contracts.
- [Native Schema 2.1](parser-schema/src/main/resources/META-INF/mono2micro/schema/2.1/bundle.schema.json), [Java r2](docs/research/java-static-semantics-extension-v1-schema-r2.json) and [Java r3](docs/research/java-static-semantics-extension-v1-schema-r3.json).

The first-party implementation, documentation, tests and synthetic fixtures are licensed under
the [Apache License, Version 2.0](LICENSE) (SPDX: `Apache-2.0`), as selected by the owner.
Keep this module-local license with standalone copies of the Java module.
[Third-party notices](THIRD_PARTY_NOTICES.md) identify the copied fixtures, Maven wrapper
and scoped EPL-2.0 JDT derivative and link their license texts. Those materials retain
their applicable terms; the first-party license does not replace them.
