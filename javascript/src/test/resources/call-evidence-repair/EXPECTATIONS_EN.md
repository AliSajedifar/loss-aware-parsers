# Frozen source meanings

The entire written function `exact`, anonymous arrow `() => 3`, and nested
function `inner` occupy their invocation's callee spans and have exact native
declarations. Their potential declared targets must be those declarations.
Optional execution does not change the runtime-dispatch UNKNOWN contract.

The conditional callee has two function values and must not select either.
The member `.call` must not be confused with the enclosed function expression.
The shadowed parameter and reassigned initializer must not inherit the original
function's complete target. The ordinary declaration remains resolvable.
The separate consumer's imported alias and object member both retain the exact
`untouched` declaration in provider.js.

The entire saved DecentCMS `transition.js` is a separately hashed real-source
control. Its outer function occupies bytes [435,1821); the invocation starts at
435. `setTimeout` has no source-proved declaration and stays uncertain.
These expectations and exact source hashes precede the first repaired output.
