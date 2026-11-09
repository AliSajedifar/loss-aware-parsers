package org.mono2micro.parser.orchestration;

import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.project.ProjectModelBuilder;

/** Production composition root for the tool-independent project and analysis path. */
public final class ToolIndependentWiring {
    private final IdentityService identities = new IdentityService();

    public ProjectModelBuilder projectModelBuilder() {
        return new ProjectModelBuilder(new CanonicalProjectIdentityAllocator(identities));
    }

    public Analyzer analyzer() {
        return new Analyzer();
    }
}
