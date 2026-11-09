package org.mono2micro.parser.intake;

import java.util.Objects;

/** Result-neutral scope evidence for one tracked Java path. */
public record JavaPathScopeEntry(String path, JavaPathScopeTerminal terminal, String authorityBasis)
        implements Comparable<JavaPathScopeEntry> {
    public JavaPathScopeEntry {
        path = IntakePaths.requireRelative(path, "Java scope path");
        Objects.requireNonNull(terminal, "terminal");
        authorityBasis = IntakeText.requireText(authorityBasis, "authorityBasis");
    }

    @Override public int compareTo(JavaPathScopeEntry other) { return path.compareTo(other.path); }
}
