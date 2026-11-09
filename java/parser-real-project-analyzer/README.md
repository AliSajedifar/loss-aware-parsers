# Subject-neutral real-project analyzer

For setup, preparation and execution, follow the [root quickstart](../README.md#quickstart) and [user guide](../docs/real-project-analysis.md). The implementation map and focused tests are in the [developer guide](../docs/DEVELOPMENT.md).

This module packages the thin analyzer JAR and adjacent `target/lib/` runtime. The recommended scripts prepare a clean Maven subject with native intake and current runtime bindings, then invoke exactly:

```text
org.mono2micro.parser.validation.harness.RealProjectAnalyzer <subject-authority-file> VALIDATED_ANALYSIS_PACKAGE
```

The scripts supply the executable and complete file-only classpath. Do not omit the checkpoint: the historical single-argument form continues into receiver projection and decomposition. `PrepareRealProjectAnalysis` only prepares; `ValidateAnalysisPackage` only reads a published native package. Neither changes extraction or resolution algorithms.

The authority binds subject identity, roots, build and dependency metadata, JDT/schema/JVM/runtime pins, two fresh-process repetitions and a create-once output directory. The parent verifies runtime, executes workers, requires source/coverage/schema/semantic/readback/sidecar/repeatability closure and publishes the native checkpoint. Output layout and configuration are documented once in the user guide. Only the parser-only helper route is documented for this source candidate.
