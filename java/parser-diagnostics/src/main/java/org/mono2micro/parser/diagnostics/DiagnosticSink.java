package org.mono2micro.parser.diagnostics;

import java.util.List;

public interface DiagnosticSink {
    void report(DiagnosticRecord diagnostic);
    List<DiagnosticRecord> freeze();
}

