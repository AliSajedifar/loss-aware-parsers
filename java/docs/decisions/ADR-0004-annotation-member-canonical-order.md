# ADR-0004: Canonical annotation member-value order and structural annotation-value paths

Status: IMPLEMENTED TECHNICAL CANONICALIZATION PENDING INDEPENDENT REVIEW.

This ADR is not scientifically approved, is not an oracle approval, and freezes nothing. It records a
technical canonicalization decision so that an independent reviewer can audit it.

## Context

`AnnotationFactRecord.memberValues` and `NestedAnnotationValue.memberValues` previously preserved the
order in which a frontend enumerated annotation members. Canonical JSON preserves array order, so two
frontends that visited the same annotation's members in different orders produced different canonical
scientific bytes for the same semantic annotation.

Separately, the coverage candidate key for an annotation value was built only from member names
(`...|member=<name>`). Inside an array of nested annotations, sibling elements legitimately repeat a
member name, so `@NamedQueries({@NamedQuery(name = "a"), @NamedQuery(name = "b")})` produced two
candidates with the same key. The declared annotation-value resolution denominator also failed to
recurse through array and constant nodes, so the declared and observed universes disagreed.

## Authoritative basis

- JPR-ANN-001 fixes annotation granularity as "annotation use and **member value**", and lists
  literals, arrays, enums, class literals, nested annotations and constants as the recursive value
  union. Member name/value pairs of one annotation use therefore form a semantic **mapping** keyed by
  member name; array values are an ordered element **sequence**.
- JPR-DET-001 requires that "nondeterministic native ordering is canonicalized, not trusted" and that
  "arrays use specified stable ordering".
- The determinism contract (specification Section 28) permits tool-native object IDs and in-memory
  enumeration to vary but states they "cannot reach canonical facts"; byte determinism requires
  canonical semantic JSON to be byte-identical under a specified key/array order.
- The representation ordering contract (specification Section 19) requires "object keys lexicographic
  in canonical payload".
- JPR-RES-001 lists "annotation value" as a resolution granularity; JPR-COV-001 requires a closed
  denominator per candidate universe and classifies an unexplained difference as SILENT_LOSS.

The specification does not spell out the annotation-member ordering rule literally. It does decide the
two facts the rule follows from: the member set is a mapping, and mappings are canonically ordered by
key.

## Decision

1. **Member mappings are canonically ordered by member name.** `AnnotationFactRecord.memberValues` and
   `NestedAnnotationValue.memberValues` are sorted by `memberName` in their constructors, so the
   representation itself is canonical rather than a comparator pretending order does not matter. The
   order is `String.compareTo` (UTF-16 code-unit order), deliberately the same total order the
   canonical JSON writer applies to object keys, so the mapping order and the canonical object-key
   order cannot diverge.
2. **A repeated member name is rejected.** A mapping cannot hold two values for one key, and a
   repeated key would leave the canonical order incomplete. This is a structural invariant, not a
   scientific judgement.
3. **Array value elements keep their element order.** `ArrayAnnotationValue.elements` is never
   reordered: `@A({1, 2})` and `@A({2, 1})` are different annotations.
4. **Raw evidence is untouched.** `AnnotationFactRecord.exactSourceSlice` and
   `AnnotationValueRecord.rawExpression` still carry lexical/source evidence verbatim. Canonicalising
   the mapping order never destroys source evidence.
5. **Annotation values carry deterministic structural paths.** Coverage candidate keys are built from
   `|member=<name>`, `|element=<index>` and `|constant` steps, so equal member names in different array
   elements cannot collide, array positions stay meaningful, and no frontend/native token contributes
   to any path.
6. **One traversal defines the annotation-value universe.** `AnnotationValueTraversal` (candidate side)
   and `AnnotationMemberOrder.flatten` (representation side) each define the recursive universe once.
   The declared resolution denominator, the observed candidate set, the FULL-mode completeness check,
   per-value validation and both validators read from those definitions instead of separate formulas.
7. **The JSON validator enforces the order on ingest.** Serialized bytes that present a member mapping
   in enumeration order are rejected at every nesting level, rather than accepted as an equally valid
   encoding. Array elements are deliberately not order-checked.

## Consequences

Semantically equivalent annotations with different frontend member enumeration order now serialize to
byte-identical canonical output, and an array of nested annotations with repeated member names is
accounted for exactly once per structural position.

Schema 2.x annotation bytes change for any bundle whose frontend did not already emit members in
canonical order. Schema 1.0 is unaffected and remains byte-identical to the locked baseline.

## What this ADR does not do

It does not validate any frontend as a parser, does not author or approve any B01-B06 expected fact,
does not approve or freeze an oracle, does not complete C01, and does not select a parser technology.
An independent reviewer must still confirm that the mapping-versus-sequence reading of JPR-ANN-001 and
the chosen total order are the ones the benchmark wants.
