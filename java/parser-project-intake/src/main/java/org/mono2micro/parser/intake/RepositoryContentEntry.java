package org.mono2micro.parser.intake;

/** Immutable evidence for one tracked repository path. */
public record RepositoryContentEntry(
        String path, String gitMode, String gitObjectId, long byteLength, String sha256)
        implements Comparable<RepositoryContentEntry> {
    public RepositoryContentEntry {
        path = IntakePaths.requireRelative(path, "content path");
        gitMode = IntakeText.requireText(gitMode, "gitMode");
        gitObjectId = IntakeText.requireSha1(gitObjectId, "gitObjectId");
        if (byteLength < 0) throw new IllegalArgumentException("byteLength must be non-negative");
        sha256 = IntakeText.requireSha256(sha256, "sha256");
    }

    String canonicalValue() {
        return String.join("\u0000", path, gitMode, gitObjectId, Long.toString(byteLength), sha256);
    }

    @Override public int compareTo(RepositoryContentEntry other) { return path.compareTo(other.path); }
}
