package org.mono2micro.parser.representation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;

/**
 * Canonical treatment of annotation member-value mappings and the recursive annotation-value tree.
 *
 * <p>JPR-ANN-001 defines annotation granularity as "annotation use and member value": the member
 * name/value pairs of one annotation use form a semantic mapping keyed by member name, not an
 * ordered sequence. JPR-DET-001 requires that "nondeterministic native ordering is canonicalized,
 * not trusted", and the representation ordering contract requires object keys to be lexicographic
 * in the canonical payload. Because the canonical JSON form serialises the mapping as an array and
 * canonical JSON preserves array order, the mapping has to be canonically ordered in the
 * representation itself, otherwise frontend enumeration order reaches canonical scientific bytes.
 *
 * <p>Array annotation <em>values</em> are a different construct: {@code @A({1, 2})} is a genuinely
 * ordered element sequence, so {@link ArrayAnnotationValue#elements()} is never reordered here.
 * Raw lexical evidence ({@code AnnotationFactRecord.exactSourceSlice} and
 * {@code AnnotationValueRecord.rawExpression}) is untouched: canonicalising the mapping order never
 * destroys source evidence.
 *
 * <p>Status: IMPLEMENTED TECHNICAL CANONICALIZATION PENDING INDEPENDENT REVIEW.
 */
public final class AnnotationMemberOrder {
    /**
     * Total order over member names. Deliberately {@link String#compareTo}, which is the same
     * UTF-16 code-unit order the canonical JSON writer applies to object keys, so the mapping order
     * and the canonical object-key order cannot diverge.
     */
    private static final Comparator<AnnotationValueRecord> CANONICAL =
            Comparator.comparing(AnnotationValueRecord::memberName);

    private AnnotationMemberOrder() { }

    /**
     * Returns the member mapping in canonical member-name order, independent of the order in which
     * a frontend enumerated the members.
     *
     * @throws IllegalArgumentException if a member name repeats, because a mapping cannot carry two
     *         values for one key and a repeated key would leave the canonical order incomplete
     */
    static List<AnnotationValueRecord> canonical(List<AnnotationValueRecord> memberValues, String owner) {
        if (memberValues == null) throw new IllegalArgumentException(owner + " memberValues is required");
        List<AnnotationValueRecord> sorted = new ArrayList<>(memberValues.size());
        for (AnnotationValueRecord value : memberValues) {
            if (value == null) throw new IllegalArgumentException(owner + " memberValues cannot contain null");
            sorted.add(value);
        }
        sorted.sort(CANONICAL);
        for (int index = 1; index < sorted.size(); index++) {
            if (sorted.get(index - 1).memberName().equals(sorted.get(index).memberName()))
                throw new IllegalArgumentException(owner + " repeats annotation member name: "
                        + sorted.get(index).memberName());
        }
        return List.copyOf(sorted);
    }

    /**
     * Every annotation-value node reachable from {@code memberValues}, recursing through nested
     * annotations, ordered array elements and constant wrappers. This is the single authoritative
     * definition of the annotation-value universe on the representation side: the resolution
     * denominator, the FULL-mode completeness check and per-value validation all read from it, so a
     * nested value inside an array cannot be silently skipped by one of them.
     */
    public static List<AnnotationValueRecord> flatten(List<AnnotationValueRecord> memberValues) {
        List<AnnotationValueRecord> flattened = new ArrayList<>();
        collect(memberValues, flattened);
        return List.copyOf(flattened);
    }

    /** Size of the reachable annotation-value universe. */
    public static long count(List<AnnotationValueRecord> memberValues) {
        return flatten(memberValues).size();
    }

    /** True when any reachable annotation-value node matches, using the same recursive universe. */
    public static boolean anyMatch(List<AnnotationValueRecord> memberValues,
                                   Predicate<AnnotationValueRecord> predicate) {
        return flatten(memberValues).stream().anyMatch(predicate);
    }

    private static void collect(List<AnnotationValueRecord> memberValues, List<AnnotationValueRecord> into) {
        for (AnnotationValueRecord value : memberValues) {
            into.add(value);
            collect(value.normalizedValue(), into);
        }
    }

    private static void collect(AnnotationNormalizedValue value, List<AnnotationValueRecord> into) {
        switch (value) {
            case NestedAnnotationValue nested -> collect(nested.memberValues(), into);
            case ArrayAnnotationValue array -> {
                for (AnnotationNormalizedValue element : array.elements()) collect(element, into);
            }
            case ConstantAnnotationValue constant -> collect(constant.value(), into);
            case LiteralAnnotationValue ignored -> { }
            case EnumAnnotationValue ignored -> { }
            case ClassLiteralAnnotationValue ignored -> { }
        }
    }
}
