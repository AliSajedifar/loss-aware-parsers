package org.mono2micro.parser.source;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class SourceDocumentTest {
    @Test
    void mapsUtf16NativeOffsetsToCanonicalUtf8Bytes() {
        String source = "class A {\r\n  String x = \"😀\";\r\n}";
        SourceDocument document = SourceDocument.decode("file:1", source.getBytes(StandardCharsets.UTF_8), "UTF-8");
        int start = source.indexOf("😀");
        SourceSpan span = document.coordinates().spanFromUtf16("file:1", start, start + 2);

        assertThat(document.slice(span)).isEqualTo("😀");
        assertThat(span.endUtf8Byte() - span.startUtf8Byte()).isEqualTo(4);
        assertThat(span.startPosition()).isEqualTo(new SourcePosition(2, 14));
    }

    @Test
    void mapsBomBackToOriginalBytes() {
        byte[] text = "class A {}".getBytes(StandardCharsets.UTF_16LE);
        byte[] bytes = new byte[text.length + 2];
        bytes[0] = (byte) 0xff;
        bytes[1] = (byte) 0xfe;
        System.arraycopy(text, 0, bytes, 2, text.length);
        SourceDocument document = SourceDocument.decode("file:2", bytes, "UTF-16");
        SourceSpan span = document.coordinates().spanFromUtf16("file:2", 0, 5);

        assertThat(span.startOriginalByte()).isEqualTo(2);
        assertThat(span.endOriginalByte()).isEqualTo(12);
        assertThat(document.slice(span)).isEqualTo("class");
        assertThat(document.coordinates().utf16OffsetFromOriginal(2)).isZero();
        assertThat(document.coordinates().utf8OffsetFromOriginal(bytes.length))
                .isEqualTo(document.canonicalUtf8Bytes().length);
        assertThat(document.coordinates().originalOffsetFromUtf8(document.canonicalUtf8Bytes().length))
                .isEqualTo(bytes.length);
    }

    @Test
    void rejectsMalformedInputWithoutReplacementCharacters() {
        assertThatThrownBy(() -> SourceDocument.decode("bad", new byte[] {(byte) 0xc3, 0x28}, "UTF-8"))
                .isInstanceOf(SourceDecodingException.class);
    }

    @Test
    void rejectsOffsetsInsideSurrogatePairs() {
        SourceDocument document = SourceDocument.decode("file:3", "😀".getBytes(StandardCharsets.UTF_8), "UTF-8");
        assertThatThrownBy(() -> document.coordinates().utf8OffsetFromUtf16(1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void mapsLegacyEncodingCombiningMarksTabsAndLiteralUnicodeEscapes() {
        String source = "// café\rclass A {\n\tString s = \"\\\\u0041\";\r\n}";
        SourceDocument document = SourceDocument.decode("file:4",
                source.getBytes(java.nio.charset.Charset.forName("ISO-8859-1")), "ISO-8859-1");
        int start = source.indexOf("café");
        SourceSpan span = document.coordinates().spanFromUtf16("file:4", start, start + 4);
        assertThat(document.slice(span)).isEqualTo("café");
        assertThat(span.endOriginalByte() - span.startOriginalByte()).isEqualTo(4);
        assertThat(span.endUtf8Byte() - span.startUtf8Byte()).isEqualTo(5);
        int tab = source.indexOf('\t');
        assertThat(document.coordinates().positionFromUtf16(tab + 1).column()).isEqualTo(1);
        assertThat(document.text()).contains("\\u0041");
        SourceDocument combining = SourceDocument.decode("file:combining",
                "e\u0301".getBytes(StandardCharsets.UTF_8), "UTF-8");
        assertThat(combining.text()).isEqualTo("e\u0301");
    }

    @Test
    void rejectsBomThatConflictsWithConfiguredEncoding() {
        byte[] bytes = new byte[] {(byte) 0xef, (byte) 0xbb, (byte) 0xbf, 'A'};
        assertThatThrownBy(() -> SourceDocument.decode("file:5", bytes, "UTF-16LE"))
                .isInstanceOf(SourceDecodingException.class).hasMessageContaining("conflicts");
    }
}
