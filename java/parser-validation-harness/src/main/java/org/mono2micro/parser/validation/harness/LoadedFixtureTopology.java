package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * The full declared build topology of one fixture variant: every build unit, every source root and
 * every controlled source file, with participation resolved from the variant manifest.
 *
 * <p>This is the generic input to {@link SyntheticFixtureExecutor#executeTopology}. Single-unit
 * fixtures are just the degenerate case of one unit with one root, so no fixture needs bespoke
 * execution code.
 */
public record LoadedFixtureTopology(Path fixtureRoot, String fixtureId, String fixtureStatus,
                                    JsonNode manifest, String variantId, JsonNode variant,
                                    List<LoadedFixtureBuildUnit> buildUnits, OracleSnapshot oracleSnapshot) {
    public LoadedFixtureTopology {
        fixtureRoot = fixtureRoot.toAbsolutePath().normalize();
        if (fixtureId == null || fixtureId.isBlank()) throw new IllegalArgumentException("fixtureId is required");
        Objects.requireNonNull(manifest, "manifest");
        Objects.requireNonNull(variant, "variant");
        variantId = variantId == null ? "" : variantId;
        buildUnits = buildUnits.stream().sorted().toList();
        if (buildUnits.isEmpty()) throw new IllegalArgumentException("A fixture topology needs a build unit");
    }

    /** Units the executor analyzes, in deterministic declared-path order. */
    public List<LoadedFixtureBuildUnit> analyzedUnits() {
        return buildUnits.stream().filter(unit -> unit.participation().analyzed()).toList();
    }

    /** Units of a given participation, in deterministic declared-path order. */
    public List<LoadedFixtureBuildUnit> unitsWith(BuildUnitParticipation participation) {
        return buildUnits.stream().filter(unit -> unit.participation() == participation).toList();
    }
}
