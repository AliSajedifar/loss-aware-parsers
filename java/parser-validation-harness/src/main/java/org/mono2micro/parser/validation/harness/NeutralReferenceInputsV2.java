package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.frontend.*;

/**
 * INACTIVE preparation source, outside Maven's source roots. This is a proposed neutral input
 * translator, not a provider execution or qualification entry point. Its inspection methods
 * construct controlled inputs only. After independent approval, integrate it exactly as described
 * in consumer-activation-plan.md; do not route a JDT provider through observations().
 *
 * Source/file/token declarations come from the source-checked v2 input document. No name, FQN,
 * descriptor, or first-match lookup is used to choose a declaration. Existing S8's explicit
 * binding transport is retained; no parser extraction or canonical identity rule changes.
 */
public final class NeutralReferenceInputsV2 {
    private static final ObjectMapper JSON = new ObjectMapper();
    public static final String VERSION = "neutral-reference-input-v2";

    public record Prepared(LoadedFixtureTopology topology,
            Map<String, Map<String, Long>> aliases,
            Map<String, Map<Long, ResolutionResult<SymbolReference>>> replacements) { }

    /** Source/input inspection only; never invokes a parser, comparator, projection, or build. */
    public Prepared inspect(LoadedFixtureTopology input) throws IOException {
        Path root = input.fixtureRoot();
        JsonNode document = JSON.readTree(root.resolve("reference-input-v2.json").toFile());
        require(VERSION.equals(document.path("input_version").asText()), "Wrong reference input version");
        require("java-parser-v2-oracle-successors-v2".equals(document.path("package_id").asText()), "Mixed input package");
        require(input.fixtureId().equals(document.path("fixture_id").asText()), "Wrong input fixture");
        require("1.0".equals(input.manifest().path("fixture_version").asText()), "Source fixture version changed");
        var files = input.buildUnits().stream().flatMap(unit -> unit.files().stream()).toList();
        Map<String, Map<String, Long>> aliases = new HashMap<>();
        Map<String, Map<Long, ResolutionResult<SymbolReference>>> replacements = new HashMap<>();
        String cell = input.fixtureId() + "/" + input.variantId();
        for (JsonNode binding : document.path("bindings")) {
            if (!cell.equals(binding.path("cell").asText())) continue;
            LoadedFixtureFile caller = file(files, binding.path("source_file").asText());
            LoadedFixtureFile target = file(files, binding.path("declaration_file").asText());
            require(caller.source().fileId().equals(binding.path("source_file_id").asText()), "Caller identity changed");
            require(target.source().fileId().equals(binding.path("declaration_file_id").asText()), "Target identity changed");
            require(caller.source().contentHash().equals(binding.path("source_sha256").asText()), "Caller bytes changed");
            require(target.source().contentHash().equals(binding.path("declaration_source_sha256").asText()), "Target bytes changed");
            for (String prefix : List.of("observation", "declaration")) {
                Path controlled = root.resolve(binding.path(prefix + "_input").asText()).normalize();
                require(controlled.startsWith(root), "Input path escaped fixture");
                require(Hashing.sha256Hex(Files.readAllBytes(controlled)).equals(
                        binding.path(prefix + "_input_sha256").asText()), "Controlled observation changed");
            }
            long token = binding.path("observation_token").asLong();
            long declaration = binding.path("declaration_token").asLong();
            require(target.frontendDefinition().parsedUnit().declarations().stream()
                    .filter(candidate -> candidate.token() == declaration).count() == 1, "Declaration token not unique");
            var observation = caller.frontendDefinition().resolutions().get(token);
            require(observation != null, "Observation token missing");
            switch (binding.path("binding_kind").asText()) {
                case "EXACT_SOURCE_DECLARATION_ALIAS" -> {
                    require(observation.target() instanceof SymbolReference.External, "Alias observation kind changed");
                    var external = (SymbolReference.External) observation.target();
                    require(external.externalId().equals(binding.path("external_id").asText()), "Alias input identity changed");
                    var registrations = aliases.computeIfAbsent(target.source().fileId(), ignored -> new HashMap<>());
                    require(registrations.putIfAbsent(external.externalId(), declaration) == null, "Duplicate alias binding");
                }
                case "PROJECT_EXCLUDED_DECLARATION" -> {
                    var owner = input.buildUnits().stream().filter(unit -> unit.files().contains(target)).toList();
                    require(owner.size() == 1 && owner.getFirst().participation() == BuildUnitParticipation.EXCLUDED,
                            "Excluded target is not owned by an excluded unit");
                    require(observation.status() == ResolutionStatus.EXCLUDED, "Excluded observation changed");
                    var excluded = new SymbolReference.ProjectExcluded(binding.path("excluded_type_id").asText(),
                            binding.path("excluded_root_id").asText(), observation.descriptor());
                    var values = replacements.computeIfAbsent(caller.source().fileId(), ignored -> new HashMap<>());
                    require(values.putIfAbsent(token, ResolutionResult.resolved(
                            ResolutionStatus.RESOLVED_PROJECT_EXCLUDED, excluded, observation.descriptor())) == null,
                            "Duplicate excluded binding");
                }
                default -> throw new IllegalArgumentException("Unknown reference binding kind");
            }
        }
        var units = input.buildUnits();
        for (JsonNode amendment : document.path("topology_amendments")) {
            if (!cell.equals(amendment.path("cell").asText())) continue;
            String owner = amendment.path("owner_module_path").asText();
            require(units.stream().filter(unit -> unit.path().equals(owner)).count() == 1, "Topology owner not unique");
            List<String> before = amendment.path("before").valueStream().map(JsonNode::asText).toList();
            List<String> after = amendment.path("after").valueStream().map(JsonNode::asText).toList();
            units = units.stream().map(unit -> {
                if (!unit.path().equals(owner)) return unit;
                require(unit.dependencyEdges().equals(before), "Topology before value changed");
                return new LoadedFixtureBuildUnit(unit.path(), unit.buildSystem(), unit.sourceRoots(),
                        unit.participation(), unit.completeness(), after, unit.files());
            }).toList();
        }
        var topology = new LoadedFixtureTopology(input.fixtureRoot(), input.fixtureId(), input.fixtureStatus(),
                input.manifest(), input.variantId(), input.variant(), units, input.oracleSnapshot());
        input.oracleSnapshot().assertUnchanged();
        return new Prepared(topology, immutable(aliases), immutable(replacements));
    }

    private static <K, V> Map<String, Map<K, V>> immutable(Map<String, Map<K, V>> input) {
        Map<String, Map<K, V>> result = new HashMap<>();
        input.forEach((key, value) -> result.put(key, Map.copyOf(value)));
        return Map.copyOf(result);
    }

    private static LoadedFixtureFile file(List<LoadedFixtureFile> files, String path) {
        var matches = files.stream().filter(file -> file.relativePath().equals(path)).toList();
        require(matches.size() == 1, "Expected one exact source file: " + path);
        return matches.getFirst();
    }

    /**
     * Proposed reference-only decorator. No execution entry point calls it in this package.
     * This transports the exact aliases and excluded declaration already inspected above.
     */
    public ParserFrontendProvider observations(ParserFrontendProvider delegate, Prepared prepared) {
        require(delegate.getClass().getName().startsWith("org.mono2micro.parser.frontend.fixture."),
                "Neutral observation translation is restricted to the fixture provider; JDT is prohibited");
        Set<String> registered = prepared.aliases().values().stream().flatMap(value -> value.keySet().stream())
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        return new ParserFrontendProvider() {
            @Override public FrontendDescriptor descriptor() { return delegate.descriptor(); }
            @Override public ParserFrontendSession open(FrontendRunContext context) {
                var session = delegate.open(context);
                return new ParserFrontendSession() {
                    @Override public FrontendDescriptor descriptor() { return session.descriptor(); }
                    @Override public <T> T withParsedUnit(ParseRequest request, ParsedUnitAction<T> action) {
                        return session.withParsedUnit(request, (unit, resolver) -> {
                            var registry = new HashMap<>(unit.localReferenceDeclarationTokens());
                            prepared.aliases().getOrDefault(unit.sourceId(), Map.of()).forEach((id, token) -> {
                                Long previous = registry.putIfAbsent(id, token);
                                require(previous == null || previous.equals(token), "Conflicting alias declaration");
                            });
                            var observed = new ParsedUnit(unit.sourceId(), unit.packageName(), unit.status(),
                                    unit.declarations(), unit.invocations(), unit.annotations(), unit.comments(),
                                    unit.diagnostics(), unit.nativeCandidateCounts(), unit.normalizationDrops(),
                                    unit.lexicalFacts(), unit.javaStaticSemantics(), unit.independentOccurrenceCensus(), registry);
                            return action.apply(observed, query -> {
                                var replacement = prepared.replacements().getOrDefault(unit.sourceId(), Map.of())
                                        .get(query.candidateToken());
                                var resolution = replacement == null ? resolver.resolve(query) : replacement;
                                var target = sourceBinding(resolution.target(), registered);
                                var status = target instanceof SymbolReference.External
                                        && resolution.status() == ResolutionStatus.RESOLVED_LOCAL
                                        ? ResolutionStatus.RESOLVED_EXTERNAL : resolution.status();
                                return new ResolutionResult<>(resolution.requested(), resolution.attempted(), status,
                                        target, resolution.candidates(), resolution.descriptor(), resolution.causeCode(),
                                        resolution.diagnosticIds(), sourceBinding(resolution.declaringTypeReference(), registered),
                                        sourceBinding(resolution.receiverTypeReference(), registered), resolution.nativeEvidenceReference());
                            });
                        });
                    }
                    @Override public void close() { session.close(); }
                };
            }
        };
    }

    private static SymbolReference sourceBinding(SymbolReference value, Set<String> aliases) {
        String id;
        String descriptor;
        if (value instanceof SymbolReference.External external) {
            id = external.externalId(); descriptor = external.descriptor();
        } else if (value instanceof SymbolReference.Local local) {
            id = local.stableId(); descriptor = local.descriptor();
        } else return value;
        if (!aliases.contains(id)) return value;
        return new SymbolReference.External(id, descriptor, "jdt-source-binding@sha256:"
                + Hashing.sha256Hex("neutral-binding-v1\n" + id));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }
}
