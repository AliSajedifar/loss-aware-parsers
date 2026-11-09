package org.mono2micro.parser.source;

import java.util.Objects;

public record SourceSpan(
        String fileId,
        long startUtf8Byte,
        long endUtf8Byte,
        long startOriginalByte,
        long endOriginalByte,
        SourcePosition startPosition,
        SourcePosition endPosition) {

    public SourceSpan {
        Objects.requireNonNull(fileId, "fileId");
        Objects.requireNonNull(startPosition, "startPosition");
        Objects.requireNonNull(endPosition, "endPosition");
        if (fileId.isBlank()) throw new IllegalArgumentException("fileId must not be blank");
        if (startUtf8Byte < 0 || endUtf8Byte < startUtf8Byte) {
            throw new IllegalArgumentException("Invalid UTF-8 half-open range");
        }
        if (startOriginalByte < 0 || endOriginalByte < startOriginalByte) {
            throw new IllegalArgumentException("Invalid original-byte half-open range");
        }
    }
}

