package org.mono2micro.parser.validation.harness;

import java.util.List;
import java.util.Objects;
import org.mono2micro.parser.orchestration.PreLocalizationAnalysisResult;
import org.mono2micro.parser.representation.RepresentationBundle;

/**
 * Technical result of executing one fixture variant across its whole declared build topology.
 *
 * <p>Every analyzed build unit keeps its own identity and its own per-file analysis results. Nothing
 * here asserts that any resulting scientific value is correct or approved.
 */
public record FixtureTopologyExecution(String fixtureId, String variantId, String snapshotId,
                                       List<BuildUnitExecution> buildUnits, RepresentationBundle bundle) {
    public FixtureTopologyExecution {
        Objects.requireNonNull(fixtureId, "fixtureId");
        variantId = variantId == null ? "" : variantId;
        Objects.requireNonNull(snapshotId, "snapshotId");
        Objects.requireNonNull(bundle, "bundle");
        buildUnits = List.copyOf(buildUnits);
    }

    /** Declared paths of the units that were actually analyzed, in deterministic order. */
    public List<String> analyzedUnitPaths() {
        return buildUnits.stream().filter(unit -> unit.participation().analyzed())
                .map(BuildUnitExecution::path).toList();
    }

    /** Declared paths of units of a given participation, in deterministic order. */
    public List<String> unitPathsWith(BuildUnitParticipation participation) {
        return buildUnits.stream().filter(unit -> unit.participation() == participation)
                .map(BuildUnitExecution::path).toList();
    }

    /** Every executed file across every analyzed unit, in deterministic unit-then-path order. */
    public List<FileExecution> files() {
        return buildUnits.stream().flatMap(unit -> unit.files().stream()).toList();
    }

    public BuildUnitExecution unit(String path) {
        return buildUnits.stream().filter(unit -> unit.path().equals(path)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No such build unit in topology: " + path));
    }

    /** One build unit's execution. A non-analyzed unit carries no file executions by construction. */
    public record BuildUnitExecution(String path, String buildUnitId, BuildUnitParticipation participation,
                                     List<String> sourceRootPaths, List<FileExecution> files) {
        public BuildUnitExecution {
            Objects.requireNonNull(path, "path");
            Objects.requireNonNull(participation, "participation");
            sourceRootPaths = List.copyOf(sourceRootPaths);
            files = List.copyOf(files);
            if (!participation.analyzed() && !files.isEmpty())
                throw new IllegalArgumentException("A non-analyzed build unit cannot carry analysis results: " + path);
            if (participation.analyzed() && (buildUnitId == null || buildUnitId.isBlank()))
                throw new IllegalArgumentException("An analyzed build unit requires an identity: " + path);
        }
    }

    /** One analyzed source file, with the per-unit identity chain that produced it. */
    public record FileExecution(String buildUnitPath, String buildUnitId, String sourceRootPath,
                                String sourceRootId, String relativePath, String fileId,
                                PreLocalizationAnalysisResult.Completed completed) {
        public FileExecution {
            Objects.requireNonNull(buildUnitPath, "buildUnitPath");
            Objects.requireNonNull(buildUnitId, "buildUnitId");
            Objects.requireNonNull(sourceRootPath, "sourceRootPath");
            Objects.requireNonNull(sourceRootId, "sourceRootId");
            Objects.requireNonNull(relativePath, "relativePath");
            Objects.requireNonNull(fileId, "fileId");
            Objects.requireNonNull(completed, "completed");
        }
    }
}
