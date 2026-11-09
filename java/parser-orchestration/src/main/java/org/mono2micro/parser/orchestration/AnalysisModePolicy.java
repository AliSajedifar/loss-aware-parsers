package org.mono2micro.parser.orchestration;

import org.mono2micro.parser.contract.AnalysisMode;
import org.mono2micro.parser.coverage.CoverageSummary;
import org.mono2micro.parser.extraction.ExtractionResult;
import org.mono2micro.parser.frontend.ParseStatus;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.project.Completeness;

public final class AnalysisModePolicy {
    public AnalysisMode decide(AnalysisMode requested, ParseStatus parseStatus,
                               ExtractionResult extraction, CoverageSummary coverage,
                               Completeness environmentCompleteness) {
        return decide(requested, parseStatus, extraction, coverage, environmentCompleteness, false);
    }

    public AnalysisMode decide(AnalysisMode requested, ParseStatus parseStatus,
                               ExtractionResult extraction, CoverageSummary coverage,
                               Completeness environmentCompleteness, boolean layeredAnnotations) {
        if (requested == AnalysisMode.DEGRADED) return AnalysisMode.DEGRADED;
        if (parseStatus != ParseStatus.PARSED_FULL || !coverage.conserved()
                || coverage.unobservableDenominators() > 0
                || environmentCompleteness != Completeness.COMPLETE) return AnalysisMode.DEGRADED;
        if (coverage.terminalBuckets().entrySet().stream()
                .anyMatch(entry -> (entry.getKey().endsWith("/DROPPED_EXPLICIT")
                        || entry.getKey().equals("NORMALIZATION/normalization.native-denominator/NOT_ATTEMPTED"))
                        && entry.getValue() > 0))
            return AnalysisMode.DEGRADED;
        boolean incompleteResolution = extraction.relations().stream()
                .anyMatch(relation -> incomplete(relation.declaredTarget()))
                || extraction.fields().stream().anyMatch(field -> incomplete(field.declaredType()))
                || extraction.annotations().stream().anyMatch(annotation -> incomplete(annotation.annotationType())
                || annotation.memberValues().stream().anyMatch(this::incomplete))
                || layeredAnnotations && (extraction.javaAnnotationOccurrences().stream().anyMatch(annotation ->
                        incomplete(annotation.typeResolution())
                                || annotation.memberValues().stream().anyMatch(this::incomplete))
                || extraction.javaAnnotationDefaults().stream().anyMatch(value -> incomplete(value.value()))
                || extraction.javaStaticSemantics().structuralRelations().stream()
                        .anyMatch(value -> incomplete(value.targetResolution())));
        return incompleteResolution ? AnalysisMode.DEGRADED : AnalysisMode.FULL;
    }

    private boolean incomplete(org.mono2micro.parser.extraction.AnnotationValueDraft value) {
        if (incomplete(value.resolution())) return true;
        return incomplete(value.normalizedValue());
    }

    private boolean incomplete(org.mono2micro.parser.extraction.NormalizedAnnotationValueDraft value) {
        return switch (value) {
            case org.mono2micro.parser.extraction.NormalizedAnnotationValueDraft.NestedAnnotation nested ->
                    incompleteReference(nested.annotationType()) || nested.memberValues().stream().anyMatch(this::incomplete);
            case org.mono2micro.parser.extraction.NormalizedAnnotationValueDraft.Array array ->
                    array.elements().stream().anyMatch(this::incomplete);
            case org.mono2micro.parser.extraction.NormalizedAnnotationValueDraft.Constant constant ->
                    incompleteReference(constant.constantReference()) || incomplete(constant.value());
            case org.mono2micro.parser.extraction.NormalizedAnnotationValueDraft.ClassLiteral literal ->
                    incompleteReference(literal.typeReference());
            case org.mono2micro.parser.extraction.NormalizedAnnotationValueDraft.EnumConstant valueEnum ->
                    incompleteReference(valueEnum.enumType());
            default -> false;
        };
    }

    private boolean incompleteReference(org.mono2micro.parser.contract.resolution.SymbolReference value) {
        return value instanceof org.mono2micro.parser.contract.resolution.SymbolReference.Unresolved
                || value instanceof org.mono2micro.parser.contract.resolution.SymbolReference.Candidates;
    }

    private boolean incomplete(ResolutionResult<?> resolution) {
        return switch (resolution.status()) {
            case RESOLVED_LOCAL, RESOLVED_PROJECT_EXCLUDED, RESOLVED_EXTERNAL, NOT_APPLICABLE, EXCLUDED -> false;
            case RECOVERED_PARTIAL, AMBIGUOUS, UNRESOLVED, NOT_ATTEMPTED, FAILED -> true;
        };
    }
}
