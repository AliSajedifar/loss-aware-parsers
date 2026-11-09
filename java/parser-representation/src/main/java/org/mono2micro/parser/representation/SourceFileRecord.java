package org.mono2micro.parser.representation;

import java.util.List;
import java.util.Base64;
import org.mono2micro.parser.contract.Hashing;

public record SourceFileRecord(String id, String semanticKey, String sourceRootId, String path,
                               String originalHash, long originalByteLength, String encoding,
                               String originalContentBase64, long canonicalUtf8Length, String canonicalUtf8Text,
                               String sourceSetRole, String origin, String componentRole,
                               String inclusionState, SourceParseStatus parseStatus,
                               List<String> diagnosticIds, List<String> requirementRefs)
        implements Comparable<SourceFileRecord> {
    public SourceFileRecord {
        requireText(id, "id"); requireText(semanticKey, "semanticKey"); requireText(sourceRootId, "sourceRootId");
        requireText(path, "path"); requireText(originalHash, "originalHash"); requireText(encoding, "encoding");
        if (originalContentBase64 == null) throw new IllegalArgumentException("originalContentBase64 is required");
        requireText(sourceSetRole, "sourceSetRole"); requireText(origin, "origin");
        requireText(componentRole, "componentRole"); requireText(inclusionState, "inclusionState");
        if (originalByteLength < 0 || canonicalUtf8Length < 0)
            throw new IllegalArgumentException("Source lengths must be non-negative");
        if (canonicalUtf8Text == null
                || canonicalUtf8Text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length != canonicalUtf8Length)
            throw new IllegalArgumentException("canonicalUtf8Text does not match canonicalUtf8Length");
        byte[] original;
        try { original = Base64.getDecoder().decode(originalContentBase64); }
        catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("originalContentBase64 is invalid", invalid); }
        if (original.length != originalByteLength || !Hashing.sha256Hex(original).equals(originalHash))
            throw new IllegalArgumentException("Original source bytes do not match length/hash provenance");
        if (parseStatus == null) throw new IllegalArgumentException("parseStatus is required");
        diagnosticIds = diagnosticIds.stream().distinct().sorted().toList();
        requirementRefs = requirementRefs.stream().distinct().sorted().toList();
    }
    @Override public int compareTo(SourceFileRecord other) { return id.compareTo(other.id); }
    private static void requireText(String v, String n) { if (v == null || v.isBlank()) throw new IllegalArgumentException(n + " is required"); }
}
