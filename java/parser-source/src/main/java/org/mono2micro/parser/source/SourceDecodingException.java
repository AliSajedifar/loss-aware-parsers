package org.mono2micro.parser.source;

public final class SourceDecodingException extends RuntimeException {
    public SourceDecodingException(String message, Throwable cause) {
        super(message, cause);
    }

    public SourceDecodingException(String message) {
        super(message);
    }
}

