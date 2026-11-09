# ADR 0040: selected platform signatures and source-owned enum helpers

Status: accepted for bounded engineering source analysis; no campaign or Adapter adoption.

The standalone JDT ASTParser hosted on JDK 21 includes the host boot image when
`includeRunningVMBootclasspath` is true. A compiler release-8 option and a later
ct.sym allowlist do not supply removed Java 8 declarations. A source-first probe
reproduced missing JAXB types and, with the same host, resolved them using the
installed ct.sym release-8 signature bytes. The latter view also rejects the
post-Java-8 String.isBlank method before neutral mapping.

For a supported earlier platform release, the frontend now materializes only that
release's unmodified public ct.sym members within its isolated session. It maps
the archive .sig suffix to .class for the compiler's classpath lookup; no class
contents, declarations, method bodies or stubs are generated. The selected view
precedes declared application binaries and replaces the host boot image. The
current release retains the running image. Existing release membership checks,
binding recovery, source visibility and input validation remain active. Runtime
and input receipts must pin the actual ct.sym bytes and frontend implementation.

JLS 8.9.3 defines public static values() and valueOf(java.lang.String) for each
source enum. Both now have ordinary executable identities under that exact enum,
LANGUAGE_IMPLICIT origin and no authored body, declaration span or source slice.
Their ordered parameters participate in identity. Exact native method-declaration
keys supply local aliases; the existing cross-unit localizer performs the join.
Return-type evidence is kept in the native sidecar, not invented source syntax.
The independent syntax census expects both helpers and projection reconciles them.
This extends the older constructor-only implicit-member scope without editing its
historical oracle. It does not conflate the helpers with java.lang.Enum.valueOf.
Calls with unproved enum argument applicability remain unresolved even if JDT
returns a candidate declaration for erroneous syntax.

For partial generic context, a nonrecovered native method declaration can retain
its identity independently of its recovered instantiated owner. A null binding
may additionally recover an exact receiver-declared public final zero-argument,
non-varargs, nongeneric method when it is the unique native declaration and the
selected platform permits it. Missing type substitutions remain uncertain. There
is no name-only type lookup, inherited Throwable fallback or promotion of missing
vendor overload/hierarchy evidence. Methods requiring uncertain arguments remain
unresolved in this bounded rule.

AnalysisModePolicy and ExternalDependencyContext are unchanged. An INCOMPLETE
external environment independently requires DEGRADED, alongside the remaining
call, field, annotation and structural reference conditions. A successor AcmeAir
pair is a separate result; prior four FULL subjects retain their original producer.

Primary normative references: [JLS 8.9.3](https://docs.oracle.com/javase/specs/jls/se8/html/jls-8.html#jls-8.9.3)
and [JDT ASTParser.setEnvironment](https://help.eclipse.org/latest/topic/org.eclipse.jdt.doc.isv/reference/api/org/eclipse/jdt/core/dom/ASTParser.html).
