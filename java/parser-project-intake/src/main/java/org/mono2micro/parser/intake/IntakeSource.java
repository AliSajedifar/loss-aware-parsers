package org.mono2micro.parser.intake;

import org.mono2micro.parser.source.SourceDocument;

/** SourceDocument plus the build/root identities needed by a future neutral run context. */
public record IntakeSource(String repositoryRelativePath, String buildUnitId,
                           String sourceRootId, SourceDocument document) implements Comparable<IntakeSource> {
    public IntakeSource {
        repositoryRelativePath = IntakePaths.requireRelative(repositoryRelativePath, "repositoryRelativePath");
        buildUnitId = IntakeText.requireText(buildUnitId, "buildUnitId");
        sourceRootId = IntakeText.requireText(sourceRootId, "sourceRootId");
        if (document == null) throw new IllegalArgumentException("document is required");
    }

    @Override public int compareTo(IntakeSource other) {
        return repositoryRelativePath.compareTo(other.repositoryRelativePath);
    }
}
