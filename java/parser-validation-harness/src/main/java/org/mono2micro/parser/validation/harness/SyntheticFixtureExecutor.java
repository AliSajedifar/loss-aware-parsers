package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.mono2micro.parser.contract.AnalysisMode;
import org.mono2micro.parser.contract.AnalysisRequest;
import org.mono2micro.parser.contract.RequirementCatalog;
import org.mono2micro.parser.contract.RequirementId;
import org.mono2micro.parser.contract.ScientificConfiguration;
import org.mono2micro.parser.contract.SemanticEnvironmentManifest;
import org.mono2micro.parser.contract.resolution.ExternalOrigin;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.frontend.FrontendDescriptor;
import org.mono2micro.parser.frontend.FrontendRunContext;
import org.mono2micro.parser.frontend.NativeEvidenceSink;
import org.mono2micro.parser.frontend.ParseRequest;
import org.mono2micro.parser.frontend.ParserFrontendProvider;
import org.mono2micro.parser.frontend.ParserFrontendSession;
import org.mono2micro.parser.frontend.ParsedUnit;
import org.mono2micro.parser.frontend.fixture.FixtureDefinition;
import org.mono2micro.parser.frontend.fixture.FixtureFrontendProvider;
import org.mono2micro.parser.frontend.DeclarationCandidate;
import org.mono2micro.parser.frontend.DeclarationKind;
import org.mono2micro.parser.identity.SemanticKey;
import org.mono2micro.parser.identity.IdentityKeyBuilders;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.orchestration.AnalysisInput;
import org.mono2micro.parser.orchestration.AnalysisResult;
import org.mono2micro.parser.orchestration.Analyzer;
import org.mono2micro.parser.orchestration.ExecutionReport;
import org.mono2micro.parser.orchestration.PreLocalizationAnalysisResult;
import org.mono2micro.parser.orchestration.PreLocalizationBundle;
import org.mono2micro.parser.orchestration.RunLevelBundleAggregator;
import org.mono2micro.parser.orchestration.RunLevelReferenceLocalizer;
import org.mono2micro.parser.project.BuildUnit;
import org.mono2micro.parser.project.Completeness;
import org.mono2micro.parser.project.ResolutionEnvironment;
import org.mono2micro.parser.project.ProjectModel;
import org.mono2micro.parser.project.SourceRoot;
import org.mono2micro.parser.representation.RepositorySnapshotRecord;
import org.mono2micro.parser.scope.ScopeInclusion;
import org.mono2micro.parser.scope.ScopeManifest;
import org.mono2micro.parser.scope.ScopeResolver;
import org.mono2micro.parser.scope.SourceOrigin;
import org.mono2micro.parser.scope.SourceRole;
import org.mono2micro.parser.diagnostics.DiagnosticCode;
import org.mono2micro.parser.diagnostics.DiagnosticDisposition;
import org.mono2micro.parser.diagnostics.DiagnosticFactory;
import org.mono2micro.parser.diagnostics.DiagnosticRecord;
import org.mono2micro.parser.diagnostics.DiagnosticSeverity;
import org.mono2micro.parser.diagnostics.DiagnosticStage;
import org.mono2micro.parser.serialization.BundleSerializer;

/**
 * Applies technical fixture/variant manifests; it never interprets oracle documents as analysis
 * inputs.
 *
 * <p>There is one execution model. {@link #executeTopology} iterates every applicable build unit and
 * source root of a variant in deterministic declared order, and {@link #execute} is the single-file
 * view of the same traversal. Nothing here is fixture-specific: unit count, root count and file count
 * all come from the manifest, so a one-unit fixture and a multi-module fixture run the same code.
 *
 * <p>Identity is derived per build unit, so two units may declare the same fully qualified name
 * without colliding, and there is never one global FQN universe.
 */
public final class SyntheticFixtureExecutor {

    /**
     * Executes the whole declared topology of one variant.
     *
     * <p>ACTIVE units are analyzed. EXCLUDED units stay in the scope manifest as excluded regions but
     * are not analyzed. MISSING units are absent from the scope manifest altogether, so the run has
     * no evidence they exist. No expected resolution outcome is implied by any of these conditions.
     */
    public FixtureTopologyExecution executeTopology(LoadedFixtureTopology topology) {
        return executeTopology(topology, null, UnaryOperator.identity(), NativeEvidenceSink.discarding());
    }

    /** Executes through an injected provider; a null provider selects the controlled fixture provider. */
    public FixtureTopologyExecution executeTopology(LoadedFixtureTopology topology,
                                                     ParserFrontendProvider injectedProvider) {
        return executeTopology(topology, injectedProvider, UnaryOperator.identity(),
                NativeEvidenceSink.discarding());
    }

    /** Executes through an injected provider while retaining native evidence in the supplied sink. */
    public FixtureTopologyExecution executeTopology(LoadedFixtureTopology topology,
                                                     ParserFrontendProvider injectedProvider,
                                                     NativeEvidenceSink nativeEvidenceSink) {
        return executeTopology(topology, Objects.requireNonNull(injectedProvider, "injectedProvider"),
                UnaryOperator.identity(), Objects.requireNonNull(nativeEvidenceSink, "nativeEvidenceSink"));
    }

    /**
     * Decorates the controlled provider after runtime fixture normalization. This is an instrument
     * seam for lifecycle and contract observation; the decorated provider still follows the exact
     * same execution path as every other provider.
     */
    FixtureTopologyExecution executeTopologyWithProviderDecorator(
            LoadedFixtureTopology topology, UnaryOperator<ParserFrontendProvider> decorator) {
        return executeTopology(topology, null, Objects.requireNonNull(decorator, "decorator"),
                NativeEvidenceSink.discarding());
    }

    private FixtureTopologyExecution executeTopology(LoadedFixtureTopology topology,
                                                      ParserFrontendProvider injectedProvider,
                                                      UnaryOperator<ParserFrontendProvider> decorator,
                                                      NativeEvidenceSink nativeEvidenceSink) {
        JsonNode manifest = topology.manifest();
        ControlledBuildVariantRunner.TechnicalBuildResult buildEvidence = null;
        if (topology.variant().has("build_execution") || topology.variant().has("manual_model")) {
            try {
                buildEvidence = new ControlledBuildVariantRunner().run(topology.fixtureRoot(), topology.variantId());
            } catch (IOException exception) {
                throw new IllegalStateException("Unable to collect controlled build-stage evidence", exception);
            }
        }
        SourceRole rootRole = SourceRole.valueOf(requiredText(manifest.path("root_role"), "root_role"));
        SourceOrigin rootOrigin = SourceOrigin.valueOf(requiredText(manifest.path("root_origin"), "root_origin"));
        ScopeInclusion rootInclusion = ScopeInclusion.valueOf(requiredText(manifest.path("root_inclusion"),
                "root_inclusion"));
        List<String> removedRoots = strings(topology.variant().path("removed_roots"));

        List<FixtureProvenance.SourceEntry> sources = new ArrayList<>();
        for (LoadedFixtureBuildUnit unit : topology.buildUnits())
            for (LoadedFixtureFile file : unit.files())
                sources.add(new FixtureProvenance.SourceEntry(file.relativePath(), file.source().contentHash()));
        String contentManifestHash = FixtureProvenance.contentManifestHash(topology.fixtureId(), sources);
        List<String> runSourceHashes = topology.buildUnits().stream()
                .filter(unit -> unit.participation().analyzed())
                .flatMap(unit -> unit.files().stream())
                .filter(file -> !removedRoots.contains(file.sourceRootPath()))
                .map(file -> file.source().contentHash()).distinct().sorted().toList();
        var snapshotKey = FixtureProvenance.snapshotKey(topology.fixtureId(),
                manifest.path("fixture_version").asText(), contentManifestHash);
        IdentityService identities = new IdentityService();
        String snapshotId = identities.register(snapshotKey, topology.fixtureId()).value();

        // One run-level scope manifest describing every source root the variant places in the
        // analysis universe, built before any file is analyzed so every unit sees the same scope.
        List<FixtureProvenance.ScopeRoot> scopeRoots = new ArrayList<>();
        for (LoadedFixtureBuildUnit unit : topology.buildUnits()) {
            for (String root : unit.sourceRoots()) {
                scopeRoots.add(new FixtureProvenance.ScopeRoot(root,
                        removedRoots.contains(root) || unit.participation() == BuildUnitParticipation.MISSING
                                ? ScopeInclusion.UNRESOLVED
                                : unit.participation() == BuildUnitParticipation.EXCLUDED
                                ? ScopeInclusion.EXCLUDED : rootInclusion, rootRole));
            }
        }
        ScopeManifest scopeManifest = FixtureProvenance.scopeManifest(scopeRoots);
        var snapshot = new RepositorySnapshotRecord(snapshotId,
                snapshotKey.canonicalString(), FixtureProvenance.repositoryKey(topology.fixtureId()),
                FixtureProvenance.revision(manifest.path("fixture_version").asText()),
                FixtureProvenance.submoduleHash(), contentManifestHash,
                List.of("JPR-SCOPE-001", "JPR-BUILD-001", "JPR-DET-001"));
        // Fake observations are private preparation data for the reference provider. An injected
        // provider must never have its output closed or corrected from fixture frontend YAML.
        Map<String, RunSymbol> referenceSymbols = injectedProvider == null
                ? buildSymbolIndex(topology, snapshotId, rootRole, rootOrigin, removedRoots) : Map.of();

        // Prepare the complete neutral run before opening candidate code. The fixture definitions
        // created here are used only when the caller did not inject another provider.
        List<BuildUnit> contextBuildUnits = new ArrayList<>();
        List<ParseRequest> contextSources = new ArrayList<>();
        List<FixtureDefinition> fixtureDefinitions = new ArrayList<>();
        Map<String, List<DiagnosticRecord>> technicalDiagnosticsByUnit = new HashMap<>();
        for (LoadedFixtureBuildUnit unit : topology.buildUnits()) {
            if (!unit.participation().analyzed()) continue;
            var unitKey = IdentityKeyBuilders.buildUnit(snapshotId, unit.buildSystem().name(), unit.path());
            String unitId = identities.register(unitKey, topology.fixtureId() + ":unit:" + unit.path()).value();
            Map<String, SourceRoot> roots = sourceRoots(topology, unit, unitId, rootRole, rootOrigin,
                    rootInclusion, removedRoots, identities);
            for (LoadedFixtureFile file : unit.files()) {
                SourceRoot root = roots.get(file.sourceRootPath());
                if (root == null) continue;
                if (injectedProvider == null) fixtureDefinitions.add(runtimeFixture(file, unit, unitId,
                        buildEvidence, referenceSymbols, topology.variant()));
            }
            List<DiagnosticRecord> unitTechnicalDiagnostics = technicalDiagnostics(unit, unitId, buildEvidence);
            technicalDiagnosticsByUnit.put(unitId, unitTechnicalDiagnostics);
            List<String> diagnosticIds = unitTechnicalDiagnostics.stream()
                    .filter(diagnostic -> diagnostic.stage() == DiagnosticStage.BUILD_MODEL
                            || diagnostic.stage() == DiagnosticStage.BUILD_EXECUTION)
                    .map(DiagnosticRecord::diagnosticId).distinct().sorted().toList();
            BuildUnit buildUnit = buildUnit(manifest, unit, unitId, List.copyOf(roots.values()), diagnosticIds);
            contextBuildUnits.add(buildUnit);
            for (LoadedFixtureFile file : unit.files())
                if (roots.containsKey(file.sourceRootPath()))
                    contextSources.add(new ParseRequest(buildUnit, file.source()));
        }
        ParserFrontendProvider selectedProvider = injectedProvider == null
                ? new FixtureFrontendProvider(fixtureDefinitions) : injectedProvider;
        ParserFrontendProvider provider = Objects.requireNonNull(decorator.apply(selectedProvider),
                "decorator returned null provider");
        if (injectedProvider != null)
            provider = withTechnicalDiagnostics(provider, technicalDiagnosticsByUnit);
        FrontendDescriptor descriptor = provider.descriptor();
        for (BuildUnit unit : contextBuildUnits)
            if (!descriptor.supportedJavaVersions().contains(unit.languageLevel()))
                throw new IllegalArgumentException("Frontend does not declare Java " + unit.languageLevel()
                        + " support: " + descriptor.providerId());
        AnalysisRequest runRequest = analysisRequest(manifest, topology.variant(), snapshot, scopeManifest,
                runSourceHashes, descriptor);
        var projectModel = new ProjectModel(contextBuildUnits, contextBuildUnits.stream()
                .flatMap(unit -> unit.dependencyEdges().stream()).collect(java.util.stream.Collectors.toSet()));
        var runContext = new FrontendRunContext(projectModel, contextSources, runRequest,
                Map.of("parallelism", "1", "process_isolation", "run-session"), nativeEvidenceSink);

        try (ParserFrontendSession session = provider.open(runContext)) {
            if (!descriptor.equals(session.descriptor()))
                throw new IllegalStateException("Provider session descriptor differs from provider descriptor");
            List<FixtureTopologyExecution.BuildUnitExecution> executions = new ArrayList<>();
            for (LoadedFixtureBuildUnit unit : topology.buildUnits()) {
            var unitKey = IdentityKeyBuilders.buildUnit(snapshotId, unit.buildSystem().name(), unit.path());
            String unitId = identities.register(unitKey, topology.fixtureId() + ":unit:" + unit.path()).value();
            if (!unit.participation().analyzed()) {
                executions.add(new FixtureTopologyExecution.BuildUnitExecution(unit.path(), unitId,
                        unit.participation(), unit.sourceRoots(), List.of()));
                continue;
            }
            Map<String, SourceRoot> roots = sourceRoots(topology, unit, unitId, rootRole, rootOrigin,
                    rootInclusion, removedRoots, identities);

            List<FixtureTopologyExecution.FileExecution> files = new ArrayList<>();
            for (LoadedFixtureFile file : unit.files()) {
                SourceRoot root = roots.get(file.sourceRootPath());
                if (root == null) continue;
                var fileKey = IdentityKeyBuilders.sourceFile(root.id(), file.relativePath());
                String fileId = identities.register(fileKey,
                        topology.fixtureId() + ":source:" + file.relativePath()).value();
                if (!fileId.equals(file.source().fileId()))
                    throw new IllegalArgumentException("Fixture loader file ID does not match controlled identity "
                            + "inputs for " + file.relativePath() + ": expected " + fileId
                            + " but loaded " + file.source().fileId());
                var completed = executeFile(new FileExecutionPlan(topology, manifest, snapshot, scopeManifest,
                        unit, unitId, List.copyOf(roots.values()), root, file, rootOrigin,
                        runSourceHashes, buildEvidence), runRequest, session);
                files.add(new FixtureTopologyExecution.FileExecution(unit.path(), unitId, root.path(),
                        root.id(), file.relativePath(), fileId, completed));
            }
            executions.add(new FixtureTopologyExecution.BuildUnitExecution(unit.path(), unitId,
                    unit.participation(), unit.sourceRoots(), files));
            }
            List<PreLocalizationBundle> fileBundles = executions.stream()
                    .flatMap(value -> value.files().stream()).map(value -> value.completed().bundle()).toList();
            var provisional = new RunLevelBundleAggregator().aggregate(fileBundles);
            var bundle = new RunLevelReferenceLocalizer().localize(provisional);
            bundle = new TopologyBundleAugmenter().augment(bundle, topology, scopeManifest, rootRole, rootOrigin,
                    removedRoots);
            new BundleSerializer().serialize(bundle);
            return new FixtureTopologyExecution(topology.fixtureId(), topology.variantId(), snapshotId, executions, bundle);
        }
    }

    private Map<String, SourceRoot> sourceRoots(LoadedFixtureTopology topology, LoadedFixtureBuildUnit unit,
                                                String unitId, SourceRole role, SourceOrigin origin,
                                                ScopeInclusion inclusion, List<String> removedRoots,
                                                IdentityService identities) {
        Map<String, SourceRoot> roots = new LinkedHashMap<>();
        for (String rootPath : unit.sourceRoots()) {
            if (removedRoots.contains(rootPath)) continue;
            var rootKey = IdentityKeyBuilders.sourceRoot(unitId, rootPath, role.name(), origin.name());
            String rootId = identities.register(rootKey,
                    topology.fixtureId() + ":root:" + unit.path() + ":" + rootPath).value();
            roots.put(rootPath, new SourceRoot(rootId, rootPath, role, origin, inclusion));
        }
        if (roots.isEmpty()) throw new IllegalArgumentException("Every source root of active build unit "
                + unit.path() + " was removed by the variant");
        return roots;
    }

    private FixtureDefinition normalizeResolutions(FixtureDefinition input, Map<String, RunSymbol> symbols) {
        Map<Long, ResolutionResult<SymbolReference>> normalized = new LinkedHashMap<>();
        input.resolutions().forEach((token, resolution) -> {
            RunSymbol symbol = symbols.get(resolution.descriptor());
            ResolutionResult<SymbolReference> value = resolution;
            if (symbol != null && symbol.participation() == BuildUnitParticipation.ACTIVE
                    && (resolution.status() == ResolutionStatus.RESOLVED_EXTERNAL
                    || resolution.status() == ResolutionStatus.RESOLVED_LOCAL)) {
                value = ResolutionResult.<SymbolReference>resolved(ResolutionStatus.RESOLVED_LOCAL,
                        new SymbolReference.Local(symbol.id(), symbol.declarationDescriptor()),
                        localizedDescriptor(resolution.descriptor(), symbol))
                        .withTypeEvidence(resolution.declaringTypeReference() == null ? null
                                        : localTypeEvidence(symbol.declaringTypeId(), symbol.declaringTypeDescriptor()),
                                resolution.receiverTypeReference() == null ? null
                                        : localTypeEvidence(symbol.declaringTypeId(), symbol.declaringTypeDescriptor()),
                                resolution.nativeEvidenceReference());
            } else if (symbol != null && symbol.participation() == BuildUnitParticipation.EXCLUDED
                    && resolution.status() == ResolutionStatus.EXCLUDED) {
                value = ResolutionResult.<SymbolReference>resolved(ResolutionStatus.RESOLVED_PROJECT_EXCLUDED,
                        new SymbolReference.ProjectExcluded(symbol.id(), symbol.rootId(), resolution.descriptor()),
                        resolution.descriptor());
            } else {
                value = value.withTypeEvidence(normalizeReference(value.declaringTypeReference(), symbols),
                        normalizeReference(value.receiverTypeReference(), symbols), value.nativeEvidenceReference());
            }
            normalized.put(token, value);
        });
        return new FixtureDefinition(input.parsedUnit(), normalized);
    }

    private SymbolReference localTypeEvidence(String id, String descriptor) {
        return id == null ? null : new SymbolReference.Local(id, descriptor);
    }

    private FixtureDefinition normalizeLocalPins(FixtureDefinition input, Map<String, RunSymbol> symbols) {
        Map<Long, ResolutionResult<SymbolReference>> normalized = new LinkedHashMap<>();
        input.resolutions().forEach((token, resolution) -> {
            RunSymbol symbol = symbols.get(resolution.descriptor());
            if (symbol != null && symbol.participation() == BuildUnitParticipation.ACTIVE
                    && resolution.status() == ResolutionStatus.RESOLVED_LOCAL) {
                normalized.put(token, ResolutionResult.<SymbolReference>resolved(ResolutionStatus.RESOLVED_LOCAL,
                        new SymbolReference.Local(symbol.id(), symbol.declarationDescriptor()),
                        localizedDescriptor(resolution.descriptor(), symbol))
                        .withTypeEvidence(resolution.declaringTypeReference() == null ? null
                                        : localTypeEvidence(symbol.declaringTypeId(), symbol.declaringTypeDescriptor()),
                                resolution.receiverTypeReference() == null ? null
                                        : localTypeEvidence(symbol.declaringTypeId(), symbol.declaringTypeDescriptor()),
                                resolution.nativeEvidenceReference()));
            } else normalized.put(token, resolution);
        });
        return new FixtureDefinition(input.parsedUnit(), normalized);
    }

    private String localizedDescriptor(String input, RunSymbol symbol) {
        return input != null && input.contains("#") ? symbol.declarationDescriptor() : input;
    }

    private SymbolReference normalizeReference(SymbolReference reference, Map<String, RunSymbol> symbols) {
        if (reference == null) return null;
        String descriptor = switch (reference) {
            case SymbolReference.Local local -> local.descriptor();
            case SymbolReference.External external -> external.descriptor();
            case SymbolReference.ProjectExcluded excluded -> excluded.descriptor();
            case SymbolReference.Unresolved unresolved -> unresolved.descriptor();
            case SymbolReference.Candidates candidates -> candidates.descriptor();
        };
        RunSymbol symbol = symbols.get(descriptor);
        if (symbol == null) return reference;
        if (symbol.participation() == BuildUnitParticipation.ACTIVE)
            return new SymbolReference.Local(symbol.id(), descriptor);
        if (symbol.participation() == BuildUnitParticipation.EXCLUDED)
            return new SymbolReference.ProjectExcluded(symbol.id(), symbol.rootId(), descriptor);
        return reference;
    }

    private Map<String, RunSymbol> buildSymbolIndex(LoadedFixtureTopology topology, String snapshotId,
                                                     SourceRole role, SourceOrigin origin,
                                                     List<String> removedRoots) {
        Map<String, RunSymbol> symbols = new LinkedHashMap<>();
        Set<String> conflicting = new java.util.TreeSet<>();
        IdentityService identities = new IdentityService();
        for (LoadedFixtureBuildUnit unit : topology.buildUnits()) {
            if (unit.participation() == BuildUnitParticipation.MISSING) continue;
            String unitId = identities.register(IdentityKeyBuilders.buildUnit(snapshotId,
                    unit.buildSystem().name(), unit.path()), "run symbol unit").value();
            for (LoadedFixtureFile file : unit.files()) {
                if (removedRoots.contains(file.sourceRootPath())) continue;
                String rootId = identities.register(IdentityKeyBuilders.sourceRoot(unitId,
                        file.sourceRootPath(), role.name(), origin.name()), "run symbol root").value();
                SemanticKey fileKey = IdentityKeyBuilders.sourceFile(rootId, file.relativePath());
                Map<Long, DeclarationCandidate> candidates = file.frontendDefinition().parsedUnit().declarations()
                        .stream().collect(java.util.stream.Collectors.toMap(DeclarationCandidate::token,
                                java.util.function.Function.identity()));
                Map<Long, SemanticKey> keys = new HashMap<>();
                Map<Long, String> qualifiedTypes = new HashMap<>();
                for (DeclarationCandidate candidate : candidates.values()) {
                    SemanticKey key = declarationKey(candidate, candidates, keys, fileKey.canonicalString(),
                            file.frontendDefinition().parsedUnit().packageName());
                    String id = identities.idFor(key).value();
                    if (isType(candidate.kind())) {
                        String qualified = qualifiedType(candidate, candidates, qualifiedTypes,
                                file.frontendDefinition().parsedUnit().packageName());
                        register(symbols, conflicting, qualified, new RunSymbol(id, rootId,
                                unit.participation(), qualified, id, qualified));
                    } else if (candidate.kind() == DeclarationKind.METHOD
                            || candidate.kind() == DeclarationKind.CONSTRUCTOR) {
                        String owner = qualifiedType(candidates.get(candidate.ownerToken()), candidates,
                                qualifiedTypes, file.frontendDefinition().parsedUnit().packageName());
                        String signature = (candidate.kind() == DeclarationKind.CONSTRUCTOR ? "<init>"
                                : candidate.simpleName()) + "(" + String.join(",", candidate.parameterTypes()) + ")";
                        String descriptor = owner + "#" + signature;
                        String ownerId = identities.idFor(keys.get(candidate.ownerToken())).value();
                        RunSymbol symbol = new RunSymbol(id, rootId, unit.participation(), signature,
                                ownerId, owner);
                        register(symbols, conflicting, descriptor, symbol);
                        register(symbols, conflicting, owner + "." + signature, symbol);
                    } else if (candidate.kind() == DeclarationKind.FIELD) {
                        String owner = qualifiedType(candidates.get(candidate.ownerToken()), candidates,
                                qualifiedTypes, file.frontendDefinition().parsedUnit().packageName());
                        String ownerId = identities.idFor(keys.get(candidate.ownerToken())).value();
                        String descriptor = owner + "." + candidate.simpleName();
                        register(symbols, conflicting, descriptor, new RunSymbol(id, rootId,
                                unit.participation(), descriptor, ownerId, owner));
                    }
                }
            }
        }
        conflicting.forEach(symbols::remove);
        return symbols;
    }

    /**
     * Registers one fixture declaration under an exact spelling of its own canonical identity.
     *
     * <p>The synthetic fixture profile has no compiler bindings, so a declaration descriptor is the
     * only join key available. A descriptor that spells two distinct canonical declaration
     * identities is therefore not exact evidence of either one, and first-registration-wins would
     * let a fixture claim a local target purely because a syntactically similar declaration exists
     * somewhere else in the run. Such a descriptor is withdrawn from the index instead, so the
     * reference keeps its own non-local terminal and never enters the local namespace by spelling.
     */
    private void register(Map<String, RunSymbol> symbols, Set<String> conflicting,
                          String descriptor, RunSymbol symbol) {
        RunSymbol previous = symbols.putIfAbsent(descriptor, symbol);
        if (previous != null && !previous.id().equals(symbol.id())) conflicting.add(descriptor);
    }

    private SemanticKey declarationKey(DeclarationCandidate value, Map<Long, DeclarationCandidate> declarations,
                                       Map<Long, SemanticKey> memo, String fileKey, String packageName) {
        SemanticKey existing = memo.get(value.token());
        if (existing != null) return existing;
        SemanticKey owner = value.ownerToken() == null ? null
                : declarationKey(declarations.get(value.ownerToken()), declarations, memo, fileKey, packageName);
        SemanticKey key;
        if (value.kind() == DeclarationKind.METHOD || value.kind() == DeclarationKind.CONSTRUCTOR)
            key = IdentityKeyBuilders.executable(owner.canonicalString(),
                    value.kind() == DeclarationKind.CONSTRUCTOR ? "<init>" : value.simpleName(),
                    value.parameterTypes(), value.typeParameterCount(), value.varargs());
        else if (value.kind() == DeclarationKind.FIELD)
            key = IdentityKeyBuilders.field(owner.canonicalString(), value.simpleName());
        else if ("LOCAL".equals(value.nestingKind()) || "ANONYMOUS".equals(value.nestingKind()))
            key = IdentityKeyBuilders.localType(owner.canonicalString(), value.kind().name(),
                    value.span().startUtf8Byte(), value.sourceOrderOrdinal(),
                    "ANONYMOUS".equals(value.nestingKind()) ? null : value.simpleName());
        else key = IdentityKeyBuilders.type(fileKey, packageName,
                    owner == null ? "" : owner.canonicalString(), value.kind().name(), value.simpleName());
        memo.put(value.token(), key);
        return key;
    }

    private boolean isType(DeclarationKind kind) {
        return switch (kind) {
            case CLASS, INTERFACE, ENUM, RECORD, ANNOTATION -> true;
            default -> false;
        };
    }

    private String qualifiedType(DeclarationCandidate value, Map<Long, DeclarationCandidate> declarations,
                                 Map<Long, String> memo, String packageName) {
        String existing = memo.get(value.token());
        if (existing != null) return existing;
        String qualified;
        if (value.ownerToken() == null) qualified = packageName.isBlank()
                ? value.simpleName() : packageName + "." + value.simpleName();
        else {
            DeclarationCandidate owner = declarations.get(value.ownerToken());
            qualified = isType(owner.kind()) ? qualifiedType(owner, declarations, memo, packageName)
                    + "." + value.simpleName() : value.simpleName();
        }
        memo.put(value.token(), qualified);
        return qualified;
    }


    /**
     * Single-file view of {@link #executeTopology}: loads the variant's topology and returns the
     * execution of the file the fixture declares as its primary controlled source.
     */
    public AnalysisResult.Completed execute(LoadedSyntheticFixture fixture) {
        LoadedFixtureTopology topology;
        try {
            topology = new SyntheticFixtureLoader().loadTopology(fixture.fixtureRoot(), fixture.variantId());
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to load fixture topology", exception);
        }
        FixtureTopologyExecution execution = executeTopology(replaceFrontend(topology, fixture));
        var primary = execution.files().stream()
                .filter(file -> file.relativePath().equals(fixture.sourceRelativePath())).findFirst()
                .orElseThrow(() -> new IllegalStateException("Fixture topology did not execute its declared source: "
                        + fixture.sourceRelativePath())).completed();
        var serialized = new BundleSerializer().serialize(execution.bundle());
        return new AnalysisResult.Completed(execution.bundle(), serialized,
                new ExecutionReport(primary.executionId(), primary.startedAt(), Instant.now(),
                        primary.frontendId(), serialized.resultHash()));
    }

    /**
     * Honours a caller-supplied frontend definition for the primary source. Tests substitute
     * controlled frontend observations (for example re-tokenised callbacks) through
     * {@link LoadedSyntheticFixture}, and that substitution has to survive the topology load.
     */
    private LoadedFixtureTopology replaceFrontend(LoadedFixtureTopology topology, LoadedSyntheticFixture fixture) {
        List<LoadedFixtureBuildUnit> units = new ArrayList<>();
        for (LoadedFixtureBuildUnit unit : topology.buildUnits()) {
            List<LoadedFixtureFile> files = unit.files().stream()
                    .map(file -> file.relativePath().equals(fixture.sourceRelativePath())
                            ? new LoadedFixtureFile(file.relativePath(), file.sourceRootPath(), fixture.source(),
                                    fixture.frontendDefinition())
                            : file).toList();
            units.add(new LoadedFixtureBuildUnit(unit.path(), unit.buildSystem(), unit.sourceRoots(),
                    unit.participation(), unit.completeness(), unit.dependencyEdges(), files));
        }
        return new LoadedFixtureTopology(topology.fixtureRoot(), topology.fixtureId(), topology.fixtureStatus(),
                topology.manifest(), topology.variantId(), topology.variant(), units, topology.oracleSnapshot());
    }

    /** The one place a source file enters the shared analyzer through the already-open run session. */
    private PreLocalizationAnalysisResult.Completed executeFile(FileExecutionPlan plan,
                                                                AnalysisRequest request,
                                                                ParserFrontendSession session) {
        JsonNode manifest = plan.manifest();
        var scopeDecision = new ScopeResolver().resolve(plan.file().relativePath(), plan.scopeManifest(),
                plan.rootOrigin());
        List<String> buildDiagnosticIds = technicalDiagnostics(plan.unit(), plan.unitId(),
                plan.buildEvidence()).stream()
                .filter(diagnostic -> diagnostic.stage() == DiagnosticStage.BUILD_MODEL
                        || diagnostic.stage() == DiagnosticStage.BUILD_EXECUTION)
                .map(DiagnosticRecord::diagnosticId).toList();
        var buildUnit = buildUnit(manifest, plan.unit(), plan.unitId(), plan.sourceRoots(), buildDiagnosticIds);
        var fileKey = IdentityKeyBuilders.sourceFile(plan.sourceRoot().id(), plan.file().relativePath());
        var input = new AnalysisInput(request, plan.snapshot(), plan.scopeManifest(), scopeDecision, buildUnit,
                plan.file().source(), plan.file().relativePath(), fileKey.canonicalString(),
                session);
        PreLocalizationAnalysisResult result = new Analyzer().analyzeForRunLevelAggregation(input);
        if (result instanceof PreLocalizationAnalysisResult.Failed failed)
            throw new IllegalStateException(failed.causeCode() + ": " + failed.message());
        return (PreLocalizationAnalysisResult.Completed) result;
    }

    private FixtureDefinition runtimeFixture(LoadedFixtureFile file, LoadedFixtureBuildUnit unit, String unitId,
                                             ControlledBuildVariantRunner.TechnicalBuildResult buildEvidence,
                                             Map<String, RunSymbol> symbols, JsonNode variant) {
        FixtureDefinition normalized = new ReferenceFixtureNormalizer(symbols, variant)
                .normalize(normalizeLocalPins(file.frontendDefinition(), symbols));
        ParsedUnit parsed = normalized.parsedUnit();
        var runtimeUnit = new ParsedUnit(parsed.sourceId(), parsed.packageName(), parsed.status(),
                parsed.declarations(), parsed.invocations(), parsed.annotations(), parsed.comments(),
                runtimeDiagnostics(file, unit, unitId, buildEvidence), parsed.nativeCandidateCounts(),
                parsed.normalizationDrops(), parsed.lexicalFacts(), parsed.javaStaticSemantics());
        return new FixtureDefinition(runtimeUnit, normalized.resolutions());
    }

    private List<DiagnosticRecord> runtimeDiagnostics(LoadedFixtureFile file, LoadedFixtureBuildUnit unit,
                                                      String unitId,
                                                      ControlledBuildVariantRunner.TechnicalBuildResult buildEvidence) {
        var diagnostics = new ArrayList<DiagnosticRecord>(file.frontendDefinition().parsedUnit().diagnostics());
        diagnostics.addAll(technicalDiagnostics(unit, unitId, buildEvidence));
        return List.copyOf(diagnostics);
    }

    /**
     * Build-model evidence belongs to the shared harness, not to a candidate parser. Inject it at
     * the neutral callback boundary so real providers and the controlled fixture provider traverse
     * the same Analyzer/validator path without asking candidate code to reconstruct build failures.
     */
    private ParserFrontendProvider withTechnicalDiagnostics(
            ParserFrontendProvider delegate, Map<String, List<DiagnosticRecord>> diagnosticsByUnit) {
        return new ParserFrontendProvider() {
            @Override public FrontendDescriptor descriptor() { return delegate.descriptor(); }

            @Override public ParserFrontendSession open(FrontendRunContext context) {
                ParserFrontendSession session = delegate.open(context);
                return new ParserFrontendSession() {
                    @Override public FrontendDescriptor descriptor() { return session.descriptor(); }

                    @Override public <T> T withParsedUnit(
                            ParseRequest request, org.mono2micro.parser.frontend.ParsedUnitAction<T> action) {
                        return session.withParsedUnit(request, (unit, resolver) -> {
                            Map<String, DiagnosticRecord> merged = new LinkedHashMap<>();
                            unit.diagnostics().forEach(value -> merged.put(value.diagnosticId(), value));
                            diagnosticsByUnit.getOrDefault(request.buildUnit().id(), List.of())
                                    .forEach(value -> merged.putIfAbsent(value.diagnosticId(), value));
                            ParsedUnit withDiagnostics = new ParsedUnit(unit.sourceId(), unit.packageName(),
                                    unit.status(), unit.declarations(), unit.invocations(), unit.annotations(),
                                    unit.comments(), List.copyOf(merged.values()), unit.nativeCandidateCounts(),
                                    unit.normalizationDrops(), unit.lexicalFacts(), unit.javaStaticSemantics(),
                                    unit.independentOccurrenceCensus(), unit.localReferenceDeclarationTokens());
                            return action.apply(withDiagnostics, resolver);
                        });
                    }

                    @Override public void close() { session.close(); }
                };
            }
        };
    }

    private List<DiagnosticRecord> technicalDiagnostics(LoadedFixtureBuildUnit unit, String unitId,
                                                        ControlledBuildVariantRunner.TechnicalBuildResult buildEvidence) {
        var diagnostics = new ArrayList<DiagnosticRecord>();
        boolean executionFailed = buildEvidence != null && buildEvidence.buildExecutionAttempted()
                && !buildEvidence.buildExecutionSucceeded();
        if (executionFailed) diagnostics.add(DiagnosticFactory.create(
                DiagnosticCode.BUILD_EXECUTION_FAILED, DiagnosticSeverity.ERROR, DiagnosticStage.BUILD_EXECUTION,
                null, Map.of("build_unit_id", unitId, "failure_locus", "COMPILER_CONFIGURATION_NOT_SOURCE"),
                List.of(unitId), DiagnosticDisposition.MODE_DOWNGRADED));
        else if (unit.completeness() != Completeness.COMPLETE) diagnostics.add(DiagnosticFactory.create(
                DiagnosticCode.BUILD_MODEL_INCOMPLETE, DiagnosticSeverity.ERROR, DiagnosticStage.BUILD_MODEL,
                null, Map.of("completeness_status", unit.completeness().name(), "build_unit_id", unitId), List.of(),
                DiagnosticDisposition.MODE_DOWNGRADED));
        return List.copyOf(diagnostics);
    }

    private BuildUnit buildUnit(JsonNode manifest, LoadedFixtureBuildUnit unit, String unitId,
                                List<SourceRoot> roots, List<String> diagnosticIds) {
        JsonNode technical = manifest.path("technical_environment");
        String jdkDescriptor = requiredText(technical.path("jdk_descriptor"),
                "technical_environment.jdk_descriptor");
        var environment = new ResolutionEnvironment(jdkDescriptor, sealedExternalOrigins(unit),
                List.of(), Map.of(), unit.completeness());
        return new BuildUnit(unitId, unit.path(), unit.buildSystem(), manifest.path("language_level").asInt(),
                roots, environment, unit.dependencyEdges(), diagnosticIds);
    }

    /**
     * The exact content-addressed external origins this build unit's own controlled inputs declare.
     *
     * <p>Module visibility is answered from a module's own sealed classpath, and an empty classpath
     * is legal but admits only the frozen platform authority rather than acting as a wildcard. A
     * fixture that declares an attributed artifact origin must therefore seal that origin on the
     * module that declares it, exactly as a real build unit does; otherwise its own external
     * evidence is unattributable to any classpath and whole-package referential integrity rejects
     * it. Nothing is invented here: only origins the fixture itself already states are sealed, the
     * platform authority is never added, and a run-local source-binding token is never a classpath
     * claim.
     */
    private List<String> sealedExternalOrigins(LoadedFixtureBuildUnit unit) {
        Set<String> origins = new java.util.TreeSet<>();
        for (LoadedFixtureFile file : unit.files())
            for (ResolutionResult<SymbolReference> resolution
                    : file.frontendDefinition().resolutions().values()) {
                collectExternalOrigins(resolution.target(), origins);
                resolution.candidates().forEach(value -> collectExternalOrigins(value, origins));
                collectExternalOrigins(resolution.declaringTypeReference(), origins);
                collectExternalOrigins(resolution.receiverTypeReference(), origins);
            }
        return List.copyOf(origins);
    }

    private void collectExternalOrigins(SymbolReference reference, Set<String> origins) {
        switch (reference) {
            case null -> { }
            case SymbolReference.External external -> {
                String origin = external.origin();
                if (ExternalOrigin.isPublishable(origin) && !"java.base".equals(origin))
                    origins.add(origin);
            }
            case SymbolReference.Candidates candidates ->
                    candidates.values().forEach(value -> collectExternalOrigins(value, origins));
            default -> { }
        }
    }

    private AnalysisRequest analysisRequest(JsonNode manifest, JsonNode variant,
                                            RepositorySnapshotRecord snapshot, ScopeManifest scopeManifest,
                                            List<String> runSourceHashes, FrontendDescriptor descriptor) {
        List<RequirementId> active = requirementIds(manifest.path("active_requirements"));
        List<RequirementId> baseline = active.stream().filter(RequirementCatalog.BASELINE_P0::contains).toList();
        List<RequirementId> profiles = active.stream()
                .filter(value -> !RequirementCatalog.BASELINE_P0.contains(value)).toList();
        AnalysisMode requested = AnalysisMode.valueOf(variant.path("requested_mode")
                .asText(requiredText(manifest.path("requested_mode"), "requested_mode")));
        String schemaVersion = variant.path("schema_version").asText("2.1");
        String resolutionProfile = variant.path("resolution_profile").asText("DECLARED_TARGETS");
        List<String> activeProfiles = variant.has("active_profiles")
                ? strings(variant.path("active_profiles")) : strings(manifest.path("active_profiles"));
        var scientific = new ScientificConfiguration(schemaVersion, "m2m-id-v1", scopeManifest.checksum(),
                requested, resolutionProfile, "UTF-8", baseline, profiles, List.of(), activeProfiles);
        JsonNode technical = manifest.path("technical_environment");
        String frontendArtifact = requiredText(technical.path("frontend_artifact"),
                "technical_environment.frontend_artifact");
        var semanticEnvironment = new SemanticEnvironmentManifest(
                requiredText(technical.path("jdk_distribution"), "technical_environment.jdk_distribution"),
                requiredText(technical.path("jdk_version"), "technical_environment.jdk_version"),
                requiredText(technical.path("build_tool_version"), "technical_environment.build_tool_version"),
                List.of(), List.of(), runSourceHashes, List.of(), List.of(frontendArtifact));
        return new AnalysisRequest(snapshot.id(), scientific, descriptor.implementationConfiguration(),
                semanticEnvironment);
    }

    /** File identity of the fixture's declared primary source, derived from controlled inputs only. */
    public String expectedFileId(LoadedSyntheticFixture fixture) {
        return fixture.source().fileId();
    }

    private List<RequirementId> requirementIds(JsonNode values) {
        List<RequirementId> result = new ArrayList<>();
        for (JsonNode value : values) result.add(RequirementId.of(value.asText()));
        if (result.isEmpty()) throw new IllegalArgumentException("active_requirements must not be empty");
        if (!RequirementCatalog.ALL.containsAll(result)) throw new IllegalArgumentException("Unknown active requirement");
        return result.stream().distinct().sorted().toList();
    }

    private List<String> strings(JsonNode values) {
        List<String> result = new ArrayList<>();
        if (values.isArray()) for (JsonNode value : values) {
            if (value.asText().isBlank()) throw new IllegalArgumentException("Blank manifest list value");
            result.add(value.asText());
        }
        return result.stream().distinct().sorted().toList();
    }

    private String requiredText(JsonNode value, String label) {
        String text = value.asText();
        if (text.isBlank()) throw new IllegalArgumentException(label + " is required");
        return text;
    }

    /** Everything one file execution needs, so the per-file routine has no hidden state. */
    private record FileExecutionPlan(LoadedFixtureTopology topology, JsonNode manifest,
                                     RepositorySnapshotRecord snapshot, ScopeManifest scopeManifest,
                                     LoadedFixtureBuildUnit unit, String unitId, List<SourceRoot> sourceRoots,
                                     SourceRoot sourceRoot, LoadedFixtureFile file, SourceOrigin rootOrigin,
                                     List<String> runSourceHashes,
                                     ControlledBuildVariantRunner.TechnicalBuildResult buildEvidence) { }
}
