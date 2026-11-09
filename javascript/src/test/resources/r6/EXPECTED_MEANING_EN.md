# Hand-specified meaning, not output-derived expectations

These two files are source data only. Do not execute them. Parse with the existing MODULE profile, pinned Babel and production pipeline. No parser build, test or execution of these controls occurred in the review environment.

## C01: escaped identifiers

`\u0061` denotes semantic identifier `a`, but the literal six-character spelling remains the exact authored source slice. The declaration, ordinary `a` read and final escaped assignment target refer to the same binding. The assignment target is WRITE; its object property label `value` is not a variable read. `\u0062` introduces parameter-pattern binding `b`; the body use resolves to it. The two `var` occurrences introduce one binding named `repeated` and retain two declaration occurrences. Do not merge distinct same-named bindings from different scopes.

Preserve original source bytes, all exact slices, spans, declaration occurrences and binding identity based on semantic identifier meaning. The raw spelling is not the identity string. Do not apply NFC/NFKC or general string-literal unescaping to identifiers. Both legal Unicode-escape syntaxes may be checked within the same tiny control. Invalid escape/reserved-word syntax must not become a successful declaration. Retain existing negative controls against genuinely wrong names/targets; do not solve the issue by dropping name integrity checks altogether.

## C02: nested default inside catch

At `value = scopeValue`, the `scopeValue` reference must target the top-level `const scopeValue`. The function-body `var scopeValue` is not visible to that parameter initializer. At `return value + scopeValue`, `value` targets the function parameter, and `scopeValue` targets the function-body var. These are distinct binding identities even though the spelling of `scopeValue` is the same.

Do not assert that a function is invoked or that the literal values 7/99 are runtime results. Preserve the corresponding source capture where established, and do not create a host-local binder. A negative expectation that selects the body binding for the default must fail the independent expected-target assertion even if schema, counts and reference types still pass.

The direct catch self-default `caughtSelf = caughtSelf` still resolves to its catch binding with ORDER_DEPENDENT availability; it must not regress to an outer binding or a proved initialized value. Retain the existing parameter-shadowing/default-scope tests. The patch must respect native intervening function-parameter/local-name scopes; a catch fix cannot indiscriminately prefer outer bindings either.
