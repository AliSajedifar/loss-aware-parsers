package org.mono2micro.parser.intake;

record MavenIntakeEvidence(MavenProjectManifest manifest, byte[] effectivePom,
                           byte[] dependencyTree, byte[] activeProfiles, byte[] effectiveSettings) {
    MavenIntakeEvidence {
        effectivePom = effectivePom.clone();
        dependencyTree = dependencyTree.clone();
        activeProfiles = activeProfiles.clone();
        effectiveSettings = effectiveSettings.clone();
    }
}
