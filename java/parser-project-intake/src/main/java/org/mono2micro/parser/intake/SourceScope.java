package org.mono2micro.parser.intake;

import java.util.List;
import java.util.Objects;

/** Explicit scope supplied by pilot authority; build-tool defaults are never inferred here. */
public record SourceScope(List<SourceRootSpec> includedRoots, List<String> excludedPaths, String encoding) {
    public SourceScope {
        includedRoots = Objects.requireNonNull(includedRoots, "includedRoots").stream()
                .distinct().sorted().toList();
        if (includedRoots.isEmpty()) throw new IllegalArgumentException("At least one source root is required");
        excludedPaths = Objects.requireNonNull(excludedPaths, "excludedPaths").stream()
                .map(value -> IntakePaths.requireRelative(value, "excluded path")).distinct().sorted().toList();
        encoding = IntakeText.requireText(encoding, "encoding");
    }
}
