package org.mono2micro.parser.intake;

/** Hash-bound artifact in Maven's production compile classpath. */
public record MavenArtifactEntry(
        String coordinate,
        String scope,
        String repositoryOrigin,
        String repositoryRelativePath,
        String absolutePath,
        long byteLength,
        String sha256,
        int classpathOrdinal) implements Comparable<MavenArtifactEntry> {

    public MavenArtifactEntry {
        coordinate = IntakeText.requireText(coordinate, "coordinate");
        scope = IntakeText.requireText(scope, "scope");
        repositoryOrigin = IntakeText.requireText(repositoryOrigin, "repositoryOrigin");
        repositoryRelativePath = IntakePaths.requireRelative(repositoryRelativePath, "repositoryRelativePath");
        absolutePath = IntakeText.requireText(absolutePath, "absolutePath");
        if (byteLength < 0 || classpathOrdinal < 0)
            throw new IllegalArgumentException("Artifact length/ordinal must be non-negative");
        sha256 = IntakeText.requireSha256(sha256, "sha256");
    }

    String canonicalValue() {
        return String.join("\u0000", Integer.toString(classpathOrdinal), coordinate, scope, repositoryOrigin,
                repositoryRelativePath, Long.toString(byteLength), sha256);
    }

    @Override public int compareTo(MavenArtifactEntry other) {
        int compared = Integer.compare(classpathOrdinal, other.classpathOrdinal);
        return compared != 0 ? compared : coordinate.compareTo(other.coordinate);
    }
}
