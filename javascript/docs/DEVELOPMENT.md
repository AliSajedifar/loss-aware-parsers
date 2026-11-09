# Developing JsParser

Use the [README](../README.md) for installation and the [user guide](USAGE.md) for the current invocation/configuration contract. This checkout contains the native JavaScript parser with a Java host and Node worker. It is separate from the legacy Java Parser, PythonParser, Adapter, and Evaluation projects.

## Execution map

```text
scripts/run-bounded.ps1
  prepare -> ProjectPrepare -> ProjectInventory -> current request JSON
  produce -> PackageCli -> Main -> ProjectInventory / PackageInput
    -> DevelopmentAnalysis -> WorkerSession -> worker.mjs
      -> container extraction / Babel options / projection / observation
    -> ProjectionDecoder -> NativeResolver / ModuleSurfaces / DirectCallee
    -> NativeFinalization / NativeValidation / ProjectValidation
    -> ProcessAccounting / CheckedContinuation -> PackageDelivery
  verify-package -> PackageReader -> full native/projection/storage/receipt validation
```

The PowerShell launcher owns the Windows process job, argument quoting, resource envelope, logs, and exit propagation. It forwards the actual request rather than choosing a research subject. `-Prepare` is a small operational entry to existing inventory discovery; it does not parse or run target code.

## Source map for maintainers

All Java paths below are relative to `src/main/java/org/jsparser/`.

| Responsibility | Actual implementation |
|---|---|
| Entry points and preparation | `ProjectPrepare.main`, `ProjectInventory.prepare`, `Main.main`, `PackageCli.main`; ordinary request vs `oracle` vs source-view route is explicit |
| Source discovery and contexts | `ProjectInventory` constructor, `selection`, `profilesFor`, `goal`, `createUnits`, `resolver`; `ResolverContexts`, `LiteralConfiguration`, `ProjectLookup` |
| Host orchestration | `DevelopmentAnalysis.analyze`, profile/catalog construction, source acquisition, normalization, and worker phase batching |
| Worker protocol and custody | `WorkerSession.run`, `validateRequest`, `accept`, verified record slices, whole worker/runtime artifact `binding` |
| Node frontend | `worker/src/worker.mjs`; exact runtime and request binding checks; `options.mjs` chooses explicit Babel goal/JSX; `containers.mjs` and `vue.mjs` extract bounded regions |
| Extraction and independent observation | `worker/src/project.mjs::project`, `occurrences.mjs::projectOccurrences`, `observe.mjs`, `module-syntax.mjs`, `execution-syntax.mjs`, `pattern-syntax.mjs`, `jsx-syntax.mjs` |
| Projection decoding | `ProjectionDecoder.decode`, `ref`, `publicSpan`, and schema/identity family maps; host validates worker-local handles and source anchors |
| Binding/module/call resolution | `NativeResolver`, `ModuleSurfaces`, `ProjectLookup`; `DirectCallee.evaluate` handles exact authored function-expression callees conservatively |
| Original and virtual source coordinates | `source/SourceDocument`, `SourceCoordinateMap`, `SourceSpan`, `SourceMaps`; synthetic/copy partitions are checked before projection |
| Restricted source views | `SourceViewPrepare`, `SourceView.select`/`restore`, separate source-view contracts and original-range custody |
| Canonical identities/output | `identity/Keys`, `SemanticKey`, `IdentityService`, `StableId`, `output/CanonicalJsonWriter`, `Json`; `PackageRoles` defines the eight artifact projections |
| Validation and accounting | `NativeValidation.validate`/`validateCore`, `NativeFinalization`, `ProjectValidation`, `CandidateClosure`, domain validation classes, `ProcessAccounting.complete`, `CheckedContinuation` |
| Resource/storage/recovery | `ResourceLimits`, `HeapHealth`, `WorkProgress`, `GraphSpill`, `RecoverySnapshot`, `PackageInput.capture`, `PackageDelivery`, `PackageReader`; retained `tools/package-storage.ps1` enforces the Windows storage boundary |

The worker produces transport records, not a ready-to-publish bundle. The host owns final IDs, accepted source coordinates, resolution, ordering, accounting, and publication. Required observations and candidate closure prevent silently dropping unsupported or failed work. `CheckedContinuation` permits only the validated accounting continuation; it is not an alternative to semantic validation.

## Build, resources, and bindings

From the checkout in PowerShell 7, install the worker lockfile and run the Maven compile/classpath command in the README. A clean staged source copy can compile without existing `target/`; do not rely on stale classes. There is no Maven wrapper or shaded executable JAR. Runtime contracts live in `src/main/resources/contracts/`: the RC1 schema, identity keys, family registry, and source-view schema/custody document. Maven copies these to classes. `SourceView.schema` and `PackageDelivery.schema` currently read source resource paths relative to the explicit checkout; source-checkout execution therefore needs the source resources as well as compiled classes.

`DevelopmentAnalysis.hostBinding` hashes current main source/resources/classes, loaded dependency JARs, Java runtime artifacts, `pom.xml`, and the retained storage helper. `WorkerSession.binding` and `worker/src/artifact.mjs` agree on worker source, installed dependencies, lock metadata, and the actual Node executable. `PackageInput.capture` honors the same `jsparser.node` setting as `Main`, avoiding a different hard-coded runtime during packaging. The launcher requires the generated `target/runtime-classpath.txt`; it has no historical evidence fallback.

The POM and worker package/lock metadata participate in producer bindings, even when only a license field changes. Use a current build and fresh attempts after such changes; do not assign a new run an old binding.

Preparation computes metadata through the exact existing discovery traversal; production still validates the recorded hash. Generated requests use the same schema/identity rules and contain no fabricated Git or historical custody fields. Changes to main source/classes alter current producer bindings. Do not assign new artifacts an old binding, rewrite historical receipts, or refresh frozen scientific requests merely to make a test run.

## Focused tests

Build/test sequentially when they share `target/` or fixtures. Run only affected controls. After the dependency setup, the preparation and core identity/coordinate checks are:

```powershell
mvn '-Dtest=ProjectPrepareTest,CoreTest' test
if ($LASTEXITCODE -ne 0) { throw 'Focused tests failed' }
Get-ChildItem -LiteralPath 'target\surefire-reports' -Filter 'TEST-*.xml'
```

Confirm fresh XML names, timestamps, test counts, failures, and errors; `pom.xml` rejects zero selected tests. `ProjectPrepareTest` uses temporary distinct source roots, verifies production-equivalent inventory/ledger, keeps existing admission boundaries, rejects changed source, and checks overwrite/self-inventory/custody failures. `CoreTest` covers strict JSON, canonical identity, and BOM/non-BMP coordinate boundaries. The README example exercises the public setup, preparation, analysis, inspection and package readback route; it is separate from the JUnit suite.

Retained tests use `-Djsparser.node` for an explicitly selected Node 24.21.0 executable. They create local `target/test-output/`, `output/`, and `jobs/` directories; use a disposable source copy for delivery tests, which intentionally create immutable published packages. Four request fixtures under `src/test/resources/requests/` are rebound to local fixture directories by `TestSupport`, preserving their inventory hashes and semantic identities. Frozen reference validators and the composed immutable graph remain independent comparison controls.

From the module root after README setup, with `$Node` set to the selected Node 24.21.0 executable, focused public checks are:

```powershell
mvn "-Djsparser.node=$Node" '-Dtest=ComposedTest,ComposedFixtureTest,CatalogScopeTest,DirectCalleeTest,SourceViewTest,R4TransportTest,R9ProjectTest,R10CorrectionsTest,R11ModuleSurfacesTest,R12SourceSurfacesTest,ProjectLookupTest' test
mvn "-Djsparser.node=$Node" '-Dtest=R13DeliveryTest,DurableDeliveryTest' test
pwsh -NoProfile -File tools/durable-guard-controls.ps1 -EvidenceDirectory target/guard-controls
```

Run these sequentially with the setup command above. Repeat checks in a new disposable copy or use the existing per-test output properties with new destinations; some negative controls deliberately leave immutable packages. The guard helper exercises ten tiny observer/process cases, including cancellation, exit propagation, silence, pressure decisions, and bounded diagnostic rotation.

For a complete public regression check, use one disposable source copy and the finite selector below. Inspect fresh XML for every selected class, including failures, errors, and skipped cases; do not aggregate focused reruns into this suite count.

```powershell
mvn "-Djsparser.node=$Node" '-Dtest=*Test' test
if ($LASTEXITCODE -ne 0) { throw 'Complete public suite failed' }
```

`R14FinalDeliveryTest.resolverRowsCountCompletedConsumersAndPreserveFixedGraph` checks completed consumers against the immutable fixture's separate row categories: 6 payloads + 12 references + 3 literals + 4 properties + 150 evidence records + 48 selected input IDs + 4 owner groups = 227. Counts are consumed-row occurrences, not unique semantic IDs. This test retains five extension payloads plus an appended catalog, so the catalog occurs twice; each evidence traversal consumes its supplied rows once. Exact graph bytes, parent counters, interrupted consumers, and ordinary/staged reloaded paths remain asserted.

Historical `CouplingTest` and `SourceSmokeTest` require acquired research subjects and are excluded. Standalone historical checkpoint/campaign drivers and the R13 fixed-subject dispatcher seam are also excluded. R13 native delivery, tamper, receipt, CLI, and cancellation controls remain. No excluded control is represented as passing.

## Practical extension walkthrough: conservative callee proof

This describes the current extension path; it does not introduce a new rule or extension API.

1. Start with a small authored example under `src/test/resources/call-evidence-repair/` or a new focused fixture beside it. Predeclare both a positive case (the exact complete function expression used as callee) and a negative case (wrong context, incomplete closure, or an indirect value-flow case). Do not alter retained real-source expectations to make a test pass.
2. Trace syntax projection from `worker/src/project.mjs` and `execution-syntax.mjs`/`occurrences.mjs`, and the independent observations in `observe.mjs`. Preserve authored anchors, occurrence ordering, evidence, and required candidate accounting. Worker handles must remain local transport references until `ProjectionDecoder` accepts them.
3. Follow `ProjectionDecoder.publicSpan` and native occurrence decoding into `NativeResolver`. For the existing exact-callee case, `DirectCallee.evaluate` checks source/context/region, complete authored spans, and native syntax evidence. `NativeResolver` uses `DirectCallee.evidence` and `question` to update the declared-target question. Runtime dispatch remains unknown. Do not replace a missing proof with a guessed target.
4. Use `DirectCalleeTest.ordinaryProducerResolvesExactSourceTargetsAndPreservesUncertainty` as the positive pattern and `validWrongContextAndIncompleteClosureNeverPromote` as the negative pattern. Also check mirrors, source spans, canonical identities, and native revalidation; an extra entity count is insufficient.
5. In a disposable checkout with worker dependencies, run `mvn "-Djsparser.node=$Node" '-Dtest=DirectCalleeTest' '-Drepair.evidence=output/direct-callee-new-control' test` against new output paths. Use the composed fixture only if affected; its JVM-local pristine graph and copied consumers must remain isolated.

A change to schema fields, enum meanings, identity material, family obligations, public target interpretation, source-view boundaries, or package roles is a public-contract change. Coordinate with downstream native consumers and update the actual schemas/identity definitions and positive/negative controls through an explicitly authorized contract task. Do not hide such a change inside setup, weaken validators, or claim cross-language equivalence. Parser-only delivery stops before Adapter or Evaluation.

## Documentation maintenance

Maintain [README](../README.md), [USAGE](USAGE.md), and this guide together. Preserve output disclosure, conservative uncertainty, platform limits, and independent fixture expectations when changing public documentation.

## Licensing and redistribution

Project-owned material uses [Apache License 2.0](../LICENSE). Preserve [donor and third-party attribution](../THIRD_PARTY_NOTICES_EN.md), component terms, and byte-bound fixtures when editing or distributing source. Package license metadata describes project-owned material; it does not relicense copied fixtures or dependencies. No registry or binary-release publishing workflow is provided here.
