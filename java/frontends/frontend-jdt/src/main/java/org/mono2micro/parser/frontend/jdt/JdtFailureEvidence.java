package org.mono2micro.parser.frontend.jdt;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.mono2micro.parser.diagnostics.*;
import org.mono2micro.parser.frontend.NativeEvidenceKind;
import org.mono2micro.parser.frontend.NativeEvidenceSink;

/** Bounded operational evidence; its content never participates in canonical diagnostics. */
final class JdtFailureEvidence {
    private static final int MAX_CHARACTERS = 2048; // At most 8192 UTF-8 bytes.
    private JdtFailureEvidence() { }

    static DiagnosticRecord record(NativeEvidenceSink sink, RuntimeException failure,
                                   String sourceId, String unitId) {
        var diagnostic = DiagnosticFactory.create(DiagnosticCode.INTERNAL_FAILURE, DiagnosticSeverity.ERROR,
                DiagnosticStage.ADAPTER, null,
                Map.of("failure_kind", failure.getClass().getSimpleName(), "operation", "JDT_PARSE_MAP"),
                List.of(), DiagnosticDisposition.FILE_PARTIAL);
        StringBuilder content = new StringBuilder();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        append(content, failure, "failure", 0, seen);
        sink.record(NativeEvidenceKind.FAILURE, content.toString(), List.of(diagnostic.diagnosticId()),
                Map.of("failureClass", failure.getClass().getName(), "operation", "JDT_PARSE_MAP",
                        "sourceFileId", sourceId, "buildUnitId", unitId));
        return diagnostic;
    }

    private static void append(StringBuilder out, Throwable failure, String relation,
                               int depth, Set<Throwable> seen) {
        if (failure == null || depth >= 6 || seen.size() >= 12 || out.length() >= MAX_CHARACTERS) return;
        if (!seen.add(failure)) { bounded(out, relation + ": [cycle]\n"); return; }
        String message = failure.getMessage();
        bounded(out, relation + ": " + failure.getClass().getName() + ": "
                + (message == null || message.isBlank() ? "(no exception message)"
                        : message.substring(0, Math.min(message.length(), 160))) + "\n");
        // Summaries precede frames so the root trace cannot crowd out the cause/suppressed chain.
        append(out, failure.getCause(), "cause", depth + 1, seen);
        Throwable[] suppressed = failure.getSuppressed();
        for (int i = 0; i < Math.min(4, suppressed.length); i++)
            append(out, suppressed[i], "suppressed", depth + 1, seen);
        StackTraceElement[] frames = failure.getStackTrace();
        for (int i = 0; i < Math.min(2, frames.length); i++) bounded(out, "  at " + frames[i] + "\n");
    }

    private static void bounded(StringBuilder out, String value) {
        int length = Math.min(value.length(), MAX_CHARACTERS - out.length());
        if (length > 0) out.append(value, 0, length);
    }
}
