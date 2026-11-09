package org.mono2micro.parser.project;

import org.mono2micro.parser.scope.ScopeInclusion;
import org.mono2micro.parser.scope.SourceOrigin;
import org.mono2micro.parser.scope.SourceRole;

public record SourceRoot(String id, String path, SourceRole role, SourceOrigin origin,
                         ScopeInclusion inclusion) implements Comparable<SourceRoot> {
    public SourceRoot {
        if (id == null || id.isBlank() || path == null || path.isBlank() || role == null || origin == null || inclusion == null)
            throw new IllegalArgumentException("SourceRoot fields are required");
    }
    @Override public int compareTo(SourceRoot other) { return id.compareTo(other.id); }
}
