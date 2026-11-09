package org.mono2micro.parser.source;

public record SourcePosition(int line, int column) {
    public SourcePosition {
        if (line < 1) throw new IllegalArgumentException("line must be one-based");
        if (column < 0) throw new IllegalArgumentException("column must be non-negative");
    }
}

