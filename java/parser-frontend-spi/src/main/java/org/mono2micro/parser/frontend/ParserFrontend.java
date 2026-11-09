package org.mono2micro.parser.frontend;

public interface ParserFrontend {
    FrontendDescriptor descriptor();
    default FrontendCapabilities capabilities() { return descriptor().capabilities(); }
    <T> T withParsedUnit(ParseRequest request, ParsedUnitAction<T> action);
}
