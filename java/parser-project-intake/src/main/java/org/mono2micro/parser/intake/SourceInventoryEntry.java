package org.mono2micro.parser.intake;

import org.mono2micro.parser.scope.SourceRole;

/** One exact source input selected by the authority scope. */
public record SourceInventoryEntry(
        String sourceId,
        String path,
        String sourceRootPath,
        SourceRole role,
        String encoding,
        long byteLength,
        String contentSha256) implements Comparable<SourceInventoryEntry> {

    public SourceInventoryEntry {
        sourceId = IntakeText.requireText(sourceId, "sourceId");
        path = IntakePaths.requireRelative(path, "source path");
        sourceRootPath = IntakePaths.requireRelative(sourceRootPath, "sourceRootPath");
        if (role == null) throw new IllegalArgumentException("role is required");
        encoding = IntakeText.requireText(encoding, "encoding");
        if (byteLength < 0) throw new IllegalArgumentException("byteLength must be non-negative");
        contentSha256 = IntakeText.requireSha256(contentSha256, "contentSha256");
    }

    String canonicalValue() {
        return String.join("\u0000", sourceId, path, sourceRootPath, role.name(), encoding,
                Long.toString(byteLength), contentSha256);
    }

    @Override public int compareTo(SourceInventoryEntry other) { return path.compareTo(other.path); }
}
