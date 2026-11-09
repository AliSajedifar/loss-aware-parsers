package org.mono2micro.parser.frontend.jdt;

import java.nio.charset.CharacterCodingException;
import org.eclipse.jdt.core.dom.ASTNode;
import org.mono2micro.parser.source.SourceDocument;
import org.mono2micro.parser.source.SourceSpan;

/** Exact JDT UTF-16 to neutral UTF-8/original-byte conversion with byte-slice verification. */
final class JdtSourceCoordinates {
    private final SourceDocument source;

    JdtSourceCoordinates(SourceDocument source) {
        this.source = java.util.Objects.requireNonNull(source, "source");
    }

    SourceSpan span(ASTNode node) {
        if (node == null || node.getStartPosition() < 0 || node.getLength() < 0)
            throw new IllegalArgumentException("JDT node has no concrete source range");
        return span(node.getStartPosition(), node.getStartPosition() + node.getLength());
    }

    SourceSpan span(int startUtf16, int endUtf16) {
        if (startUtf16 < 0 || endUtf16 < startUtf16 || endUtf16 > source.text().length())
            throw new IllegalArgumentException("Invalid JDT UTF-16 source range");
        SourceSpan span = source.coordinates().spanFromUtf16(source.fileId(), startUtf16, endUtf16);
        String canonicalSlice = source.slice(span);
        String originalSlice = decodeOriginal(span);
        if (!canonicalSlice.equals(originalSlice))
            throw new IllegalArgumentException("JDT source range does not reverse to the supplied original bytes");
        return span;
    }

    SourceSpan safeSpan(ASTNode node) {
        try {
            return span(node);
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    SourceSpan safeSpan(int startUtf16, int endUtf16) {
        try {
            return span(startUtf16, endUtf16);
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private String decodeOriginal(SourceSpan span) {
        int start = Math.toIntExact(span.startOriginalByte());
        int end = Math.toIntExact(span.endOriginalByte());
        try {
            return source.decodeOriginalRange(start, end);
        } catch (CharacterCodingException exception) {
            throw new IllegalArgumentException("JDT range splits the original source encoding", exception);
        }
    }
}
