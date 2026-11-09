package org.mono2micro.parser.diagnostics;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class InMemoryDiagnosticSink implements DiagnosticSink {
    private final Map<String, DiagnosticRecord> diagnostics = new HashMap<>();
    private boolean frozen;

    @Override
    public synchronized void report(DiagnosticRecord diagnostic) {
        if (frozen) throw new IllegalStateException("Diagnostic sink is frozen");
        Objects.requireNonNull(diagnostic, "diagnostic");
        DiagnosticRecord previous = diagnostics.putIfAbsent(diagnostic.diagnosticId(), diagnostic);
        if (previous != null && !previous.equals(diagnostic)) {
            throw new IllegalStateException("Conflicting diagnostic ID: " + diagnostic.diagnosticId());
        }
    }

    @Override
    public synchronized List<DiagnosticRecord> freeze() {
        frozen = true;
        ArrayList<DiagnosticRecord> result = new ArrayList<>(diagnostics.values());
        result.sort(null);
        return List.copyOf(result);
    }
}

