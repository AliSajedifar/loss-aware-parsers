package org.mono2micro.parser.orchestration;

import java.util.Objects;
import org.mono2micro.parser.identity.CanonicalProjectIdentities;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.project.ProjectIdentityAllocator;
import org.mono2micro.parser.repository.BuildSystem;
import org.mono2micro.parser.scope.SourceOrigin;
import org.mono2micro.parser.scope.SourceRole;

public final class CanonicalProjectIdentityAllocator implements ProjectIdentityAllocator {
    private final CanonicalProjectIdentities identities;

    public CanonicalProjectIdentityAllocator(IdentityService identities) {
        this.identities = new CanonicalProjectIdentities(Objects.requireNonNull(identities, "identities"));
    }

    @Override public String buildUnitId(String snapshotId, BuildSystem buildSystem, String modulePath) {
        return identities.buildUnitId(snapshotId, buildSystem.name(), modulePath);
    }

    @Override public String sourceRootId(String buildUnitId, String path, SourceRole role, SourceOrigin origin) {
        return identities.sourceRootId(buildUnitId, path, role.name(), origin.name());
    }
}
