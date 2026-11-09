package org.mono2micro.parser.validation.harness;

import java.util.List;
import org.mono2micro.parser.contract.AnalysisMode;
import org.mono2micro.parser.scope.ScopeManifest;

/** Build- and approval-model-neutral authority view used by the unchanged semantic core. */
interface SemanticAnalysisAuthority {
    String FINAL_PROFILE_ID = "JAVA_TEN_SUBJECT_VALIDATED_PROFILE_V1";
    String JAVA_EXTENSION_ID = "org.mono2micro.java.staticsemantics:1.0.0";

    String authorityId();
    String fileSha256();
    String payloadSha256();
    String subjectName();
    String repositoryKey();
    String subjectCommit();
    String subjectGitTree();
    String analyzerDistribution();
    String analyzerJavaVersion();
    String encoding();
    AnalysisMode requestedAnalysisMode();
    String requestedResolutionProfile();
    ScopeManifest scopeManifest();

    /** The semantic authority, rather than the analysis core, selects the publishable profile. */
    default List<String> activeProfiles() { return List.of(FINAL_PROFILE_ID); }

    default List<String> enabledExtensions() { return List.of(JAVA_EXTENSION_ID); }
}
