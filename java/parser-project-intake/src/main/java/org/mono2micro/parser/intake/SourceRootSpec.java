package org.mono2micro.parser.intake;

import java.util.Objects;
import org.mono2micro.parser.scope.SourceRole;

/** One explicitly authorized repository-relative Java source root. */
public record SourceRootSpec(String path, SourceRole role) implements Comparable<SourceRootSpec> {
    public SourceRootSpec {
        path = IntakePaths.requireRelative(path, "source root");
        Objects.requireNonNull(role, "role");
    }

    @Override public int compareTo(SourceRootSpec other) {
        int compared = path.compareTo(other.path);
        return compared != 0 ? compared : role.compareTo(other.role);
    }
}
