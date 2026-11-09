package org.mono2micro.parser.representation;

import java.util.List;

public record RepositorySnapshotRecord(
        String id,
        String semanticKey,
        String repositoryKey,
        String revision,
        String submoduleStateHash,
        String contentManifestHash,
        List<String> requirementRefs) implements Comparable<RepositorySnapshotRecord> {

    public RepositorySnapshotRecord {
        requireText(id, "id");
        requireText(semanticKey, "semanticKey");
        requireText(repositoryKey, "repositoryKey");
        requireText(revision, "revision");
        requireText(submoduleStateHash, "submoduleStateHash");
        requireText(contentManifestHash, "contentManifestHash");
        requirementRefs = requirementRefs.stream().distinct().sorted().toList();
    }

    @Override public int compareTo(RepositorySnapshotRecord other) { return id.compareTo(other.id); }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
    }
}
