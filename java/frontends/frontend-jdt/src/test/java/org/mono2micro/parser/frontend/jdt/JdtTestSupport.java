package org.mono2micro.parser.frontend.jdt;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.mono2micro.parser.contract.AnalysisMode;
import org.mono2micro.parser.contract.AnalysisRequest;
import org.mono2micro.parser.contract.RequirementCatalog;
import org.mono2micro.parser.contract.RequirementId;
import org.mono2micro.parser.contract.ScientificConfiguration;
import org.mono2micro.parser.contract.SemanticEnvironmentManifest;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.frontend.DeclarationKind;
import org.mono2micro.parser.frontend.FrontendRunContext;
import org.mono2micro.parser.frontend.ParseRequest;
import org.mono2micro.parser.frontend.ParsedUnit;
import org.mono2micro.parser.frontend.ParserFrontendSession;
import org.mono2micro.parser.frontend.ResolutionQuery;
import org.mono2micro.parser.project.BuildUnit;
import org.mono2micro.parser.project.Completeness;
import org.mono2micro.parser.project.ProjectModel;
import org.mono2micro.parser.project.ResolutionEnvironment;
import org.mono2micro.parser.project.SourceRoot;
import org.mono2micro.parser.repository.BuildSystem;
import org.mono2micro.parser.scope.ScopeInclusion;
import org.mono2micro.parser.scope.SourceOrigin;
import org.mono2micro.parser.scope.SourceRole;
import org.mono2micro.parser.source.SourceDocument;

final class JdtTestSupport {
    private JdtTestSupport() { }

    static BuildUnit build(String id, String path, List<String> rootPaths, List<String> dependencyEdges) {
        return build(id, path, rootPaths, dependencyEdges, Map.of());
    }

    static BuildUnit build(String id, String path, List<String> rootPaths, List<String> dependencyEdges,
                           Map<String, String> compilerOptions) {
        List<SourceRoot> roots = new ArrayList<>();
        for (int index = 0; index < rootPaths.size(); index++) {
            roots.add(new SourceRoot("root:" + id + ":" + index, rootPaths.get(index), SourceRole.PRODUCTION,
                    SourceOrigin.DECLARED_BUILD, ScopeInclusion.INCLUDED));
        }
        var environment = new ResolutionEnvironment("running-jdk-21", List.of(), List.of(), compilerOptions,
                Completeness.COMPLETE);
        return new BuildUnit(id, path, BuildSystem.MANUAL, 21, roots, environment,
                dependencyEdges, List.of());
    }

    static ParseRequest source(BuildUnit build, String fileId, String text) {
        SourceDocument source = SourceDocument.decode(fileId, text.getBytes(StandardCharsets.UTF_8), "UTF-8");
        return new ParseRequest(build, source);
    }

    static FrontendRunContext context(JdtFrontendProvider provider, List<BuildUnit> builds,
                                      List<ParseRequest> sources, Set<String> projectEdges,
                                      String resolutionProfile, List<RequirementId> profileRequirements) {
        return context(provider, builds, sources, projectEdges, resolutionProfile,
                profileRequirements, Map.of(), Map.of());
    }

    static FrontendRunContext context(JdtFrontendProvider provider, List<BuildUnit> builds,
                                      List<ParseRequest> sources, Set<String> projectEdges,
                                      String resolutionProfile, List<RequirementId> profileRequirements,
                                      Map<String, String> sourceModuleOwnership,
                                      Map<String, List<String>> moduleDependencies) {
        return context(provider, builds, sources, projectEdges, resolutionProfile,
                profileRequirements, sourceModuleOwnership, moduleDependencies, Map.of());
    }

    static FrontendRunContext context(JdtFrontendProvider provider, List<BuildUnit> builds,
                                      List<ParseRequest> sources, Set<String> projectEdges,
                                      String resolutionProfile, List<RequirementId> profileRequirements,
                                      Map<String, String> sourceModuleOwnership,
                                      Map<String, List<String>> moduleDependencies,
                                      Map<String, List<String>> moduleClasspaths) {
        return context(provider, builds, sources, projectEdges, resolutionProfile, profileRequirements,
                sourceModuleOwnership, moduleDependencies, moduleClasspaths, Map.of(), Map.of());
    }

    static FrontendRunContext context(JdtFrontendProvider provider, List<BuildUnit> builds,
                                      List<ParseRequest> sources, Set<String> projectEdges,
                                      String resolutionProfile, List<RequirementId> profileRequirements,
                                      Map<String, String> sourceModuleOwnership,
                                      Map<String, List<String>> moduleDependencies,
                                      Map<String, List<String>> moduleClasspaths,
                                      Map<String, Integer> moduleLanguageLevels,
                                      Map<String, String> binaryOrigins) {
        var scientific = new ScientificConfiguration("2.1", "m2m-id-v1", "0".repeat(64),
                AnalysisMode.FULL, resolutionProfile, "UTF-8",
                RequirementCatalog.BASELINE_P0.stream().sorted().toList(), profileRequirements,
                List.of(), profileRequirements.isEmpty() ? List.of() : List.of("P1"));
        var descriptor = provider.descriptor();
        var semantic = new SemanticEnvironmentManifest("running-jdk", "21", "Maven 3.9.12",
                List.of(), List.of(), sources.stream().map(value -> value.source().contentHash()).toList(),
                List.of(), descriptor.implementationConfiguration().frontendArtifacts());
        var request = new AnalysisRequest("snapshot:" + "0".repeat(64), scientific,
                descriptor.implementationConfiguration(), semantic);
        return new FrontendRunContext(new ProjectModel(builds, projectEdges), sources, request,
                Map.of("parallelism", "1", "process_isolation", "test-session"),
                org.mono2micro.parser.frontend.NativeEvidenceSink.discarding(),
                sourceModuleOwnership, moduleDependencies, moduleClasspaths,
                moduleLanguageLevels, binaryOrigins);
    }

    static Observation parse(ParserFrontendSession session, ParseRequest request) {
        return session.withParsedUnit(request, (unit, resolver) -> {
            Map<Long, ResolutionResult<SymbolReference>> resolutions = new LinkedHashMap<>();
            unit.invocations().forEach(value -> resolutions.put(value.token(),
                    resolver.resolve(new ResolutionQuery(value.token(), "DECLARED_TARGET"))));
            unit.declarations().stream().filter(value -> value.kind() == DeclarationKind.FIELD)
                    .forEach(value -> resolutions.put(value.token(),
                            resolver.resolve(new ResolutionQuery(value.token(), "DECLARED_TYPE"))));
            unit.annotations().forEach(value -> {
                resolutions.put(value.token(), resolver.resolve(
                        new ResolutionQuery(value.token(), "ANNOTATION_TYPE")));
                value.memberValues().forEach(member -> resolutions.put(member.resolutionToken(),
                        resolver.resolve(new ResolutionQuery(member.resolutionToken(), "ANNOTATION_VALUE"))));
            });
            return new Observation(unit, Map.copyOf(resolutions));
        });
    }

    record Observation(ParsedUnit unit, Map<Long, ResolutionResult<SymbolReference>> resolutions) { }
}
