package org.mono2micro.parser.source;

import static org.assertj.core.api.Assertions.*;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class OriginalRangeDecodingTest {
    @Test void allByteRangesMatchTheFormerCopyingDecoderIncludingStrictErrors() throws Exception {
        for (String encoding : new String[] {"UTF-8", "UTF-16LE", "UTF-16BE", "ISO-8859-1"}) {
            String text = encoding.equals("ISO-8859-1") ? "Aé\r\nB\rC\n" : "Aé😀é\r\nB\rC\n";
            byte[] bytes = text.getBytes(Charset.forName(encoding));
            checkEveryRange(SourceDocument.decode("plain", bytes, encoding));
            if (!encoding.equals("ISO-8859-1")) {
                byte[] bom = switch (encoding) {
                    case "UTF-8" -> new byte[] {(byte) 0xef, (byte) 0xbb, (byte) 0xbf};
                    case "UTF-16LE" -> new byte[] {(byte) 0xff, (byte) 0xfe};
                    default -> new byte[] {(byte) 0xfe, (byte) 0xff};
                };
                byte[] withBom = Arrays.copyOf(bom, bom.length + bytes.length);
                System.arraycopy(bytes, 0, withBom, bom.length, bytes.length);
                checkEveryRange(SourceDocument.decode("bom", withBom,
                        encoding.startsWith("UTF-16") ? "UTF-16" : encoding));
            }
        }
    }

    @Test void defensiveCopiesBoundsAndSurrogateRejectionRemainEffective() throws Exception {
        byte[] bytes = "A😀é".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        SourceDocument document = SourceDocument.decode("immutable", bytes, "UTF-8");
        String hash = document.contentHash();
        Arrays.fill(bytes, (byte) 0);
        Arrays.fill(document.originalBytes(), (byte) 0);
        Arrays.fill(document.canonicalUtf8Bytes(), (byte) 0);
        assertThat(document.decodeOriginalRange(0, 7)).isEqualTo("A😀é");
        assertThat(document.contentHash()).isEqualTo(hash);
        assertThatThrownBy(() -> document.decodeOriginalRange(-1, 1)).isInstanceOf(IndexOutOfBoundsException.class);
        assertThatThrownBy(() -> document.decodeOriginalRange(1, 8)).isInstanceOf(IndexOutOfBoundsException.class);
        assertThatThrownBy(() -> document.decodeOriginalRange(2, 1)).isInstanceOf(IndexOutOfBoundsException.class);
        assertThatThrownBy(() -> document.coordinates().spanFromUtf16("immutable", 1, 2))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static void checkEveryRange(SourceDocument source) throws Exception {
        int length = source.originalBytes().length;
        for (int start = 0; start <= length; start++) {
            for (int end = start; end <= length; end++) {
                int first = start, last = end;
                String expected;
                try { expected = baseline(source, start, end); }
                catch (CharacterCodingException exception) {
                    assertThatThrownBy(() -> source.decodeOriginalRange(first, last))
                            .isExactlyInstanceOf(exception.getClass()).hasMessage(exception.getMessage());
                    continue;
                }
                assertThat(source.decodeOriginalRange(start, end)).isEqualTo(expected);
            }
        }
    }

    private static String baseline(SourceDocument source, int start, int end) throws Exception {
        byte[] bytes = source.originalBytes();
        return source.originalCharset().newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(Arrays.copyOfRange(bytes, start, end))).toString();
    }
}
