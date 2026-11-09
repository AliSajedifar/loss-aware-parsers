package org.mono2micro.parser.cli;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.mono2micro.parser.contract.AnalysisMode;
import org.mono2micro.parser.contract.AnalysisRequest;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.contract.RequirementCatalog;
import org.mono2micro.parser.contract.ScientificConfiguration;
import org.mono2micro.parser.contract.SemanticEnvironmentManifest;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.frontend.DeclarationCandidate;
import org.mono2micro.parser.frontend.DeclarationKind;
import org.mono2micro.parser.frontend.InvocationCandidate;
import org.mono2micro.parser.frontend.InvocationKind;
import org.mono2micro.parser.frontend.FrontendRunContext;
import org.mono2micro.parser.frontend.ParseRequest;
import org.mono2micro.parser.frontend.ParseStatus;
import org.mono2micro.parser.frontend.ParsedUnit;
import org.mono2micro.parser.frontend.fixture.FixtureDefinition;
import org.mono2micro.parser.frontend.fixture.FixtureFrontendProvider;
import org.mono2micro.parser.identity.IdentityKeyBuilders;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.orchestration.AnalysisInput;
import org.mono2micro.parser.orchestration.AnalysisResult;
import org.mono2micro.parser.orchestration.Analyzer;
import org.mono2micro.parser.project.BuildUnit;
import org.mono2micro.parser.project.Completeness;
import org.mono2micro.parser.project.ProjectModel;
import org.mono2micro.parser.project.ResolutionEnvironment;
import org.mono2micro.parser.project.SourceRoot;
import org.mono2micro.parser.representation.RepositorySnapshotRecord;
import org.mono2micro.parser.repository.BuildSystem;
import org.mono2micro.parser.serialization.BundleSerializer;
import org.mono2micro.parser.source.SourceDocument;
import org.mono2micro.parser.scope.ScopeInclusion;
import org.mono2micro.parser.scope.ScopeManifest;
import org.mono2micro.parser.scope.SourceOrigin;
import org.mono2micro.parser.scope.SourceRole;
import org.mono2micro.parser.scope.ScopeResolver;
import org.mono2micro.parser.scope.ScopeRule;

public final class ParserCli {
    private ParserCli() { }

    public static void main(String[] args) throws Exception {
        String command = args.length == 0 ? "demo" : args[0];
        switch (command) {
            case "--help", "-h", "help" -> System.out.println(usage());
            case "demo", "analyze" -> {
                if (args.length > 2 || (args.length == 2 && args[1].startsWith("--"))) usageAndExit();
                if ("analyze".equals(command)) System.err.println(
                        "analyze is a compatibility alias for the fixed fixture demo. "
                        + "For real projects use scripts/prepare_analysis.py and scripts/run_validated_analysis.py.");
                demo(args.length > 1 ? Path.of(args[1]) : null);
            }
            case "validate" -> {
                if (args.length != 2) usageAndExit();
                new BundleSerializer().readValidated(Files.readAllBytes(Path.of(args[1])));
                System.out.println("VALID");
            }
            default -> usageAndExit();
        }
    }

    private static void demo(Path output) throws Exception {
        String sourceText = "class A { void run() { missing(); } }\n";
        IdentityService bootstrapIds = new IdentityService();
        String submodulesHash = Hashing.sha256Hex("none");
        String contentManifestHash = Hashing.sha256Hex("demo-source-manifest");
        var snapshotKey = IdentityKeyBuilders.snapshot("demo-repository", "demo-revision",
                submodulesHash, contentManifestHash);
        String snapshotId = bootstrapIds.register(snapshotKey, "fixture-snapshot").value();
        var unitKey = IdentityKeyBuilders.buildUnit(snapshotId, "MANUAL", ".");
        String unitId = bootstrapIds.register(unitKey, "fixture-unit").value();
        var rootKey = IdentityKeyBuilders.sourceRoot(unitId, "src/main/java", "PRODUCTION", "MANIFEST");
        String rootId = bootstrapIds.register(rootKey, "fixture-root").value();
        var fileKey = IdentityKeyBuilders.sourceFile(rootId, "src/main/java/A.java");
        String fileId = bootstrapIds.register(fileKey, "fixture-file").value();
        SourceDocument source = SourceDocument.decode(fileId, sourceText.getBytes(StandardCharsets.UTF_8), "UTF-8");
        var typeSpan = source.coordinates().spanFromUtf16(fileId, 0, sourceText.length());
        var methodSpan = source.coordinates().spanFromUtf16(fileId, 10, 36);
        var invocationSpan = source.coordinates().spanFromUtf16(fileId, 23, 32);
        var unit = new ParsedUnit(fileId, ParseStatus.PARSED_FULL, List.of(
                new DeclarationCandidate(1, DeclarationKind.CLASS, "A", null, List.of(), 0, false, typeSpan, "SOURCE"),
                new DeclarationCandidate(2, DeclarationKind.METHOD, "run", 1L, List.of(), 0, false, methodSpan, "SOURCE"),
                new DeclarationCandidate(4, DeclarationKind.CONSTRUCTOR, "A", 1L, List.of(), 0, false,
                        null, "LANGUAGE_IMPLICIT", "NOT_APPLICABLE", true)),
                List.of(new InvocationCandidate(3, InvocationKind.METHOD_CALL, 2, "missing()", invocationSpan)),
                List.of(), Map.of("declaration", 3L, "invocation", 1L, "annotation", 0L, "comment", 0L));
        var provider = new FixtureFrontendProvider(new FixtureDefinition(unit,
                Map.of(3L, ResolutionResult.unresolved("missing()", "NO_DECLARATION"))));
        var environment = new ResolutionEnvironment("fixture-jdk-21", List.of(), List.of(), Map.of(), Completeness.COMPLETE);
        var buildUnit = new BuildUnit(unitId, ".", BuildSystem.MANUAL, 21,
                List.of(new SourceRoot(rootId, "src/main/java", SourceRole.PRODUCTION, SourceOrigin.MANIFEST,
                        ScopeInclusion.INCLUDED)), environment);
        var scopeManifest = new ScopeManifest("1.0", List.of(new ScopeRule("src/main/java",
                ScopeInclusion.INCLUDED, SourceRole.PRODUCTION, "CONTROLLED_DEMO_INPUT")));
        var scopeDecision = new ScopeResolver().resolve("src/main/java/A.java", scopeManifest, SourceOrigin.MANIFEST);
        var scientific = new ScientificConfiguration("2.1", "m2m-id-v1", scopeManifest.checksum(), AnalysisMode.FULL,
                "DECLARED_TARGETS", "UTF-8", RequirementCatalog.BASELINE_P0.stream().sorted().toList(), List.of(), List.of());
        var implementation = provider.descriptor().implementationConfiguration();
        var semanticEnvironment = new SemanticEnvironmentManifest("fixture-jdk", "21", "Maven 3.9.12", List.of(), List.of(),
                List.of(source.contentHash()), List.of(), provider.descriptor().artifacts().stream()
                .map(org.mono2micro.parser.frontend.FrontendArtifact::configurationValue).toList());
        var request = new AnalysisRequest(snapshotId, scientific, implementation, semanticEnvironment);
        var snapshot = new RepositorySnapshotRecord(snapshotId, snapshotKey.canonicalString(),
                "demo-repository", "demo-revision", submodulesHash, contentManifestHash,
                List.of("JPR-SCOPE-001", "JPR-BUILD-001", "JPR-DET-001"));
        AnalysisResult result;
        var runContext = new FrontendRunContext(new ProjectModel(List.of(buildUnit), java.util.Set.of()),
                List.of(new ParseRequest(buildUnit, source)), request, Map.of("parallelism", "1"));
        try (var session = provider.open(runContext)) {
            result = new Analyzer().analyze(new AnalysisInput(request, snapshot, scopeManifest,
                    scopeDecision, buildUnit, source, "src/main/java/A.java", fileKey.canonicalString(), session));
        }
        if (result instanceof AnalysisResult.Failed failed) throw new IllegalStateException(failed.causeCode() + ": " + failed.message());
        var completed = (AnalysisResult.Completed) result;
        if (output == null) System.out.write(completed.serialized().bytes());
        else Files.write(output, completed.serialized().bytes());
        System.err.println("result_hash=" + completed.serialized().resultHash());
    }

    private static void usageAndExit() {
        throw new IllegalArgumentException(usage());
    }

    private static String usage() {
        return "Usage: parser-cli [demo [output.json]|analyze [output.json]|validate <bundle.json>|--help]\n"
                + "demo and analyze run a fixed fixture, not a user project. No arguments also runs demo.\n"
                + "For real projects: scripts/prepare_analysis.py, then scripts/run_validated_analysis.py.\n"
                + "validate reads one native bundle; scripts/validate_analysis.py also checks a native package.";
    }
}
