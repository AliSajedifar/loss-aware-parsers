# Java Parser engineering workflow

Build and develop within the `java` module directory. The future Git root is its parent.
The [user guide](real-project-analysis.md) owns operational setup and configuration.

## Implementation map

Paths below are relative to this checkout. Java package roots are `src/main/java/org/mono2micro/parser/` within each named module.

| Responsibility | Module / actual symbols |
| --- | --- |
| Intake and identity-bearing snapshot | `parser-project-intake`: `intake.RealProjectIntake`, `MavenProjectIntake`, `GitRepositoryInspector`, `SourceInventoryBuilder`, `IntakeArtifactWriter`, `MavenAnalysisIntakeAdapter`. Prepared alternatives: `AuthorityBoundMavenIntake`, `AuthorityBoundGradleIntake`, `SealedBuildRootAnalysisIntakeAdapter`. |
| Project, build-unit and scope model | `parser-project-model`: `project.ProjectModel`, `BuildUnit`, `ResolutionEnvironment`; `parser-scope`: `scope.ScopeManifest`, `ScopeResolver`, `SourceRole`. Source intake carries an explicit Java-path scope ledger. |
| Original source and coordinates | `parser-source`: `source.SourceDocument`, `SourceCoordinateMap`, `SourceSpan`. Preserve original bytes and reversible encoding/UTF-16/UTF-8 coordinate mappings. |
| JDT core compatibility | `frontends/frontend-jdt/jdt-standalone`: source-built `ASTParser` boundary; exact upstream provenance, local patch and upgrade procedure are in its README. |
| JDT session and mapping | `frontends/frontend-jdt`: `frontend.jdt.JdtFrontendProvider`, `JdtFrontendDescriptor`, `JdtFrontendSession`, `JdtUnitMapper`, `JdtPlatformReleaseSymbols`. The session owns temporary materialized source/platform views. |
| Extraction and independent census | `parser-extraction`: `extraction.StandardExtractor`, `IndependentJavaOccurrenceAssurance`; JDT's `IndependentJdtOccurrenceCensus` implements the independent SPI census. Do not replace independent observations with counts copied from emitted facts. |
| Assembly and localization | `parser-orchestration`: `orchestration.Analyzer`, `RepresentationAssembler`, `RunLevelBundleAggregator`, `RunLevelReferenceLocalizer`. Per-file provisional facts become one repository representation before local targets are finalized. |
| Stable identities | `parser-identity`: `identity.IdentityKeyBuilders`, `IdentityService`, `CanonicalProjectIdentities`. Do not introduce machine paths into semantic identities. |
| Diagnostics and coverage | `parser-diagnostics`: `diagnostics.DiagnosticCode`, `DiagnosticFactory`; `parser-coverage`: `coverage.CoverageLedger`, `CoverageSummary`, `TerminalState`. Uncertainty and exclusions must have explicit outcomes. |
| Native representation | `parser-representation`: `representation.RepresentationBundle`, `JavaStaticSemanticsExtension` and typed base records. |
| Schemas and validation | `parser-schema`: `schema.SchemaRegistry`; `parser-validation-core`: `validation.SemanticInvariantValidator`, `JsonSemanticInvariantValidator`, `JavaStaticSemanticsJsonValidator`, `JavaStaticSemanticsSchemaContract`. |
| Serialization and independent RI readback | `parser-serialization`: `serialization.BundleSerializer`, `CanonicalJsonWriter`, `SemanticReferentialIntegrityAuditor`. Tree-based schema/semantic readback and streaming operational readback serve different purposes. |
| Parent, worker and publication | `parser-real-project-analyzer`: `validation.harness.SubjectAuthority`, `AuthorityRuntimeVerifier`, `RealProjectAnalyzer`, `RealProjectAnalysisWorker`, `SemanticAnalysisCore`, `RealProjectAnalysisFinalizer`, `PackageIntegrity`. |
| Operational entry points | `scripts/prepare_analysis.py` -> `PrepareRealProjectAnalysis`; `scripts/run_validated_analysis.py` -> `RealProjectAnalyzer` with the parser-only checkpoint; `scripts/validate_analysis.py` -> `ValidateAnalysisPackage`. `parser-cli` is separately fixture-backed. |

Python handles argument parsing, manifest-based package discovery, file pins, bounded process ownership and source-witness postconditions. Java owns intake/hash semantics, configuration seals, JDT, native validation and publication. The preparation adapter calls existing intake/writers and creates an `ENGINEERING_ONLY_NOT_SCIENTIFIC` authority using `PilotAuthorityValidator.payloadHash`; it never creates a scientific approval or edits historical pins.

The analyzer is a thin JAR with adjacent `target/lib/` dependencies. The Python package reader follows its manifest rather than enumerating arbitrary JARs. `AuthorityRuntimeVerifier` verifies executed membership and bytes, Java and worker code sources, JDT descriptor and Schema 2.1. Rebuilds require newly prepared bindings. There is no historical runtime-lock file required by this onboarding route.

Base schemas and their `schema-lock.json`/index are packaged by `parser-schema`. The Java r2/r3 JSON schemas under `docs/research` are executable resources: `parser-validation-harness/pom.xml` copies them to `META-INF/mono2micro/contracts`. Java validation also has its bundled contract resources; `RequirementCatalog` defines the required JPR IDs in code. Preserve these resources when packaging. Ordinary source analysis does not look up the Git-common-directory scientific oracle publication.

## Public build and test scope

The Maven reactor consists of the parent aggregator and 24 child modules.
These modules provide the native parser/intake/schema/serialization kernel, JDT,
fixture frontend/TCK, CLI, validation support and real-project analyzer. Unused extensions,
method-adapter and reference-mapping API modules are omitted. Standalone Adapter export,
service derivation, benchmark/campaign launchers, publication replay tests and their inputs
are omitted. No historical results or installed Parser binaries belong to this distribution.

Compile-time exceptions remain: `RealProjectAnalyzer` directly references the decomposition
library and receiver projection; the worker directly references capsule/runtime and authority
classes used by other entry points. Their transitive source closure remains to preserve the
implementation without redesign. The strict namespace-validation helper and neutral module-visibility fixture method are retained
in test scope with their original checks; their unrelated campaign tools are omitted. These are not additional advertised workflows. The
Python runner always selects `VALIDATED_ANALYSIS_PACKAGE`. The unused service-runtime classifier
is not built.

`LOCAL_DEV` (default) runs retained public tests except `packaged-runtime`. `PACKAGED_RUNTIME`
selects runtime membership/freshness checks after packaging. Historical/legacy profiles are not
shipped. Within mixed classes, only the historical Ecommerce package replay and Stage 7
fresh-process qualification methods are omitted; native schema and sidecar assertions remain.
Test compilation includes all retained tests even with `-DskipTests`.

Use the tool/repository variables from the user guide. For example:

```powershell
& $Maven -B -PLOCAL_DEV -pl parser-source -am "-Dtest=SourceDocumentTest,OriginalRangeDecodingTest" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dmaven.repo.local=$BuildRepository" test
& $Maven -B -PPACKAGED_RUNTIME -pl parser-real-project-analyzer -am "-Dtest=RuntimeClasspathFreshnessTest" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dmaven.repo.local=$BuildRepository" package
```

Select focused tests for the changed surface and check Surefire counts. `-am` builds upstream
modules, not downstream tests. Use `package` when a test needs adjacent runtime JARs.

Before treating a candidate as technically ready, run both complete Java selections from
`java`, propagating each exit code. Reuse a populated public dependency repository; add `-o`
only if its prerequisites are present. These acceptance commands contain no test selector:

```powershell
& $Maven -B -ntp "-Dmaven.repo.local=$BuildRepository" -fae -PLOCAL_DEV package
if ($LASTEXITCODE -ne 0) { throw 'Complete public Java suite failed' }
& $Maven -B -ntp "-Dmaven.repo.local=$BuildRepository" -PPACKAGED_RUNTIME package
if ($LASTEXITCODE -ne 0) { throw 'Packaged runtime selection failed' }
```

Keep fresh Surefire XML for each invocation separately: packaged-only execution can leave
old default-suite reports on disk. Count cases, failures, errors and skips from that invocation,
and reconcile discovered classes with the retained source selection. An ignored-test
`BUILD SUCCESS` is diagnostic continuation, not acceptance. Do not remove tags or filters
from the POM to manufacture a count. The focused commands above are development checks.

## Python launcher checks

Run the existing launcher guard tests from the parser checkout root:

```powershell
python -B -m unittest discover -s scripts/tests -p 'test_*.py' -v
```

The tests locate the launcher relative to their own file. For restricted sandboxes,
use process-local `TEMP`, `TMP` and `TMPDIR` values pointing to a writable task-local
directory. See [real-project analysis](real-project-analysis.md) for invocation. These synthetic guard tests do not prove Java build or own-project analysis; use the two-stage preparation/launch/readback route for a changed operational boundary.

## Change-impact checks

| Changed surface | Minimum relevant evidence |
| --- | --- |
| Documentation only | Review links, commands and scope; no Java run required |
| Tests/fixtures/selectors | Changed methods, fixture positives and discriminating negatives, actual tag smoke and identity map |
| Source bytes/ranges or frontend | Source encoding/boundary tests, native JDT spans/census, independent target/owner facts, orchestration/serialization validators and tiny public semantic route |
| Schema, identity, serializer or validators | Valid-invalid-valid sequences, strict negatives, all dependent readers/writers, package guards and affected public reader/writer tests |
| Provenance/intake | Multiple BuildUnits, ordered content-bound classpaths, generated roots, same-size mutations and tiny native mixed-build route |
| POM/runtime/classpath/CLI | Package, exact runtime membership/bytes, classloading, relevant public entry points |
| Lifecycle/authority/publication | Pre-merge phase matrix, no-clobber, ownership, post-move/callback and native ledger checks |

A schema under docs/research is an executable resource: use the schema row, not the documentation row.
Use tiny neutral fixtures and explicit downstream selections. Report commands, counts, skips,
failures and unavailable inputs. Broad JDT comparisons allowing MISMATCH remain diagnostic;
the small native expected-fact test has a separate source-authored oracle.

The selected-release system-library check is maintained in the isolated
[JDT compatibility module](../frontends/frontend-jdt/jdt-standalone/README.md), pinned to
JDT/ECJ 3.46.0. It supplies one checksummed JDT Core provider. `JdtProjectIsolationTest`
and `ResolutionOnlyBuildUnitProjectionIntegrationTest` remain required, with their original
release inputs. `JdtSelectedPlatformTest` adds real binary-core/API controls, repeated mixed
releases, invalid-library/cache rejection and duplicate-provider detection. Run these with
`package` when selecting the analyzer reactor, then run the complete unfiltered selections
above. A passing example or packaged-only selection does not establish complete suite readiness.
Do not exclude these classes or substitute release21 for older-release inputs.

## Extension walkthrough: owned type parameters

This is a development walkthrough of existing support, not a request to add another language feature. Start with the small `Sample<T extends Number>` source in [SourceTypeParameterIntegrationTest](../parser-real-project-analyzer/src/test/java/org/mono2micro/parser/validation/harness/SourceTypeParameterIntegrationTest.java). Its method-local `T` shadows the class `T`, making owner mistakes visible without a large project.

1. Inspect `JdtUnitMapper`'s `TypeParameter` visitor. It captures native identity, owner, source-order ordinal, bounds, erasure and exact source slice. Check adjacent type-use mapping and `IndependentJdtOccurrenceCensus`; an emitted count is not an independent census.
2. Follow the candidates through `StandardExtractor` and `RepresentationAssembler` into `JavaStaticSemanticsExtension.DeclarationFact`. Type parameters have extension IDs/owners and are not extra base `java_types`. Use existing identity builders and retain unresolved/recovered evidence when bounds are missing.
3. Follow run-level localization of structural references. Scope and owner distinguish identical spellings; do not resolve an inner `T` to the class `T` merely by name.
4. Keep typed and JSON invariants together in the validation module, and check `SemanticReferentialIntegrityAuditor`. Extend a neutral source fixture and discriminating malformed-owner/dangling-target cases before changing a mapping. Preserve original-source spans and census conservation.
5. For this surface, run the focused integration class after dependencies are available:

```powershell
& $Maven -B -PLOCAL_DEV -pl parser-real-project-analyzer -am "-Dtest=SourceTypeParameterIntegrationTest" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dmaven.repo.local=$BuildRepository" test
```

The actual positive method is `nativeTypeVariablesHaveDistinctOwnersBoundsErasureAndRoundTrip`; negatives include `absentVariableAndMissingUpperBoundDoNotBecomeObjectOrComplete` and `wrongOwnerShadowingAndDanglingTargetsFailTypedAndJsonValidation`. This class is untagged and selected in LOCAL_DEV. Its fixture uses the core for focused diagnostics; it is not public onboarding evidence. Source/encoding-only edits can use the much cheaper `SourceDocumentTest`/`OriginalRangeDecodingTest` instead.

If package resources or the public route changed, run `package` for the analyzer reactor and use a fresh small project through the user guide's preparation/launch/readback sequence. `test` alone does not refresh the complete thin runtime. Do not execute a historical campaign to demonstrate a local extension.

Compatibility review spans base Schema 2.1, extension r2 and additive r3, serializer/readers, stable IDs, source-coordinate conventions and downstream projections. Type-parameter r3 retains the r2 contract; report schema versions are unrelated. An additive field still needs reader/schema validation, not an assertion that all consumers accept it. Method references remain reference evidence, and extension-only declarations must not silently enter base call/decomposition denominators.

## Public oracle and byte-sensitive resources

B01/B02 and oracle-freeze regressions use the shipped `public-oracle` test-resource subset.
Its test-only lookup validates all five original pins and every fixture member against the
original index. Expected facts and review attribution remain byte-identical; no candidate
output supplies expectations. The historical whole-publication validation route is omitted,
not skipped or redirected to research. See the [fixture provenance](../parser-validation-harness/src/test/resources/public-oracle/README.md).

The D04 canonical JSON is a small existing reader regression fixture, not a newly generated
result. Ecommerce `UserServiceImpl.java` retains its CRLF bytes and targeted `.gitattributes`
rule. The r3 schema has a separate `-text -eol` rule: its required SHA-256 is
`008d24b2f123491d204650e24f507c296b2f72b4c40b17e8ce2edc39c80a5757`.
Its original CRLF bytes are part of the resource contract. Check the Git index, an actual
checkout and the packaged/classloader resource; changing the accepted hash is not a repair.
`SourceTypeParameterIntegrationTest.bundledR3ResourceRetainsItsExactPinnedBytes` checks the
loaded resource. Base schema locks, extension r2/r3 and the historical schema/loader remain unchanged.
`docs/research` contains only the three required schema resources, not research reports.

B03's frozen Stage 3 oracle still records an anonymous-constructor gap as
`SKIPPED_BY_POLICY`. The current extraction contract explicitly reports an unmaterialized
constructor as `DROPPED_EXPLICIT` with the existing owner-bound loss diagnostic. Tests retain
the historical comparison as a named `/coverage` mismatch, then apply that one independently
specified terminal/cause/bucket change and compare the entire current expectation through
the unchanged closed-world comparator. No frozen oracle or approval is rewritten.
`ValidatorParityTest` also rejects unowned, unexplained and undiagnosed gap events.

First-party implementation, documentation, tests and synthetic fixtures use [Apache-2.0](../LICENSE).
Preserve the source attribution and distinct terms in [third-party notices](../THIRD_PARTY_NOTICES.md).
Source checks do not qualify redistribution of shaded binaries.

## Runtime service lifetime

The serial semantic core owns one Analyzer and BundleSerializer per run. Schema instances may
be reused within that service, while every bundle gets fresh trees, validation errors and
invariant checks. A new runtime, classloader, schema resource set or validation configuration
requires a new service; these services are not a global cache or a parallel execution API.

Prepared generated-source provenance retains the immutable intake ledger slices for each exact
BuildUnit. Declared canonical origins can be reused because their resolution performs no file
observation. Undeclared origins and nonempty classpaths retain fresh inspection on each call,
including JAR service entries. Complete manifests are cached only for dependency-free units
with declared origins. Broader JAR caching is deferred until an unchanged-input interval is
enforced; path, size and timestamp alone are insufficient.

Both worker readbacks remain separate: the package contract requires json_validation and
typed_readback telemetry phases. Consolidating them requires a separately scoped telemetry
contract change. Bounded JDT failure chains use the existing operational evidence sink and do
not change canonical diagnostic fields, IDs or failure disposition.
