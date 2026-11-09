package org.mono2micro.parser.frontend;

/** Factory boundary for exactly one frontend session per scientific run cell. */
public interface ParserFrontendProvider {
    FrontendDescriptor descriptor();
    ParserFrontendSession open(FrontendRunContext context);
}
