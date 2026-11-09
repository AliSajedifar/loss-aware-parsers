package org.mono2micro.parser.intake;

import java.util.List;
import java.util.Objects;
import org.mono2micro.parser.contract.M2mCanonical;

/** Closed, deterministically ordered inventory of Java source inputs, including exact empty
 * inventories for authority-declared resolution-only build roots. */
public record SourceInventoryManifest(String manifestHash, List<SourceInventoryEntry> entries) {
    public SourceInventoryManifest {
        manifestHash = IntakeText.requireSha256(manifestHash, "manifestHash");
        entries = Objects.requireNonNull(entries, "entries").stream().distinct().sorted().toList();
        if (!manifestHash.equals(calculateHash(entries)))
            throw new IllegalArgumentException("Source inventory hash mismatch");
    }

    static String calculateHash(List<SourceInventoryEntry> entries) {
        return M2mCanonical.hash("m2m-real-project-source-inventory-v1",
                M2mCanonical.list(entries.stream().sorted().map(SourceInventoryEntry::canonicalValue).toList()));
    }
}
