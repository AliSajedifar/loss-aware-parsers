package org.mono2micro.parser.frontend;

import java.util.Objects;
import org.mono2micro.parser.source.SourceSpan;

public record InvocationCandidate(long token, InvocationKind kind, long callerToken,
                                  String lexicalDescriptor, String lexicalName, SourceSpan span,
                                  SourceSpan receiverSpan, int argumentCount) {
    public InvocationCandidate(long token, InvocationKind kind, long callerToken,
                               String lexicalDescriptor, SourceSpan span) {
        this(token, kind, callerToken, lexicalDescriptor, lexicalDescriptor, span, null, 0);
    }

    public InvocationCandidate {
        if (token < 0 || callerToken < 0) throw new IllegalArgumentException("tokens must be non-negative");
        Objects.requireNonNull(kind, "kind");
        if (lexicalDescriptor == null || lexicalDescriptor.isBlank())
            throw new IllegalArgumentException("lexicalDescriptor is required");
        Objects.requireNonNull(span, "span");
        if (lexicalName == null || lexicalName.isBlank())
            throw new IllegalArgumentException("lexicalName is required");
        if (argumentCount < 0) throw new IllegalArgumentException("argumentCount must be non-negative");
        if (receiverSpan != null && (!receiverSpan.fileId().equals(span.fileId())
                || receiverSpan.startUtf8Byte() < span.startUtf8Byte()
                || receiverSpan.endUtf8Byte() > span.endUtf8Byte())) {
            throw new IllegalArgumentException("receiverSpan must be within invocation span");
        }
    }
}
