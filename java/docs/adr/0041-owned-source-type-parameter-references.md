# ADR 0041: Owned source type parameters in structural references

Status: Bounded initial engineering correction; no benchmark or Adapter adoption.

## Problem and decision

JDT supplies a nonrecovered binding for the method type variable in `ServiceLocator.getService`.
The previous mapper displayed its erasure as `java.lang.Object`, had no declaration target for
the variable itself, and left four structural source occurrences unresolved.

Reuse the Java static-semantics extension declaration record with the additive kind
`TYPE_PARAMETER`. It is not a base entity or a `JavaTypeRecord`. Its stable identity includes
the existing file identity, exact owner identity, source ordinal, name and declaration span.
`declared_type_syntax` and reversible source spans preserve the authored parameter and bounds.
Existing structural occurrences preserve explicit bound types with their own resolution states.
The optional `type_parameter_erasure` is separate native evidence, populated only when the
native erasure and bounds are not recovered. An unbounded variable can have the erasure
`java.lang.Object`; its reference target remains its owned type-parameter declaration.

The declaration binding must be a nonrecovered native type variable whose native owner equals
the actual source declaration binding. Its exact binding alias, never a name lookup, joins
structural occurrences to the declaration during extraction. Callback tokens and native aliases
do not enter the canonical target. Class and method variables with the same spelling remain
distinct. Missing declarations and recovered upper bounds remain uncertain.

## Validation and contract

Schema revision r3 adds this declaration kind and optional erasure field. The r2 schema bytes,
hash and historical loader remain unchanged. Native scientific package validation loads the
checksummed r3 contract. Existing payload and profile versions remain v1: this is an additive
declaration vocabulary and field, not a renamed analysis mode.

Typed, JSON and streaming referential-integrity validators accept a type-parameter target only
in structural type positions, with a unique declaration, admitted local owner, the same file,
matching source spelling and lexical containment. A closer same-named parameter rejects an
outer target. Existing entity-kind checks continue for all other references. The pre-localization
typed gate defers only scope-decision closure, as it already does for other local references;
the final gates require closure. The independent AST census now observes each parameter
declaration and its ownership before canonical mapping.

## Bounded applicability check and limits

A negative regression demonstrated that JDT can return a nonrecovered method binding for
`AtomicReference<String>.set(1)`. A conservative guard rejects a provably incompatible argument
against an already selected, instantiated, non-varargs, nongeneric method on a known
parameterized receiver. It selects no alternative target and does not resolve missing generic
arguments, captures, wildcards, external hierarchies or overloads.

The AcmeAir `AtomicReference<ObjectGrid>` argument-bearing calls remain unresolved: Java 8
signatures establish the declaration family, but there is no nonrecovered selected method and
the missing external substitution is not established. No ObjectGrid search or substitution is
part of this change.

This correction represents the requested source structural type-variable positions. It is not a
general Java generic type algebra or a claim that the base Schema 2.1 field/reference contracts
can reference extension declarations. Those base contracts remain conservative. Array, capture,
wildcard and cross-file generic substitution are not newly claimed. The environment completeness
guard and native FULL/DEGRADED predicate are unchanged.

Validation: the focused `SourceTypeParameterIntegrationTest` covers owned/shadowed variables,
bounded and unbounded erasure, unavailable bounds and undeclared variables, typed reconstruction,
schema/JSON round trip, wrong-owner and dangling-target rejection, and applicable/inapplicable
parameterized calls. Exact run receipts and any failed attempts accompany the engineering closeout.
