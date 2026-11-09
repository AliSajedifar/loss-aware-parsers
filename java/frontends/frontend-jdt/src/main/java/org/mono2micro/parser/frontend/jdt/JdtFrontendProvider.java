package org.mono2micro.parser.frontend.jdt;

import java.util.Objects;
import org.mono2micro.parser.frontend.FrontendDescriptor;
import org.mono2micro.parser.frontend.FrontendRunContext;
import org.mono2micro.parser.frontend.ParserFrontendProvider;
import org.mono2micro.parser.frontend.ParserFrontendSession;

/** Public ServiceLoader entry point for the isolated Eclipse JDT DOM adapter. */
public final class JdtFrontendProvider implements ParserFrontendProvider {
    private static final FrontendDescriptor DESCRIPTOR = JdtFrontendDescriptor.create();

    public JdtFrontendProvider() { }

    @Override
    public FrontendDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public ParserFrontendSession open(FrontendRunContext context) {
        Objects.requireNonNull(context, "context");
        if (!DESCRIPTOR.implementationConfiguration().equals(
                context.analysisRequest().implementationConfiguration())) {
            throw new IllegalArgumentException(
                    "Run implementation configuration does not match the Eclipse JDT descriptor");
        }
        for (var unit : context.projectModel().buildUnits()) {
            if (!DESCRIPTOR.supportedJavaVersions().contains(unit.languageLevel())) {
                throw new IllegalArgumentException("Eclipse JDT adapter does not declare Java "
                        + unit.languageLevel() + " support");
            }
        }
        return new JdtFrontendSession(context, DESCRIPTOR);
    }
}
