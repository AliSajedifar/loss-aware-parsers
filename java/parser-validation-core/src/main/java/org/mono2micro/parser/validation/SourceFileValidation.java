package org.mono2micro.parser.validation;

import java.nio.charset.StandardCharsets;
import java.nio.CharBuffer;
import java.nio.charset.CodingErrorAction;
import java.util.Objects;
import org.mono2micro.parser.source.SourceDocument;

/** One immutable set of source derivations shared by every invariant check for a file. */
final class SourceFileValidation {
    private final int originalByteLength;
    private final String originalDigest;
    private final SourceDocument document;
    private final byte[] canonicalBytes;

    private SourceFileValidation(int originalByteLength, SourceDocument document, byte[] canonicalBytes) {
        this.originalByteLength = originalByteLength;
        this.originalDigest = document.contentHash();
        this.document = document;
        this.canonicalBytes = canonicalBytes;
    }

    static SourceFileValidation decode(String fileId, byte[] originalBytes, String encoding,
                                       String canonicalText) {
        Objects.requireNonNull(originalBytes, "originalBytes");
        SourceDocument document = SourceDocument.decode(fileId, originalBytes, encoding);
        byte[] canonical = document.text().equals(canonicalText)
                ? document.canonicalUtf8Bytes() : canonicalText.getBytes(StandardCharsets.UTF_8);
        return new SourceFileValidation(originalBytes.length, document, canonical);
    }

    SourceDocument document() {
        return document;
    }

    byte[] originalBytes() {
        return document.originalBytes();
    }

    String originalDigest() {
        return originalDigest;
    }

    int originalByteLength() {
        return originalByteLength;
    }

    int canonicalByteLength() {
        return canonicalBytes.length;
    }

    boolean canonicalRangeEquals(long startValue, long endValue, String claimedSlice) {
        int start = Math.toIntExact(startValue);
        int end = Math.toIntExact(endValue);
        if (start < 0 || end < start || end > canonicalBytes.length) return false;
        try {
            var claimed = StandardCharsets.UTF_8.newEncoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .encode(CharBuffer.wrap(claimedSlice));
            if (claimed.remaining() != end - start) return false;
            for (int index = start; index < end; index++) {
                if (canonicalBytes[index] != claimed.get()) return false;
            }
        } catch (java.nio.charset.CharacterCodingException invalidUnicode) {
            return false;
        }
        return true;
    }
}
