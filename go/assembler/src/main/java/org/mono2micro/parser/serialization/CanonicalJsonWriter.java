// Modified for GoParser: separate 256-byte small-value/validation buffers
// from 64 KiB bulk-file buffers; canonical encoding is preserved.
// Historical donor origin and original hash: docs/donor-sources.json.
package org.mono2micro.parser.serialization;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;

/**
 * RFC 8785 style canonical JSON.
 *
 * <p>The document is encoded straight to UTF-8 bytes as it is walked. It was previously built as
 * one {@link StringBuilder}, copied into a {@link String} and then encoded with
 * {@code String.getBytes}, which retained the whole document three times over and, above roughly
 * seven hundred million characters, asked for a byte array larger than the maximum array length
 * and failed before producing anything. The emitted bytes are unchanged: the same characters are
 * produced in the same order and encoded with the same UTF-8 rules, and unpaired surrogates are
 * still rejected rather than substituted.
 */
public final class CanonicalJsonWriter {
    private static final int SMALL_CAPACITY = 256; // >= largest atomic write (17-byte signed safe integer)
    private static final int BULK_CAPACITY = 1 << 16;
    private static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;
    private static final byte[] TRUE = "true".getBytes(StandardCharsets.UTF_8);
    private static final byte[] FALSE = "false".getBytes(StandardCharsets.UTF_8);
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    /** Canonical bytes of a document small enough to hold in one array. */
    public byte[] write(JsonNode node) {
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream(SMALL_CAPACITY);
        writeTo(node, output, SMALL_CAPACITY);
        return output.toByteArray();
    }

    /** Streams the canonical bytes of a document of any size. The stream is not closed. */
    public void writeTo(JsonNode node, OutputStream output) {
        writeTo(node, output, BULK_CAPACITY);
    }

    /** Strict scalar/key validation without a bulk-file buffer or retained bytes. */
    public void validate(JsonNode node) {
        writeTo(node, OutputStream.nullOutputStream(), SMALL_CAPACITY);
    }

    private void writeTo(JsonNode node, OutputStream output, int capacity) {
        Sink sink = new Sink(output, capacity);
        append(node, sink);
        sink.flush();
    }

    private void append(JsonNode node, Sink output) {
        if (node == null || node.isNull()) throw new IllegalArgumentException("Semantic JSON cannot contain null");
        if (node.isObject()) {
            output.ascii('{');
            var fields = new ArrayList<java.util.Map.Entry<String, JsonNode>>();
            node.fields().forEachRemaining(fields::add);
            fields.sort(Comparator.comparing(java.util.Map.Entry::getKey));
            for (int i = 0; i < fields.size(); i++) {
                if (i > 0) output.ascii(',');
                appendString(fields.get(i).getKey(), output);
                output.ascii(':');
                append(fields.get(i).getValue(), output);
            }
            output.ascii('}');
        } else if (node.isArray()) {
            output.ascii('[');
            for (int i = 0; i < node.size(); i++) {
                if (i > 0) output.ascii(',');
                append(node.get(i), output);
            }
            output.ascii(']');
        } else if (node.isTextual()) {
            appendString(node.textValue(), output);
        } else if (node.isBoolean()) {
            output.bytes(node.booleanValue() ? TRUE : FALSE);
        } else if (node.isIntegralNumber()) {
            long value;
            try { value = node.longValue(); }
            catch (ArithmeticException exception) { throw new IllegalArgumentException("Integer exceeds v1 domain", exception); }
            if (!node.canConvertToLong() || value < -MAX_SAFE_INTEGER || value > MAX_SAFE_INTEGER)
                throw new IllegalArgumentException("Integer exceeds RFC 8785 safe range: " + node);
            output.number(value);
        } else {
            throw new IllegalArgumentException("Unsupported semantic JSON value: " + node.getNodeType());
        }
    }

    private void appendString(String value, Sink output) {
        output.ascii('"');
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            switch (ch) {
                case '"' -> { output.ascii('\\'); output.ascii('"'); }
                case '\\' -> { output.ascii('\\'); output.ascii('\\'); }
                case '\b' -> { output.ascii('\\'); output.ascii('b'); }
                case '\t' -> { output.ascii('\\'); output.ascii('t'); }
                case '\n' -> { output.ascii('\\'); output.ascii('n'); }
                case '\f' -> { output.ascii('\\'); output.ascii('f'); }
                case '\r' -> { output.ascii('\\'); output.ascii('r'); }
                default -> {
                    if (ch < 0x20) {
                        output.ascii('\\');
                        output.ascii('u');
                        output.ascii(HEX[(ch >> 12) & 0xF]);
                        output.ascii(HEX[(ch >> 8) & 0xF]);
                        output.ascii(HEX[(ch >> 4) & 0xF]);
                        output.ascii(HEX[ch & 0xF]);
                    } else if (Character.isHighSurrogate(ch)) {
                        if (i + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(i + 1)))
                            throw new IllegalArgumentException("Unpaired high surrogate in JSON string");
                        output.supplementary(Character.toCodePoint(ch, value.charAt(++i)));
                    } else if (Character.isLowSurrogate(ch)) {
                        throw new IllegalArgumentException("Unpaired low surrogate in JSON string");
                    } else {
                        output.character(ch);
                    }
                }
            }
        }
        output.ascii('"');
    }

    /** Buffered UTF-8 sink. Encoding follows the standard three-range rule plus surrogate pairs. */
    private static final class Sink {
        private final OutputStream target;
        private final byte[] buffer;
        private int size;

        Sink(OutputStream target, int capacity) { this.target = target; this.buffer = new byte[capacity]; }

        void ascii(char value) {
            room(1);
            buffer[size++] = (byte) value;
        }

        void bytes(byte[] values) {
            room(values.length);
            System.arraycopy(values, 0, buffer, size, values.length);
            size += values.length;
        }

        void number(long value) {
            bytes(Long.toString(value).getBytes(StandardCharsets.UTF_8));
        }

        /** A basic multilingual plane character that is not a surrogate. */
        void character(char value) {
            if (value < 0x80) {
                room(1);
                buffer[size++] = (byte) value;
            } else if (value < 0x800) {
                room(2);
                buffer[size++] = (byte) (0xC0 | (value >> 6));
                buffer[size++] = (byte) (0x80 | (value & 0x3F));
            } else {
                room(3);
                buffer[size++] = (byte) (0xE0 | (value >> 12));
                buffer[size++] = (byte) (0x80 | ((value >> 6) & 0x3F));
                buffer[size++] = (byte) (0x80 | (value & 0x3F));
            }
        }

        void supplementary(int codePoint) {
            room(4);
            buffer[size++] = (byte) (0xF0 | (codePoint >> 18));
            buffer[size++] = (byte) (0x80 | ((codePoint >> 12) & 0x3F));
            buffer[size++] = (byte) (0x80 | ((codePoint >> 6) & 0x3F));
            buffer[size++] = (byte) (0x80 | (codePoint & 0x3F));
        }

        private void room(int required) {
            if (size + required > buffer.length) flush();
        }

        void flush() {
            if (size == 0) return;
            try {
                target.write(buffer, 0, size);
            } catch (IOException exception) {
                throw new UncheckedIOException("Canonical JSON could not be written", exception);
            }
            size = 0;
        }
    }
}
