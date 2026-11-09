package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.frontend.AnnotationCandidate;
import org.mono2micro.parser.frontend.AnnotationValueCandidate;
import org.mono2micro.parser.frontend.CommentCandidate;
import org.mono2micro.parser.frontend.DeclarationCandidate;
import org.mono2micro.parser.frontend.DeclarationKind;
import org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate;
import org.mono2micro.parser.frontend.ParsedUnit;
import org.mono2micro.parser.frontend.fixture.FixtureDefinition;
import org.mono2micro.parser.identity.IdentityKeyBuilders;
import org.mono2micro.parser.identity.IdentityService;

/** Derives canonical reference-provider observations from controlled syntax and run symbols. */
final class ReferenceFixtureNormalizer {
    private static final Set<String> PRIMITIVES = Set.of("boolean", "byte", "short", "int", "long",
            "char", "float", "double", "void");
    private final Map<String, RunSymbol> symbols;
    private final boolean syntacticOnly;

    ReferenceFixtureNormalizer(Map<String, RunSymbol> symbols, JsonNode variant) {
        this.symbols = symbols;
        this.syntacticOnly = "NOT_ATTEMPTED".equals(variant.path("resolution_profile").asText());
    }

    FixtureDefinition normalize(FixtureDefinition input) {
        ParsedUnit unit = input.parsedUnit();
        Map<Long, DeclarationCandidate> declarations = new HashMap<>();
        unit.declarations().forEach(value -> declarations.put(value.token(), value));
        Map<Long, String> descriptors = new HashMap<>();
        Map<Long, SymbolReference> desiredTargets = new HashMap<>();
        for (DeclarationCandidate declaration : unit.declarations()) {
            if (declaration.kind() == DeclarationKind.FIELD) {
                ResolutionResult<SymbolReference> existing = input.resolutions().get(declaration.token());
                String observed = existing == null ? null : existing.descriptor();
                descriptors.put(declaration.token(), observed != null && !observed.startsWith("primitive-")
                        ? observed : canonicalType(declaration.declaredTypeSyntax(), unit.packageName()));
            }
        }

        List<AnnotationCandidate> annotations = new ArrayList<>();
        for (AnnotationCandidate annotation : unit.annotations()) {
            String owner = annotationOwner(annotation, declarations, unit.packageName());
            descriptors.put(annotation.token(), owner);
            List<AnnotationValueCandidate> values = new ArrayList<>();
            for (AnnotationValueCandidate value : annotation.memberValues()) {
                values.add(normalizeValue(value, owner, unit.packageName(), descriptors, desiredTargets));
            }
            annotations.add(new AnnotationCandidate(annotation.token(), annotation.targetToken(), annotation.span(), values));
        }

        Map<Long, ResolutionResult<SymbolReference>> resolutions = new LinkedHashMap<>();
        input.resolutions().forEach((token, value) -> {
            String descriptor = descriptors.getOrDefault(token, value.descriptor());
            ResolutionResult<SymbolReference> normalized = withDescriptor(value, descriptor);
            if (syntacticOnly) normalized = notAttempted(descriptor);
            else {
                SymbolReference desiredTarget = desiredTargets.get(token);
                if (desiredTarget != null && isResolved(value.status()))
                    normalized = withTarget(normalized, desiredTarget);
                RunSymbol member = symbol(descriptor == null ? null : descriptor + "()", unit.packageName());
                if (member != null && value.status() == ResolutionStatus.NOT_APPLICABLE
                        && ("DEFAULT_VALUE".equals(value.causeCode()) || "LITERAL_VALUE".equals(value.causeCode())))
                    normalized = local(member, descriptor);
            }
            resolutions.put(token, normalized);
        });

        List<CommentCandidate> comments = unit.comments().stream().map(value -> {
            Long containment = "JAVADOC".equals(value.commentKind()) && value.docTargetToken() != null
                    ? null : value.containmentOwnerToken();
            String association = value.docTargetToken() == null && !value.adjacencyTargetTokens().isEmpty()
                    ? "AMBIGUOUS" : value.associationStatus();
            return new CommentCandidate(value.token(), value.span(), value.commentKind(), containment,
                    value.docTargetToken(), value.adjacencyTargetTokens(), association);
        }).toList();
        ParsedUnit normalizedUnit = new ParsedUnit(unit.sourceId(), unit.packageName(), unit.status(),
                unit.declarations(), unit.invocations(), annotations, comments, unit.diagnostics(),
                unit.nativeCandidateCounts(), unit.normalizationDrops(), unit.lexicalFacts());
        return new FixtureDefinition(normalizedUnit, resolutions);
    }

    private AnnotationValueCandidate normalizeValue(AnnotationValueCandidate value, String owner,
                                                      String packageName, Map<Long, String> descriptors,
                                                      Map<Long, SymbolReference> desiredTargets) {
        NormalizedAnnotationValueCandidate normalized = normalizeValue(value.normalizedValue(), packageName,
                descriptors, desiredTargets);
        String descriptor = valueDescriptor(value.memberName(), normalized, owner);
        descriptors.put(value.resolutionToken(), descriptor);
        SymbolReference desiredTarget = desiredTarget(normalized);
        if (desiredTarget != null) desiredTargets.put(value.resolutionToken(), desiredTarget);
        return new AnnotationValueCandidate(value.memberName(), value.valueKind(), value.rawExpression(),
                normalized, value.origin(), value.resolutionToken());
    }

    private NormalizedAnnotationValueCandidate normalizeValue(NormalizedAnnotationValueCandidate value,
                                                                String packageName,
                                                                Map<Long, String> descriptors,
                                                                Map<Long, SymbolReference> desiredTargets) {
        return switch (value) {
            case NormalizedAnnotationValueCandidate.Literal literal -> literal;
            case NormalizedAnnotationValueCandidate.EnumConstant enumValue ->
                    new NormalizedAnnotationValueCandidate.EnumConstant(
                            reference(enumValue.enumType(), packageName), enumValue.constantName());
            case NormalizedAnnotationValueCandidate.ClassLiteral classValue ->
                    new NormalizedAnnotationValueCandidate.ClassLiteral(reference(classValue.typeReference(), packageName));
            case NormalizedAnnotationValueCandidate.Array array -> new NormalizedAnnotationValueCandidate.Array(
                    array.elements().stream().map(element -> normalizeValue(element, packageName, descriptors,
                            desiredTargets)).toList());
            case NormalizedAnnotationValueCandidate.Constant constant ->
                    new NormalizedAnnotationValueCandidate.Constant(reference(constant.constantReference(), packageName),
                            normalizeValue(constant.value(), packageName, descriptors, desiredTargets));
            case NormalizedAnnotationValueCandidate.NestedAnnotation nested -> {
                SymbolReference annotationType = reference(nested.annotationType(), packageName);
                String owner = descriptor(annotationType);
                List<AnnotationValueCandidate> members = nested.memberValues().stream()
                        .map(member -> normalizeValue(member, owner, packageName, descriptors, desiredTargets)).toList();
                yield new NormalizedAnnotationValueCandidate.NestedAnnotation(annotationType, members);
            }
        };
    }

    private String annotationOwner(AnnotationCandidate annotation, Map<Long, DeclarationCandidate> declarations,
                                   String packageName) {
        Set<String> members = annotation.memberValues().stream().map(AnnotationValueCandidate::memberName)
                .collect(java.util.stream.Collectors.toSet());
        List<DeclarationCandidate> matches = declarations.values().stream()
                .filter(value -> value.kind() == DeclarationKind.ANNOTATION)
                .filter(type -> declarations.values().stream()
                        .filter(member -> java.util.Objects.equals(member.ownerToken(), type.token())
                                && member.kind() == DeclarationKind.METHOD)
                        .map(DeclarationCandidate::simpleName).collect(java.util.stream.Collectors.toSet())
                        .containsAll(members))
                .toList();
        if (matches.size() != 1) {
            // The controlled provider must not guess when syntax does not identify one annotation type.
            throw new IllegalArgumentException("Annotation members do not identify one declaration type");
        }
        return qualify(matches.get(0), declarations, packageName, new HashMap<>());
    }

    private String valueDescriptor(String memberName, NormalizedAnnotationValueCandidate value, String owner) {
        return switch (value) {
            case NormalizedAnnotationValueCandidate.Constant constant -> descriptor(constant.constantReference());
            case NormalizedAnnotationValueCandidate.EnumConstant enumValue ->
                    descriptor(enumValue.enumType()) + "." + enumValue.constantName();
            case NormalizedAnnotationValueCandidate.ClassLiteral classValue -> descriptor(classValue.typeReference());
            case NormalizedAnnotationValueCandidate.Array array -> arrayDescriptor(array);
            case NormalizedAnnotationValueCandidate.NestedAnnotation nested -> descriptor(nested.annotationType());
            case NormalizedAnnotationValueCandidate.Literal ignored -> owner + "." + memberName;
        };
    }

    private String arrayDescriptor(NormalizedAnnotationValueCandidate.Array array) {
        if (array.elements().isEmpty()) return "java.lang.Object[]";
        return switch (array.elements().get(0)) {
            case NormalizedAnnotationValueCandidate.Literal literal -> switch (literal.literalKind()) {
                case "STRING" -> "java.lang.String[]";
                case "INT" -> "int[]";
                case "LONG" -> "long[]";
                case "BOOLEAN" -> "boolean[]";
                default -> "java.lang.Object[]";
            };
            default -> "java.lang.Object[]";
        };
    }

    private ResolutionResult<SymbolReference> withDescriptor(ResolutionResult<SymbolReference> value,
                                                              String descriptor) {
        return new ResolutionResult<>(value.requested(), value.attempted(), value.status(), value.target(),
                value.candidates(), descriptor, value.causeCode(), value.diagnosticIds(),
                value.declaringTypeReference(), value.receiverTypeReference(), value.nativeEvidenceReference());
    }

    private ResolutionResult<SymbolReference> withTarget(ResolutionResult<SymbolReference> value,
                                                           SymbolReference target) {
        return new ResolutionResult<>(value.requested(), value.attempted(), value.status(), target,
                value.candidates(), value.descriptor(), value.causeCode(), value.diagnosticIds(),
                value.declaringTypeReference(), value.receiverTypeReference(), value.nativeEvidenceReference());
    }

    private boolean isResolved(ResolutionStatus status) {
        return status == ResolutionStatus.RESOLVED_LOCAL
                || status == ResolutionStatus.RESOLVED_PROJECT_EXCLUDED
                || status == ResolutionStatus.RESOLVED_EXTERNAL;
    }

    private SymbolReference desiredTarget(NormalizedAnnotationValueCandidate value) {
        return switch (value) {
            case NormalizedAnnotationValueCandidate.EnumConstant enumValue -> enumValue.enumType();
            case NormalizedAnnotationValueCandidate.ClassLiteral classValue -> classValue.typeReference();
            case NormalizedAnnotationValueCandidate.Constant constant -> constant.constantReference();
            case NormalizedAnnotationValueCandidate.NestedAnnotation nested -> nested.annotationType();
            case NormalizedAnnotationValueCandidate.Literal ignored -> null;
            case NormalizedAnnotationValueCandidate.Array ignored -> null;
        };
    }

    private ResolutionResult<SymbolReference> notAttempted(String descriptor) {
        return new ResolutionResult<>(false, false, ResolutionStatus.NOT_ATTEMPTED, null, List.of(),
                descriptor, "PROFILE_NOT_REQUESTED", List.of());
    }

    private ResolutionResult<SymbolReference> local(RunSymbol symbol, String descriptor) {
        return ResolutionResult.<SymbolReference>resolved(ResolutionStatus.RESOLVED_LOCAL,
                new SymbolReference.Local(symbol.id(), symbol.declarationDescriptor()), descriptor);
    }

    private SymbolReference reference(SymbolReference input, String packageName) {
        String descriptor = descriptor(input);
        RunSymbol symbol = symbol(descriptor, packageName);
        if (symbol != null) return new SymbolReference.Local(symbol.id(), symbol.declarationDescriptor());
        String javaType = javaLang(descriptor);
        if (javaType != null) {
            String id = new IdentityService().idFor(IdentityKeyBuilders.externalSymbol(
                    "java.base", javaType, "")).value();
            return new SymbolReference.External(id, javaType, "java.base");
        }
        return input;
    }

    private String canonicalType(String syntax, String packageName) {
        if (syntax == null) return null;
        String value = syntax.strip();
        if (PRIMITIVES.contains(value)) return value;
        RunSymbol symbol = symbol(value, packageName);
        return symbol == null ? value : symbol.declarationDescriptor();
    }

    private RunSymbol symbol(String descriptor, String packageName) {
        if (descriptor == null) return null;
        RunSymbol exact = symbols.get(descriptor);
        if (exact != null) return exact;
        return packageName == null || packageName.isBlank() ? null : symbols.get(packageName + "." + descriptor);
    }

    private String javaLang(String descriptor) {
        if (descriptor == null) return null;
        return switch (descriptor) {
            case "String", "java.lang.String" -> "java.lang.String";
            case "Object", "java.lang.Object" -> "java.lang.Object";
            case "Class", "java.lang.Class" -> "java.lang.Class";
            default -> null;
        };
    }

    private String descriptor(SymbolReference reference) {
        return switch (reference) {
            case SymbolReference.Local local -> local.descriptor();
            case SymbolReference.External external -> external.descriptor();
            case SymbolReference.ProjectExcluded excluded -> excluded.descriptor();
            case SymbolReference.Unresolved unresolved -> unresolved.descriptor();
            case SymbolReference.Candidates candidates -> candidates.descriptor();
        };
    }

    private String qualify(DeclarationCandidate value, Map<Long, DeclarationCandidate> declarations,
                           String packageName, Map<Long, String> memo) {
        String existing = memo.get(value.token());
        if (existing != null) return existing;
        String qualified;
        if (value.ownerToken() == null) qualified = packageName.isBlank()
                ? value.simpleName() : packageName + "." + value.simpleName();
        else qualified = qualify(declarations.get(value.ownerToken()), declarations, packageName, memo)
                + "." + value.simpleName();
        memo.put(value.token(), qualified);
        return qualified;
    }
}
