package org.mono2micro.parser.frontend;

/** A run-scoped frontend reused across every source file in one run and then closed exactly once. */
public interface ParserFrontendSession extends ParserFrontend, AutoCloseable {
    @Override void close();
}
