package org.mono2micro.parser.extraction;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.mono2micro.parser.coverage.CoverageInvariantException;
import org.mono2micro.parser.frontend.DeclarationCandidate;
import org.mono2micro.parser.frontend.DeclarationKind;
import org.mono2micro.parser.frontend.IndependentJavaOccurrence;
import org.mono2micro.parser.frontend.IndependentJavaOccurrenceCensus;
import org.mono2micro.parser.frontend.JavaDeclarationSemanticsCandidate;
import org.mono2micro.parser.frontend.JavaInvocationSemanticsCandidate;
import org.mono2micro.parser.frontend.ParsedUnit;
import org.mono2micro.parser.source.SourceSpan;

/** Candidate-independent census comparison performed before normalization. */
final class IndependentJavaOccurrenceAssurance {
    private IndependentJavaOccurrenceAssurance() { }

    static IndependentOccurrenceAssuranceReport enforce(ParsedUnit unit) {
        IndependentJavaOccurrenceCensus census = unit.independentOccurrenceCensus();
        if (census == null) return IndependentOccurrenceAssuranceReport.NOT_AVAILABLE;
        List<Key> expected = census.occurrences().stream().map(Key::from).toList();
        List<Key> actual = project(unit);
        Diff diff = diff(expected, actual);
        IndependentOccurrenceAssuranceReport report = new IndependentOccurrenceAssuranceReport(
                census.contractVersion(), expected.size(), actual.size(), diff.missing,
                diff.extra, diff.duplicates, diff.span, diff.owner, diff.kind);
        if (!report.passes())
            throw new CoverageInvariantException("Independent Java occurrence census mismatch: "
                    + "missing=" + diff.missing + ", extra=" + diff.extra
                    + ", duplicates=" + diff.duplicates + ", span=" + diff.span
                    + ", owner=" + diff.owner + ", kind=" + diff.kind
                    + ", examples=" + diff.examples);
        return report;
    }

    private static List<Key> project(ParsedUnit unit) {
        Projection projection = new Projection(unit);
        projection.declarations();
        projection.invocations();
        projection.annotations();
        projection.comments();
        projection.lexical();
        projection.structuralRelations();
        return List.copyOf(projection.output);
    }

    private static Diff diff(List<Key> expected, List<Key> actual) {
        Map<String, Long> expectedCounts = counts(expected, Key::exact);
        Map<String, Long> actualCounts = counts(actual, Key::exact);
        long duplicates = actualCounts.values().stream().mapToLong(value -> Math.max(0, value - 1)).sum();
        List<Key> missingKeys = subtract(expected, actualCounts);
        List<Key> extraKeys = subtract(actual, expectedCounts);
        long owner = pairMismatch(missingKeys, extraKeys, Key::withoutOwner);
        long kind = pairMismatch(missingKeys, extraKeys, Key::withoutKind);
        long span = pairMismatch(missingKeys, extraKeys, Key::withoutSpan);
        long paired = owner + kind + span;
        long missing = Math.max(0, missingKeys.size() - paired);
        long extra = Math.max(0, extraKeys.size() - paired);
        List<String> examples = new ArrayList<>();
        missingKeys.stream().limit(3).map(value -> "missing:" + value.exact()).forEach(examples::add);
        extraKeys.stream().limit(3).map(value -> "extra:" + value.exact()).forEach(examples::add);
        return new Diff(missing, extra, duplicates, span, owner, kind, examples);
    }

    private static long pairMismatch(List<Key> missing, List<Key> extra, Function<Key, String> relaxed) {
        Map<String, Long> left = counts(missing, relaxed);
        Map<String, Long> right = counts(extra, relaxed);
        return left.entrySet().stream().mapToLong(entry ->
                Math.min(entry.getValue(), right.getOrDefault(entry.getKey(), 0L))).sum();
    }

    private static List<Key> subtract(List<Key> source, Map<String, Long> remove) {
        Map<String, Long> remaining = new HashMap<>(remove);
        List<Key> result = new ArrayList<>();
        for (Key key : source) {
            long count = remaining.getOrDefault(key.exact(), 0L);
            if (count > 0) remaining.put(key.exact(), count - 1);
            else result.add(key);
        }
        return result;
    }

    private static Map<String, Long> counts(List<Key> values, Function<Key, String> key) {
        return values.stream().collect(Collectors.groupingBy(key, Collectors.counting()));
    }

    private record Diff(long missing, long extra, long duplicates, long span, long owner,
                        long kind, List<String> examples) { }

    private record Key(String family, String kind, Long start, Long end, String owner,
                       String syntheticKind, String syntheticAnchor) {
        private static Key from(IndependentJavaOccurrence value) {
            return value.occurrenceSpan() == null
                    ? synthetic(value.family(), value.exactKind(), value.syntheticKind(),
                            value.ownerAnchor(), value.syntheticAnchor())
                    : source(value.family(), value.exactKind(), value.occurrenceSpan(),
                            value.ownerAnchor());
        }
        private static Key source(String family, String kind, SourceSpan span, String owner) {
            return new Key(family, kind, span.startUtf8Byte(), span.endUtf8Byte(), owner, null, null);
        }
        private static Key synthetic(String family, String kind, String syntheticKind,
                                     String owner, String anchor) {
            return new Key(family, kind, null, null, owner, syntheticKind, anchor);
        }
        private String exact() {
            return start == null ? family + '|' + kind + "|synthetic|" + syntheticKind + '|'
                    + owner + '|' + syntheticAnchor
                    : family + '|' + kind + '|' + start + '|' + end + '|' + owner;
        }
        private String withoutOwner() {
            return family + '|' + kind + '|' + start + '|' + end + '|' + syntheticKind
                    + '|' + syntheticAnchor;
        }
        private String withoutKind() {
            return family + '|' + start + '|' + end + '|' + owner + '|' + syntheticKind
                    + '|' + syntheticAnchor;
        }
        private String withoutSpan() {
            return family + '|' + kind + '|' + owner + '|' + syntheticKind;
        }
    }

    private static final class Projection {
        private final ParsedUnit unit;
        private final List<Key> output = new ArrayList<>();
        private final Map<Long, DeclarationCandidate> base;
        private final Map<Long, JavaDeclarationSemanticsCandidate> semantics;
        private final Map<Long, String> anchors = new HashMap<>();

        private Projection(ParsedUnit unit) {
            this.unit = unit;
            base = unit.declarations().stream().collect(Collectors.toMap(
                    DeclarationCandidate::token, Function.identity()));
            semantics = unit.javaStaticSemantics().declarations().stream().collect(Collectors.toMap(
                    JavaDeclarationSemanticsCandidate::token, Function.identity()));
        }

        private void declarations() {
            for (JavaDeclarationSemanticsCandidate value : semantics.values()) {
                String owner = value.ownerDeclarationToken() == null
                        ? "FILE" : anchor(value.ownerDeclarationToken());
                if (value.implicit()) {
                    if (value.name().equals("$static_initializer")
                            || value.name().equals("$instance_initializer")) {
                        String kind = value.name().equals("$static_initializer")
                                ? "STATIC_INITIALIZER" : "INSTANCE_INITIALIZER";
                        output.add(Key.synthetic("declaration", "EXECUTABLE_DETAIL", kind, owner,
                                "synthetic:" + kind + ':' + owner));
                    } else if (base.get(value.token()) != null
                            && base.get(value.token()).kind() == DeclarationKind.CONSTRUCTOR) {
                        boolean anonymousOwner = value.ownerDeclarationToken() != null
                                && base.get(value.ownerDeclarationToken()) != null
                                && "ANONYMOUS".equals(base.get(value.ownerDeclarationToken()).nestingKind());
                        output.add(Key.synthetic("declaration", "EXECUTABLE_DETAIL",
                                anonymousOwner ? "ANONYMOUS_CONSTRUCTOR" : "IMPLICIT_CONSTRUCTOR", owner,
                                anonymousOwner ? owner + "|constructor" : "synthetic:IMPLICIT_CONSTRUCTOR:" + owner));
                    } else {
                        boolean enumOwner = value.ownerDeclarationToken() != null
                                && base.get(value.ownerDeclarationToken()) != null
                                && base.get(value.ownerDeclarationToken()).kind() == DeclarationKind.ENUM;
                        output.add(Key.synthetic("declaration", "EXECUTABLE_DETAIL",
                                enumOwner ? "ENUM_HELPER" : "RECORD_ACCESSOR", owner, value.name()));
                    }
                } else {
                    SourceSpan occurrence = occurrenceSpan(value);
                    output.add(Key.source("declaration", value.kind(), occurrence, owner));
                }
            }
            addImplicitConstructors();
            base.values().stream().filter(value -> isType(value.kind())
                    && "ANONYMOUS".equals(value.nestingKind()))
                    .filter(value -> base.values().stream().noneMatch(member ->
                            member.kind() == DeclarationKind.CONSTRUCTOR
                                    && java.util.Objects.equals(member.ownerToken(), value.token())))
                    .forEach(value -> {
                String owner = anchor(value.token());
                output.add(Key.synthetic("declaration", "EXECUTABLE_DETAIL",
                        "ANONYMOUS_CONSTRUCTOR", owner, owner + "|constructor"));
            });
        }

        private void addImplicitConstructors() {
            for (DeclarationCandidate type : base.values()) {
                if (!isType(type.kind()) || type.kind() == DeclarationKind.INTERFACE
                        || type.kind() == DeclarationKind.ANNOTATION
                        || "ANONYMOUS".equals(type.nestingKind())) continue;
                List<DeclarationCandidate> constructors = base.values().stream()
                        .filter(value -> value.kind() == DeclarationKind.CONSTRUCTOR
                                && java.util.Objects.equals(value.ownerToken(), type.token())).toList();
                boolean missing = switch (type.kind()) {
                    case CLASS, ENUM -> constructors.isEmpty();
                    case RECORD -> constructors.stream().noneMatch(value ->
                            value.parameterTypes().equals(type.recordComponentTypes()));
                    default -> false;
                };
                if (missing) {
                    String owner = anchor(type.token());
                    output.add(Key.synthetic("declaration", "EXECUTABLE_DETAIL",
                            "IMPLICIT_CONSTRUCTOR", owner,
                            "synthetic:IMPLICIT_CONSTRUCTOR:" + owner));
                }
            }
        }

        private void invocations() {
            Map<Long, JavaInvocationSemanticsCandidate> details = unit.javaStaticSemantics().invocations()
                    .stream().collect(Collectors.toMap(
                            JavaInvocationSemanticsCandidate::invocationToken, Function.identity()));
            unit.invocations().forEach(value -> {
                JavaInvocationSemanticsCandidate detail = details.get(value.token());
                if (detail == null) return;
                output.add(Key.source("invocation", detail.exactKind(), value.span(),
                        anchor(value.callerToken())));
            });
        }

        private void annotations() {
            unit.annotations().forEach(value -> output.add(Key.source(
                    "annotation.application", "APPLICATION", value.span(), anchor(value.targetToken()))));
            unit.javaStaticSemantics().annotations().forEach(value -> output.add(Key.source(
                    "annotation.application", "APPLICATION", value.span(),
                    anchor(value.targetSemanticsToken()))));
            unit.javaStaticSemantics().annotationOccurrences().forEach(value -> {
                String owner = anchor(value.targetSemanticsToken()) + value.ownerSuffix();
                output.add(value.span() == null
                        ? Key.synthetic(value.family(), value.exactKind(), value.syntheticKind(),
                                owner, value.syntheticAnchor())
                        : Key.source(value.family(), value.exactKind(), value.span(), owner));
            });
        }

        private void comments() {
            unit.comments().forEach(value -> {
                Long token = value.docTargetToken() != null
                        ? value.docTargetToken() : value.containmentOwnerToken();
                output.add(Key.source("comment", value.commentKind(), value.span(),
                        token == null ? "FILE" : anchor(token)));
            });
        }

        private void lexical() {
            unit.lexicalFacts().forEach(value -> output.add(Key.source(
                    "lexical.identifier", value.role(), value.span(), anchor(value.targetToken()))));
        }

        private void structuralRelations() {
            unit.javaStaticSemantics().structuralRelations().forEach(value -> output.add(Key.source(
                    "structural_relation", value.kind(), value.span(),
                    anchor(value.sourceDeclarationToken()))));
        }

        private String anchor(long token) {
            String present = anchors.get(token);
            if (present != null) return present;
            JavaDeclarationSemanticsCandidate value = semantics.get(token);
            if (value == null) throw new CoverageInvariantException(
                    "Independent census projection references unknown declaration token " + token);
            String result;
            if (value.implicit() && value.name().equals("$static_initializer"))
                result = "synthetic:STATIC_INITIALIZER:" + anchor(value.ownerDeclarationToken());
            else if (value.implicit() && value.name().equals("$instance_initializer"))
                result = "synthetic:INSTANCE_INITIALIZER:" + anchor(value.ownerDeclarationToken());
            else {
                String prefix = switch (value.kind()) {
                    case "TYPE_DETAIL" -> anonymous(value) ? "ANONYMOUS_TYPE" : "TYPE";
                    case "EXECUTABLE_DETAIL" -> "EXECUTABLE";
                    case "FIELD_DETAIL" -> "FIELD";
                    case "PARAMETER" -> "PARAMETER";
                    case "INITIALIZER" -> "INITIALIZER";
                    case "RECORD_COMPONENT" -> "RECORD_COMPONENT";
                    case "LOCAL" -> "LOCAL";
                    case "PACKAGE" -> "PACKAGE";
                    case "TYPE_USE" -> "TYPE_USE";
                    case "TYPE_PARAMETER" -> "TYPE_PARAMETER";
                    default -> throw new IllegalStateException(value.kind());
                };
                SourceSpan span = value.nameSpan() == null ? value.declarationSpan() : value.nameSpan();
                result = prefix + ':' + span.startUtf8Byte() + ':' + span.endUtf8Byte();
            }
            anchors.put(token, result);
            return result;
        }

        private boolean anonymous(JavaDeclarationSemanticsCandidate value) {
            DeclarationCandidate candidate = value.baseDeclarationToken() == null
                    ? null : base.get(value.baseDeclarationToken());
            return candidate != null && "ANONYMOUS".equals(candidate.nestingKind());
        }

        private SourceSpan occurrenceSpan(JavaDeclarationSemanticsCandidate value) {
            if (value.nameSpan() != null) return value.nameSpan();
            return value.declarationSpan();
        }

        private static boolean isType(DeclarationKind kind) {
            return Set.of(DeclarationKind.CLASS, DeclarationKind.INTERFACE, DeclarationKind.ENUM,
                    DeclarationKind.RECORD, DeclarationKind.ANNOTATION).contains(kind);
        }
    }
}
