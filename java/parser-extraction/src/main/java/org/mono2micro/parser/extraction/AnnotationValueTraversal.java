package org.mono2micro.parser.extraction;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import org.mono2micro.parser.frontend.AnnotationValueCandidate;
import org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate;

/**
 * Single authoritative semantic traversal of one annotation's member-value tree.
 *
 * <p>Every reachable {@link AnnotationValueCandidate} is one resolution candidate (JPR-ANN-001
 * granularity: "annotation use and member value"; JPR-RES-001 granularity includes "annotation
 * value"). The traversal assigns each node a deterministic structural path built only from semantic
 * ingredients:
 *
 * <ul>
 *   <li>{@code |member=<name>} for a member of an annotation mapping;
 *   <li>{@code |element=<index>} for one element of an ordered array value;
 *   <li>{@code |constant} for the value a resolved constant reference unwraps to.
 * </ul>
 *
 * <p>The array index is what keeps {@code @NamedQueries({@NamedQuery(name="a"),
 * @NamedQuery(name="b")})} from collapsing: both nested annotations carry a member called
 * {@code name}, and without the enclosing array position their coverage candidate keys would
 * collide. No frontend/native token contributes to a path, so structural paths stay
 * tool-independent, and the enumerated path set is independent of member enumeration order.
 *
 * <p>Because {@link #count(List)} and {@link #paths(List, String)} walk the same recursion that
 * {@code StandardExtractor} uses to mint candidates, the declared resolution denominator and the
 * observed candidate universe are derived from one definition instead of two drifting formulas.
 */
public final class AnnotationValueTraversal {
    private AnnotationValueTraversal() { }

    /** Structural path of one member inside the mapping rooted at {@code parentPath}. */
    public static String memberPath(String parentPath, String memberName) {
        return parentPath + "|member=" + memberName;
    }

    /** Structural path of one element of the ordered array value at {@code parentPath}. */
    public static String elementPath(String parentPath, int index) {
        return parentPath + "|element=" + index;
    }

    /** Structural path of the value a constant reference at {@code parentPath} unwraps to. */
    public static String constantPath(String parentPath) {
        return parentPath + "|constant";
    }

    /**
     * Number of annotation-value resolution candidates reachable from {@code memberValues}. This is
     * the authoritative annotation-value contribution to the {@code RESOLUTION/attempt} denominator.
     */
    public static long count(List<AnnotationValueCandidate> memberValues) {
        long[] total = {0};
        forEach(memberValues, "", (path, candidate) -> total[0]++);
        return total[0];
    }

    /** Number of canonical value positions, including array elements and unwrapped constants. */
    public static long structuralCount(List<AnnotationValueCandidate> memberValues) {
        return memberValues.stream().mapToLong(AnnotationValueTraversal::structuralMemberCount).sum();
    }

    private static long structuralMemberCount(AnnotationValueCandidate candidate) {
        return 1 + structuralChildCount(candidate.normalizedValue());
    }

    private static long structuralChildCount(NormalizedAnnotationValueCandidate value) {
        return switch (value) {
            case NormalizedAnnotationValueCandidate.NestedAnnotation nested -> nested.memberValues().stream()
                    .mapToLong(AnnotationValueTraversal::structuralMemberCount).sum();
            case NormalizedAnnotationValueCandidate.Array array -> array.elements().stream()
                    .mapToLong(element -> 1 + structuralChildCount(element)).sum();
            case NormalizedAnnotationValueCandidate.Constant constant -> 1 + structuralChildCount(constant.value());
            case NormalizedAnnotationValueCandidate.Literal ignored -> 0;
            case NormalizedAnnotationValueCandidate.EnumConstant ignored -> 0;
            case NormalizedAnnotationValueCandidate.ClassLiteral ignored -> 0;
        };
    }

    /** Structural paths of every reachable candidate, in deterministic traversal order. */
    public static List<String> paths(List<AnnotationValueCandidate> memberValues, String parentPath) {
        List<String> paths = new ArrayList<>();
        forEach(memberValues, parentPath, (path, candidate) -> paths.add(path));
        return List.copyOf(paths);
    }

    /** Visits every reachable candidate with its structural path. */
    public static void forEach(List<AnnotationValueCandidate> memberValues, String parentPath,
                               BiConsumer<String, AnnotationValueCandidate> visitor) {
        for (AnnotationValueCandidate candidate : memberValues) visitMember(parentPath, candidate, visitor);
    }

    private static void visitMember(String parentPath, AnnotationValueCandidate candidate,
                                    BiConsumer<String, AnnotationValueCandidate> visitor) {
        String path = memberPath(parentPath, candidate.memberName());
        visitor.accept(path, candidate);
        visitNormalized(path, candidate.normalizedValue(), visitor);
    }

    private static void visitNormalized(String parentPath, NormalizedAnnotationValueCandidate value,
                                        BiConsumer<String, AnnotationValueCandidate> visitor) {
        switch (value) {
            case NormalizedAnnotationValueCandidate.NestedAnnotation nested -> {
                for (AnnotationValueCandidate member : nested.memberValues())
                    visitMember(parentPath, member, visitor);
            }
            case NormalizedAnnotationValueCandidate.Array array -> {
                for (int index = 0; index < array.elements().size(); index++)
                    visitNormalized(elementPath(parentPath, index), array.elements().get(index), visitor);
            }
            case NormalizedAnnotationValueCandidate.Constant constant ->
                    visitNormalized(constantPath(parentPath), constant.value(), visitor);
            case NormalizedAnnotationValueCandidate.Literal ignored -> { }
            case NormalizedAnnotationValueCandidate.EnumConstant ignored -> { }
            case NormalizedAnnotationValueCandidate.ClassLiteral ignored -> { }
        }
    }
}
