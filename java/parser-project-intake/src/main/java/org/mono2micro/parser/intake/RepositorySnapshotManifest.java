package org.mono2micro.parser.intake;

import java.util.List;
import java.util.Objects;
import org.mono2micro.parser.contract.M2mCanonical;

/** Deterministic snapshot evidence independent of a frontend or fixture. */
public record RepositorySnapshotManifest(
        String snapshotId,
        String repositoryKey,
        String commit,
        String gitTree,
        String submoduleStateHash,
        String contentManifestHash,
        boolean cleanWorktree,
        List<RepositoryContentEntry> entries) {

    public RepositorySnapshotManifest {
        snapshotId = IntakeText.requireText(snapshotId, "snapshotId");
        repositoryKey = IntakeText.requireText(repositoryKey, "repositoryKey");
        commit = IntakeText.requireSha1(commit, "commit");
        gitTree = IntakeText.requireSha1(gitTree, "gitTree");
        submoduleStateHash = IntakeText.requireSha256(submoduleStateHash, "submoduleStateHash");
        contentManifestHash = IntakeText.requireSha256(contentManifestHash, "contentManifestHash");
        entries = Objects.requireNonNull(entries, "entries").stream().distinct().sorted().toList();
        if (entries.isEmpty()) throw new IllegalArgumentException("Repository snapshot must contain tracked entries");
        String expected = calculateContentHash(entries);
        if (!expected.equals(contentManifestHash))
            throw new IllegalArgumentException("Repository content manifest hash mismatch");
    }

    static String calculateContentHash(List<RepositoryContentEntry> entries) {
        return M2mCanonical.hash("m2m-real-project-content-manifest-v1",
                M2mCanonical.list(entries.stream().sorted().map(RepositoryContentEntry::canonicalValue).toList()));
    }
}
