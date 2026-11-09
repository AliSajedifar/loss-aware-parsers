# Pinned standalone JDT compatibility

This module supplies the only JDT Core classes in the parser runtime. It builds a small
change to Eclipse JDT Core **3.46.0** from source and retains the remaining upstream class
and resource bytes. ECJ stays at **3.46.0** and is included in the same unsigned provider JAR. The ordinary frontend uses public JDT APIs;
this isolated, explicitly maintained derivative is the internal compatibility boundary.

## Reproduced cause and change

On JDK 21, the selected-release classpath contains the genuine `ct.sym` binary signatures.
For release 9 or later, upstream `ASTParser.checkForSystemLibrary` demands a `java.base`
module descriptor. The standalone, flattened public-signature view has real `Object` and
`String` but no module descriptor, so parsing throws `Missing system library` before normal
binding lookup. Release 8 and the current release 21 host image do not take that failing path.

The local change retains the guard. Only when there is no project and no system module,
it initializes the supplied classpaths and requires genuine binary `java/lang/Object`
and `java/lang/String`, checking their binary names. Source stand-ins and incomplete or
empty environments are rejected. No host image, synthetic platform type, reflection or
private resolver mutation is added. Project-backed and ordinary host-image checks retain
the upstream behavior. The selected-release inventory and bytes remain the adapter's job.

[Eclipse issue 4919](https://github.com/eclipse-jdt/eclipse.jdt.core/issues/4919) and the
[SonarSource standalone integration](https://github.com/SonarSource/sonar-java-jdt) identify
this boundary. The SonarSource branch had moved to 3.47.0 when checked. Its project-only
check is a compatibility lead, not the adopted patch: this integration adds the binary-core
invariant against the installed 3.46.0 source instead of simply deleting the standalone guard.

## Exact provenance and licensing

- Upstream: `org.eclipse.jdt:org.eclipse.jdt.core:3.46.0`.
- Core source revision: `247b3dbfeb183cc6fc364722953862664210d516`.
- [Original ASTParser.java](https://github.com/eclipse-jdt/eclipse.jdt.core/blob/247b3dbfeb183cc6fc364722953862664210d516/org.eclipse.jdt.core/dom/org/eclipse/jdt/core/dom/ASTParser.java).
- ECJ upstream revision: `ef3d6f2115df89d7964bc13aa363ab8d6bd21256`. Its classes are unchanged.
- Original source Git blob: `06ea754503cf4f3bf435a4d2ceb60b352dbc5a63`.
- Original source SHA-256: `98e7a8ddd9f142fd6bff90649fc8cc09edaee00b9016935705001961c315d7c4`.
- [Source archive](https://repo.maven.apache.org/maven2/org/eclipse/jdt/org.eclipse.jdt.core/3.46.0/org.eclipse.jdt.core-3.46.0-sources.jar)
  SHA-256: `e586425cbc8846de25ad3389c8298674e09ca4114c7aa8541e6c469855ffd1c4`.
- Copyright IBM Corporation and others; original header and contributors retained.
  [EPL-2.0](../../../LICENSES/EPL-2.0.txt) applies to this JDT derivative. The parser's
  first-party material is separately licensed under [Apache-2.0](../../../LICENSE).

The POM unpacks the pinned core and ECJ artifacts during `generate-resources`, excludes its
`ASTParser.class` and generated companion, compiles the supplied modified source and packages one replacement core/compiler
JAR. The default JAR goal is bound to `process-classes` (also reached by `package`), so reactor
`test` uses a real checksummed dependency JAR, preserving the frontend descriptor contract.
The original signed manifest and signature files are excluded because Eclipse's
signature cannot attest this derivative. Both original `about.html` notices are retained under `META-INF/upstream-jdt-core/` and
`META-INF/upstream-ecj/`, along with a scoped local notice and full EPL text. The core root
`about.html` and tooling metadata remain; ECJ's colliding `.api_description` and `eclipse.inf`
are omitted. There is no original core or ECJ JAR runtime dependency and no duplicate-class
ordering requirement. Core and ECJ share four packages: keeping signed ECJ next to rebuilt
unsigned core was independently reproduced to cause a signer mismatch when loading
`CharOperation` followed by `IScanner`. Combining their non-overlapping classes in this
one provider avoids that invalid classloader state; both upstream versions remain pinned. This derivative is not an OSGi drop-in replacement.

## Maintenance and acceptance

Do not bump `eclipse-jdt.version` alone. Match the upstream source archive, SCM revision,
core and ECJ versions, dependency closure and the guard implementation. Review the small
source diff against the pinned original. Rebuild from a clean checkout; confirm every upstream class outside ASTParser and its generated companion is byte-identical and only one provider of each JDT class is on the runtime.
A future upstream fix may replace this module after the same discriminating checks pass.

`JdtSelectedPlatformTest` checks real binary Object/String and an ordinary String method,
release-17 rejection and release-21 acceptance of `Thread.startVirtualThread`, release-8
rejection of `String.isBlank`, repeated mixed releases, hidden host-internal types, empty or
incomplete libraries, damaged cache entries and one JDT provider. Keep the full
`JdtProjectIsolationTest` and `ResolutionOnlyBuildUnitProjectionIntegrationTest` unchanged in
selection; run the complete strict reactor, packaged selection, Python tests and tiny real
release17/release21 prepare/analyze/native-readback routes after changing this boundary.

The selected-view cache includes the release, resolved archive path and SHA-256. A reused
view must have the exact marker and original Object/String signature hashes. Public symbol
identities remain release-based; machine-specific archive paths do not enter semantic IDs.
This signature classpath supports the declared classpath profile, not arbitrary JPMS graphs.
