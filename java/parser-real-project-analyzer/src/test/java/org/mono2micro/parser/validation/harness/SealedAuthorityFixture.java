package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.intake.PilotAuthorityValidator;

/** Builds neutral sealed authorities for tests. It contains no subject identity or expected result. */
final class SealedAuthorityFixture {
    private final Path temporary;
    private Path analyzerJar;
    private Path dependencyJar;
    private Path schemaFile;
    private Path analyzerJava;
    private byte[] workerClassBytes;
    private String jdtDescriptorHash;

    SealedAuthorityFixture(Path temporary) {
        this.temporary = temporary;
    }

    static final String CHECKPOINTS = """
            checkpoints:
              create_once: true
              overwrite_allowed: false
              validated_analysis_package: RESULT_ROOT
              receiver_projection_package: 'checkpoint-projection'
              decomposition_package: 'checkpoint-decomposition'
              post_run_integrity_package: 'checkpoint-integrity'
            """;

    Path sealedAuthority(boolean applicationStartup) throws Exception {
        return sealedAuthority(applicationStartup, "");
    }

    Path sealedAuthority(boolean applicationStartup, String checkpoints) throws Exception {
        return sealedAuthority(applicationStartup, checkpoints, "SCIENTIFIC");
    }

    Path sealedAuthority(boolean applicationStartup, String checkpoints, String classification) throws Exception {
        Path checkout = Files.createDirectories(temporary.resolve("checkout"));
        Path mavenRepository = Files.createDirectories(temporary.resolve("maven-repository"));
        Path mavenHome = Files.createDirectories(temporary.resolve("maven-home"));
        Path subjectJava = Files.createDirectories(temporary.resolve("subject-java"));
        analyzerJava = Files.createDirectories(temporary.resolve("analyzer-java"));
        Path bin = Files.createDirectories(analyzerJava.resolve("bin"));
        Files.writeString(bin.resolve("java"), "test");
        Files.writeString(bin.resolve("java.exe"), "test");
        Files.writeString(analyzerJava.resolve("release"), "test");
        Path evidence = Files.createDirectories(temporary.resolve("evidence"));
        for (String name : List.of("content.json", "sources.json", "effective-pom.xml",
                "dependencies.txt", "classpath.json", "jdt.json", "environment.json")) {
            Files.writeString(evidence.resolve(name), "{}\n");
        }
        schemaFile = evidence.resolve("schema-2.1.json");
        Files.writeString(schemaFile, "{\"schema\":\"2.1\"}\n");
        createRuntime(evidence.resolve("runtime.json"));
        String javaExecutableHash = Hashing.sha256HexOfFile(bin.resolve("java.exe"));
        String javaReleaseHash = Hashing.sha256HexOfFile(analyzerJava.resolve("release"));
        String jdtManifestHash = Hashing.sha256HexOfFile(evidence.resolve("jdt.json"));
        String schemaHash = Hashing.sha256HexOfFile(schemaFile);
        String analyzerHash = Hashing.sha256HexOfFile(analyzerJar);
        String runtimeFileHash = Hashing.sha256HexOfFile(evidence.resolve("runtime.json"));
        String runtimeManifestHash = runtimeClasspathManifestHash();
        String sha = "a".repeat(64);
        String authority = """
                authority_classification: %s
                authority_purpose: Scientific test execution under a sealed neutral fixture.
                status: SEALED_EXECUTABLE
                execution_gate: {decision: ALLOW, blockers: []}
                subject_repository:
                  name: Neutral Subject
                  repository_key: neutral.example/repository
                  commit: '%s'
                  git_tree: '%s'
                  content_manifest:
                    file: %s
                    semantic_hash: %s
                    snapshot_id: snapshot:test
                project_intake:
                  build_model: {evidence: build.xml}
                  source_roots:
                    included:
                      - {path: code/production, role: PRODUCTION, reason: AUTHORITY_PRODUCTION_ROOT}
                    excluded:
                      - {path: code/verification, role: TEST, reason: AUTHORITY_TEST_EXCLUSION}
                      - {path: generated-output, role: GENERATED, reason: AUTHORITY_GENERATED_EXCLUSION}
                  source_scope:
                    version: neutral-scope-v1
                    checksum: d0c2405712aa1323b5a219ae7ce4ca58bffa0a140b2bd6c0daeb0df0574a69fe
                  source_inventory:
                    file: %s
                    semantic_hash: %s
                    included_file_count: 2
                  dependency_discovery:
                    effective_pom_file: %s
                    dependency_tree_file: %s
                    classpath_manifest_file: %s
                    classpath_semantic_hash: %s
                    maven_model_hash: %s
                    resolution_artifact_manifest_hash: %s
                    compile_classpath_artifact_count: 0
                    resolution_pom_and_jar_count: 0
                  build_unit: {language_level: 21}
                environment:
                  analyzer_runtime:
                    distribution: Test Runtime
                    java_version: 21-test
                    java_home: %s
                    release_file_sha256: %s
                    java_executable_sha256: %s
                  subject_build_runtime: {java_home: %s}
                  locale: en-US
                  timezone: UTC
                  filesystem_encoding: UTF-8
                  controlled_paths:
                    checkout_root: %s
                    isolated_maven_repository: %s
                    isolated_maven_user_home: %s
                    run_root: %s
                  environment_evidence_file: %s
                jdt_adapter:
                  provider_id: eclipse-jdt
                  frontend_version: 3.46.0
                  descriptor_hash: %s
                  checksum_bound_artifact_count: 18
                  artifact_manifest_file: %s
                  artifact_manifest_file_sha256: %s
                generic_analyzer:
                  main_class: org.mono2micro.parser.validation.harness.RealProjectAnalyzer
                  public_argument_policy: ONE_SUBJECT_AUTHORITY_PATH_AND_AN_OPTIONAL_CHECKPOINT_NAME
                  executable: %s
                  executable_sha256: %s
                  runtime_classpath_artifact_count: 1
                  runtime_classpath_manifest_hash: %s
                  runtime_manifest_file: %s
                  runtime_manifest_file_sha256: %s
                  readiness: READY
                execution_controls:
                  requested_analysis_mode: FULL
                  resolution_profile: DECLARED_TARGETS
                  repetitions: 2
                  process_isolation: FRESH_PROCESS_PER_REPETITION
                  parallelism: SERIAL_SINGLE_THREAD
                  timeout_millis_per_repetition: 1000
                  maximum_heap_bytes: 67108864
                  analysis_network_access: false
                  application_startup: %s
                  test_execution: false
                  build_execution_during_analysis: false
                  mutation_of_subject_checkout: false
                  native_evidence_sidecar: true
                  raw_native_evidence_in_canonical_bundle: false
                output:
                  root: %s
                  create_once: true
                  overwrite_allowed: false
                validation:
                  schema_version: "2.1"
                  schema_file: %s
                  schema_sha256: %s
                """.formatted(
                classification,
                "1".repeat(40), "2".repeat(40), yamlPath(evidence.resolve("content.json")), sha,
                yamlPath(evidence.resolve("sources.json")), sha,
                yamlPath(evidence.resolve("effective-pom.xml")),
                yamlPath(evidence.resolve("dependencies.txt")),
                yamlPath(evidence.resolve("classpath.json")), sha, sha, sha,
                yamlPath(analyzerJava), javaReleaseHash, javaExecutableHash, yamlPath(subjectJava), yamlPath(checkout),
                yamlPath(mavenRepository), yamlPath(mavenHome), yamlPath(temporary.resolve("result")),
                yamlPath(evidence.resolve("environment.json")), jdtDescriptorHash,
                yamlPath(evidence.resolve("jdt.json")), jdtManifestHash,
                yamlPath(analyzerJar), analyzerHash, runtimeManifestHash,
                yamlPath(evidence.resolve("runtime.json")), runtimeFileHash, applicationStartup,
                yamlPath(temporary.resolve("result")), yamlPath(schemaFile), schemaHash);
        String resultRoot = yamlPath(temporary.resolve("result"));
        authority = authority + checkpoints.replace("RESULT_ROOT", resultRoot);
        Path file = temporary.resolve("authority-"
                + Integer.toHexString((applicationStartup + checkpoints).hashCode()) + ".yaml");
        Files.writeString(file, authority);
        String payloadHash = new PilotAuthorityValidator().payloadHash(file);
        Files.writeString(file, authority + "authority_seal:\n  payload_sha256: \""
                + payloadHash + "\"\n");
        return file;
    }

    AuthorityRuntimeVerifier.RuntimeObservation runtimeObservation() throws Exception {
        return new AuthorityRuntimeVerifier.RuntimeObservation(analyzerJar, List.of(dependencyJar), analyzerJar,
                workerClassBytes, jdtDescriptorHash, analyzerJava.resolve("bin/java.exe"), analyzerJava,
                "21-test", analyzerJava.resolve("release"), Files.readAllBytes(schemaFile));
    }

    Path analyzerJar() { return analyzerJar; }
    Path dependencyJar() { return dependencyJar; }
    Path schemaFile() { return schemaFile; }

    private void createRuntime(Path runtimeManifest) throws Exception {
        Path runtime = Files.createDirectories(temporary.resolve("runtime"));
        Path library = Files.createDirectories(runtime.resolve("lib"));
        analyzerJar = runtime.resolve("neutral-analyzer.jar");
        dependencyJar = library.resolve("neutral-dependency.jar");
        Files.writeString(dependencyJar, "sealed dependency bytes\n");
        String workerResource = "/" + RealProjectAnalysisWorker.class.getName().replace('.', '/') + ".class";
        try (InputStream input = RealProjectAnalysisWorker.class.getResourceAsStream(workerResource)) {
            if (input == null) throw new IllegalStateException("Test worker class bytes are absent");
            workerClassBytes = input.readAllBytes();
        }
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, RealProjectAnalyzer.class.getName());
        manifest.getMainAttributes().put(Attributes.Name.CLASS_PATH, "lib/" + dependencyJar.getFileName());
        try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(analyzerJar), manifest)) {
            output.putNextEntry(new JarEntry(workerResource.substring(1)));
            output.write(workerClassBytes);
            output.closeEntry();
        }
        jdtDescriptorHash = "b".repeat(64);
        Map<String, Object> artifact = new LinkedHashMap<>();
        artifact.put("name", dependencyJar.getFileName().toString());
        artifact.put("bytes", Files.size(dependencyJar));
        artifact.put("sha256", Hashing.sha256HexOfFile(dependencyJar));
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("main_class", RealProjectAnalyzer.class.getName());
        document.put("public_argument_policy", AuthorityRuntimeVerifier.PUBLIC_ARGUMENT_POLICY);
        document.put("jar_path", analyzerJar.toAbsolutePath().normalize().toString());
        document.put("jar_bytes", Files.size(analyzerJar));
        document.put("jar_sha256", Hashing.sha256HexOfFile(analyzerJar));
        document.put("manifest_classpath_entry_count", 1);
        document.put("classpath_hash_rule", "SHA-256 of name<TAB>byte-size<TAB>sha256 rows sorted by name and joined with LF without trailing LF.");
        document.put("classpath_manifest_sha256", runtimeClasspathManifestHash());
        document.put("artifacts", List.of(artifact));
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(runtimeManifest.toFile(), document);
    }

    private String runtimeClasspathManifestHash() throws Exception {
        String row = dependencyJar.getFileName() + "\t" + Files.size(dependencyJar) + "\t"
                + Hashing.sha256HexOfFile(dependencyJar);
        return Hashing.sha256Hex(row);
    }

    private String yamlPath(Path path) {
        return "'" + path.toAbsolutePath().normalize().toString().replace("'", "''") + "'";
    }
}
