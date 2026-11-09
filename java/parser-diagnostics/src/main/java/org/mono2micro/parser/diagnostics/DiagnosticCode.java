package org.mono2micro.parser.diagnostics;

public enum DiagnosticCode {
    SCOPE_CLASSIFICATION_UNRESOLVED(DiagnosticCategory.SCOPE_CONFIGURATION),
    SCOPE_EXCLUSION_APPLIED(DiagnosticCategory.SCOPE_CONFIGURATION),
    CONFIGURATION_INCOMPARABLE(DiagnosticCategory.SCOPE_CONFIGURATION),
    SOURCE_DECODING_FAILED(DiagnosticCategory.SOURCE),
    SOURCE_PROVENANCE_INVALID(DiagnosticCategory.SOURCE),
    BUILD_DISCOVERY_FAILURE(DiagnosticCategory.BUILD_MODEL),
    BUILD_MODEL_INCOMPLETE(DiagnosticCategory.BUILD_MODEL),
    BUILD_EXECUTION_FAILED(DiagnosticCategory.BUILD_MODEL),
    PARSE_FAILED(DiagnosticCategory.PARSE_RECOVERY),
    PARSE_RECOVERED(DiagnosticCategory.PARSE_RECOVERY),
    COMPILER_DIAGNOSTIC(DiagnosticCategory.RESOLUTION),
    SYMBOL_UNRESOLVED(DiagnosticCategory.RESOLUTION),
    SYMBOL_AMBIGUOUS(DiagnosticCategory.RESOLUTION),
    GENERATED_SOURCE_GAP(DiagnosticCategory.GENERATED_SOURCE),
    GENERATED_MEMBER_GAP(DiagnosticCategory.GENERATED_SOURCE),
    UNOBSERVABLE_DENOMINATOR(DiagnosticCategory.COVERAGE),
    COVERAGE_INVARIANT_FAILURE(DiagnosticCategory.COVERAGE),
    NORMALIZATION_DROP(DiagnosticCategory.COVERAGE),
    /** Historical compatibility only. New explicit drops use {@link #NORMALIZATION_DROP}. */
    SILENT_LOSS(DiagnosticCategory.COVERAGE),
    ID_DUPLICATE_CONFLICT(DiagnosticCategory.IDENTITY),
    ID_COLLISION(DiagnosticCategory.IDENTITY),
    SCHEMA_VALIDATION_FAILED(DiagnosticCategory.SCHEMA_SERIALIZATION),
    SEMANTIC_INVARIANT_FAILED(DiagnosticCategory.SCHEMA_SERIALIZATION),
    MODE_DOWNGRADED(DiagnosticCategory.SCOPE_CONFIGURATION),
    FRAMEWORK_INTERPRETATION_NOT_ATTEMPTED(DiagnosticCategory.EXTENSION_PROFILE),
    PROFILE_INPUT_INCOMPLETE(DiagnosticCategory.EXTENSION_PROFILE),
    INTERNAL_FAILURE(DiagnosticCategory.INTERNAL_TOOL);

    private final DiagnosticCategory category;

    DiagnosticCode(DiagnosticCategory category) { this.category = category; }

    public DiagnosticCategory category() { return category; }

    public String stableCode() { return "M2M-" + name().replace('_', '-'); }
}
