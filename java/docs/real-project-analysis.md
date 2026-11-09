# Real-project analysis user guide

The [README quickstart](../README.md#installation-and-build) is the complete recommended Windows/PowerShell sequence. Use `prepare_analysis.py`, `run_validated_analysis.py`, then `validate_analysis.py`. They connect the existing Maven intake, SubjectAuthority, JDT analyzer and native readers. Preparation creates an engineering authority; it does not sign or qualify a scientific experiment.

## Setup and tool selection

Build from the `java` module directory, including its shipped scripts and resources. `mvn -B -pl parser-real-project-analyzer -am -DskipTests package` is the smallest complete package selection for this route. Supply the process-local repository and temporary-directory arguments shown in the README. The analyzer POM binds dependency copying to `process-test-classes`; stopping at `compile`, or invoking a dependency goal outside the reactor, does not supply the complete current runtime. `-am` includes the decomposition library because it is a declared dependency, but the recommended checkpoint never executes decomposition.

The root POM enforces Maven `[3.9.0,4.0.0)` and Java `[21,)`, selects compiler JDK `[21,22)`, and compiles with `--release 21`. Use JDK 21 for the host to keep the verified platform view. The wrapper properties pin Maven 3.9.12 and wrapper 3.3.4 (script-only distribution). An installed Maven 3.9.x avoids a wrapper download; `& "$ProjectRoot/mvnw.cmd"` can replace `$Maven` for the Parser build when network/cache access permits. The wrapper download cache is separate from `-Dmaven.repo.local`; use a task-local `MAVEN_USER_HOME` if testing its download. The 8 November 2026 installation audit exercised a fresh wrapper download and Maven 3.9.12 successfully.

Distinguish three Java choices:

| Choice | Meaning |
| --- | --- |
| Analyzer host (`--java`) | JDK running the packaged analyzer, runtime descriptor and platform symbol provider; JDK 21 is the documented route. |
| Metadata host (`--subject-java-home`) | JDK under which Maven evaluates the subject's effective model; may differ if that project's tooling needs it. It does not set the analyzed language level. |
| Source/platform level | Derived from the effective Maven model. The reader considers release, `java.version`, source and compiler-plugin settings in its actual order; see `MavenProjectIntake.effectiveModel`. It enforces 8–21. JDT uses the analyzer host's `ct.sym` for older public API releases, or the running platform for the host release. |

[JdtFrontendDescriptor](../frontends/frontend-jdt/src/main/java/org/mono2micro/parser/frontend/jdt/JdtFrontendDescriptor.java) declares 8–21, not later syntax merely recognized by the library. [JdtPlatformReleaseSymbols](../frontends/frontend-jdt/src/main/java/org/mono2micro/parser/frontend/jdt/JdtPlatformReleaseSymbols.java) implements the platform view. Exact vendor/patch strings in generated authority files bind that run; they are not minimum installation requirements.

Python requires 3.11+ and only its standard library. Git must run native subprocesses, including its submodule helper. No personal Python directory, Oracle publication, external research repository or prebuilt historical analyzer is consumed by the recommended route.

For deliberately cached verification, set `$BuildRepository` to a compatible third-party build cache and `$Repository` to a separate cache containing the pinned metadata plugins and their transitive dependencies; add `-o` to the build and `--offline` to preparation. These cache paths are external prerequisites, not shipped Parser resources. The ordinary user Maven cache may have build dependencies but lack metadata-plugin dependencies. Do not call this a fresh install. Prefer a dedicated repository for real runs: intake hashes all POM/JAR files in the selected repository as resolution evidence. Changes to that repository between preparation and repetitions invalidate the binding. Do not run other builds against it concurrently.

Tool environment settings are process/session-local. Python helpers remove `JAVA_TOOL_OPTIONS`, `JDK_JAVA_OPTIONS` and `_JAVA_OPTIONS` from their Java child environment; set the documented heap/temp options instead. Metadata intake sets its own `JAVA_HOME`, `MAVEN_USER_HOME`, project base, locale, timezone and `MAVEN_OPTS`, including the selected Java temporary directory. It does not edit global PATH, Maven settings or permissions.

## Your own project

Use an existing **clean Git checkout**, with tracked source files and a root `pom.xml`. The onboarding example uses source release **21**. The tiny release17 variant and both tiny release21 examples pass preparation, analysis and native readback on the JDK 21 analyzer host. The earlier standalone `Missing system library` defect is repaired by the [pinned compatibility integration](../frontends/frontend-jdt/jdt-standalone/README.md). Keep a real project's effective source/API level unchanged. Other releases remain declared capabilities, not verified onboarding profiles. The intake verifies the exact full commit, tree, submodule state, materialized tracked bytes and worktree cleanliness. It rejects untracked or modified content. It does not silently initialize or commit your repository.

If you need a disposable snapshot of an already committed project, choose a new destination and clone the chosen revision there. This does not carry uncommitted changes:

```powershell
$Original = (Resolve-Path (Read-Host 'Existing project checkout')).Path
$Revision = git -C "$Original" rev-parse HEAD
$Subject = Join-Path $Work 'my project snapshot'
git clone --no-hardlinks --no-checkout -- "$Original" "$Subject"
if ($LASTEXITCODE -ne 0) { throw 'Snapshot clone failed' }
git -C "$Subject" checkout --detach "$Revision"
if ($LASTEXITCODE -ne 0) { throw 'Snapshot checkout failed' }
git -C "$Subject" status --porcelain
```

Submodules must already be materialized at the selected revisions. Decide separately what to do with dirty user work; the preparation tool will not commit it. The README's copied example is a separate disposable repository, with its own real identity, not the Parser's commit.

Choose a cross-file call present in this input. Write a witness JSON outside the checkout, using the existing launcher's expected-field format. For the supplied example, [minimal-java-witness.json](../configs/examples/minimal-java-witness.json) is complete. For another project replace all five values:

```json
{
  "source_path": "src/main/java/measurement/Meter.java",
  "caller_signature": "read()",
  "target_signature": "adjusted(int)",
  "target_source_path": "src/main/java/measurement/Scale.java",
  "site_source_text": "scale.adjusted(41)"
}
```

Signatures are native executable signatures, including parameter types, not fully qualified caller names. Choose an unambiguous source call whose declared local target should resolve. The witness proves one selected relationship; it does not certify every call. This bounded launcher requires such a witness, so single-file inputs or projects with no local cross-file call need a different explicitly scoped workflow.

With the tool variables from the README, prepare and run your chosen checkout:

```powershell
$Subject = (Resolve-Path (Read-Host 'Clean subject checkout')).Path
$Revision = git -C "$Subject" rev-parse HEAD
$RepositoryKey = Read-Host 'Stable repository identity, for example team/project'
$Witness = (Resolve-Path (Read-Host 'Witness JSON path')).Path
$Prepared = Join-Path $Work 'my project prepared'
$Output = Join-Path $Work 'my project output'
python -B "$ProjectRoot/scripts/prepare_analysis.py" --java "$Java" --subject-java-home "$JavaHome" --maven "$MetadataMaven" --maven-distribution "$MavenZip" --maven-repository "$Repository" --repository "$Subject" --repository-key "$RepositoryKey" --commit "$Revision" --prepare-dir "$Prepared" --output "$Output" --temporary-directory "$Temporary" --witness "$Witness" --source-root 'src/main/java:PRODUCTION' --exclude 'src/test/java:TEST' --exclude 'target/generated-sources:GENERATED'
if ($LASTEXITCODE -ne 0) { throw 'Preparation failed' }
python -B "$ProjectRoot/scripts/run_validated_analysis.py" "$Prepared/launch.json" "$Work/my project receipt.json"
if ($LASTEXITCODE -ne 0) { throw 'Analysis failed' }
python -B "$ProjectRoot/scripts/validate_analysis.py" "$Prepared/launch.json"
if ($LASTEXITCODE -ne 0) { throw 'Readback failed' }
```

These absolute script paths work from another working directory; user-supplied relative paths still resolve from that working directory. Preparation derives the source hash from this checkout, repository/content/source-inventory hashes via native intake, scope checksum via `ScopeManifest`, and runtime/JDT/schema/JVM pins from the current packaged process. `PilotAuthorityValidator.payloadHash` seals the resulting authority; `SubjectAuthority.load` and `AuthorityRuntimeVerifier` check it before `launch.json` is published. All generated paths are absolute so that changing the caller's directory does not change prepared bindings.

### What metadata evaluation runs

The preparation adapter uses [RealProjectIntake](../parser-project-intake/src/main/java/org/mono2micro/parser/intake/RealProjectIntake.java) and [MavenProjectIntake](../parser-project-intake/src/main/java/org/mono2micro/parser/intake/MavenProjectIntake.java). The latter runs `mvn -v`, then these pinned plugin goals with a selected repository and settings:

- `org.apache.maven.plugins:maven-help-plugin:3.5.1:effective-pom`
- `org.apache.maven.plugins:maven-dependency-plugin:3.8.1:tree` (compile scope)
- `org.apache.maven.plugins:maven-dependency-plugin:3.8.1:build-classpath` (compile scope)
- `org.apache.maven.plugins:maven-dependency-plugin:3.8.1:list` (compile scope, absolute filenames)
- `org.apache.maven.plugins:maven-help-plugin:3.5.1:active-profiles`
- `org.apache.maven.plugins:maven-help-plugin:3.5.1:effective-settings` (password display disabled)

No subject `compile`, `package`, `test`, application startup or annotation processing is requested. Maven metadata evaluation still executes project tooling/extensions and is **not a sandbox**. Only use projects whose build configuration you trust. Each analysis worker repeats metadata discovery offline, despite the authority's `build_execution_during_analysis: false`: that switch excludes build lifecycle execution, not metadata goals.

A dependency-free project legitimately has an empty compile classpath; intake accepts it only when the dependency list also has no artifacts. Nonempty classpath entries must still exist, carry coordinates and match the selected repository. Declared dependencies must be resolved before analysis. Missing private dependencies are not replaced with fabricated JARs or globally disabled binding.

### Maven wrappers and scope

Default `--maven-provenance EXPLICIT_DIRECT` uses a wrapperless project. [PinnedMavenExecution](../parser-project-intake/src/main/java/org/mono2micro/parser/intake/PinnedMavenExecution.java) compares the installed Maven `bin`, `boot`, `lib` and `conf` files with the original binary ZIP. Do not repack an installation to manufacture matching provenance.

For a project declaring `.mvn/wrapper/maven-wrapper.properties`, use `--maven-provenance WRAPPER_DECLARED` with the matching selected Maven and ZIP. Existing properties and any wrapper JAR remain bound; declared distribution filename/checksum checks apply. `EXPLICIT_DIRECT` cannot override an existing wrapper. The lower-level `RealProjectIntakeCli intake` also has a wrapper-execution route requiring the wrapper JAR, but it does not produce the complete launch configuration and is not the onboarding entry point. The new adapter uses explicit direct execution in both provenance modes and writes isolated empty settings; custom private-repository/settings preparation is not exposed by this helper.

Default included root is `src/main/java:PRODUCTION`; defaults exclude `src/test/java:TEST` and `target/generated-sources:GENERATED`. Repeat options to choose roots explicitly. Roots are repository-relative, with roles `PRODUCTION`, `TEST` or `GENERATED`. Adding a role does not generate files or resolve test-scope dependencies. This single-build-unit Maven route uses the compile classpath. Prefer production-only analysis here; include tests/generated material only when the required source/dependency/provenance inputs are genuinely present. The scope ledger accounts for excluded Java paths rather than silently removing them from coverage claims.

The prepared mixed-build APIs also represent resolution-only BuildUnits and per-module visibility. They are not created by this helper. A complete generic Gradle capture-to-authority producer has not been established by this onboarding workflow; a saved subject capture is not a reusable Gradle setup procedure.

`ExternalDependencyContext` in the prepared-slice contract supports explicit `ALLOW_DECLARED_EXTERNAL_GAPS_V1`, versus strict `REQUIRE_MATERIALIZED_EXTERNALS`. It requires module-bound coordinates, availability, reasons, dependency paths, unknown transitive closure for unavailable dependencies and honest hashes for every supplied artifact. It preserves local source occurrences and unresolved/recovered states and marks the environment incomplete. This opt-in is **not exposed by the Maven preparation helper**. Do not edit a prepared authority to bypass missing dependencies. The strict incomplete-environment behavior remains fail-closed; validated `DEGRADED`, complete file processing and complete target resolution are different outcomes.

## Configuration and path rules

The enforcing interfaces are [prepare_analysis.py](../scripts/prepare_analysis.py), [PrepareRealProjectAnalysis](../parser-real-project-analyzer/src/main/java/org/mono2micro/parser/validation/harness/PrepareRealProjectAnalysis.java), [run_validated_analysis.py](../scripts/run_validated_analysis.py), and [SubjectAuthority](../parser-real-project-analyzer/src/main/java/org/mono2micro/parser/validation/harness/SubjectAuthority.java). There is no new configuration framework.

| Preparation option | Required/default; allowed values and purpose |
| --- | --- |
| `--project-root` | Optional; script's parent checkout. Finds its current package manifest. |
| `--java`, `--subject-java-home` | Required executable/JDK directory; analyzer and metadata hosts respectively. |
| `--maven`, `--maven-distribution` | Required explicit executable and matching original binary ZIP. |
| `--maven-provenance` | Optional; `EXPLICIT_DIRECT` or `WRAPPER_DECLARED`, default first. |
| `--maven-repository` | Required writable dependency repository; no inferred personal `.m2`. |
| `--repository`, `--repository-key`, `--commit` | Required clean checkout, user-chosen stable identity and full expected 40-hex commit. |
| `--prepare-dir`, `--output` | Required new, separate paths outside subject. Output parent must already exist. Never reuse a successful or failed destination. |
| `--temporary-directory` | Required existing writable directory; used by parent, workers, source materialization and metadata processes. |
| `--witness` | Required five-field JSON above; repository/revision/source hash are derived. |
| `--source-root` | Optional repeatable `path:ROLE`; absent means `src/main/java:PRODUCTION`. Supplying it replaces that default. |
| `--exclude` | Optional repeatable `path:ROLE`; absent means the two test/generated exclusions above. Supplying it replaces those defaults. |
| `--offline` | Optional false by default; true means cache reuse during preparation. Analysis metadata is always offline. |
| `--maximum-heap-bytes` | Optional positive integer, default 1073741824 bytes; applies to preparation JVM, analyzer parent and each serial worker. |
| `--timeout-seconds` | Optional integer 1–900, default 900; preparation's outer command cap, launcher cap and native per-worker/metadata timeout (converted to milliseconds). |

All explicitly supplied relative paths use the caller's current directory, except source/exclusion/witness source paths, which are relative to the subject. The project-root default alone is script-relative. The Java authority's legacy relative-path rule searches upward for `.git` and otherwise uses the authority's parent; the helper emits absolute paths to avoid relying on that rule.

`launch.json` is the existing runner format:

| Field | Required/default and ownership |
| --- | --- |
| `java`, `authority` | Required `{path, sha256}`; generated from actual files. |
| `classpath` | Required nonempty ordered array of file pins. Generated from the current analyzer JAR's manifest, including the executable; no directories, wildcard discovery or stale installed snapshots. |
| `output_root` | Required; generated equal to authority output root. |
| `timeout_seconds`, `remaining_external_budget_seconds` | Required seconds; helper sets both to selected timeout. Runner uses the minimum of both and 900 for the entire parent invocation, including both repetitions; it is not an extra allowance per worker. A positive remaining budget is explicit, not inferred from chat time. |
| `temporary_directory` | Optional in the older runner (JVM/environment defaults when omitted); always generated by helper and required by the readback wrapper. |
| `maximum_heap_bytes` | Optional in older runner (JVM default parent heap when omitted); helper always supplies it. Worker heap remains authority-controlled. |
| `expected` | Required repository key, exact revision, source path/hash, caller/target signatures, target path and exact site text. Five user witness values plus tooling-derived identity/hash. |

The generated SubjectAuthority records selected roots/roles/exclusions, UTF-8 encoding, `en-US`/UTC metadata environment, one Maven BuildUnit, observed counts/hashes, exact JVM/JDT/schema/runtime files, two repetitions, serial fresh processes, requested `FULL`/`DECLARED_TARGETS`, native sidecars and non-overwriting publication. It requests `FULL`; it cannot force achieved `FULL`. No user environment variable overrides sealed values. Runtime or authority changes invalidate launcher pins. Preparation parameters select values first; the emitted authority then controls Java; runner fields control only the parent launch and witness. This is not a general “CLI wins” precedence rule.

To change output, roots, sources, dependencies, JDK or rebuilt runtime, rerun preparation with a **new** preparation directory and output name, then run/read back that new `launch.json`. Do not hand-edit derived hashes. A receipt path must be new and outside output. The receipt, authority, runtime verification, per-run execution manifests and sidecars record the effective inputs; no additional audit service is needed. Generated configs are host-specific records, not reusable defaults or frozen scientific profiles. The native active-profile ID remains `JAVA_TEN_SUBJECT_VALIDATED_PROFILE_V1`; using that implementation contract does not turn an engineering run into qualification of the retained ten-subject dataset.

## Native output and meaning

This route publishes the Stage 7 native checkpoint, not a universal R10 export envelope:

| Location | Content |
| --- | --- |
| `analysis-package.json` | Successful checkpoint descriptor, subject/authority identity, canonical hash, counts and repetitions. |
| `authority.yaml` | Copy of the prepared authority (JSON is accepted YAML). |
| `run-1/`, `run-2/` | Canonical bundle, `execution-manifest.json`, `cell-result.json`, `evidence-sidecar.json`, `java-path-scope-ledger.json`, stdout/stderr and related scope evidence. |
| `validation/analysis-validation.json` | Source, schema, semantic, coverage and consistency results. |
| `validation/repeatability.json` | Fresh-process canonical-byte comparison evidence. |
| `intake/` | Bound source inventory, content manifest, effective POM, dependency tree, classpath/JDT/environment evidence. |
| `derived/` | Readable project structure, methods, invocations and method/class/package dependency views; these remain projections of native facts. |
| `SHA256SUMS` | Publication file inventory/digests, checked with the native package reader. |

The Java static-semantics and annotation-occurrence extensions live under `extensions` in `canonical-bundle.json`. There is no promised separate extension JSON. Base [Schema 2.1](../parser-schema/src/main/resources/META-INF/mono2micro/schema/2.1/bundle.schema.json), [extension schema-r2](research/java-static-semantics-extension-v1-schema-r2.json) and additive [schema-r3](research/java-static-semantics-extension-v1-schema-r3.json) are separate version axes. The r3 type-parameter representation preserves the r2 contract; report-schema numbers are another axis. Other language parser outputs are not automatically interchangeable.

For a concrete join in the bundled example, find the invocation whose `exact_source_slice`
is `repository.count()`: its `caller_id` joins the `OrderService` method entity, and
`declared_target.target.stable_id` joins `OrderRepository.count()`. Follow each
method's `owner_id` to its type and `file_id` to `source_files`. IDs are content-derived;
copy them from the current package instead of hard-coding IDs from a prior run.

Declarations have stable IDs and explicit owners: a method/field belongs to a type; nested declarations and extension facts retain their corresponding owner IDs. Invocation/reference sites are source occurrences. `INVOKES_DECLARED` projects a call's declared target; method/constructor references are `REFERENCES_EXECUTABLE`, not executed calls or runtime dispatch predictions. Local targets join source declarations; external targets identify dependency/platform symbols. Unresolved, ambiguous and recovered-partial targets retain uncertainty rather than becoming invented local entities.

[SourceSpan](../parser-source/src/main/java/org/mono2micro/parser/source/SourceSpan.java) stores zero-based **half-open byte offsets** `[start,end)` in both original encoding and decoded UTF-8 views. Original content and its SHA-256 are retained. [SourceCoordinateMap](../parser-source/src/main/java/org/mono2micro/parser/source/SourceCoordinateMap.java) converts JDT UTF-16 boundaries; lines are one-based, columns zero-based Unicode code-point counts. Use original-byte spans against decoded `original_content_base64`, not string indices or inclusive endpoints. Implicit declarations need not have a source span.

Coverage counts observed candidates and their terminal dispositions, including explicit exclusions and diagnostics. Conserved counts/zero silent loss establish accounting relative to admitted scope and independent occurrence checks, not that every project file or target is fully understood. `PARSED_FULL` describes a file's parsing status. Analysis `FULL` additionally requires the supported semantic obligations; `DEGRADED` can be a valid package when unresolved/recovered evidence remains. Native schema, ownership/RI, source closure, sidecar and repeatability validation prove different consistency properties and do not establish framework or runtime semantics.

### Readback and inspection

```powershell
python -B "$ProjectRoot/scripts/validate_analysis.py" "$Prepared/launch.json"
$Descriptor = Get-Content -Raw -LiteralPath "$Output/analysis-package.json" | ConvertFrom-Json
$Validation = Get-Content -Raw -LiteralPath "$Output/validation/analysis-validation.json" | ConvertFrom-Json
$Descriptor | Select-Object checkpoint,overall_status,subject_commit,canonical_bundle_sha256
$Validation | ConvertTo-Json -Depth 8
```

`ValidateAnalysisPackage` verifies native package/nested checksums, invokes `BundleSerializer.readValidatedFile` (schema and JSON semantic invariants, including extensions), and `SemanticReferentialIntegrityAuditor.validateCanonicalCandidate`. It then reports achieved mode and counts. The Python wrapper also verifies the authority pin, subject/source witness and published digest. This is read-only; it launches no analysis, Adapter, projection checkpoint or decomposition. It is stronger than syntax or checksum validation alone, but it retains a full JSON tree, so budget memory for the package size. Successful original publication has already validated both repetitions; readback validates the first canonical bundle plus the package inventory.

## Troubleshooting

| Symptom | Action |
| --- | --- |
| Maven Central DNS/network failure | Preserve the log. Resolve access through the normal environment, or select a compatible existing cache with offline flags. Cache reuse is not fresh installation evidence. |
| Metadata help/dependency plugin missing offline | Preparation has its own pinned plugins, independent of Parser build plugins. Run preparation online into a dedicated repository; never run a subject lifecycle to fill the gap. |
| Git MSYS `NtCreateDirectoryObject ... 0xC0000022` | A restricted process sandbox can block Git's shell. Use an authorized ordinary process environment; do not skip submodule/clean-source checks or change system permissions. |
| Temp access error | Pass an existing writable task-local `--temporary-directory`; inspect the actual exception. Do not inject global Java option banners or suppress publication checks. |
| Runtime digest/classpath mismatch | Rebuild the selected reactor with `package`, then prepare new bindings. Keep adjacent `lib/` intact. Do not copy historical binaries or relabel their pins. |
| Dirty subject, unexpected source count/hash | Inspect `git status` and selected roots. Preserve user changes; use a separately chosen committed snapshot. |
| `Missing system library` | The selected-release path requires the genuine JDK `lib/ct.sym` and the pinned JDT compatibility runtime. Empty/incomplete platform libraries still fail. Rebuild the complete runtime and prepare new authority pins; do not enable host fallback, retag the source release, or inject empty annotation evidence. The earlier release17 guard defect is closed for the verified tiny route. |
| Empty dependency-free classpath | Supported when dependency-list evidence also contains no artifacts; missing declared artifacts still fail. |
| Existing output/receipt/preparation | Choose new paths. Failed staging is retained under the output parent's `.work/`; do not reuse or overwrite it. |
| Launcher failure | Read `<receipt-stem>.stderr.log`, `.stdout.log`, the JSON receipt and retained worker logs. Nonzero subprocess exits propagate; there is no demo fallback. |
| Valid `DEGRADED` | Inspect diagnostics and resolution statuses; do not equate coverage conservation with complete binding or edit mode labels. |
| Witness failure | Check the intended source, native signature, exact call slice and target visibility. A successful Java package alone does not satisfy a wrong witness. |

## Installation evidence and boundaries

The maintained implementation was exercised on Windows 11/PowerShell, Python 3.13.11,
Temurin JDK 21.0.12+8, Git 2.54.0.windows.1, Parser-build/wrapper Maven 3.9.12 and metadata Maven 3.9.8 with its matching
original ZIP. These are observations, not new minimum patch-version requirements.
The 8 November 2026 installation audit acquired fresh public dependencies successfully. Subsequent repair verification reuses that recorded dependency cache and rebuilds the changed parser; it does not repeat an empty-cache installation campaign.
Cached third-party dependency use, rebuilding Parser source, fresh network installation and
independence of this source distribution are separate checks. A successful cached build does
not establish fresh installation. The wrapper download was verified by that installation audit; other operating systems remain unverified.

The Java module root is independent of the future parent Git root. The recommended package and
preparation route reads shipped resources from this module and newly built JARs; it does not
need the research Git database or identify the producer as a historical scientific commit.
Analyzed projects still require their own real clean Git identity. Regenerate preparation after
every rebuild; current runtime byte hashes are generated by the existing preparation adapter.

First-party implementation, documentation, tests and synthetic fixtures use [Apache-2.0](../LICENSE). Copied fixtures and third-party components retain the terms and provenance described in [third-party notices](../THIRD_PARTY_NOTICES.md).

Source/API releases 17 and 21 pass the tiny real-project chain with the analyzer host at 21. Native binding controls additionally cover release8 and repeated mixed releases, including rejection of a host-only API under 17. These controls do not establish arbitrary JPMS, multi-module, Gradle, other OS or every 8–21 source profile.
