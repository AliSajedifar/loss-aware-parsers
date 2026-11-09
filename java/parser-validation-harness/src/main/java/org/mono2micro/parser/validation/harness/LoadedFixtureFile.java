package org.mono2micro.parser.validation.harness;

import java.util.Objects;
import org.mono2micro.parser.frontend.fixture.FixtureDefinition;
import org.mono2micro.parser.source.SourceDocument;

/**
 * One controlled source file of a fixture build unit, with the fake frontend observations that drive
 * its analysis. The observations are implementation inputs; they are never oracle evidence.
 */
public record LoadedFixtureFile(String relativePath, String sourceRootPath, SourceDocument source,
                                FixtureDefinition frontendDefinition)
        implements Comparable<LoadedFixtureFile> {
    public LoadedFixtureFile {
        if (relativePath == null || relativePath.isBlank())
            throw new IllegalArgumentException("relativePath is required");
        if (sourceRootPath == null || sourceRootPath.isBlank())
            throw new IllegalArgumentException("sourceRootPath is required");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(frontendDefinition, "frontendDefinition");
    }

    @Override public int compareTo(LoadedFixtureFile other) {
        return relativePath.compareTo(other.relativePath);
    }
}
