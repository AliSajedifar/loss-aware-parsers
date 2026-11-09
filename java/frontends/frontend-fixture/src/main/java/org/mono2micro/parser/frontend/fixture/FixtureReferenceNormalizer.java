package org.mono2micro.parser.frontend.fixture;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.frontend.DeclarationCandidate;
import org.mono2micro.parser.frontend.InvocationCandidate;
import org.mono2micro.parser.frontend.InvocationKind;
import org.mono2micro.parser.frontend.ParsedUnit;

/** Canonicalizes legacy fixture observations at the reference-provider boundary. */
final class FixtureReferenceNormalizer {
    private FixtureReferenceNormalizer() {}

    static FixtureDefinition normalize(FixtureDefinition definition) {
        ParsedUnit unit = definition.parsedUnit();
        Map<String, InvocationCandidate> constructorsBySpan = unit.invocations().stream()
                .filter(candidate -> candidate.kind() == InvocationKind.CONSTRUCTOR_CALL)
                .collect(Collectors.toMap(candidate -> spanKey(candidate.span()), Function.identity()));
        List<DeclarationCandidate> declarations = unit.declarations().stream().map(candidate -> {
            InvocationCandidate constructor = constructorsBySpan.get(spanKey(candidate.span()));
            if (!"ANONYMOUS".equals(candidate.nestingKind()) || constructor == null) return candidate;
            return new DeclarationCandidate(candidate.token(), candidate.kind(), constructor.lexicalName(),
                    candidate.ownerToken(), candidate.parameterTypes(), candidate.typeParameterCount(),
                    candidate.varargs(), candidate.span(), candidate.bodySpan(), candidate.provenance(),
                    candidate.nestingKind(), candidate.implicit(), candidate.sourceOrderOrdinal(),
                    candidate.declaredTypeSyntax(), candidate.recordComponentTypes());
        }).toList();
        List<InvocationCandidate> invocations = unit.invocations().stream().map(candidate ->
                new InvocationCandidate(candidate.token(), candidate.kind(), candidate.callerToken(),
                        canonicalLexicalDescriptor(candidate), candidate.lexicalName(), candidate.span(),
                        candidate.receiverSpan(), candidate.argumentCount())).toList();
        Map<Long, InvocationCandidate> invocationsByToken = invocations.stream()
                .collect(Collectors.toUnmodifiableMap(InvocationCandidate::token, Function.identity()));
        ParsedUnit normalizedUnit = new ParsedUnit(unit.sourceId(), unit.packageName(), unit.status(), declarations,
                invocations, unit.annotations(), unit.comments(), unit.diagnostics(), unit.nativeCandidateCounts(),
                unit.normalizationDrops(), unit.lexicalFacts());
        Map<Long, ResolutionResult<SymbolReference>> resolutions = definition.resolutions().entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey,
                        entry -> normalize(entry.getValue(), invocationsByToken.get(entry.getKey()))));
        return new FixtureDefinition(normalizedUnit, resolutions);
    }

    private static String spanKey(org.mono2micro.parser.source.SourceSpan span) {
        if (span == null) return "";
        return span.fileId() + ":" + span.startUtf8Byte() + ":" + span.endUtf8Byte();
    }

    private static String canonicalLexicalDescriptor(InvocationCandidate candidate) {
        String descriptor = candidate.lexicalDescriptor();
        if (candidate.kind() != InvocationKind.CONSTRUCTOR_CALL) return descriptor;
        int anonymousBody = descriptor.indexOf('{');
        return anonymousBody < 0 ? descriptor : descriptor.substring(0, anonymousBody).stripTrailing();
    }

    private static ResolutionResult<SymbolReference> normalize(ResolutionResult<SymbolReference> result,
                                                                InvocationCandidate invocation) {
        boolean constructorCall = invocation != null && invocation.kind() == InvocationKind.CONSTRUCTOR_CALL;
        String descriptor = result.status()
                == org.mono2micro.parser.contract.resolution.ResolutionStatus.UNRESOLVED && invocation != null
                ? invocation.lexicalDescriptor() : canonicalDescriptor(result.descriptor());
        return new ResolutionResult<>(result.requested(), result.attempted(), result.status(),
                normalize(result.target()), result.candidates().stream()
                        .map(FixtureReferenceNormalizer::normalize).toList(),
                descriptor, canonicalCause(result.causeCode()),
                result.diagnosticIds(), constructorCall || unresolved(result) ? null
                        : normalize(result.declaringTypeReference()),
                constructorCall || unresolved(result) ? null : normalize(result.receiverTypeReference()), null);
    }

    private static SymbolReference normalize(SymbolReference reference) {
        if (reference == null) return null;
        return switch (reference) {
            case SymbolReference.External external -> new SymbolReference.External(external.externalId(),
                    canonicalDescriptor(external.descriptor()), external.origin());
            case SymbolReference.Candidates candidates -> new SymbolReference.Candidates(
                    candidates.values().stream().map(FixtureReferenceNormalizer::normalize).toList(),
                    canonicalDescriptor(candidates.descriptor()));
            case SymbolReference.Local local -> local;
            case SymbolReference.ProjectExcluded excluded -> excluded;
            case SymbolReference.Unresolved unresolved -> unresolved;
        };
    }

    private static String canonicalDescriptor(String descriptor) {
        if (descriptor == null) return null;
        if (descriptor.startsWith("primitive-")) return descriptor.substring("primitive-".length());
        if ("array-literal".equals(descriptor)) return "java.lang.String[]";
        return descriptor.replace("#", ".");
    }

    private static boolean unresolved(ResolutionResult<SymbolReference> result) {
        return result.status() == org.mono2micro.parser.contract.resolution.ResolutionStatus.UNRESOLVED;
    }

    private static String canonicalCause(String cause) {
        return "NO_DECLARATION".equals(cause) || "MISSING_DEPENDENCY".equals(cause)
                || "MISSING_BUILD_UNIT".equals(cause)
                ? "DECLARATION_NOT_FOUND" : cause;
    }
}
