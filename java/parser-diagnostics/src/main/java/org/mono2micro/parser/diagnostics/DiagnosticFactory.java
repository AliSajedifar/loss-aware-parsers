package org.mono2micro.parser.diagnostics;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.contract.M2mCanonical;
import org.mono2micro.parser.source.SourceSpan;

public final class DiagnosticFactory {
    private DiagnosticFactory() {}

    public static DiagnosticRecord create(DiagnosticCode code, DiagnosticSeverity severity,
                                          DiagnosticStage stage, SourceSpan location,
                                          Map<String, String> parameters, List<String> relatedFactIds,
                                          DiagnosticDisposition disposition) {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(stage, "stage");
        Objects.requireNonNull(parameters, "parameters");
        Objects.requireNonNull(relatedFactIds, "relatedFactIds");
        validateParameters(code, parameters);
        String id = recomputeId(code, stage, location, parameters, relatedFactIds);
        return new DiagnosticRecord(id, code, severity, stage, location, parameters, relatedFactIds, disposition);
    }

    /** Recomputes the ID exclusively from ingredients serialized in Schema 2.1. */
    public static String recomputeId(DiagnosticCode code, DiagnosticStage stage, SourceSpan location,
                                     Map<String, String> parameters, List<String> relatedFactIds) {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(stage, "stage");
        Objects.requireNonNull(parameters, "parameters");
        Objects.requireNonNull(relatedFactIds, "relatedFactIds");
        String locationKey = location == null ? "<none>" : location.fileId() + ':'
                + location.startUtf8Byte() + ':' + location.endUtf8Byte();
        List<String> related = relatedFactIds.stream().distinct().sorted(M2mCanonical.utf8Order()).toList();
        String body = String.join("|",
                M2mCanonical.segment("code", code.stableCode()),
                M2mCanonical.segment("category", code.category().name()),
                M2mCanonical.segment("stage", stage.name()),
                M2mCanonical.segment("location", locationKey),
                M2mCanonical.segment("parameters", M2mCanonical.map(parameters)),
                M2mCanonical.segment("related", M2mCanonical.list(related)));
        return "diagnostic:" + M2mCanonical.hash("m2m-diagnostic-id-v1", body);
    }

    private static void validateParameters(DiagnosticCode code, Map<String, String> parameters) {
        java.util.Set<String> expected = switch (code) {
            case BUILD_MODEL_INCOMPLETE -> java.util.Set.of("build_unit_id", "completeness_status");
            case BUILD_EXECUTION_FAILED -> java.util.Set.of("build_unit_id", "failure_locus");
            case SCOPE_EXCLUSION_APPLIED -> java.util.Set.of("build_unit_id", "inclusion_state");
            case SYMBOL_UNRESOLVED -> java.util.Set.of("descriptor", "expected_kind");
            case MODE_DOWNGRADED -> java.util.Set.of("requested_mode", "achieved_mode", "cause");
            case GENERATED_SOURCE_GAP -> java.util.Set.of("build_unit_id",
                    "processor_artifact_count", "observed_generated_java_count",
                    "completeness_state");
            case GENERATED_MEMBER_GAP -> java.util.Set.of("owner_entity_id", "member_kind");
            default -> null;
        };
        if (expected != null && !parameters.keySet().equals(expected)) {
            throw new IllegalArgumentException(code + " parameters must be exactly " + expected);
        }
        parameters.forEach((name, value) -> {
            if (name == null || name.isBlank() || value == null || value.isBlank())
                throw new IllegalArgumentException("Diagnostic parameters must be non-blank strings");
        });
    }
}
