package org.mono2micro.parser.intake;

/** Every POM/JAR materialized while Maven builds the effective model and compile classpath. */
public record MavenResolutionArtifactEntry(
        String coordinate,
        String usage,
        String repositoryOrigin,
        String repositoryRelativePath,
        String absolutePath,
        long byteLength,
        String sha256) implements Comparable<MavenResolutionArtifactEntry> {

    public MavenResolutionArtifactEntry {
        coordinate = IntakeText.requireText(coordinate, "coordinate");
        usage = IntakeText.requireText(usage, "usage");
        repositoryOrigin = IntakeText.requireText(repositoryOrigin, "repositoryOrigin");
        repositoryRelativePath = IntakePaths.requireRelative(repositoryRelativePath, "repositoryRelativePath");
        absolutePath = IntakeText.requireText(absolutePath, "absolutePath");
        if (byteLength < 0) throw new IllegalArgumentException("byteLength must be non-negative");
        sha256 = IntakeText.requireSha256(sha256, "sha256");
    }

    String canonicalValue() {
        return String.join("\u0000", coordinate, usage, repositoryOrigin, repositoryRelativePath,
                Long.toString(byteLength), sha256);
    }

    @Override public int compareTo(MavenResolutionArtifactEntry other) {
        return repositoryRelativePath.compareTo(other.repositoryRelativePath);
    }
}
