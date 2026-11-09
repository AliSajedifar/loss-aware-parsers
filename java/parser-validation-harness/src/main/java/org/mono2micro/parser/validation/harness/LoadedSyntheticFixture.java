package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import org.mono2micro.parser.frontend.fixture.FixtureDefinition;
import org.mono2micro.parser.source.SourceDocument;

public record LoadedSyntheticFixture(Path fixtureRoot, String fixtureId, String fixtureStatus,
                                     JsonNode manifest, String sourceRelativePath,
                                     SourceDocument source, FixtureDefinition frontendDefinition,
                                     Map<String, JsonNode> expectedFactDrafts,
                                     JsonNode reviewRecord, OracleSnapshot oracleSnapshot,
                                     String variantId, JsonNode variant) {
    public LoadedSyntheticFixture(Path fixtureRoot, String fixtureId, String fixtureStatus,
                                  JsonNode manifest, String sourceRelativePath, SourceDocument source,
                                  FixtureDefinition frontendDefinition, Map<String, JsonNode> expectedFactDrafts,
                                  JsonNode reviewRecord, OracleSnapshot oracleSnapshot) {
        this(fixtureRoot, fixtureId, fixtureStatus, manifest, sourceRelativePath, source, frontendDefinition,
                expectedFactDrafts, reviewRecord, oracleSnapshot, "",
                com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode());
    }
    public LoadedSyntheticFixture {
        fixtureRoot = fixtureRoot.toAbsolutePath().normalize();
        expectedFactDrafts = Map.copyOf(new TreeMap<>(expectedFactDrafts));
        variantId = variantId == null ? "" : variantId;
        if (variant == null) throw new IllegalArgumentException("variant node is required");
    }
}
