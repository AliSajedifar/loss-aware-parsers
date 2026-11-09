package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.mono2micro.parser.contract.AnalysisMode;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.intake.PilotAuthorityValidator;
import org.mono2micro.parser.intake.SourceRootSpec;
import org.mono2micro.parser.scope.ScopeInclusion;
import org.mono2micro.parser.scope.ScopeManifest;
import org.mono2micro.parser.scope.ScopeRule;
import org.mono2micro.parser.scope.SourceRole;

/** Strict, subject-neutral view of the only public analyzer input. */
final class SubjectAuthority {
    private final Path source;
    private final Path authorityRoot;
    private final JsonNode document;
    private final String fileSha256;
    private final String payloadSha256;

    private SubjectAuthority(Path source, Path authorityRoot, JsonNode document,
                             String fileSha256, String payloadSha256) {
        this.source = source;
        this.authorityRoot = authorityRoot;
        this.document = document;
        this.fileSha256 = fileSha256;
        this.payloadSha256 = payloadSha256;
        validateExecutionBoundary();
    }

    static SubjectAuthority load(Path input) throws IOException {
        Path source = input.toAbsolutePath().normalize();
        if (!Files.isRegularFile(source)) {
            throw new IllegalArgumentException("Subject Authority is not a regular file: " + source);
        }
        PilotAuthorityValidator.Validation validation = new PilotAuthorityValidator().validate(source);
        if (!validation.valid()) {
            throw new IllegalArgumentException("Subject Authority validation failed: "
                    + validation.errors());
        }
        byte[] bytes = Files.readAllBytes(source);
        ObjectMapper yaml = new ObjectMapper(YAMLFactory.builder()
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());
        JsonNode document = yaml.readTree(bytes);
        return new SubjectAuthority(source, locateAuthorityRoot(source), document,
                Hashing.sha256Hex(bytes), validation.actualPayloadSha256());
    }

    Path source() { return source; }
    JsonNode document() { return document; }
    String fileSha256() { return fileSha256; }
    String payloadSha256() { return payloadSha256; }

    String authorityClassification() { return optionalText("/authority_classification"); }
    String authorityPurpose() { return optionalText("/authority_purpose"); }
    String subjectName() { return text("/subject_repository/name"); }
    String repositoryKey() { return text("/subject_repository/repository_key"); }
    String canonicalRepositoryIdentity() {
        String value = document.at("/subject_repository/canonical_identity").asText();
        return value.isBlank() ? repositoryKey() : value;
    }
    String subjectCommit() { return text("/subject_repository/commit"); }
    String subjectGitTree() { return text("/subject_repository/git_tree"); }
    String buildDescriptor() { return text("/project_intake/build_model/evidence"); }
    String locale() { return text("/environment/locale"); }
    String timezone() { return text("/environment/timezone"); }
    String encoding() { return text("/environment/filesystem_encoding"); }
    String analyzerDistribution() { return text("/environment/analyzer_runtime/distribution"); }
    String analyzerJavaVersion() { return text("/environment/analyzer_runtime/java_version"); }
    String requestedResolutionProfile() { return text("/execution_controls/resolution_profile"); }
    AnalysisMode requestedAnalysisMode() {
        return AnalysisMode.valueOf(text("/execution_controls/requested_analysis_mode"));
    }

    Path checkoutRoot() { return controlledPath("/environment/controlled_paths/checkout_root"); }
    Path mavenRepository() {
        return controlledPath("/environment/controlled_paths/isolated_maven_repository");
    }
    Path mavenUserHome() {
        return controlledPath("/environment/controlled_paths/isolated_maven_user_home");
    }
    Path subjectJavaHome() { return controlledPath("/environment/subject_build_runtime/java_home"); }
    Path analyzerJavaHome() { return controlledPath("/environment/analyzer_runtime/java_home"); }
    Path outputRoot() { return controlledPath("/output/root"); }
    Path genericAnalyzerExecutable() { return controlledPath("/generic_analyzer/executable"); }
    Path runtimeManifestFile() { return controlledPath("/generic_analyzer/runtime_manifest_file"); }
    Path jdtArtifactManifestFile() { return controlledPath("/jdt_adapter/artifact_manifest_file"); }
    Path schemaFile() { return controlledPath("/validation/schema_file"); }

    org.mono2micro.parser.intake.PinnedMavenExecution directMaven() {
        String prefix = "/environment/direct_maven";
        if (document.at(prefix).isMissingNode()) return null;
        return new org.mono2micro.parser.intake.PinnedMavenExecution(
                controlledPath(prefix + "/executable"), text(prefix + "/executable_sha256"),
                controlledPath(prefix + "/distribution_archive"), text(prefix + "/distribution_sha256"),
                controlledPath(prefix + "/user_settings"), text(prefix + "/user_settings_sha256"),
                controlledPath(prefix + "/global_settings"), text(prefix + "/global_settings_sha256"),
                org.mono2micro.parser.intake.PinnedMavenExecution.DistributionProvenance.valueOf(
                        document.at(prefix + "/distribution_provenance").asText("WRAPPER_DECLARED")));
    }

    org.mono2micro.parser.intake.AuthorityBoundBuildRootSliceRequest sealedBuildRootSlice() throws IOException {
        String prefix = "/project_intake/sealed_build_root_slice";
        if (document.at(prefix).isMissingNode()) return null;
        requireEqual("EXISTING_SEALED_BUILD_ROOT_SLICE_V1", text(prefix + "/route"), "sealed slice route");
        Path file = controlledPath(prefix + "/file");
        requireEqual(text(prefix + "/sha256"), Hashing.sha256HexOfFile(file), "sealed slice file hash");
        var mapper = new ObjectMapper(com.fasterxml.jackson.core.JsonFactory.builder()
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());
        return mapper.readValue(file.toFile(), org.mono2micro.parser.intake.AuthorityBoundBuildRootSliceRequest.class);
    }

    org.mono2micro.parser.repository.BuildSystem buildSystem() {
        return org.mono2micro.parser.repository.BuildSystem.valueOf(
                document.at("/project_intake/build_model/kind").asText("MAVEN"));
    }

    /** True when the authority declares independent create-once roots for each checkpoint. */
    boolean declaresCheckpointRoots() { return document.at("/checkpoints").isObject(); }

    /**
     * The create-once root a checkpoint publishes into. The validated analysis package always
     * publishes into the authority output root, so an authority without a checkpoint section still
     * produces the whole workflow in that single root.
     */
    Path checkpointRoot(Stage7Checkpoint checkpoint) {
        if (checkpoint == Stage7Checkpoint.VALIDATED_ANALYSIS_PACKAGE && !declaresCheckpointRoots()) {
            return outputRoot();
        }
        if (!declaresCheckpointRoots()) {
            throw new IllegalArgumentException(
                    "Checkpoint-scoped execution requires a checkpoints section: " + checkpoint);
        }
        return controlledPath("/checkpoints/" + checkpoint.authorityKey());
    }

    Path analyzerJavaExecutable() {
        Path bin = analyzerJavaHome().resolve("bin");
        Path windows = bin.resolve("java.exe");
        Path unix = bin.resolve("java");
        if (Files.isRegularFile(windows)) return windows;
        if (Files.isRegularFile(unix)) return unix;
        throw new IllegalArgumentException("Analyzer Java executable is absent under " + bin);
    }

    int repetitions() { return integer("/execution_controls/repetitions"); }
    long timeoutMillis() { return positiveLong("/execution_controls/timeout_millis_per_repetition"); }
    long maximumHeapBytes() { return positiveLong("/execution_controls/maximum_heap_bytes"); }
    int expectedSourceCount() { return integer("/project_intake/source_inventory/included_file_count"); }
    int expectedClasspathCount() {
        return integer("/project_intake/dependency_discovery/compile_classpath_artifact_count");
    }
    int expectedResolutionArtifactCount() {
        return integer("/project_intake/dependency_discovery/resolution_pom_and_jar_count");
    }
    int expectedLanguageLevel() { return integer("/project_intake/build_unit/language_level"); }

    List<SourceRootSpec> includedRoots() {
        List<SourceRootSpec> roots = new ArrayList<>();
        JsonNode values = requiredArray("/project_intake/source_roots/included");
        for (JsonNode value : values) {
            roots.add(new SourceRootSpec(required(value, "path"),
                    SourceRole.valueOf(required(value, "role").toUpperCase(Locale.ROOT))));
        }
        return List.copyOf(roots);
    }

    List<String> excludedPaths() {
        List<String> paths = new ArrayList<>();
        for (JsonNode value : requiredArray("/project_intake/source_roots/excluded")) {
            paths.add(value.isTextual() ? value.asText() : required(value, "path"));
        }
        return List.copyOf(paths);
    }

    ScopeManifest scopeManifest() {
        List<ScopeRule> rules = new ArrayList<>();
        for (SourceRootSpec root : includedRoots()) {
            JsonNode value = findRoot("/project_intake/source_roots/included", root.path());
            rules.add(new ScopeRule(root.path(), ScopeInclusion.INCLUDED, root.role(),
                    required(value, "reason")));
        }
        for (JsonNode value : requiredArray("/project_intake/source_roots/excluded")) {
            String path = required(value, "path");
            String role = required(value, "role");
            String reason = required(value, "reason");
            rules.add(new ScopeRule(path, ScopeInclusion.EXCLUDED,
                    SourceRole.valueOf(role.toUpperCase(Locale.ROOT)), reason));
        }
        return new ScopeManifest(text("/project_intake/source_scope/version"), rules,
                text("/project_intake/source_scope/checksum"));
    }

    List<IntakeEvidenceFile> intakeEvidenceFiles() {
        List<IntakeEvidenceFile> files = new ArrayList<>(List.of(
                evidence("/subject_repository/content_manifest/file", "subject-content-manifest.json"),
                evidence("/project_intake/source_inventory/file", "source-inventory.json"),
                evidence("/project_intake/dependency_discovery/effective_pom_file", "effective-pom.xml"),
                evidence("/project_intake/dependency_discovery/dependency_tree_file", "dependency-tree.txt"),
                evidence("/project_intake/dependency_discovery/classpath_manifest_file", "compile-classpath.json"),
                evidence("/jdt_adapter/artifact_manifest_file", "jdt-artifacts.json"),
                evidence("/environment/environment_evidence_file", "environment.json")));
        if (!document.at("/project_intake/sealed_build_root_slice").isMissingNode())
            files.add(evidence("/project_intake/sealed_build_root_slice/file", "sealed-build-root-slice.json"));
        return List.copyOf(files);
    }

    String text(String pointer) {
        JsonNode value = document.at(pointer);
        if (!value.isTextual() || value.asText().isBlank()) {
            throw new IllegalArgumentException("Missing Subject Authority text: " + pointer);
        }
        return value.asText();
    }

    private String optionalText(String pointer) {
        JsonNode value = document.at(pointer);
        return value.isTextual() && !value.asText().isBlank() ? value.asText() : "<MISSING>";
    }

    int integer(String pointer) {
        JsonNode value = document.at(pointer);
        if (!value.isIntegralNumber() || !value.canConvertToInt()) {
            throw new IllegalArgumentException("Missing Subject Authority integer: " + pointer);
        }
        return value.asInt();
    }

    boolean booleanValue(String pointer) {
        JsonNode value = document.at(pointer);
        if (!value.isBoolean()) {
            throw new IllegalArgumentException("Missing Subject Authority boolean: " + pointer);
        }
        return value.asBoolean();
    }

    Path resolveAuthorityPath(String value) {
        Path path = Path.of(value);
        return (path.isAbsolute() ? path : authorityRoot.resolve(path)).toAbsolutePath().normalize();
    }

    private void validateExecutionBoundary() {
        if (includedRoots().isEmpty()) {
            throw new IllegalArgumentException("Subject Authority must include at least one source root");
        }
        if (repetitions() < 2) {
            throw new IllegalArgumentException("At least two fresh-process repetitions are required");
        }
        requireEqual("FRESH_PROCESS_PER_REPETITION",
                text("/execution_controls/process_isolation"), "process isolation");
        requireEqual("SERIAL_SINGLE_THREAD",
                text("/execution_controls/parallelism"), "parallelism");
        requireFalse("/execution_controls/analysis_network_access");
        requireFalse("/execution_controls/application_startup");
        requireFalse("/execution_controls/test_execution");
        requireFalse("/execution_controls/build_execution_during_analysis");
        requireFalse("/execution_controls/mutation_of_subject_checkout");
        if (!booleanValue("/execution_controls/native_evidence_sidecar")) {
            throw new IllegalArgumentException("Native evidence sidecar must be enabled");
        }
        requireFalse("/execution_controls/raw_native_evidence_in_canonical_bundle");
        if (!booleanValue("/output/create_once") || booleanValue("/output/overwrite_allowed")) {
            throw new IllegalArgumentException("Output must be create-once and non-overwriting");
        }
        Path controlledRunRoot = controlledPath("/environment/controlled_paths/run_root");
        if (!controlledRunRoot.equals(outputRoot())) {
            throw new IllegalArgumentException("output.root differs from controlled run_root");
        }
        validateCheckpointBoundary();
        if (expectedSourceCount() < 1 || expectedClasspathCount() < 0
                || expectedResolutionArtifactCount() < 0 || expectedLanguageLevel() < 8) {
            throw new IllegalArgumentException("Subject Authority intake counts or language level are invalid");
        }
        timeoutMillis();
        maximumHeapBytes();
        requireDirectory(checkoutRoot(), "subject checkout");
        requireDirectory(mavenRepository(), "isolated Maven repository");
        requireDirectory(mavenUserHome(), "isolated Maven user home");
        requireDirectory(subjectJavaHome(), "subject Java home");
        requireDirectory(analyzerJavaHome(), "analyzer Java home");
        analyzerJavaExecutable();
        intakeEvidenceFiles();
    }

    private void validateCheckpointBoundary() {
        if (!declaresCheckpointRoots()) return;
        if (!booleanValue("/checkpoints/create_once")
                || booleanValue("/checkpoints/overwrite_allowed")) {
            throw new IllegalArgumentException("Checkpoints must be create-once and non-overwriting");
        }
        List<Path> roots = new ArrayList<>();
        for (Stage7Checkpoint checkpoint : Stage7Checkpoint.values()) {
            Path root = controlledPath("/checkpoints/" + checkpoint.authorityKey());
            if (roots.contains(root)) {
                throw new IllegalArgumentException("Checkpoint roots must be distinct: " + root);
            }
            roots.add(root);
        }
        if (!roots.getFirst().equals(outputRoot())) {
            throw new IllegalArgumentException(
                    "checkpoints." + Stage7Checkpoint.VALIDATED_ANALYSIS_PACKAGE.authorityKey()
                            + " must equal output.root");
        }
    }

    private IntakeEvidenceFile evidence(String pointer, String outputName) {
        Path input = resolveAuthorityPath(text(pointer));
        if (!Files.isRegularFile(input)) {
            throw new IllegalArgumentException("Authority-bound intake evidence is absent: " + input);
        }
        return new IntakeEvidenceFile(input, outputName);
    }

    private Path controlledPath(String pointer) { return resolveAuthorityPath(text(pointer)); }

    private long positiveLong(String pointer) {
        JsonNode value = document.at(pointer);
        if (!value.isIntegralNumber() || value.asLong() < 1) {
            throw new IllegalArgumentException("Missing positive Subject Authority integer: " + pointer);
        }
        return value.asLong();
    }

    private JsonNode requiredArray(String pointer) {
        JsonNode value = document.at(pointer);
        if (!value.isArray()) throw new IllegalArgumentException("Missing Subject Authority array: " + pointer);
        return value;
    }

    private JsonNode findRoot(String pointer, String path) {
        for (JsonNode value : requiredArray(pointer)) {
            if (path.equals(required(value, "path"))) return value;
        }
        throw new IllegalArgumentException("Missing Subject Authority source root: " + path);
    }

    private void requireFalse(String pointer) {
        if (booleanValue(pointer)) throw new IllegalArgumentException(pointer + " must be false");
    }

    private static String required(JsonNode object, String field) {
        JsonNode value = object.path(field);
        if (!value.isTextual() || value.asText().isBlank()) {
            throw new IllegalArgumentException("Missing Subject Authority field: " + field);
        }
        return value.asText();
    }

    private static void requireEqual(String expected, String actual, String label) {
        if (!expected.equals(actual)) {
            throw new IllegalArgumentException(label + " differs: expected " + expected
                    + " but found " + actual);
        }
    }

    private static void requireDirectory(Path path, String label) {
        if (!Files.isDirectory(path)) {
            throw new IllegalArgumentException(label + " is not a directory: " + path);
        }
    }

    private static Path locateAuthorityRoot(Path source) {
        Path fallback = source.getParent();
        for (Path current = fallback; current != null; current = current.getParent()) {
            if (Files.exists(current.resolve(".git"))) return current;
        }
        return fallback;
    }

    record IntakeEvidenceFile(Path input, String outputName) { }
}
