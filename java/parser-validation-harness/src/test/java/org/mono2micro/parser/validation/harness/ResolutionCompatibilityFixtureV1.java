package org.mono2micro.parser.validation.harness;

import java.io.IOException;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.frontend.*;
import org.mono2micro.parser.identity.IdentityKeyBuilders;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.orchestration.AnalysisResult;
import org.mono2micro.parser.orchestration.ExecutionReport;
import org.mono2micro.parser.serialization.BundleSerializer;

/**
 * Neutral compatibility inputs v1. Explicit file/token bindings extend the old observations at
 * the provider boundary, without changing any frozen file or deriving expectations from output.
 * B01's dependency file declares tokens 1=Missing and 3=call. B02's lib Target file declares
 * token 1=Target; app explicitly depends on lib. No declaration is emitted by a consumer.
 */
final class ResolutionCompatibilityFixtureV1 {
    static final String B01_CALLER = "project/src/main/java/app/UsesMissing.java";
    static final String B01_TARGET = "dependency/src/main/java/dep/Missing.java";
    static final String B02_CALLER = "modules/app/src/main/java/app/UseShared.java";
    static final String B02_TARGET = "modules/lib/src/main/java/api/Target.java";

    AnalysisResult.Completed execute(LoadedSyntheticFixture fixture) throws IOException {
        var execution = executeTopology(new SyntheticFixtureLoader()
                .loadTopology(fixture.fixtureRoot(), fixture.variantId()));
        var primary = execution.files().stream().filter(file ->
                file.relativePath().equals(fixture.sourceRelativePath())).findFirst().orElseThrow().completed();
        var serialized = new BundleSerializer().serialize(execution.bundle());
        return new AnalysisResult.Completed(execution.bundle(), serialized,
                new ExecutionReport(primary.executionId(), primary.startedAt(), Instant.now(),
                        primary.frontendId(), serialized.resultHash()));
    }

    FixtureTopologyExecution executeTopology(LoadedFixtureTopology topology) {
        return executeTopology(topology, true, true);
    }

    FixtureTopologyExecution executeTopology(LoadedFixtureTopology original,
                                              boolean registerAliases, boolean declareDependency) {
        var topology = withDependency(original, declareDependency);
        var files = topology.buildUnits().stream().flatMap(unit -> unit.files().stream()).toList();
        var aliases = new HashMap<String, Map<String, Long>>();
        var replacements = new HashMap<String, Map<Long, ResolutionResult<SymbolReference>>>();
        if (topology.fixtureId().equals("B01")) {
            if (topology.variantId().equals("baseline")) {
                bind(files, aliases, B01_CALLER, 2, B01_TARGET, 1);
                bind(files, aliases, B01_CALLER, 20, B01_TARGET, 3);
            }
        } else if (topology.fixtureId().equals("B02")) {
            if (topology.variantId().equals("complete"))
                bind(files, aliases, B02_CALLER, 2, B02_TARGET, 1);
            else if (topology.variantId().equals("excluded-module")) {
                // The input explicitly identifies the excluded declaration, not a same-name match.
                var excluded = excludedTarget(topology, files);
                replacements.put(file(files, B02_CALLER).source().fileId(), Map.of(2L,
                        ResolutionResult.resolved(ResolutionStatus.RESOLVED_PROJECT_EXCLUDED,
                                excluded, "api.Target")));
            }
        } else throw new IllegalArgumentException("Not a v1 resolution compatibility fixture");
        return new SyntheticFixtureExecutor().executeTopologyWithProviderDecorator(topology,
                delegate -> observations(delegate, registerAliases ? aliases : Map.of(), replacements));
    }

    LoadedFixtureTopology withDependency(LoadedFixtureTopology input, boolean declared) {
        if (!input.fixtureId().equals("B02") || !input.variantId().equals("complete"))
            return input;
        var units = input.buildUnits().stream().map(unit -> new LoadedFixtureBuildUnit(unit.path(),
                unit.buildSystem(), unit.sourceRoots(), unit.participation(), unit.completeness(),
                unit.path().equals("modules/app")
                        ? (declared ? List.of("modules/app->modules/lib") : List.of())
                        : unit.dependencyEdges(), unit.files())).toList();
        return new LoadedFixtureTopology(input.fixtureRoot(), input.fixtureId(), input.fixtureStatus(),
                input.manifest(), input.variantId(), input.variant(), units, input.oracleSnapshot());
    }

    private static LoadedFixtureFile file(List<LoadedFixtureFile> files, String path) {
        var matches = files.stream().filter(file -> file.relativePath().equals(path)).toList();
        if (matches.size() != 1) throw new IllegalArgumentException("Expected one exact fixture file: " + path);
        return matches.getFirst();
    }

    private void bind(List<LoadedFixtureFile> files, Map<String, Map<String, Long>> aliases,
                      String caller, long referenceToken, String target, long declarationToken) {
        var reference = file(files, caller).frontendDefinition().resolutions().get(referenceToken);
        if (!(reference.target() instanceof SymbolReference.External external))
            throw new IllegalArgumentException("Expected explicit external alias input");
        aliases.computeIfAbsent(file(files, target).source().fileId(), ignored -> new HashMap<>())
                .put(external.externalId(), declarationToken);
    }

    private SymbolReference.ProjectExcluded excludedTarget(LoadedFixtureTopology topology,
                                                            List<LoadedFixtureFile> files) {
        var inputs = files.stream().map(file -> new FixtureProvenance.SourceEntry(
                file.relativePath(), file.source().contentHash())).toList();
        var identities = new IdentityService();
        String snapshot = identities.idFor(FixtureProvenance.snapshotKey(topology.fixtureId(),
                topology.manifest().path("fixture_version").asText(),
                FixtureProvenance.contentManifestHash(topology.fixtureId(), inputs))).value();
        String unit = identities.idFor(IdentityKeyBuilders.buildUnit(snapshot, "MANUAL", "modules/lib")).value();
        String root = identities.idFor(IdentityKeyBuilders.sourceRoot(unit,
                "modules/lib/src/main/java", "PRODUCTION", "MANIFEST")).value();
        var key = IdentityKeyBuilders.sourceFile(root, B02_TARGET);
        var declaration = file(files, B02_TARGET).frontendDefinition().parsedUnit().declarations().stream()
                .filter(value -> value.token() == 1).findFirst().orElseThrow();
        String id = identities.idFor(IdentityKeyBuilders.type(key.canonicalString(), "api", "",
                declaration.kind().name(), declaration.simpleName())).value();
        return new SymbolReference.ProjectExcluded(id, root, "api.Target");
    }

    static ParserFrontendProvider observations(ParserFrontendProvider delegate,
            Map<String, Map<String, Long>> aliases,
            Map<String, Map<Long, ResolutionResult<SymbolReference>>> replacements) {
        var registered = aliases.values().stream().flatMap(value -> value.keySet().stream())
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
                            registry.putAll(aliases.getOrDefault(unit.sourceId(), Map.of()));
                            var observed = new ParsedUnit(unit.sourceId(), unit.packageName(), unit.status(),
                                    unit.declarations(), unit.invocations(), unit.annotations(), unit.comments(),
                                    unit.diagnostics(), unit.nativeCandidateCounts(), unit.normalizationDrops(),
                                    unit.lexicalFacts(), unit.javaStaticSemantics(),
                                    unit.independentOccurrenceCensus(), registry);
                            return action.apply(observed, query -> {
                                var replacement = replacements.getOrDefault(unit.sourceId(), Map.of())
                                        .get(query.candidateToken());
                                var resolution = replacement == null ? resolver.resolve(query) : replacement;
                                // Registration is explicit provider evidence. Attribute these exact
                                // IDs as run-local source bindings, never as binary artifacts.
                                var target = sourceBinding(resolution.target(), registered);
                                var status = target instanceof SymbolReference.External
                                        && resolution.status() == ResolutionStatus.RESOLVED_LOCAL
                                        ? ResolutionStatus.RESOLVED_EXTERNAL : resolution.status();
                                return new ResolutionResult<>(resolution.requested(), resolution.attempted(),
                                        status, target, resolution.candidates(), resolution.descriptor(),
                                        resolution.causeCode(), resolution.diagnosticIds(),
                                        sourceBinding(resolution.declaringTypeReference(), registered),
                                        sourceBinding(resolution.receiverTypeReference(), registered),
                                        resolution.nativeEvidenceReference());
                            });
                        });
                    }
                    @Override public void close() { session.close(); }
                };
            }
        };
    }

    private static SymbolReference sourceBinding(SymbolReference value, java.util.Set<String> aliases) {
        String id;
        String descriptor;
        if (value instanceof SymbolReference.External external) {
            id = external.externalId(); descriptor = external.descriptor();
        } else if (value instanceof SymbolReference.Local local) {
            id = local.stableId(); descriptor = local.descriptor();
        } else return value;
        if (!aliases.contains(id)) return value;
        return new SymbolReference.External(id, descriptor, "jdt-source-binding@sha256:"
                + org.mono2micro.parser.contract.Hashing.sha256Hex("neutral-binding-v1\n" + id));
    }
}
