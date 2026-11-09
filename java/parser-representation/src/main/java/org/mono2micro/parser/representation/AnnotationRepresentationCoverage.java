package org.mono2micro.parser.representation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.source.SourceDocument;
import org.mono2micro.parser.source.SourceSpan;

/** Explicit layered view contract. A row is one source annotation, not one representation. */
public final class AnnotationRepresentationCoverage {
    public static final String CONTRACT = "java-layered-annotation-representation-v1";
    private AnnotationRepresentationCoverage() { }
    public record RepresentationPath(String view, String representationId, String targetId,
                                     String memberPath, String valueDigest) implements Comparable<RepresentationPath> {
        @Override public int compareTo(RepresentationPath other) {
            return (view + representationId + targetId + memberPath).compareTo(
                    other.view + other.representationId + other.targetId + other.memberPath);
        }
    }
    public record Candidate(String candidateKey, SourceSpan span, String exactSourceSlice,
                            boolean baseViewAvailable, List<RepresentationPath> representations)
                            implements Comparable<Candidate> {
        public Candidate { representations = representations.stream().sorted().toList(); }
        @Override public int compareTo(Candidate other) { return candidateKey.compareTo(other.candidateKey); }
    }
    private record Root(String id, String target, SourceSpan span, String view,
                        List<AnnotationValueRecord> values) { }

    public static List<Candidate> prove(SourceDocument source, List<AnnotationFactRecord> base,
            List<JavaAnnotationOccurrenceExtension.ApplicationValueFact> applications,
            List<JavaAnnotationOccurrenceExtension.DefaultValueFact> defaults,
            List<JavaAnnotationOccurrenceExtension.OccurrenceTerminalFact> terminals) {
        Map<SourceSpan, List<RepresentationPath>> paths = new LinkedHashMap<>();
        List<Root> roots = new ArrayList<>();
        for (var fact : base) if (source.fileId().equals(fact.fileId())) {
            roots.add(new Root(fact.id(), fact.targetId(), fact.span(), "BASE_RECORD", fact.memberValues()));
            add(paths, fact.span(), new RepresentationPath("BASE_RECORD", fact.id(), fact.targetId(), "", valueDigest(fact.memberValues())));
        }
        for (var fact : applications) {
            roots.add(new Root(fact.id(), fact.targetId(), fact.span(), "TYPED_APPLICATION", fact.memberValues()));
            add(paths, fact.span(), new RepresentationPath("TYPED_APPLICATION", fact.id(), fact.targetId(), "", valueDigest(fact.memberValues())));
        }
        for (var fact : defaults) roots.add(new Root(fact.id(), fact.declarationId(),
                fact.declarationSpan(), "DEFAULT_VALUE", List.of(fact.value())));
        for (var terminal : terminals) {
            if (!"NESTED_ANNOTATION".equals(terminal.exactKind())) continue;
            if (terminal.span() == null || !"annotation.value".equals(terminal.family()))
                throw new IllegalArgumentException("Nested annotation has no source occurrence");
            String path = terminal.ownerSuffix();
            List<Root> owners = roots.stream().filter(root -> root.target.equals(terminal.targetId())
                    && contains(root.span, terminal.span()) && selectsNested(root, path)).toList();
            if (owners.size() != 1) throw new IllegalArgumentException("Nested annotation requires one enclosing representation");
            Root root = owners.getFirst();
            if (!path.startsWith("|")) throw new IllegalArgumentException("Nested annotation member path is absent");
            AnnotationNormalizedValue value = at(root.values, path.substring(1), root.view.equals("DEFAULT_VALUE"));
            if (!(value instanceof NestedAnnotationValue nested))
                throw new IllegalArgumentException("Nested annotation member path does not select a nested value");
            String slice = source.slice(terminal.span());
            if (!slice.equals(terminal.exactSourceSlice()) || !slice.startsWith("@"))
                throw new IllegalArgumentException("Nested annotation source span disagrees");
            for (var member : nested.memberValues()) if ("EXPLICIT".equals(member.origin())) {
                var children = terminals.stream().filter(child -> child.targetId().equals(root.target)
                        && child.ownerSuffix().equals(path + "." + member.memberName())
                        && "annotation.value".equals(child.family())
                        && contains(terminal.span(), child.span())).toList();
                if (children.size() != 1 || !source.slice(children.getFirst().span()).equals(member.rawExpression()))
                    throw new IllegalArgumentException("Nested annotation value span/order disagrees with member path");
            }
            add(paths, terminal.span(), new RepresentationPath("NESTED_VALUE", root.id, root.target, path, valueDigest(nested.memberValues())));
        }
        return paths.entrySet().stream().map(entry -> {
            String key = Hashing.sha256Hex(CONTRACT + "\n" + source.fileId() + "\n"
                    + entry.getKey().startUtf8Byte() + ":" + entry.getKey().endUtf8Byte());
            List<RepresentationPath> refs = entry.getValue();
            if (refs.stream().distinct().count() != refs.size())
                throw new IllegalArgumentException("Duplicate annotation representation path");
            return new Candidate(key, entry.getKey(), source.slice(entry.getKey()),
                    refs.stream().anyMatch(ref -> ref.view.equals("BASE_RECORD")), refs);
        }).sorted().toList();
    }
    private static boolean selectsNested(Root root, String path) {
        if (!path.startsWith("|")) return false;
        try { return at(root.values, path.substring(1), root.view.equals("DEFAULT_VALUE")) instanceof NestedAnnotationValue; }
        catch (IllegalArgumentException missing) { return false; }
    }

    /** Reference IDs are localized later; their semantic joins are validated separately. */
    public static String valueDigest(List<AnnotationValueRecord> values) {
        return Hashing.sha256Hex("annotation-member-values-v1\n" + members(values));
    }
    private static String members(List<AnnotationValueRecord> values) {
        return org.mono2micro.parser.contract.M2mCanonical.list(values.stream().map(value ->
                part(value.memberName()) + part(value.valueKind()) + part(value.origin())
                        + part(value.rawExpression()) + normalized(value.normalizedValue())).toList());
    }
    private static String part(String value) {
        return value == null ? "null;" : org.mono2micro.parser.contract.M2mCanonical.segment("v", value);
    }
    private static String normalized(AnnotationNormalizedValue value) {
        return switch (value) {
            case LiteralAnnotationValue literal -> part("LITERAL") + part(literal.literalKind()) + part(literal.canonicalValue());
            case ArrayAnnotationValue array -> part("ARRAY") + org.mono2micro.parser.contract.M2mCanonical.list(
                    array.elements().stream().map(AnnotationRepresentationCoverage::normalized).toList());
            case NestedAnnotationValue nested -> part("NESTED_ANNOTATION") + members(nested.memberValues());
            case EnumAnnotationValue enumValue -> part("ENUM_CONSTANT") + part(enumValue.constantName());
            case ClassLiteralAnnotationValue ignored -> part("CLASS_LITERAL");
            case ConstantAnnotationValue constant -> part("CONSTANT") + normalized(constant.value());
        };
    }

    private static void add(Map<SourceSpan, List<RepresentationPath>> paths, SourceSpan span, RepresentationPath ref) {
        if (span == null) throw new IllegalArgumentException("Source annotation span is absent");
        paths.computeIfAbsent(span, ignored -> new ArrayList<>()).add(ref);
    }
    public static boolean contains(SourceSpan outer, SourceSpan inner) {
        return outer != null && inner != null && outer.fileId().equals(inner.fileId())
                && outer.startUtf8Byte() <= inner.startUtf8Byte() && outer.endUtf8Byte() >= inner.endUtf8Byte();
    }
    private static AnnotationNormalizedValue at(List<AnnotationValueRecord> values, String path, boolean defaultRoot) {
        int end = 0;
        while (end < path.length() && Character.isJavaIdentifierPart(path.charAt(end))) end++;
        String member = path.substring(0, end);
        List<AnnotationValueRecord> matches = defaultRoot && member.equals("default") ? values
                : values.stream().filter(value -> value.memberName().equals(member)).toList();
        if (matches.size() != 1) throw new IllegalArgumentException("Annotation member path is absent or ambiguous");
        AnnotationNormalizedValue value = matches.getFirst().normalizedValue();
        String tail = path.substring(end);
        while (!tail.isEmpty()) {
            if (tail.charAt(0) == '[') {
                int close = tail.indexOf(']');
                if (!(value instanceof ArrayAnnotationValue array) || close < 2)
                    throw new IllegalArgumentException("Annotation array path is invalid");
                int index = Integer.parseInt(tail.substring(1, close));
                if (index < 0 || index >= array.elements().size())
                    throw new IllegalArgumentException("Annotation array path is outside its value");
                value = array.elements().get(index); tail = tail.substring(close + 1);
            } else if (tail.charAt(0) == '.' && value instanceof NestedAnnotationValue nested) {
                return at(nested.memberValues(), tail.substring(1), false);
            } else throw new IllegalArgumentException("Annotation member path is invalid");
        }
        return value;
    }
}
