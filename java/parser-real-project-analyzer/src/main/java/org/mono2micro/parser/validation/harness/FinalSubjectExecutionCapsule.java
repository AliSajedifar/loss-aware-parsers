package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.validation.harness.FinalCampaignAuthorityPlan.ExecutionRoute;

/** Strict, result-neutral final-subject execution capsule. */
public final class FinalSubjectExecutionCapsule {
    public static final String CONTRACT = "final-subject-execution-capsule-v1";
    public static final String VERSION = "1";
    public static final String READINESS = "PREPARED";
    private static final Set<Integer> LANGUAGE_LEVELS = Set.of(8, 11, 15, 17, 21);
    private static final Set<String> REQUIRED_EVIDENCE_ROLES = Set.of(
            "SUBJECT_AUTHORITY", "SOURCE_MANIFEST", "RESOURCE_MANIFEST",
            "BUILD_MANIFEST", "CLASSPATH_MANIFEST");
    private static final ObjectMapper JSON = new ObjectMapper(
            com.fasterxml.jackson.core.JsonFactory.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());

    private final Path repositoryRoot;
    private final Path source;
    private final JsonNode document;
    private final String sha256;
    private final String subjectId;
    private final ExecutionRoute route;
    private final RepositoryIdentity repository;
    private final List<Integer> languageLevels;
    private final Map<String, Integer> buildUnitLanguageLevels;
    private final List<FileBinding> evidence;
    private final RuntimeBinding runtime;
    private final List<String> executionIds;

    private FinalSubjectExecutionCapsule(Path repositoryRoot, Path source, JsonNode document,
            String sha256, String subjectId, ExecutionRoute route, RepositoryIdentity repository,
            List<Integer> languageLevels, Map<String, Integer> buildUnitLanguageLevels,
            List<FileBinding> evidence, RuntimeBinding runtime, List<String> executionIds) {
        this.repositoryRoot = repositoryRoot;
        this.source = source;
        this.document = document;
        this.sha256 = sha256;
        this.subjectId = subjectId;
        this.route = route;
        this.repository = repository;
        this.languageLevels = List.copyOf(languageLevels);
        this.buildUnitLanguageLevels = Map.copyOf(buildUnitLanguageLevels);
        this.evidence = List.copyOf(evidence);
        this.runtime = runtime;
        this.executionIds = List.copyOf(executionIds);
    }

    public static FinalSubjectExecutionCapsule load(Path repositoryRoot, Path capsuleFile)
            throws Exception {
        Path root = repositoryRoot.toAbsolutePath().normalize();
        Path capsule = regular(capsuleFile, "execution capsule");
        if (!capsule.startsWith(root)) throw invalid("Execution capsule is outside repository");
        byte[] bytes = Files.readAllBytes(capsule);
        JsonNode document = JSON.readTree(bytes);
        rejectExpectedResults(document, "");
        equal(CONTRACT, text(document, "/capsule_contract"), "capsule contract");
        equal(VERSION, text(document, "/capsule_version"), "capsule version");
        String subject = text(document, "/subject_id");
        ExecutionRoute route;
        try { route = ExecutionRoute.valueOf(text(document, "/execution_route")); }
        catch (RuntimeException failure) { throw invalid("Unsupported capsule execution route"); }
        if (route == ExecutionRoute.STAGE8_DERIVATION)
            throw invalid("Semantic capsule cannot declare a derivation route");

        RepositoryIdentity repository = new RepositoryIdentity(
                text(document, "/repository/canonical_identity"),
                git(text(document, "/repository/revision"), "repository revision"),
                git(text(document, "/repository/tree"), "repository tree"));
        List<Integer> languageLevels = integerArray(document.at("/language_levels"),
                "capsule language levels");
        if (languageLevels.isEmpty() || languageLevels.stream().distinct().count()
                != languageLevels.size() || languageLevels.stream().anyMatch(
                        value -> !LANGUAGE_LEVELS.contains(value)))
            throw invalid("Capsule language levels are empty, duplicated, or unsupported");
        Map<String, Integer> buildUnits = new TreeMap<>();
        JsonNode buildUnitValues = document.at("/build_units");
        if (!buildUnitValues.isArray()) throw invalid("Capsule build-unit language levels are absent");
        for (JsonNode value : buildUnitValues) {
            String id = text(value, "/id");
            int level = integer(value, "/language_level");
            if (!languageLevels.contains(level) || buildUnits.putIfAbsent(id, level) != null)
                throw invalid("Capsule build-unit language level is invalid: " + id);
        }
        if (route == ExecutionRoute.STAGE8_COMPOSITE && buildUnits.isEmpty())
            throw invalid("Composite capsule per-BuildUnit language levels are absent");

        JsonNode evidenceValues = document.at("/subject_scope_evidence");
        if (!evidenceValues.isArray() || evidenceValues.isEmpty())
            throw invalid("Capsule subject-scope evidence is absent");
        List<FileBinding> evidence = new ArrayList<>();
        Set<String> roles = new HashSet<>();
        Set<Path> paths = new HashSet<>();
        for (JsonNode value : evidenceValues) {
            String role = text(value, "/role");
            FileBinding binding = binding(root, value, "subject-scope evidence");
            binding.verify();
            if (!paths.add(binding.resolvedPath()))
                throw invalid("Capsule subject-scope evidence path is duplicated");
            roles.add(role);
            evidence.add(new FileBinding(role, binding.logicalPath(), binding.sha256(),
                    binding.resolvedPath()));
        }
        if (!roles.containsAll(REQUIRED_EVIDENCE_ROLES))
            throw invalid("Capsule source/resource/build/classpath evidence is incomplete");
        if (route != ExecutionRoute.STAGE7_MONOLITH
                && (!roles.contains("SERVICE_OWNERSHIP") || !roles.contains("MODULE_OWNERSHIP")))
            throw invalid("Stage 8 capsule ownership evidence is incomplete");
        equal("EXCLUDED", text(document, "/generated_source_policy"),
                "capsule generated-source policy");

        boolean sealedLaunch = !document.at("/current_runtime/launch_contract").isMissingNode()
                || !document.at("/current_runtime/readiness_mode").isMissingNode();
        String launchContract = sealedLaunch
                ? text(document, "/current_runtime/launch_contract") : null;
        String readinessMode = sealedLaunch
                ? text(document, "/current_runtime/readiness_mode") : null;
        if (sealedLaunch) {
            equal(SealedRuntimeClasspathLauncher.CONTRACT, launchContract,
                    "capsule runtime launch contract");
            equal(SealedRuntimeClasspathLauncher.READINESS_MODE, readinessMode,
                    "capsule runtime readiness mode");
        }
        RuntimeBinding runtime = new RuntimeBinding(
                git(text(document, "/current_runtime/implementation/commit"),
                        "runtime implementation commit"),
                git(text(document, "/current_runtime/implementation/tree"),
                        "runtime implementation tree"),
                text(document, "/current_runtime/entry_point"),
                launchContract, readinessMode,
                binding(root, document.at("/current_runtime/snapshot_manifest"),
                        "current runtime snapshot"),
                sha(document, "/current_runtime/artifact_set_sha256"),
                text(document, "/current_runtime/java/executable"),
                sha(document, "/current_runtime/java/executable_sha256"),
                text(document, "/current_runtime/java/release_file"),
                sha(document, "/current_runtime/java/release_file_sha256"),
                binding(root, document.at("/current_runtime/schema"), "Schema 2.1"),
                binding(root, document.at("/current_runtime/java_extension"),
                        "Java static-semantics extension"));
        runtime.snapshotManifest().verify();
        runtime.schema().verify();
        runtime.javaExtension().verify();

        equal("DISABLED", text(document, "/prohibitions/network"), "capsule network policy");
        equal("PROHIBITED", text(document, "/prohibitions/build_lifecycle"),
                "capsule build policy");
        equal("PROHIBITED", text(document, "/prohibitions/application_startup"),
                "capsule application policy");
        if (!document.at("/no_expected_result").isBoolean()
                || !document.at("/no_expected_result").booleanValue())
            throw invalid("Capsule no-expected-result declaration is absent");
        equal(READINESS, text(document, "/readiness_state"), "capsule readiness state");
        List<String> executionIds = strings(document.at("/future_semantic_execution_ids"),
                "capsule future execution IDs");
        validateExecutionIds(executionIds, subject, sealedLaunch);

        if (sealedLaunch) {
            String expectedMain = route == ExecutionRoute.STAGE7_MONOLITH
                    ? RealProjectAnalysisWorker.class.getName()
                    : Stage8MicroserviceAnalysisEntryPoint.class.getName();
            equal(expectedMain, runtime.entryPoint(), "capsule route main class");
        }

        FinalSubjectRuntimeSnapshot.Snapshot snapshot = FinalSubjectRuntimeSnapshot.load(
                root, runtime.snapshotManifest().resolvedPath(), subject,
                runtime.implementationCommit(), runtime.implementationTree(),
                runtime.entryPoint());
        equal(runtime.artifactSetSha256(), snapshot.artifactSetSha256(),
                "capsule runtime artifact set");
        equal(runtime.javaExecutable(), snapshot.javaExecutable().toString(),
                "capsule Java executable");
        equal(runtime.javaExecutableSha256(), Hashing.sha256HexOfFile(snapshot.javaExecutable()),
                "capsule Java executable hash");
        equal(runtime.javaReleaseFile(), snapshot.javaReleaseFile().toString(),
                "capsule Java release file");
        equal(runtime.javaReleaseFileSha256(), Hashing.sha256HexOfFile(snapshot.javaReleaseFile()),
                "capsule Java release hash");
        equal(runtime.schema().logicalPath(), snapshot.schemaPath(), "capsule Schema path");
        equal(runtime.schema().sha256(), snapshot.schemaSha256(), "capsule Schema hash");
        equal(runtime.javaExtension().logicalPath(), snapshot.extensionPath(),
                "capsule extension path");
        equal(runtime.javaExtension().sha256(), snapshot.extensionSha256(),
                "capsule extension hash");

        return new FinalSubjectExecutionCapsule(root, capsule, document,
                Hashing.sha256Hex(bytes), subject, route, repository, languageLevels,
                buildUnits, evidence, runtime, executionIds);
    }

    static void validateExecutionIds(List<String> executionIds, String subject,
            boolean sealedLaunch) {
        if (executionIds.size() != 2)
            throw invalid("Capsule must declare exactly two ordered campaign execution IDs");
        Pattern firstId = Pattern.compile("^execution:" + Pattern.quote(subject)
                + "-final-(r[1-9][0-9]*)-1$");
        Matcher first = firstId.matcher(executionIds.get(0));
        if (!first.matches())
            throw invalid("Capsule must declare exactly two ordered campaign execution IDs");
        String revision = first.group(1);
        if ((!sealedLaunch && !"r2".equals(revision))
                || (sealedLaunch && ("r1".equals(revision) || "r2".equals(revision))))
            throw invalid("Capsule campaign revision is incompatible with its launch contract");
        String expectedSecond = "execution:" + subject + "-final-" + revision + "-2";
        if (!expectedSecond.equals(executionIds.get(1)))
            throw invalid("Capsule must declare exactly two ordered campaign execution IDs");
    }

    public Path repositoryRoot() { return repositoryRoot; }
    public Path source() { return source; }
    public String sha256() { return sha256; }
    public String subjectId() { return subjectId; }
    public ExecutionRoute route() { return route; }
    public RepositoryIdentity repository() { return repository; }
    public List<Integer> languageLevels() { return languageLevels; }
    public Map<String, Integer> buildUnitLanguageLevels() { return buildUnitLanguageLevels; }
    public List<FileBinding> evidence() { return evidence; }
    public RuntimeBinding runtime() { return runtime; }
    public List<String> executionIds() { return executionIds; }

    public FinalSubjectRuntimeSnapshot.Snapshot runtimeSnapshot() throws Exception {
        return FinalSubjectRuntimeSnapshot.load(repositoryRoot,
                runtime.snapshotManifest().resolvedPath(), subjectId,
                runtime.implementationCommit(), runtime.implementationTree(), runtime.entryPoint());
    }

    public Path routePath(String field) {
        return resolvePath(repositoryRoot, text(document, "/route_inputs/" + field),
                "capsule route input");
    }

    public String routeText(String field) {
        return text(document, "/route_inputs/" + field);
    }

    public String authorityId() { return routeText("subject_authority_id"); }
    public String authorityVersion() { return routeText("subject_authority_version"); }

    /** Ensures every regular file reopened by a Stage 8 route is hash-bound in the capsule. */
    void verifyRouteFileBindings() {
        switch (route) {
            case STAGE8_LEGACY -> {
                requireRouteEvidenceBinding("subject_authority", "SUBJECT_AUTHORITY");
                requireRouteEvidenceBinding("subject_approval", "SUBJECT_APPROVAL");
                requireRouteEvidenceBinding("historical_runtime_evidence",
                        "HISTORICAL_RUNTIME_EVIDENCE");
            }
            case STAGE8_COMPOSITE -> {
                requireRouteEvidenceBinding("package_index", "SUBJECT_AUTHORITY");
                requireRouteEvidenceBinding("independent_review", "INDEPENDENT_REVIEW");
                requireRouteEvidenceBinding("subject_approval", "SUBJECT_APPROVAL");
                requireRouteEvidenceBinding("scope_projection", "SCOPE_PROJECTION");
            }
            default -> { }
        }
    }

    private void requireRouteEvidenceBinding(String field, String role) {
        Path path = routePath(field);
        long matches = evidence.stream().filter(value -> value.role().equals(role)
                && value.resolvedPath().equals(path)).count();
        if (matches != 1)
            throw invalid("Capsule route input is not uniquely hash-bound as " + role
                    + ": " + field);
    }

    public List<Path> exactEvidencePaths() {
        List<Path> result = new ArrayList<>();
        result.add(source);
        evidence.forEach(value -> result.add(value.resolvedPath()));
        result.add(runtime.snapshotManifest().resolvedPath());
        try { result.addAll(runtimeSnapshot().artifactPaths()); }
        catch (Exception failure) { throw invalid("Cannot reopen current runtime snapshot"); }
        result.add(Path.of(runtime.javaExecutable()).toAbsolutePath().normalize());
        result.add(Path.of(runtime.javaReleaseFile()).toAbsolutePath().normalize());
        result.add(runtime.schema().resolvedPath());
        result.add(runtime.javaExtension().resolvedPath());
        return result.stream().distinct().sorted().toList();
    }

    private static FileBinding binding(Path root, JsonNode value, String label) {
        if (!value.isObject()) throw invalid(label + " binding is absent");
        String logical = text(value, "/path");
        Path resolved = resolvePath(root, logical, label);
        return new FileBinding(label, logical, sha(value, "/sha256"), resolved);
    }

    private static Path resolvePath(Path root, String value, String label) {
        Path declared = Path.of(value.replace('/', java.io.File.separatorChar));
        Path resolved = (declared.isAbsolute() ? declared : root.resolve(declared))
                .toAbsolutePath().normalize();
        if (!declared.isAbsolute() && !resolved.startsWith(root))
            throw invalid(label + " escapes repository");
        return resolved;
    }

    private static void rejectExpectedResults(JsonNode value, String pointer) {
        if (value.isObject()) {
            value.fields().forEachRemaining(entry -> {
                String key = entry.getKey().toLowerCase(Locale.ROOT);
                String child = pointer + "/" + entry.getKey();
                if (!"no_expected_result".equals(key)
                        && (key.contains("expected_result") || key.contains("expected_count")
                        || key.contains("expected_hash") || key.contains("expected_edge")
                        || key.contains("expected_pair") || key.contains("expected_diagnostic")
                        || key.contains("expected_terminal")))
                    throw invalid("Expected-result contamination in capsule: " + child);
                rejectExpectedResults(entry.getValue(), child);
            });
        } else if (value.isArray()) {
            for (int index = 0; index < value.size(); index++)
                rejectExpectedResults(value.get(index), pointer + "/" + index);
        }
    }

    private static Path regular(Path file, String label) {
        Path path = file.toAbsolutePath().normalize();
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path))
            throw invalid(label + " is absent, linked, or not regular: " + path);
        return path;
    }

    private static String text(JsonNode node, String pointer) {
        JsonNode value = node.at(pointer);
        if (!value.isTextual() || value.textValue().isBlank())
            throw invalid("Missing capsule text: " + pointer);
        return value.textValue();
    }

    private static String sha(JsonNode node, String pointer) {
        String value = text(node, pointer);
        if (!value.matches("[0-9a-f]{64}")) throw invalid("Invalid capsule SHA-256: " + pointer);
        return value;
    }

    private static String git(String value, String label) {
        if (!value.matches("[0-9a-f]{40}")) throw invalid("Invalid " + label);
        return value;
    }

    private static int integer(JsonNode node, String pointer) {
        JsonNode value = node.at(pointer);
        if (!value.canConvertToInt()) throw invalid("Missing capsule integer: " + pointer);
        return value.intValue();
    }

    private static List<Integer> integerArray(JsonNode value, String label) {
        if (!value.isArray()) throw invalid(label + " is absent");
        List<Integer> result = new ArrayList<>();
        for (JsonNode item : value) {
            if (!item.canConvertToInt()) throw invalid(label + " contains non-integer data");
            result.add(item.intValue());
        }
        return List.copyOf(result);
    }

    private static List<String> strings(JsonNode value, String label) {
        if (!value.isArray()) throw invalid(label + " is absent");
        List<String> result = new ArrayList<>();
        for (JsonNode item : value) {
            if (!item.isTextual() || item.textValue().isBlank())
                throw invalid(label + " contains non-text data");
            result.add(item.textValue());
        }
        return List.copyOf(result);
    }

    private static void equal(String expected, String actual, String label) {
        if (!expected.equals(actual))
            throw invalid(label + " differs: expected " + expected + " but was " + actual);
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }

    public record RepositoryIdentity(String canonicalIdentity, String revision, String tree) { }

    public record FileBinding(String role, String logicalPath, String sha256, Path resolvedPath) {
        public FileBinding {
            if (role == null || role.isBlank() || logicalPath == null || logicalPath.isBlank()
                    || !sha256.matches("[0-9a-f]{64}") || resolvedPath == null)
                throw invalid("Capsule file binding is incomplete");
            resolvedPath = resolvedPath.toAbsolutePath().normalize();
        }

        public void verify() throws Exception {
            Path file = regular(resolvedPath, role);
            if (!sha256.equals(Hashing.sha256HexOfFile(file)))
                throw invalid(role + " binding hash differs: " + logicalPath);
        }
    }

    public record RuntimeBinding(String implementationCommit, String implementationTree,
            String entryPoint, String launchContract, String readinessMode,
            FileBinding snapshotManifest, String artifactSetSha256,
            String javaExecutable, String javaExecutableSha256, String javaReleaseFile,
            String javaReleaseFileSha256, FileBinding schema, FileBinding javaExtension) { }
}
