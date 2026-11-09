package org.mono2micro.parser.diagnostics;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.mono2micro.parser.source.SourceSpan;

public record DiagnosticRecord(
        String diagnosticId,
        DiagnosticCode code,
        DiagnosticCategory category,
        DiagnosticSeverity severity,
        DiagnosticStage stage,
        SourceSpan location,
        Map<String, String> parameters,
        List<String> relatedFactIds,
        DiagnosticDisposition disposition,
        List<String> requirementRefs) implements Comparable<DiagnosticRecord> {

    public DiagnosticRecord(String diagnosticId, DiagnosticCode code, DiagnosticSeverity severity,
                            DiagnosticStage stage, SourceSpan location, Map<String, String> parameters,
                            List<String> relatedFactIds, DiagnosticDisposition disposition) {
        this(diagnosticId, code, code.category(), severity, stage, location, parameters, relatedFactIds, disposition);
    }

    public DiagnosticRecord(String diagnosticId, DiagnosticCode code, DiagnosticCategory category,
                            DiagnosticSeverity severity, DiagnosticStage stage, SourceSpan location,
                            Map<String, String> parameters, List<String> relatedFactIds,
                            DiagnosticDisposition disposition) {
        this(diagnosticId, code, category, severity, stage, location, parameters, relatedFactIds,
                disposition, defaultRequirements(code));
    }

    public DiagnosticRecord {
        requireText(diagnosticId, "diagnosticId");
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(category, "category");
        if (category != code.category()) throw new IllegalArgumentException("Diagnostic category must match code");
        Objects.requireNonNull(severity, "severity");
        Objects.requireNonNull(stage, "stage");
        Objects.requireNonNull(disposition, "disposition");
        parameters = Map.copyOf(new TreeMap<>(Objects.requireNonNull(parameters, "parameters")));
        relatedFactIds = Objects.requireNonNull(relatedFactIds, "relatedFactIds").stream().distinct().sorted().toList();
        requirementRefs = Objects.requireNonNull(requirementRefs, "requirementRefs").stream().distinct().sorted().toList();
        if (requirementRefs.isEmpty()) throw new IllegalArgumentException("Diagnostic requirementRefs are required");
    }

    @Override
    public int compareTo(DiagnosticRecord other) {
        int value = code.stableCode().compareTo(other.code.stableCode());
        if (value != 0) return value;
        value = stage.compareTo(other.stage);
        if (value != 0) return value;
        String thisFile = location == null ? "" : location.fileId();
        String otherFile = other.location == null ? "" : other.location.fileId();
        value = thisFile.compareTo(otherFile);
        if (value != 0) return value;
        long thisOffset = location == null ? -1 : location.startUtf8Byte();
        long otherOffset = other.location == null ? -1 : other.location.startUtf8Byte();
        value = Long.compare(thisOffset, otherOffset);
        return value != 0 ? value : diagnosticId.compareTo(other.diagnosticId);
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
    }

    private static List<String> defaultRequirements(DiagnosticCode code) {
        return code.category() == DiagnosticCategory.COVERAGE
                ? List.of("JPR-COV-001", "JPR-DIAG-001") : List.of("JPR-DIAG-001");
    }
}
