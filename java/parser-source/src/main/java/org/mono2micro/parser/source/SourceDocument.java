package org.mono2micro.parser.source;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;
import org.mono2micro.parser.contract.Hashing;

public final class SourceDocument {
    private final String fileId;
    private final byte[] originalBytes;
    private final Charset originalCharset;
    private final String text;
    private final byte[] canonicalUtf8Bytes;
    private final String contentHash;
    private final SourceCoordinateMap coordinates;

    private SourceDocument(String fileId, byte[] originalBytes, Charset charset, String text,
                           int contentOffset) {
        this.fileId = requireText(fileId, "fileId");
        this.originalBytes = Arrays.copyOf(originalBytes, originalBytes.length);
        this.originalCharset = charset;
        this.text = text;
        this.canonicalUtf8Bytes = text.getBytes(StandardCharsets.UTF_8);
        this.contentHash = Hashing.sha256Hex(originalBytes);
        this.coordinates = new SourceCoordinateMap(text, charset, contentOffset, originalBytes.length);
    }

    public static SourceDocument decode(String fileId, byte[] bytes, String requestedEncoding) {
        Objects.requireNonNull(bytes, "bytes");
        Charset requested = Charset.forName(requireText(requestedEncoding, "requestedEncoding"));
        Bom bom = Bom.detect(bytes);
        Charset actual = selectCharset(requested, bom);
        int offset = bom.length;
        try {
            CharBuffer decoded = actual.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, offset, bytes.length - offset));
            return new SourceDocument(fileId, bytes, actual, decoded.toString(), offset);
        } catch (CharacterCodingException exception) {
            throw new SourceDecodingException("Unable to decode " + fileId + " as " + actual.name(), exception);
        }
    }

    public String fileId() { return fileId; }
    public byte[] originalBytes() { return Arrays.copyOf(originalBytes, originalBytes.length); }
    /** Strictly decodes an original-byte range without exposing or copying the backing array. */
    public String decodeOriginalRange(int startInclusive, int endExclusive)
            throws CharacterCodingException {
        Objects.checkFromToIndex(startInclusive, endExclusive, originalBytes.length);
        return originalCharset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(originalBytes, startInclusive, endExclusive - startInclusive))
                .toString();
    }

    public Charset originalCharset() { return originalCharset; }
    public String text() { return text; }
    public byte[] canonicalUtf8Bytes() { return Arrays.copyOf(canonicalUtf8Bytes, canonicalUtf8Bytes.length); }
    public String contentHash() { return contentHash; }
    public SourceCoordinateMap coordinates() { return coordinates; }

    public String slice(SourceSpan span) {
        if (!fileId.equals(span.fileId())) throw new IllegalArgumentException("Span belongs to another file");
        int start = coordinates.utf16OffsetFromUtf8(Math.toIntExact(span.startUtf8Byte()));
        int end = coordinates.utf16OffsetFromUtf8(Math.toIntExact(span.endUtf8Byte()));
        return text.substring(start, end);
    }

    private static Charset selectCharset(Charset requested, Bom bom) {
        if (bom == Bom.NONE) {
            if (requested.name().equalsIgnoreCase("UTF-16")) {
                throw new SourceDecodingException("UTF-16 source requires an explicit BOM or endian-specific encoding");
            }
            return requested;
        }
        if (!bom.compatibleWith(requested)) {
            throw new SourceDecodingException("BOM " + bom + " conflicts with requested encoding " + requested.name());
        }
        return bom.charset;
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }

    private enum Bom {
        NONE(0, null),
        UTF8(3, StandardCharsets.UTF_8),
        UTF16_LE(2, StandardCharsets.UTF_16LE),
        UTF16_BE(2, StandardCharsets.UTF_16BE);

        private final int length;
        private final Charset charset;

        Bom(int length, Charset charset) {
            this.length = length;
            this.charset = charset;
        }

        boolean compatibleWith(Charset requested) {
            if (this == UTF8) return requested.equals(StandardCharsets.UTF_8);
            if (requested.name().equalsIgnoreCase("UTF-16")) return this == UTF16_LE || this == UTF16_BE;
            return requested.equals(charset);
        }

        static Bom detect(byte[] bytes) {
            if (bytes.length >= 3 && (bytes[0] & 0xff) == 0xef && (bytes[1] & 0xff) == 0xbb
                    && (bytes[2] & 0xff) == 0xbf) return UTF8;
            if (bytes.length >= 2 && (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xfe) return UTF16_LE;
            if (bytes.length >= 2 && (bytes[0] & 0xff) == 0xfe && (bytes[1] & 0xff) == 0xff) return UTF16_BE;
            return NONE;
        }
    }
}

