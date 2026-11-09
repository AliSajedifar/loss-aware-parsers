# Independent expectations: data-only R8 controls

These new inputs have NOT been parsed or executed in the review environment. Qualify their grammar using the pinned production pipeline, never by running them as programs. Use MODULE for the two class controls and COMMONJS for dynamic-joins.cjs / dep.cjs, with all paths in the same explicit small root. Do not execute eval strings, require the fixtures, or instantiate their classes.

## Class initializer roots

Holder.Child is an authored field. Its value has a field INITIALIZER whose span is the written class expression. The calls chooseBase() in its heritage and chooseKey() in its member name evaluate as part of that outer initializer, not PROGRAM. The nested field's supply() has its own field-value initializer. Static-block supply() has the static-block initializer. Method-body supply() belongs to method(). The native CLASS scope's evaluation owner and invocation caller agree while retaining the appropriate lexical parent.

defaultClass's Klass default is a separate PARAMETER-owned initializer. Its chooseBase() and chooseKey() belong to that initializer; the written method body has its own executable. Preserve default lookup outside FUNCTION_BODY and the original R6 behavior. Never discard the class expression or move all calls to the surrounding function merely to pass an equality check. Existing arrow/function initializer cases must still pass.

## Private contexts

In PrivateOuter.build's Inner.read, object.#shared names the outer PrivateOuter declaration because Inner declares no matching private name. In InnerShadow.read the local #shared declaration shadows it. In InnerHeritage's extends expression, object.#Parent is interpreted in PrivateOuter's private environment, not the environment newly created for InnerHeritage's body. Identify these exact source declarations/context anchors in evidence. The lexical name context does not prove that object has the needed private brand or that a runtime access/heritage evaluation succeeds. Keep receiver/dispatch uncertainty.

A negative mutation that replaces outer declaration-context evidence with the nearest inner class must fail an independent semantic assertion (and the corresponding integrity rule where representable). Do not validate only that some class ID exists.

## Dynamic joins

Outside with, the safe require and the require after the with body retain the existing exact selected-inventory evidence for dep.cjs under COMMONJS. SafeClass retains the existing source-class heritage evidence for Base, without complete runtime dispatch claims.

Inside with, box can supply a different require or Base. Preserve every written occurrence and any matching literal-file/lexical-declaration candidate evidence. Do not assert a known CommonJS loader, unconditional dependency edge or proven superclass for those intercepted lookups. A lexical declaration of local within the body remains useful and resolved. No claim is made about which properties box actually has or whether the statements execute.

For defaultBeforeBodyEval, the outside reference in value = outside resolves to the outer const and its source-defined capture is retained. A potential body eval does not move that default into the body environment. After eval, the outside lookup in the body may be dynamically affected; do not force a closed target there solely from Babel's outer lexical binding. Keep the declared value parameter useful according to its actual environment rather than contaminating the whole file. Mapper/census observations must agree on real obligations, not by deleting the default occurrence or copying mapper outputs.

Mutations: replace an initializer caller with PROGRAM; replace a private context with the wrong class; mark intercepted loader/heritage as established; delete/misbind the parameter-default capture. Each must fail a distinguishing expected-meaning assertion. Keep the prior R7 negative controls for missing field/static block, wrong environment, safe with-local loss and write ordering.

## Index cleanup acceptance

P01 must preserve all positive and negative validation behavior and in-build output determinism. An index belongs to one validation call, never a reusable answer to a mutated bundle. No exact performance threshold or cross-build hash equality is an acceptance criterion.
