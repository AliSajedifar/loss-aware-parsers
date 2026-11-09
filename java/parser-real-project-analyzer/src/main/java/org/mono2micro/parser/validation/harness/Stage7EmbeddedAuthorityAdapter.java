package org.mono2micro.parser.validation.harness;

import org.mono2micro.parser.contract.AnalysisMode;
import org.mono2micro.parser.scope.ScopeManifest;

/** Compatibility adapter retaining the Stage 7 embedded-seal authority path unchanged. */
final class Stage7EmbeddedAuthorityAdapter implements SemanticAnalysisAuthority {
    private final SubjectAuthority authority;

    Stage7EmbeddedAuthorityAdapter(SubjectAuthority authority) {
        if (authority == null) throw new IllegalArgumentException("Stage 7 authority is required");
        this.authority = authority;
    }

    @Override public String authorityId() { return authority.text("/authority_id"); }
    @Override public String fileSha256() { return authority.fileSha256(); }
    @Override public String payloadSha256() { return authority.payloadSha256(); }
    @Override public String subjectName() { return authority.subjectName(); }
    @Override public String repositoryKey() { return authority.repositoryKey(); }
    @Override public String subjectCommit() { return authority.subjectCommit(); }
    @Override public String subjectGitTree() { return authority.subjectGitTree(); }
    @Override public String analyzerDistribution() { return authority.analyzerDistribution(); }
    @Override public String analyzerJavaVersion() { return authority.analyzerJavaVersion(); }
    @Override public String encoding() { return authority.encoding(); }
    @Override public AnalysisMode requestedAnalysisMode() { return authority.requestedAnalysisMode(); }
    @Override public String requestedResolutionProfile() { return authority.requestedResolutionProfile(); }
    @Override public ScopeManifest scopeManifest() { return authority.scopeManifest(); }
}
