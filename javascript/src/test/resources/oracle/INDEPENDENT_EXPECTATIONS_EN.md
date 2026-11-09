# M1 — Independent Source-to-Output Expectations R2

Date: 2026-09-16  
Status: `HAND_AUTHORED_EXPECTATIONS — NO_PARSER_OR_TEST_EXECUTION`

## 1. Purpose and exact source basis

Keep the existing M0 eighteen-root symbolic package as a shape example. This additional oracle addresses the decisive cross-file/callable/closure/CommonJS/Vue relationships required by the staged M1 path. It is not a complete native package, a generated golden snapshot, or a claim to cover all JavaScript. Later M2–M4 cases still complete the wider obligations.

`ORACLE_SOURCE_DEFINITIONS_R2_EN.json` supplies the exact original text, UTF-8 base64, lengths and hashes for four **document-defined** inputs. They are not obtained from a subject checkout. The arithmetic is independent of a mapper and does not execute JavaScript. All four texts together contain 570 original bytes. Supporting literal context metadata is defined below; the eventual fixture remains within the existing eight-file/64-KiB envelope. No .js/.cjs/.vue files or test runner are created in this packet.

All plain sources use UTF-8 without a BOM and LF, including the final newline. Widget.vue uses a leading UTF-8 BOM and CRLF throughout. The JSON data is authoritative for exact text; the readable blocks below display ordinary line breaks.

### lib.js

```javascript
export function identity(value) {
  return value;
}
export function makeBox(Base, seed) {
  return class extends Base {
    read() { return seed; }
  };
}
```

### main.js

```javascript
import { identity, makeBox } from './lib.js';
export function apply(callback, value) {
  return callback(value);
}
identity(2);
```

### legacy.cjs

```javascript
function keep(value) { return value; }
module.exports = keep;
return;
```

### Widget.vue

```html
<template><span>🙂</span></template>
<script>
import { identity } from './lib.js';
export default { methods: { echo(value) { return identity(value); } } };
</script>
<style>span { display: block; }</style>
```

## 2. Literal context rules, not executed configuration

Use one document-defined SCRIPT_ROOT unit and one physical source-file record for each of the four inputs. The browser context admits lib.js/main.js as MODULE and the ordinary Widget.vue script as MODULE, with strict module semantics and no JSX needed for these particular inputs. The server context admits legacy.cjs as COMMONJS, source-directed strictness and top-level return. The source role is EXAMPLE; origin and ownership are HANDWRITTEN/FIRST_PARTY for this authored document example only.

Static relative module resolution has an explicit base at the importing file directory, exact extension-bearing paths and a closed inventory containing these four files. No alias, external dependency, application build, loader or configuration is executed. The path ./lib.js resolves to that recorded input. This oracle does not claim runtime interoperability of an application. Source-file identity is not duplicated to create contexts.

Vue extraction inventories template/script/style and analyzes only the ordinary script under the declared minimum. Preserve PARTIAL whole-container coverage for deferred template semantics separately from fully parsed native script. The template emoji is not a JavaScript literal. The STYLE region does not become JavaScript source.

## 3. Independently required positive facts and distinguishing negatives

| Expectation | Required source/contract meaning | Mutation that must fail | Existing check / stage |
|---|---|---|---|
| P1 — byte and context custody | Exactly four document-defined physical file records; their hashes/text and contexts agree. Widget has BOM/CRLF/non-BMP evidence. | Duplicate Widget bytes for a second context; replace original offsets with UTF-16 offsets. | AC01/AC03/AC08, M1 |
| P2 — known internal module | main.js and the Vue script both retain their written import clauses and resolve ./lib.js to the same physical file under their admitted context. | Leave the independently known target unresolved; use the parser launch directory instead of the explicit resolution base. | AC07/AC12, M1 seed then M3 |
| P3 — known callable declaration | Each written identity(...) call links through the lexical/import binding to the source identity executable in lib.js; known declared origin is separate from runtime dispatch. Default dispatch remains UNKNOWN/UNENUMERATED. | Treat an import binding itself as an executable, or declare the runtime target set COMPLETE merely because the declaration is known. | AC05/AC07/AC12, M1 |
| P4 — parameter is not a callable target | callback(value) resolves the lexical callback name to the apply parameter binding. The actual callable declaration is unestablished: use truthful UNRESOLVED static result/cause/evidence and required diagnostic; dispatch remains UNKNOWN. | Turn the parameter binding into a function declaration or a complete empty runtime set. | AC05/AC07, M1 seed then M2 |
| P5 — anonymous derived class and capture | makeBox contains a genuinely anonymous class. read is owned by that class with CLASS_PROTOTYPE home-object meaning. Its seed read captures the enclosing seed binding. Base resolves lexically to the factory parameter, not to a proved superclass declaration. | Invent a class name, owner read by makeBox instead of the class, or invent a source constructor. | AC04/AC05/AC09, M1 selected seam then M2 |
| P6 — CommonJS goal survives | legacy.cjs retains its ordinary keep function and environment-bound module.exports write; the final return is admitted by the recorded COMMONJS profile. There is no authored wrapper. | Parse as MODULE/SCRIPT and relabel the recovery FULL; reconstruct the goal from an AST script flag; fabricate a wrapper executable. | AC02/AC07, M1 |
| P7 — object method, not Java class | Vue echo is a method of the nested methods object literal with OBJECT_LITERAL home object; its local parameter/use and identity call remain source anchored. | Classify the object as a Java/native class or give echo an unrelated class owner. | AC04/AC08, M1 selected seam then M2/M4 |
| P8 — independent closure | Candidates for the selected declarations, uses, sites and source regions are observed independently of emitted mapper records; details and mirrors do not inflate source counts. | Remove an occurrence and replace it with a duplicate while preserving aggregate totals, or derive expected owners from mapper handles. | AC09, M1 onward |

The table is a set of decisive assertions, not a complete census table for the four files. Do not invent expected total counts for other families. M1 must form and check the actual full native candidate universe under the admitted fixture profile. Larger support obligations retain M2–M4 completion; no hard case is removed because the first seed is narrow.

Additional existing small variants (not new campaign stages) cover EJS control across markup, Pug CRLF/expression boundaries, duplicate Vue blocks, JSX-in-.js, ordered duplicate properties/spreads, alias-only changes and shadowed/member require. Those remain the FE/BUILD tiny seam checks.

## 4. An exact coordinate assertion without running a parser

For the entire Vue import statement, including its semicolon, the document-defined byte arithmetic gives:

| Coordinate system | Half-open range |
|---|---|
| Original UTF-8 bytes, including BOM | [53, 89) |
| Decoded-file UTF-8 bytes, excluding BOM | [50, 86) |
| Decoded-file UTF-16 units | [48, 84) |
| Script-content-local UTF-16 units, including its initial CRLF | [2, 38) |

The RC1 position is line 3, scalar columns 0–36. The four offset systems are not interchangeable. The host derives the final original/decoded-byte span; the worker does not claim independent custody of a BOM it was not sent. A local offset inside a surrogate pair must be rejected in the separate AC01 negative.

## 5. Boundary controls reuse this input, not more infrastructure

Within the same real composed fixture, perform only the relevant later authorized mutations: incomplete input versus INPUT_END, wrong input/profile hash, extraction-local handle reused in analysis, wrong owner/target, reordered semantic array, missing candidate and truncated result. They must not publish a successful unclosed unit. A parameterized set can share one worker and fixture setup. Do not import a generic mutation-testing platform.

Alias-only modification belongs to a small M3 variant. The unchanged syntax may be reusable, but a changed resolver profile changes context identity and requires rekeyed final facts/references under RDY-03. Compare native semantic results independently; no stale canonical package is accepted by a reused timestamp.

At publication, validation phase measurements appear before PRE_INDEX cutoff. Index/publication/published-readback measurements are in the separately bound receipt. A receipt is not actual native-consumer acceptance. The intended actual_intake_status remains NOT_EXECUTED until that separate real path is authorized and run.

All positive expectations and negative controls above remain UNEXECUTED. Byte arithmetic is not a schema PASS, parser output or benchmark. Source definitions do not instantiate missing runtime artifact, dependency-lock, native identity or validator-evidence slots.

## 6. Basis

Derived as new design examples from RC1 §§4–11, FE §§5–10, BUILD M1–M4 and AC01–AC12, and the owner's explicit known-declaration/unknown-dispatch rule. These examples are not new observations of the five subjects. The original one-binding symbolic specimen retains its narrower stated meaning.
