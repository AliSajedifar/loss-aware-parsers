package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.frontend.jdt.JdtFrontendProvider;
import org.mono2micro.parser.intake.IntakeArtifactWriter;
import org.mono2micro.parser.intake.IntakeEnvironmentControls;
import org.mono2micro.parser.intake.PilotAuthorityValidator;
import org.mono2micro.parser.intake.PinnedMavenExecution;
import org.mono2micro.parser.intake.RealProjectIntake;
import org.mono2micro.parser.intake.RepositoryIntakeRequest;
import org.mono2micro.parser.intake.SourceRootSpec;
import org.mono2micro.parser.intake.SourceScope;
import org.mono2micro.parser.scope.ScopeInclusion;
import org.mono2micro.parser.scope.ScopeManifest;
import org.mono2micro.parser.scope.ScopeRule;
import org.mono2micro.parser.scope.SourceRole;

/** Thin engineering preparation adapter; all identities and seals use existing native writers. */
public final class PrepareRealProjectAnalysis {
    private static final ObjectMapper JSON = new ObjectMapper();

    private PrepareRealProjectAnalysis() { }

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && "--help".equals(args[0])) {
            System.out.println("Use python scripts/prepare_analysis.py --help. "
                    + "This adapter prepares one clean Maven Git snapshot; it does not analyze it.");
            return;
        }
        // Python handles user-facing option parsing; these arguments are deliberately positional.
        if (args.length != 15) throw new IllegalArgumentException(
                "Expected repository key commit subject-java maven distribution repository-cache "
                + "preparation output offline heap timeout provenance roots-json exclusions-json");
        Path checkout = absolute(args[0]);
        Path subjectJava = absolute(args[3]);
        Path maven = absolute(args[4]);
        Path distribution = absolute(args[5]);
        Path cache = absolute(args[6]);
        Path preparation = absolute(args[7]);
        Path output = absolute(args[8]);
        if (preparation.startsWith(checkout) || output.startsWith(checkout)
                || preparation.startsWith(output) || output.startsWith(preparation))
            throw new IllegalArgumentException("Preparation and output must be separate and outside the subject checkout");
        if (Files.exists(preparation) || Files.exists(output))
            throw new IllegalArgumentException("Preparation and output must both be new paths");
        if (output.getParent() == null || !Files.isDirectory(output.getParent()))
            throw new IllegalArgumentException("Output parent must already exist");
        long heap = Long.parseLong(args[10]);
        long timeout = Long.parseLong(args[11]);
        if (heap <= 0 || timeout <= 0) throw new IllegalArgumentException("Heap and timeout must be positive");
        if (!List.of("true", "false").contains(args[9]))
            throw new IllegalArgumentException("offline must be true or false");
        var observed = AuthorityRuntimeVerifier.RuntimeObservation.current();
        if (!Files.isRegularFile(observed.analyzerExecutable())
                || observed.runtimeArtifacts().stream().anyMatch(p -> !Files.isRegularFile(p)))
            throw new IllegalArgumentException("Build package first; a file-only production JAR classpath is required");
        var descriptor = new JdtFrontendProvider().descriptor();
        List<SourceRootSpec> included = new ArrayList<>();
        List<ScopeRule> rules = new ArrayList<>();
        for (var root : JSON.readTree(args[13])) {
            var role = SourceRole.valueOf(root.path("role").asText());
            String path = root.path("path").asText();
            included.add(new SourceRootSpec(path, role));
            rules.add(new ScopeRule(path, ScopeInclusion.INCLUDED, role, "USER_INCLUDED_ROOT"));
        }
        List<String> excluded = new ArrayList<>();
        for (var root : JSON.readTree(args[14])) {
            String path = root.path("path").asText();
            excluded.add(path);
            rules.add(new ScopeRule(path, ScopeInclusion.EXCLUDED,
                    SourceRole.valueOf(root.path("role").asText()), "USER_EXCLUDED_ROOT"));
        }
        ScopeManifest scope = new ScopeManifest("user-maven-scope-v1", rules);
        Files.createDirectories(preparation);
        Path userHome = Files.createDirectory(preparation.resolve("maven-home"));
        Path settings = preparation.resolve("settings.xml");
        Files.writeString(settings, "<settings xmlns=\"http://maven.apache.org/SETTINGS/1.2.0\"/>\n",
                StandardOpenOption.CREATE_NEW);
        var direct = new PinnedMavenExecution(maven, hash(maven), distribution, hash(distribution),
                settings, hash(settings), settings, hash(settings),
                PinnedMavenExecution.DistributionProvenance.valueOf(args[12]));
        var request = new RepositoryIntakeRequest(checkout, args[1], args[2], "pom.xml",
                new SourceScope(included, excluded, "UTF-8"),
                new IntakeEnvironmentControls(subjectJava, cache, userHome, "en-US", "UTC", "UTF-8",
                        timeout, Boolean.parseBoolean(args[9]), direct));
        var execution = new RealProjectIntake().inspect(request, preparation.resolve("metadata-work"));
        var intake = execution.result();
        var model = intake.mavenProject();
        if (!descriptor.supportedJavaVersions().contains(model.languageLevel()))
            throw new IllegalArgumentException("Source level is not declared supported: " + model.languageLevel());
        Path evidence = preparation.resolve("intake");
        new IntakeArtifactWriter().write(evidence, request, execution);
        Path schema = preparation.resolve("bundle.schema.json");
        Files.write(schema, observed.schemaBytes(), StandardOpenOption.CREATE_NEW);
        Path jdt = preparation.resolve("jdt-artifacts.json");
        write(jdt, descriptor.artifacts());

        ObjectNode runtime = JSON.createObjectNode();
        runtime.put("main_class", RealProjectAnalyzer.class.getName());
        runtime.put("public_argument_policy", AuthorityRuntimeVerifier.PUBLIC_ARGUMENT_POLICY);
        runtime.put("jar_path", observed.analyzerExecutable().toString());
        runtime.put("jar_bytes", Files.size(observed.analyzerExecutable()));
        runtime.put("jar_sha256", hash(observed.analyzerExecutable()));
        var artifacts = runtime.putArray("artifacts");
        List<String> rows = new ArrayList<>();
        for (Path library : observed.runtimeArtifacts().stream().sorted().toList()) {
            String name = library.getFileName().toString();
            long bytes = Files.size(library);
            String digest = hash(library);
            artifacts.addObject().put("name", name).put("bytes", bytes).put("sha256", digest);
            rows.add(name + "\t" + bytes + "\t" + digest);
        }
        String runtimeHash = Hashing.sha256Hex(String.join("\n", rows.stream().sorted().toList()));
        runtime.put("manifest_classpath_entry_count", artifacts.size());
        runtime.put("classpath_manifest_sha256", runtimeHash);
        Path runtimeFile = preparation.resolve("generic-analyzer-runtime.json");
        write(runtimeFile, runtime);

        ObjectNode authority = JSON.createObjectNode();
        authority.put("authority_version", "user-maven-authority-v1");
        authority.put("authority_id", "user-maven:" + intake.repositorySnapshot().snapshotId());
        authority.put("authority_classification", "ENGINEERING_ONLY_NOT_SCIENTIFIC");
        authority.put("authority_purpose", "User-selected source analysis with current packaged runtime");
        authority.put("status", "SEALED_EXECUTABLE");
        authority.putObject("execution_gate").put("decision", "ALLOW").putArray("blockers");
        var subject = authority.putObject("subject_repository");
        subject.put("name", args[1]).put("repository_key", args[1]).put("canonical_identity", args[1]);
        subject.put("commit", intake.repositorySnapshot().commit()).put("git_tree", intake.repositorySnapshot().gitTree());
        subject.putObject("content_manifest").put("file", evidence.resolve("subject-content-manifest.json").toString())
                .put("semantic_hash", intake.repositorySnapshot().contentManifestHash())
                .put("snapshot_id", intake.repositorySnapshot().snapshotId());
        var project = authority.putObject("project_intake");
        project.putObject("build_model").put("kind", "MAVEN").put("evidence", "pom.xml");
        var roots = project.putObject("source_roots");
        var admitted = roots.putArray("included");
        var omitted = roots.putArray("excluded");
        for (var rule : rules) {
            (rule.inclusion() == ScopeInclusion.INCLUDED ? admitted : omitted).addObject()
                    .put("path", rule.pathPrefix()).put("role", rule.role().name()).put("reason", rule.reason());
        }
        project.putObject("source_scope").put("version", scope.version()).put("checksum", scope.checksum());
        project.putObject("source_inventory").put("file", evidence.resolve("source-inventory.json").toString())
                .put("semantic_hash", intake.sourceInventory().manifestHash()).put("included_file_count", intake.sources().size());
        project.putObject("dependency_discovery")
                .put("effective_pom_file", evidence.resolve("effective-pom.xml").toString())
                .put("dependency_tree_file", evidence.resolve("dependency-tree.txt").toString())
                .put("classpath_manifest_file", evidence.resolve("compile-classpath.json").toString())
                .put("classpath_semantic_hash", model.classpathManifestHash()).put("maven_model_hash", model.mavenModelHash())
                .put("resolution_artifact_manifest_hash", model.resolutionArtifactManifestHash())
                .put("compile_classpath_artifact_count", model.compileClasspath().size())
                .put("resolution_pom_and_jar_count", model.resolutionArtifacts().size());
        project.putObject("build_unit").put("language_level", model.languageLevel());
        var environment = authority.putObject("environment");
        environment.putObject("analyzer_runtime").put("distribution", System.getProperty("java.vendor"))
                .put("java_version", observed.jvmVersion()).put("java_home", observed.jvmHome().toString())
                .put("release_file_sha256", hash(observed.jvmReleaseFile()))
                .put("java_executable_sha256", hash(observed.jvmExecutable()));
        environment.putObject("subject_build_runtime").put("java_home", subjectJava.toString());
        environment.put("locale", "en-US").put("timezone", "UTC").put("filesystem_encoding", "UTF-8");
        environment.putObject("controlled_paths").put("checkout_root", checkout.toString())
                .put("isolated_maven_repository", cache.toString()).put("isolated_maven_user_home", userHome.toString())
                .put("run_root", output.toString());
        environment.put("environment_evidence_file", evidence.resolve("environment.json").toString());
        environment.putObject("direct_maven").put("executable", maven.toString()).put("executable_sha256", direct.executableSha256())
                .put("distribution_archive", distribution.toString()).put("distribution_sha256", direct.distributionSha256())
                .put("user_settings", settings.toString()).put("user_settings_sha256", hash(settings))
                .put("global_settings", settings.toString()).put("global_settings_sha256", hash(settings))
                .put("distribution_provenance", direct.distributionProvenance().name());
        authority.putObject("jdt_adapter").put("provider_id", descriptor.providerId())
                .put("frontend_version", descriptor.frontendVersion()).put("descriptor_hash", descriptor.descriptorHash())
                .put("checksum_bound_artifact_count", descriptor.artifacts().size())
                .put("artifact_manifest_file", jdt.toString()).put("artifact_manifest_file_sha256", hash(jdt));
        authority.putObject("generic_analyzer").put("main_class", RealProjectAnalyzer.class.getName())
                .put("public_argument_policy", AuthorityRuntimeVerifier.PUBLIC_ARGUMENT_POLICY)
                .put("executable", observed.analyzerExecutable().toString()).put("executable_sha256", hash(observed.analyzerExecutable()))
                .put("runtime_classpath_artifact_count", artifacts.size()).put("runtime_classpath_manifest_hash", runtimeHash)
                .put("runtime_manifest_file", runtimeFile.toString()).put("runtime_manifest_file_sha256", hash(runtimeFile))
                .put("readiness", "READY");
        var controls = authority.putObject("execution_controls");
        controls.put("requested_analysis_mode", "FULL").put("resolution_profile", "DECLARED_TARGETS")
                .put("repetitions", 2).put("process_isolation", "FRESH_PROCESS_PER_REPETITION")
                .put("parallelism", "SERIAL_SINGLE_THREAD").put("timeout_millis_per_repetition", timeout)
                .put("maximum_heap_bytes", heap).put("native_evidence_sidecar", true).put("preserve_failed_staging", true);
        for (String key : List.of("analysis_network_access", "application_startup", "test_execution",
                "build_execution_during_analysis", "mutation_of_subject_checkout", "raw_native_evidence_in_canonical_bundle"))
            controls.put(key, false);
        authority.putObject("output").put("root", output.toString()).put("create_once", true).put("overwrite_allowed", false);
        authority.putObject("validation").put("schema_version", "2.1").put("schema_file", schema.toString())
                .put("schema_sha256", hash(schema));
        String payload = new PilotAuthorityValidator().payloadHash(authority);
        authority.putObject("authority_seal").put("algorithm", "SHA-256")
                .put("canonicalization", "recursively key-sorted canonical JSON with authority_seal removed")
                .put("payload_sha256", payload);
        Path authorityFile = preparation.resolve("subject-authority.json");
        write(authorityFile, authority);
        var verification = new AuthorityRuntimeVerifier().verify(SubjectAuthority.load(authorityFile));
        new AuthorityRuntimeVerifier().writeNew(preparation.resolve("runtime-verification.json"), verification);
        if (!verification.passed()) throw new IllegalStateException("Prepared runtime failed: " + verification.failureSummary());
        System.out.println("PREPARED " + authorityFile);
    }

    private static Path absolute(String value) { return Path.of(value).toAbsolutePath().normalize(); }
    private static String hash(Path value) throws Exception { return Hashing.sha256HexOfFile(value); }
    private static void write(Path path, Object value) throws Exception {
        Files.write(path, JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(value), StandardOpenOption.CREATE_NEW);
    }
}
