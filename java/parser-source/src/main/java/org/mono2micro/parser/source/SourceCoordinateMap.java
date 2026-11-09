package org.mono2micro.parser.source;

import java.nio.charset.Charset;
import java.util.Arrays;
import java.util.NavigableMap;
import java.util.TreeMap;

public final class SourceCoordinateMap {
    private final String text;
    private final int[] utf16ToUtf8;
    private final int[] utf16ToOriginal;
    private final NavigableMap<Integer, Integer> utf8ToUtf16;
    private final NavigableMap<Integer, Integer> originalToUtf16;
    private final int[] lineStartUtf16;

    SourceCoordinateMap(String text, Charset originalCharset, int originalContentOffset, int originalLength) {
        this.text = text;
        this.utf16ToUtf8 = new int[text.length() + 1];
        this.utf16ToOriginal = new int[text.length() + 1];
        Arrays.fill(utf16ToUtf8, -1);
        Arrays.fill(utf16ToOriginal, -1);
        this.utf8ToUtf16 = new TreeMap<>();
        this.originalToUtf16 = new TreeMap<>();

        int utf16 = 0;
        int utf8 = 0;
        int original = originalContentOffset;
        setBoundary(utf16, utf8, original);
        while (utf16 < text.length()) {
            int codePoint = text.codePointAt(utf16);
            String scalar = new String(Character.toChars(codePoint));
            int utf16Width = Character.charCount(codePoint);
            int utf8Width = scalar.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            int originalWidth = scalar.getBytes(originalCharset).length;
            utf16 += utf16Width;
            utf8 += utf8Width;
            original += originalWidth;
            setBoundary(utf16, utf8, original);
        }
        if (original != originalLength) {
            throw new SourceDecodingException("Encoding is not reversibly mappable for canonical source coordinates: "
                    + originalCharset.name());
        }
        this.lineStartUtf16 = computeLineStarts(text);
    }

    public int utf8OffsetFromUtf16(int utf16Offset) {
        requireUtf16Boundary(utf16Offset);
        return utf16ToUtf8[utf16Offset];
    }

    public int originalOffsetFromUtf16(int utf16Offset) {
        requireUtf16Boundary(utf16Offset);
        return utf16ToOriginal[utf16Offset];
    }

    public int utf16OffsetFromUtf8(int utf8Offset) {
        Integer value = utf8ToUtf16.get(utf8Offset);
        if (value == null) throw new IllegalArgumentException("UTF-8 offset is not a Unicode scalar boundary: " + utf8Offset);
        return value;
    }

    public int utf16OffsetFromOriginal(int originalByteOffset) {
        Integer value = originalToUtf16.get(originalByteOffset);
        if (value == null) throw new IllegalArgumentException(
                "Original byte offset is not a decoded Unicode scalar boundary: " + originalByteOffset);
        return value;
    }

    public int originalOffsetFromUtf8(int utf8Offset) {
        return originalOffsetFromUtf16(utf16OffsetFromUtf8(utf8Offset));
    }

    public int utf8OffsetFromOriginal(int originalByteOffset) {
        return utf8OffsetFromUtf16(utf16OffsetFromOriginal(originalByteOffset));
    }

    public SourcePosition positionFromUtf16(int utf16Offset) {
        requireUtf16Boundary(utf16Offset);
        int lineIndex = Arrays.binarySearch(lineStartUtf16, utf16Offset);
        if (lineIndex < 0) lineIndex = -lineIndex - 2;
        int lineStart = lineStartUtf16[lineIndex];
        int column = text.codePointCount(lineStart, utf16Offset);
        return new SourcePosition(lineIndex + 1, column);
    }

    public SourceSpan spanFromUtf16(String fileId, int startUtf16, int endUtf16) {
        requireUtf16Boundary(startUtf16);
        requireUtf16Boundary(endUtf16);
        if (endUtf16 < startUtf16) throw new IllegalArgumentException("end must not precede start");
        return new SourceSpan(fileId,
                utf16ToUtf8[startUtf16], utf16ToUtf8[endUtf16],
                utf16ToOriginal[startUtf16], utf16ToOriginal[endUtf16],
                positionFromUtf16(startUtf16), positionFromUtf16(endUtf16));
    }

    public int utf8Length() {
        return utf16ToUtf8[text.length()];
    }

    private void setBoundary(int utf16, int utf8, int original) {
        utf16ToUtf8[utf16] = utf8;
        utf16ToOriginal[utf16] = original;
        utf8ToUtf16.put(utf8, utf16);
        originalToUtf16.put(original, utf16);
    }

    private void requireUtf16Boundary(int offset) {
        if (offset < 0 || offset >= utf16ToUtf8.length || utf16ToUtf8[offset] < 0) {
            throw new IllegalArgumentException("UTF-16 offset is not a Unicode scalar boundary: " + offset);
        }
    }

    private static int[] computeLineStarts(String text) {
        int[] working = new int[text.length() + 1];
        int count = 1;
        working[0] = 0;
        for (int i = 0; i < text.length();) {
            char current = text.charAt(i);
            if (current == '\r') {
                i += (i + 1 < text.length() && text.charAt(i + 1) == '\n') ? 2 : 1;
                working[count++] = i;
            } else if (current == '\n') {
                working[count++] = ++i;
            } else {
                i += Character.charCount(text.codePointAt(i));
            }
        }
        return Arrays.copyOf(working, count);
    }
}
