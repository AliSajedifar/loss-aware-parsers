package org.mono2micro.parser.project;

import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.mono2micro.parser.repository.DiscoveredBuildUnit;
import org.mono2micro.parser.scope.ScopeInclusion;
import org.mono2micro.parser.scope.SourceOrigin;
import org.mono2micro.parser.scope.SourceRole;

public final class ProjectModelBuilder {
    private final ProjectIdentityAllocator identities;

    public ProjectModelBuilder(ProjectIdentityAllocator identities) {
        this.identities = java.util.Objects.requireNonNull(identities, "identities");
    }

    public ProjectModel build(String snapshotId, List<DiscoveredBuildUnit> discovered, int languageLevel,
                              Function<DiscoveredBuildUnit, ResolutionEnvironment> environments) {
        var units = discovered.stream().map(unit -> {
            String unitId = identities.buildUnitId(snapshotId, unit.buildSystem(), unit.path());
            List<SourceRoot> roots = unit.sourceRoots().stream().map(path -> {
                SourceRole role = role(path);
                return new SourceRoot(identities.sourceRootId(unitId, path, role, SourceOrigin.DISCOVERED), path,
                        role, SourceOrigin.DISCOVERED, ScopeInclusion.UNRESOLVED);
            }).toList();
            return new BuildUnit(unitId, unit.path(), unit.buildSystem(), languageLevel, roots, environments.apply(unit));
        }).toList();
        return new ProjectModel(units, Set.of());
    }

    private SourceRole role(String path) {
        if (path.contains("/test/")) return SourceRole.TEST;
        if (path.contains("generated")) return SourceRole.GENERATED;
        return SourceRole.PRODUCTION;
    }
}
