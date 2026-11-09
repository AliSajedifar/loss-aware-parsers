package org.mono2micro.parser.frontend.tck;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.diagnostics.DiagnosticRecord;
import org.mono2micro.parser.frontend.FrontendCapability;
import org.mono2micro.parser.frontend.FrontendDescriptor;
import org.mono2micro.parser.frontend.ParseStatus;
import org.mono2micro.parser.frontend.ParsedUnit;
import org.mono2micro.parser.source.SourceDocument;
import org.mono2micro.parser.source.SourceSpan;

/** Executable, frontend-neutral Stage 7 probes that every future adapter must satisfy. */
public final class FrontendTckMatrixAssertions {
    private FrontendTckMatrixAssertions() { }

    public static void assertAllCapabilities(FrontendDescriptor descriptor) {
        FrontendContractAssertions.assertDescriptorValid(descriptor);
        if (descriptor.capabilityClaims().size() != 13
                || !descriptor.capabilityClaims().keySet().equals(Set.of(FrontendCapability.values())))
            throw new AssertionError("The descriptor must explicitly evidence all 13 capabilities");
    }

    public static void assertAllResolutionStates(
            Map<ResolutionStatus, ResolutionResult<SymbolReference>> probes) {
        Objects.requireNonNull(probes, "probes");
        if (!probes.keySet().equals(Set.of(ResolutionStatus.values())))
            throw new AssertionError("Resolution probes must cover all ten normalized states");
        probes.forEach((status, result) -> {
            if (result == null || result.status() != status)
                throw new AssertionError("Resolution probe key/result mismatch: " + status);
        });
        requireTarget(probes.get(ResolutionStatus.RESOLVED_LOCAL), SymbolReference.Local.class);
        requireTarget(probes.get(ResolutionStatus.RESOLVED_PROJECT_EXCLUDED),
                SymbolReference.ProjectExcluded.class);
        requireTarget(probes.get(ResolutionStatus.RESOLVED_EXTERNAL), SymbolReference.External.class);
        if (probes.get(ResolutionStatus.AMBIGUOUS).candidates().size() < 2)
            throw new AssertionError("AMBIGUOUS must preserve multiple candidates");
        if (probes.get(ResolutionStatus.RECOVERED_PARTIAL).causeCode() == null)
            throw new AssertionError("RECOVERED_PARTIAL must preserve a recovery cause");
        if (probes.get(ResolutionStatus.FAILED).diagnosticIds().isEmpty())
            throw new AssertionError("FAILED resolution must preserve diagnostic evidence");
        if (probes.get(ResolutionStatus.UNRESOLVED).causeCode() == null)
            throw new AssertionError("UNRESOLVED must preserve a cause");
    }

    public static void assertAllParseStates(Map<ParseStatus, ParsedUnit> probes) {
        if (probes == null || !probes.keySet().equals(Set.of(ParseStatus.values())))
            throw new AssertionError("Parse probes must cover full, partial, failed, and not-attempted states");
        probes.forEach((status, unit) -> {
            if (unit == null || unit.status() != status)
                throw new AssertionError("Parse probe key/result mismatch: " + status);
            if ((status == ParseStatus.PARSED_PARTIAL || status == ParseStatus.PARSED_FAILED)
                    && unit.diagnostics().isEmpty())
                throw new AssertionError(status + " must preserve a frontend diagnostic");
        });
    }

    public static void assertCandidateAccounting(Collection<CandidateAccounting> accounting) {
        if (accounting == null || accounting.isEmpty())
            throw new AssertionError("Candidate accounting must not be empty");
        Set<String> families = new HashSet<>();
        for (CandidateAccounting family : accounting) {
            if (!families.add(family.family())) throw new AssertionError("Duplicate accounting family");
            if (!family.unobservableDenominator() && family.silentLossCount() != 0)
                throw new AssertionError("Silent loss in " + family.family() + ": " + family.silentLossCount());
        }
    }

    public static void assertNormalizationDropsAccounted(Collection<CandidateAccounting> accounting,
                                                          Collection<String> droppedCandidateKeys) {
        long declaredDrops = accounting.stream().mapToLong(CandidateAccounting::explicitLoss).sum();
        long distinctKeys = droppedCandidateKeys.stream().filter(value -> value != null && !value.isBlank())
                .distinct().count();
        if (declaredDrops != distinctKeys)
            throw new AssertionError("Every normalization drop requires one distinct source-derived candidate key");
    }

    public static void assertDiagnosticClosure(Collection<DiagnosticRecord> diagnostics,
                                               Set<String> canonicalFactIds) {
        Set<String> diagnosticIds = new HashSet<>();
        for (DiagnosticRecord diagnostic : diagnostics) {
            if (!diagnosticIds.add(diagnostic.diagnosticId()))
                throw new AssertionError("Duplicate frontend diagnostic id: " + diagnostic.diagnosticId());
            if (!canonicalFactIds.containsAll(diagnostic.relatedFactIds()))
                throw new AssertionError("Frontend diagnostic has a missing related fact");
            if (diagnostic.stage() == null || diagnostic.code() == null || diagnostic.disposition() == null)
                throw new AssertionError("Frontend diagnostic mapping is incomplete");
        }
    }

    public static void assertSourceSlices(SourceDocument source, Map<SourceSpan, String> expectedSlices) {
        if (expectedSlices == null || expectedSlices.isEmpty())
            throw new AssertionError("Source probe corpus must not be empty");
        expectedSlices.forEach((span, expected) -> {
            if (!source.fileId().equals(span.fileId()))
                throw new AssertionError("Source span belongs to another supplied document");
            String actual = source.slice(span);
            if (!Objects.equals(expected, actual))
                throw new AssertionError("Source slice is not reversible: expected=" + expected + ", actual=" + actual);
            int start = source.coordinates().utf16OffsetFromUtf8(Math.toIntExact(span.startUtf8Byte()));
            int end = source.coordinates().utf16OffsetFromUtf8(Math.toIntExact(span.endUtf8Byte()));
            if (!span.equals(source.coordinates().spanFromUtf16(source.fileId(), start, end)))
                throw new AssertionError("UTF-8/Unicode/line coordinate round trip failed");
        });
    }

    public static void assertLexicalDenominatorPolicy(LexicalDenominatorPolicy policy,
                                                       CandidateAccounting lexicalAccounting) {
        if (policy != LexicalDenominatorPolicy.SOURCE_BACKED_LEXICAL_OCCURRENCES)
            throw new AssertionError("Unknown lexical denominator policy");
        if (!"lexical".equals(lexicalAccounting.family()) || lexicalAccounting.unobservableDenominator())
            throw new AssertionError("Lexical candidates must use an observable source-backed denominator");
        assertCandidateAccounting(List.of(lexicalAccounting));
    }

    public static void assertNormalizedEvidenceReferences(Collection<String> references) {
        for (String reference : references) {
            if (reference == null || !reference.matches("native-evidence:[0-9a-f]{64}"))
                throw new AssertionError("Native evidence must use a normalized content-addressed reference");
        }
    }

    public static void assertNativeTokensAbsentFromScientificIdentity(Collection<String> identityInputs,
                                                                      Collection<String> rawNativeTokens) {
        for (String identity : identityInputs) {
            for (String token : rawNativeTokens) {
                if (token != null && !token.isBlank() && identity.contains(token))
                    throw new AssertionError("Raw native token leaked into scientific identity");
            }
        }
    }

    private static void requireTarget(ResolutionResult<SymbolReference> result,
                                      Class<? extends SymbolReference> type) {
        if (!type.isInstance(result.target()))
            throw new AssertionError(result.status() + " has the wrong normalized target kind");
    }
}
