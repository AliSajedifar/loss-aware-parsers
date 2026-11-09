package org.mono2micro.parser.identity;

import java.util.Objects;

/** Allocates project-structure identities through the central identity scheme. */
public final class CanonicalProjectIdentities {
    private final IdentityService identities;

    public CanonicalProjectIdentities(IdentityService identities) {
        this.identities = Objects.requireNonNull(identities, "identities");
    }

    public String buildUnitId(String snapshotId, String buildSystem, String modulePath) {
        var key = IdentityKeyBuilders.buildUnit(snapshotId, buildSystem, modulePath);
        return identities.register(key, "build-unit:" + IdentityKeyBuilders.normalizePath(modulePath)).value();
    }

    public String buildModuleId(String buildUnitId, String modulePath) {
        var key = IdentityKeyBuilders.buildModule(buildUnitId, modulePath);
        return identities.register(key, "build-module:" + IdentityKeyBuilders.normalizePath(modulePath)).value();
    }

    public String sourceRootId(String buildUnitId, String path, String role, String origin) {
        var key = IdentityKeyBuilders.sourceRoot(buildUnitId, path, role, origin);
        return identities.register(key, "source-root:" + IdentityKeyBuilders.normalizePath(path)).value();
    }
}
