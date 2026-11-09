package org.jsparser.source;

import java.nio.charset.Charset;
import java.util.Arrays;

public final class SourceCoordinateMap {
    private final String text;
    private final int[] utf16ToUtf8;
    private final int[] utf16ToOriginal;
    private final int[] scalarBoundaries;
    private int boundaryCount;
    private final int[] lineStartUtf16;
    private com.fasterxml.jackson.databind.JsonNode selected;
    void selected(com.fasterxml.jackson.databind.JsonNode chunks){this.selected=chunks.deepCopy();}
    private com.fasterxml.jackson.databind.JsonNode chunk(int offset,boolean end){
        com.fasterxml.jackson.databind.JsonNode last=null;
        for(var c:selected){int a=c.path("admitted_start_utf16").asInt(),b=c.path("admitted_end_utf16").asInt();
            if(offset>=a&&offset<=b){if(offset==b&&!end){last=c;continue;}return c;}}
        if(last!=null)return last;throw new IllegalArgumentException("VIEW_COORDINATE_GAP");
    }
    private int original(int offset,boolean end){if(selected==null)return utf16ToOriginal[offset];var c=chunk(offset,end);return c.path("original_start").asInt()+utf16ToUtf8[offset]-utf16ToUtf8[c.path("admitted_start_utf16").asInt()];}
    private SourcePosition position(int offset,boolean end){
        if(selected==null)return positionFromUtf16(offset);
        var c=chunk(offset,end);int start=c.path("admitted_start_utf16").asInt();String prefix=text.substring(start,offset);
        int[] starts=computeLineStarts(prefix);int line=starts.length-1;
        return new SourcePosition(c.path("original_line").asInt()+line,(line==0?c.path("original_column").asInt():0)+prefix.codePointCount(starts[line],prefix.length()));
    }

    SourceCoordinateMap(String text, Charset originalCharset, int originalContentOffset, int originalLength) {
        this.text = text;
        this.utf16ToUtf8 = new int[text.length() + 1];
        this.utf16ToOriginal = new int[text.length() + 1];
        Arrays.fill(utf16ToUtf8, -1);
        Arrays.fill(utf16ToOriginal, -1);
        this.scalarBoundaries = new int[text.length()+1];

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
            utf8 = Math.addExact(utf8, utf8Width);
            original = Math.addExact(original, originalWidth);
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
        return original(utf16Offset,false);
    }

    public int utf16OffsetFromUtf8(int utf8Offset) {
        return inverse(utf16ToUtf8,utf8Offset,"UTF-8");
    }

    public int utf16OffsetFromOriginal(int originalByteOffset) {
        if(selected!=null){
            for(var c:selected)if(originalByteOffset>=c.path("original_start").asInt()&&originalByteOffset<=c.path("original_end").asInt())return utf16OffsetFromUtf8(utf16ToUtf8[c.path("admitted_start_utf16").asInt()]+originalByteOffset-c.path("original_start").asInt());
            throw new IllegalArgumentException("Original byte offset lies outside the admitted source view: "+originalByteOffset);
        }
        return inverse(utf16ToOriginal,originalByteOffset,"Original byte");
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
                original(startUtf16,false), original(endUtf16,endUtf16>startUtf16),
                position(startUtf16,false), position(endUtf16,endUtf16>startUtf16));
    }

    public int utf8Length() {
        return utf16ToUtf8[text.length()];
    }

    private void setBoundary(int utf16, int utf8, int original) {
        utf16ToUtf8[utf16] = utf8;
        utf16ToOriginal[utf16] = original;
        scalarBoundaries[boundaryCount++]=utf16;
    }

    private int inverse(int[] offsets,int byteOffset,String kind) {
        int low=0,high=boundaryCount-1;
        while(low<=high){int middle=(low+high)>>>1,utf16=scalarBoundaries[middle],value=offsets[utf16];
            if(value==byteOffset)return utf16;if(value<byteOffset)low=middle+1;else high=middle-1;}
        throw new IllegalArgumentException(kind+" offset is not a Unicode scalar boundary: "+byteOffset);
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
            } else if (current == '\n' || current == '\u2028' || current == '\u2029') {
                working[count++] = ++i;
            } else {
                i += Character.charCount(text.codePointAt(i));
            }
        }
        return Arrays.copyOf(working, count);
    }
}
