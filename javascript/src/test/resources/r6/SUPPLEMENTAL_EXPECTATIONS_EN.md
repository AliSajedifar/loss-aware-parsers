# Additional distinguishing controls for C01–C02

The two packet controls remain byte-for-byte unchanged. All fixture files are source data only and are never executed.

`spelling-controls.js` uses the braced escape for c and a supplementary scalar identifier. Those declarations and their ordinary-spelling reads must share native bindings. Its program a and the function's escaped a must remain different bindings despite equal semantic names. The decomposed identifier e + combining acute and the composed é remain different; normalization is forbidden. A mutation linking the program a pattern to the inner a binding must fail owner integrity, despite equal spelling meaning. Wrong names, cross-file/wrong-name targets and missing declaration links also remain invalid.

`invalid-escape.js` has an out-of-range Unicode escape. `invalid-reserved.js` escapes the reserved word if. `invalid-identifier.js` escapes a digit in the identifier-start position. Each must preserve its parse diagnostic and fail to introduce a successful declaration/binding. Babel's recovery can retain invalid identifier nodes: the worker must reject those recovered units for semantic admission while preserving other recovery behavior.

`catch-shadow-controls.js` protects native lookup inside a nested function located in a catch default. The second parameter's first reference targets that function's first parameter, and the again default's localName targets the named function expression's local binding. Neither may be replaced by the same-named program declaration. The original nested-catch control separately requires the default's scopeValue to target the program const, the body use to target the body var, an outer-source capture, and a direct caughtSelf default to retain its catch target and ORDER_DEPENDENT availability.

The two new production-path test methods share each analysis result across their related assertions. The final standalone correction fixture combines all seven files, including the three intentional parse failures; valid files must retain their successful native facts.
