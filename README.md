# Loss-aware, validated static-analysis parsers for Java, JavaScript, Go, and Python

These four language-specific parsers turn source code into native static-analysis artifacts: declarations, ownership, source locations, references, relationships, and evidence about what could or could not be established. They help researchers and developers build source-analysis datasets and tools without treating every missing fact as an absent dependency or every possible target as a known call.

The parsers preserve source evidence, record bounded uncertainty and exclusions, and validate the artifacts they produce. Each module includes a small example, an own-project workflow, native readback, and developer tests. The four modules have **distinct native contracts and execution models**.

## Choose a parser

The environments below describe the maintained user routes. Follow the linked module requirements for exact tool selection and setup.

| Parser | Input route and important boundaries | Native output | Tested environment / required runtimes |
|---|---|---|---|
| [Java](java/README.md) | Clean Git checkout of one Maven project, explicit source roots and available compile dependencies. The onboarding route covers source releases 17/21 and requires a local cross-file call as a semantic witness. | `analysis-package.json`, canonical bundles, native sidecars, validation evidence and checksums; two fresh-JVM repetitions. | Windows / PowerShell; JDK 21, Maven 3.9.x with its matching original binary ZIP, Python 3.11+, Git. |
| [JavaScript](javascript/README.md) | Source directory plus configuration, prepared into a request bound to selected file bytes. JavaScript/ESM/CommonJS/JSX and bounded regions in supported container formats; TypeScript, Flow and decorators are not universally supported. | Native bundle plus eight artifact roles, package index and local publication receipt. | Windows / local NTFS, PowerShell 7, JDK 21, Maven, **Node 24.21.0** and its npm. |
| [Go](go/README.md) | One selected Go module within a repository directory, with prepared dependencies. Production packages, tests disabled, no extra build tags, workspaces off; cgo requires its documented toolchain/dependencies. | `input.json`, `native.json`, `validation.json`, `complete.json`; extraction facts are intermediate transport. | Windows PowerShell / Python / JDK 21 plus WSL; **Go 1.27.1 linux/amd64**. Maven prepares Java dependencies. |
| [Python](python/README.md) | Explicitly selected `.py`/`.pyi` files with roles and provider context, captured into a request. No automatic directory discovery; Git and target dependencies are unnecessary for this route. | `semantic-bundle.json`, `validation-report.json`, `manifest.json`; a three-file package. | Windows publication; **CPython 3.14.2 final, 64-bit, GIL-enabled**, with the pinned Python dependencies. |

Java's prepared Gradle/mixed-build contracts are separate from its Maven onboarding route. Go's all-Linux orchestration remains an unverified alternative. Check each guide's limitations before selecting a workflow for a different platform or build profile.

## Start here

This README is at the shared repository root, `github-parsers/`. Each language directory is its own module root. From a PowerShell session at the shared root, choose **one** module, for example:

```powershell
Set-Location -LiteralPath ./java
```

Then follow that module's installation and quickstart in the same session; its commands define the required variables. For the other parsers, select `./javascript`, `./go`, or `./python` from the shared root. Python's setup also supports starting elsewhere by explicitly selecting the `python/` directory. There is no shared installation command.

| Parser | Setup and example | Your project and configuration | Readback and limitations | Development and tests |
|---|---|---|---|---|
| Java | [Build](java/README.md#installation-and-build) · [Quickstart](java/README.md#quickstart) | [Own project](java/docs/real-project-analysis.md#your-own-project) · [Configuration](java/docs/real-project-analysis.md#configuration-and-path-rules) | [Native output/readback](java/docs/real-project-analysis.md#native-output-and-meaning) · [Limits](java/README.md#important-limitations) | [Implementation guide](java/docs/DEVELOPMENT.md) · [Test selections](java/docs/DEVELOPMENT.md#public-build-and-test-scope) |
| JavaScript | [Build](javascript/README.md#installation-and-build) · [Quickstart](javascript/README.md#quickstart) | [Own project](javascript/README.md#running-on-your-own-project) · [Configuration](javascript/docs/USAGE.md#configuration-reference) | [Native output/readback](javascript/docs/USAGE.md#native-output-and-inspection) · [Limits](javascript/README.md#development-and-limitations) | [Implementation guide](javascript/docs/DEVELOPMENT.md) · [Tests](javascript/docs/DEVELOPMENT.md#focused-tests) |
| Go | [Setup and quickstart](go/README.md#quickstart) | [Own project](go/README.md#analyze-your-own-project) · [Configuration](go/docs/USAGE.md#configuration-reference) | [Output/status](go/docs/USAGE.md#native-output-and-status) · [Scope limits](go/docs/USAGE.md#scope-actually-implemented) | [Implementation guide](go/docs/DEVELOPMENT.md) · [Tests](go/docs/DEVELOPMENT.md#focused-development-checks) |
| Python | [Install](python/README.md#installation-from-a-source-checkout) · [Quickstart](python/README.md#quickstart) | [Own project](python/README.md#running-on-your-own-project) · [Configuration](python/README.md#configuration) | [Native readback](python/README.md#understanding-and-validating-output) · [Limits](python/README.md#important-limitations) | [Implementation guide](python/docs/DEVELOPMENT.md) · [Public checks](python/docs/DEVELOPMENT.md#public-source-checks) |

Use a new output destination for each attempt. The module guides explain where outputs may be placed and how to inspect them before downstream use.

## What loss awareness means

A missing relationship can mean several things: no relationship was found, the source was excluded, analysis was not attempted, a construct was unsupported, or a target could not be resolved. The parsers expose these distinctions within their implemented scope through source inventories, coverage accounting, diagnostics, resolution states, and explicit limitations.

The details differ by parser. Java and JavaScript retain terminal coverage dispositions and resolution evidence. Go distinguishes file membership and unavailable required facts, with `COMPLETE` or `PARTIAL` semantics. Python records assessment questions, candidate targets, causes and an `unknown_remainder`. These mechanisms let consumers interpret missing or uncertain facts instead of silently treating them as exact graph edges. They do not detect every possible loss outside the supported analysis scope.

## What validation establishes

Validation checks whether an artifact obeys its native contract: its structure, identities, ownership and references, source coordinates and byte evidence, and package membership and hashes. The workflows also apply their own source-accounting, runtime-binding, repeatability or authored-witness checks. Readback checks the resulting artifact again; a stored success label alone is insufficient.

**Artifact validity and semantic completeness are different.** A valid package can contain unresolved targets, partial evidence or `DEGRADED` analysis. Coverage conservation concerns the declared observation universe, and static declaration targets do not prove runtime dispatch. Separate observation passes and receiving readers provide useful checks, but shared frontends and bounded rules still limit what they establish. Passing software tests is not an extraction-accuracy percentage.

### A valid package with an unknown call

The shipped [Python example](python/examples/small_project/README.md) includes this function in [checkout.py](python/examples/small_project/checkout.py):

```python
def checkout(unit_price, quantity, notify):
    amount = subtotal(unit_price, quantity)
    notify(amount)
    return amount
```

The direct `subtotal` call resolves to the selected local provider. The value passed as `notify` is unknown. After the [example quickstart](python/README.md#quickstart), `scripts/read_package.py` reports a valid package while preserving that uncertainty. Selected fields from its report and the relation for `notify(amount)` are shown below; IDs and unrelated fields are omitted:

```json
{
  "report": {
    "status": "VALID",
    "scope": "COMPLETE_WITHIN_WP3_SCOPE"
  },
  "relations": [
    {
      "site": { "text": "notify(amount)" },
      "status": "UNRESOLVED",
      "cause": "NONQUALIFYING_OR_PARAMETER_VALUE",
      "unknown_remainder": true
    }
  ]
}
```

`COMPLETE_WITHIN_WP3_SCOPE` refers to the selected bounded rules. It does not assert that every call is resolved. A consumer can retain this call as an unresolved observation instead of inventing a target or dropping it.

## Architecture and native contracts

Each module owns its intake, extraction, native representation and validation path:

| Module | Execution flow | Contract entry point |
|---|---|---|
| Java | Python preparation/launch → Maven intake and Eclipse JDT → Java assembly/validation → native package | [Native Schema 2.1](java/parser-schema/src/main/resources/META-INF/mono2micro/schema/2.1/bundle.schema.json) and [Java extensions/output](java/docs/real-project-analysis.md#native-output-and-meaning) |
| JavaScript | PowerShell launcher → Java host + Node/Babel worker → conservative resolution/validation → package/readback | [Native schema](javascript/src/main/resources/contracts/rc1/javascript-bundle-0.1.0-rc1.schema.json) and [output guide](javascript/docs/USAGE.md#native-output-and-inspection) |
| Go | Python/Bash orchestration → Go extraction → Java assembly/validation → native bundle | [Native consumer contract](go/docs/design/CONSUMER_CONTRACT_AND_METHOD_EN.md) and [current scope](go/docs/USAGE.md#native-output-and-status) |
| Python | Explicit source capture → CPython AST and bounded resolution → validated package → receiving reader | [Native contract and reader](python/docs/usage/USAGE.md#native-output-and-independent-reader); schema and receiving checks live in [common.py](python/src/m2m_python_parser/common.py) |

Similar field names or statuses do not imply interchangeable schemas. Follow each native contract when consuming or extending the output. The developer guides identify the extraction rules, fixtures, focused tests and downstream compatibility considerations for each module.

To use a validated package downstream, choose a workflow in the [Mono2Micro Benchmark](https://github.com/AliSajedifar/microservice-decomposition-benchmark). Its [method Adapter contracts](https://github.com/AliSajedifar/microservice-decomposition-benchmark/blob/main/adapter/docs/DATA_CONTRACTS.md) specify the accepted producer, source bindings and any required cohort evidence. Its [Baseline usage guide](https://github.com/AliSajedifar/microservice-decomposition-benchmark/blob/main/baseline-benchmark/docs/USAGE.md#from-your-python-source-to-a-result) demonstrates a fresh Python capture through all five families on Tide.

The study used the [four-language PetClinic applications](https://github.com/AliSajedifar/petclinic-cross-language-benchmark) as experimental subjects. You can also supply your own project through the language guides above. For the demonstrated parser revisions and the study's source snapshots, see the [research artifact guide](https://github.com/AliSajedifar/microservice-decomposition-benchmark/blob/main/docs/RESEARCH_ARTIFACTS.md).

Static analysis is not automatically a sandbox for arbitrary projects. In particular, [Java Maven metadata preparation](java/docs/real-project-analysis.md#what-metadata-evaluation-runs) can execute project tooling/extensions, and Go loading may require compiler/cgo tooling. Use trusted project build configurations and the documented preparation boundaries. Outputs can contain original source bytes and paths; semantic exclusion does not imply redaction.

## License

The repository's first-party implementation, documentation, tests, examples and synthetic fixtures are licensed under the [Apache License, Version 2.0](LICENSE) (SPDX: `Apache-2.0`), as selected by the owner. Each module retains its own license for standalone source copies: [Java](java/LICENSE), [JavaScript](javascript/LICENSE), [Go](go/LICENSE), and [Python](python/LICENSE).

Third-party components and copied material retain their applicable licenses, copyrights and attribution. The shared license does not replace Java's MIT/EPL/Apache notices, JavaScript's Bootstrap MIT terms, or separately installed dependencies' terms. Preserve the corresponding license and notice material with copies:

- [Java third-party notices](java/THIRD_PARTY_NOTICES.md), including the scoped EPL-2.0 JDT derivative.
- [JavaScript third-party notices](javascript/THIRD_PARTY_NOTICES_EN.md), including donor attribution and Bootstrap.
- [Go licensing and attribution](go/docs/USAGE.md#licensing-and-attribution) and [donor provenance](go/docs/donor-sources.json).
- [Python license scope](python/README.md#license).

The parser license does not grant rights in source supplied by users for analysis.
