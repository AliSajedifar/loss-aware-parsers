package org.mono2micro.parser.project;

import java.util.List;
import java.util.Map;
import org.mono2micro.parser.diagnostics.*;

/** Shared deterministic diagnostic for an explicitly incomplete input environment. */
public final class BuildEnvironmentDiagnostics {
    private BuildEnvironmentDiagnostics() { }
    public static DiagnosticRecord incomplete(String buildUnitId) {
        return DiagnosticFactory.create(DiagnosticCode.BUILD_MODEL_INCOMPLETE,
                DiagnosticSeverity.WARNING, DiagnosticStage.BUILD_MODEL, null,
                Map.of("build_unit_id", buildUnitId, "completeness_status", "INCOMPLETE"),
                List.of(buildUnitId), DiagnosticDisposition.MODE_DOWNGRADED);
    }
}
