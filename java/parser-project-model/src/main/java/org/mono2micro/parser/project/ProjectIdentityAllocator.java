package org.mono2micro.parser.project;

import org.mono2micro.parser.repository.BuildSystem;
import org.mono2micro.parser.scope.SourceOrigin;
import org.mono2micro.parser.scope.SourceRole;

/** Port that keeps canonical identity implementation outside the project-model module. */
public interface ProjectIdentityAllocator {
    String buildUnitId(String snapshotId, BuildSystem buildSystem, String modulePath);

    String sourceRootId(String buildUnitId, String path, SourceRole role, SourceOrigin origin);
}
