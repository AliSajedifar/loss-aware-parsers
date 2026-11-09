# Hand-specified R5 controls

Written before accepting the corresponding mapper output. These fixtures are parsed as source data only.

- `{[prop]: _, nested: [first = outer, , ...others], ...remaining}` declares four individual bindings (_, first, others, remaining); prop is a read, and nested is a label. Its ordered object members are PROPERTY, PROPERTY, REST. The nested array members are ELEMENT, ELISION, REST, with an ASSIGNMENT default on first.
- The object assignment writes renamed, x and rest. Its name and nested labels are not reads. The member assignment writes obj[prop], while obj and prop are reads; x and rest are writes. Default outer remains a read.
- sample preserves four complete parameter occurrences; the first has a whole ASSIGNMENT pattern with its OBJECT target and nested default. local, next, later and args are separate bindings. The outer in the local default resolves to the program const, never the body's let. next's later use and selfDefault's self use retain parameter-order uncertainty. bodyOnly in missingDefault cannot resolve to the body's declaration.
- Catch destructuring declares caught and extra. Both var repeated occurrences share exactly one native binding. The for-of x target is a write.
- Empty [] has a zero-member ARRAY_ELEMENTS sequence. [x,] has one EXPRESSION; [,] one ELISION; [x,,] EXPRESSION/ELISION; [,,x,...tail] ELISION/ELISION/EXPRESSION/SPREAD. The comment/string/nested control has ELISION/EXPRESSION/EXPRESSION/SPREAD. The outer arrays initializer has six EXPRESSION slots.
- Elisions use the real comma ending the empty slot: offsets 1 in [,], 3 in [x,,], and 1/2 in [,,x,...tail]. Comments, string commas and nested commas do not become outer slots. No entity or reference is created for an elision. Trailing separators add no element.
- duplicate preserves DATA_PROPERTY/SPREAD/DATA_PROPERTY, including both same keys.
- picked from a destructured function value is not that function's declaration target. Its call remains unresolved with unknown runtime dispatch. The selfLexical default and laterDefault captured inside a parameter-default arrow preserve ORDER_DEPENDENT availability.
- ['😀',,] has EXPRESSION/ELISION with original UTF-8 offsets; a line-comment comma does not create an element. A var pattern inside a block retains the native program binding scope.
- In the non-strict CommonJS control, repeated function and repeated parameter declarations retain two binding-declaration occurrences each, sharing native identities only within the corresponding scope. A rest parameter can target an ARRAY pattern, and an object-assignment rest can target a MEMBER_TARGET.
- Negative controls keep record counts equal while replacing a nested pattern or elision with a duplicate of a different source occurrence; keyed closure must reject both. Native validation rejects wrong target roles, reordered members, missing nested links, wrong contexts, cyclic patterns and incomplete parameter links.
- A catch-pattern self-default keeps ORDER_DEPENDENT availability rather than asserting initialization success.
