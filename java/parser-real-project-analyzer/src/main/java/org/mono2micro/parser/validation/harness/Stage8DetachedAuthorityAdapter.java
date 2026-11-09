package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.mono2micro.parser.contract.AnalysisMode;
import org.mono2micro.parser.intake.AuthorityBoundGradleIntakeRequest;
import org.mono2micro.parser.intake.AuthorityBoundMavenIntakeRequest;
import org.mono2micro.parser.intake.AuthorityBoundMavenModule;
import org.mono2micro.parser.intake.CanonicalFileManifestBinding;
import org.mono2micro.parser.intake.SourceRootSpec;
import org.mono2micro.parser.intake.SourceScope;
import org.mono2micro.parser.repository.BuildSystem;
import org.mono2micro.parser.scope.ScopeInclusion;
import org.mono2micro.parser.scope.ScopeManifest;
import org.mono2micro.parser.scope.ScopeRule;
import org.mono2micro.parser.scope.SourceRole;
import org.mono2micro.parser.validation.harness.DetachedAuthorityApprovalValidator.ValidationResult;

/** Stage 8 authority adapter; approval remains detached from the immutable declaration. */
final class Stage8DetachedAuthorityAdapter implements SemanticAnalysisAuthority {
    static final String GRADLE_RESOLUTION_PROFILE = "STAGE8_AUTHORITY_BOUND_GRADLE_CLOSURE";
    static final String MAVEN_RESOLUTION_PROFILE = "STAGE8_AUTHORITY_BOUND_MAVEN_CLOSURE";
    static final String RESOLUTION_PROFILE = GRADLE_RESOLUTION_PROFILE;
    static final String ENCODING = "UTF-8";
    private static final ObjectMapper YAML = new ObjectMapper(YAMLFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());
    private static final ObjectMapper JSON = new ObjectMapper(
            com.fasterxml.jackson.core.JsonFactory.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());

    private final Path repositoryRoot;
    private final Path source;
    private final Path approval;
    private final JsonNode document;
    private final ValidationResult validation;
    private final List<SourceRootSpec> includedRoots;
    private final ScopeManifest scopeManifest;

    private Stage8DetachedAuthorityAdapter(Path repositoryRoot, Path source, Path approval,
                                           JsonNode document, ValidationResult validation,
                                           List<SourceRootSpec> includedRoots) {
        this.repositoryRoot = repositoryRoot;
        this.source = source;
        this.approval = approval;
        this.document = document;
        this.validation = validation;
        this.includedRoots = List.copyOf(includedRoots);
        List<ScopeRule> rules = includedRoots.stream().map(root -> new ScopeRule(root.path(),
                ScopeInclusion.INCLUDED, root.role(),
                "Sealed Stage 8 service-inventory production root")).toList();
        this.scopeManifest = new ScopeManifest("stage-8-authority-source-scope-v1", rules);
        validateBoundary();
    }

    static Stage8DetachedAuthorityAdapter load(Path repositoryRoot, Path authority, Path approval)
            throws Exception {
        Path root = repositoryRoot.toAbsolutePath().normalize();
        Path source = authority.toAbsolutePath().normalize();
        Path approvalPath = approval.toAbsolutePath().normalize();
        ValidationResult validation = new DetachedAuthorityApprovalValidator()
                .validate(root, source, approvalPath);
        JsonNode document = YAML.readTree(Files.readAllBytes(source));
        List<SourceRootSpec> roots = new ArrayList<>();
        JsonNode inventoryReference = document.at("/service_inventory/inventory_file");
        if (inventoryReference.isTextual()) {
            JsonNode inventory = JSON.readTree(Files.readAllBytes(resolve(root,
                    requiredText(inventoryReference, ""))));
            for (JsonNode service : requiredArray(inventory, "/services")) {
                for (JsonNode value : requiredArray(service, "/source_roots")) {
                    roots.add(new SourceRootSpec(requiredText(value, ""), SourceRole.PRODUCTION));
                }
            }
        } else {
            if (buildSystem(document) == BuildSystem.MAVEN) {
                for (MavenModuleSpec module : mavenModuleSpecs(document)) {
                    roots.add(new SourceRootSpec(module.productionJavaRoot(), SourceRole.PRODUCTION));
                }
            } else {
                for (JsonNode service : requiredArray(document, "/service_inventory/services")) {
                    roots.add(new SourceRootSpec(requiredText(service, "/production_source_root"),
                            SourceRole.PRODUCTION));
                }
            }
        }
        roots = roots.stream().distinct().sorted().toList();
        return new Stage8DetachedAuthorityAdapter(root, source, approvalPath, document,
                validation, roots);
    }

    AuthorityBoundGradleIntakeRequest gradleRequest(Path gradleUserHome) {
        if (buildSystem() != BuildSystem.GRADLE) {
            throw new IllegalArgumentException("Stage 8 authority is not a Gradle subject");
        }
        JsonNode unit = requiredArray(document, "/service_build_boundary/build_units").get(0);
        List<String> descriptors = new ArrayList<>();
        requiredArray(unit, "/descriptor_files").forEach(value -> descriptors.add(requiredText(value, "")));
        return new AuthorityBoundGradleIntakeRequest(
                checkoutRoot(), repositoryKey(), subjectCommit(), subjectGitTree(),
                new SourceScope(includedRoots, List.of(), ENCODING), timeoutMillis(),
                gradleVersion(), 17, gradleUserHome, descriptors,
                authorityPath("/service_inventory/source_inventory_file"),
                text("/service_inventory/source_inventory_file_sha256"),
                authorityPath("/service_inventory/inventory_file"),
                text("/service_inventory/inventory_file_sha256"),
                authorityPath("/dependency_closure/build_units/0/direct_dependency_manifest"),
                text("/dependency_closure/build_units/0/direct_dependency_manifest_sha256"),
                authorityPath("/dependency_closure/build_units/0/transitive_dependency_manifest"),
                text("/dependency_closure/build_units/0/transitive_dependency_manifest_sha256"),
                authorityPath("/dependency_closure/build_units/0/plugin_or_tool_dependency_manifest"),
                text("/dependency_closure/build_units/0/plugin_or_tool_dependency_manifest_sha256"),
                text("/generated_artifacts/generated_source_policy"));
    }

    AuthorityBoundMavenIntakeRequest mavenRequest(
            Stage8AnalysisRuntimeBindingValidator.MavenRuntime runtime) {
        if (buildSystem() != BuildSystem.MAVEN || runtime == null) {
            throw new IllegalArgumentException("Stage 8 Maven authority/runtime binding is incomplete");
        }
        List<String> descriptors = new ArrayList<>();
        descriptors.add(optionalText("/module_ownership/root_descriptor", "pom.xml"));
        List<AuthorityBoundMavenModule> modules = new ArrayList<>();
        Map<String, String> modulePaths = mavenModuleRepositoryPaths();
        for (MavenModuleSpec module : mavenModuleSpecs(document)) {
            String moduleId = module.authorityModuleId();
            String repositoryPath = modulePaths.get(moduleId);
            if (repositoryPath == null) {
                throw new IllegalArgumentException("Maven module repository path is absent: " + moduleId);
            }
            descriptors.add(repositoryPath + "/pom.xml");
            Stage8AnalysisRuntimeBindingValidator.MavenModuleRuntime moduleRuntime =
                    runtime.modules().get(moduleId);
            if (moduleRuntime == null) {
                throw new IllegalArgumentException(
                        "Runtime binding omits an authority Maven module: " + moduleId);
            }
            requireEqual(repositoryPath, moduleRuntime.repositoryPath(),
                    "Maven runtime module repository path");
            modules.add(new AuthorityBoundMavenModule(moduleId, repositoryPath, module.ownerId(),
                    module.productionJavaRoot(),
                    moduleRuntime.reactorDependencies(), moduleRuntime.compileClasspath(),
                    moduleRuntime.compileClasspathManifestSha256()));
        }
        return new AuthorityBoundMavenIntakeRequest(
                checkoutRoot(), repositoryKey(), subjectCommit(), subjectGitTree(),
                new SourceScope(includedRoots, List.of(), ENCODING), 120_000L,
                mavenVersion(), languageLevel(), runtime.mavenExecutable(),
                boundHash("/build_closure/toolchain/maven_launcher_sha256",
                        runtime.mavenExecutableSha256(), "Maven executable"),
                runtime.mavenDistributionZip(),
                boundHashOneOf(runtime.mavenDistributionSha256(), "Maven distribution",
                        "/build_closure/toolchain/maven_distribution_sha256",
                        "/build_closure/toolchain/maven_distribution_archive_sha256"),
                runtime.javaHome(),
                javaVersion(),
                boundHash("/build_closure/toolchain/java_executable_sha256",
                        runtime.javaExecutableSha256(), "Java executable"),
                boundHash("/build_closure/toolchain/javac_executable_sha256",
                        runtime.javacExecutableSha256(), "javac executable"),
                boundHash("/build_closure/toolchain/java_release_file_sha256",
                        runtime.javaReleaseFileSha256(), "Java release file"),
                Path.of(text("/dependency_closure/isolated_cache_path")), descriptors,
                canonicalManifest("/repository_identity/repository_manifest",
                        "REPOSITORY", "repository.tsv"),
                canonicalManifest("/source_inventory/production_java_manifest",
                        "SOURCE", "production-java.tsv"),
                canonicalManifest("/dependency_closure/full_cache_manifest",
                        "DEPENDENCY_CACHE", "dependency-cache.tsv"),
                canonicalManifest("/dependency_closure/transitive_dependency_manifest",
                        "TRANSITIVE_DEPENDENCY", "transitive-dependencies.tsv"),
                runtime.compileClasspath(), runtime.compileClasspathManifestSha256(), modules,
                generatedSourcePolicy());
    }

    Path source() { return source; }
    Path approval() { return approval; }
    String authorityVersion() { return text("/authority_version"); }
    String approvalFileSha256() { return validation.approvalFileSha256(); }
    Path checkoutRoot() { return Path.of(text("/repository_identity/immutable_checkout/path"))
            .toAbsolutePath().normalize(); }
    int repetitions() { return optionalInteger("/execution_controls/repetitions", 2); }
    long timeoutMillis() { return optionalLong("/execution_controls/timeout_millis_per_repetition", 120_000L); }
    long maximumHeapBytes() { return optionalLong("/execution_controls/maximum_heap_bytes", 0L); }
    BuildSystem buildSystem() {
        return buildSystem(document);
    }
    String mavenVersion() {
        if (buildSystem() != BuildSystem.MAVEN) {
            throw new IllegalArgumentException("Stage 8 authority is not Maven");
        }
        return text("/build_closure/toolchain/maven_version");
    }
    Path dependencyCachePath() {
        if (buildSystem() != BuildSystem.MAVEN) {
            throw new IllegalArgumentException("Stage 8 authority is not Maven");
        }
        return Path.of(text("/dependency_closure/isolated_cache_path"))
                .toAbsolutePath().normalize();
    }

    Map<String, String> mavenModuleRepositoryPaths() {
        if (buildSystem() != BuildSystem.MAVEN) {
            throw new IllegalArgumentException("Stage 8 authority is not Maven");
        }
        Map<String, String> result = new java.util.TreeMap<>();
        for (MavenModuleSpec module : mavenModuleSpecs(document)) {
            if (result.put(module.authorityModuleId(), module.repositoryPath()) != null) {
                throw new IllegalArgumentException(
                        "Duplicate Maven module: " + module.authorityModuleId());
            }
        }
        return Map.copyOf(result);
    }

    Map<String, String> mavenModuleArtifactIds() {
        Map<String, String> result = new java.util.TreeMap<>();
        for (MavenModuleSpec module : mavenModuleSpecs(document)) {
            if (result.put(module.authorityModuleId(), module.mavenArtifactId()) != null) {
                throw new IllegalArgumentException(
                        "Duplicate Maven module: " + module.authorityModuleId());
            }
        }
        return Map.copyOf(result);
    }
    String gradleVersion() {
        String value = text("/service_build_boundary/build_units/0/build_system");
        if (!value.startsWith("Gradle Wrapper ")) {
            throw new IllegalArgumentException("Unsupported Stage 8 build system: " + value);
        }
        return value.substring("Gradle Wrapper ".length());
    }

    @Override public String authorityId() { return text("/authority_id"); }
    @Override public String fileSha256() { return validation.authorityFileSha256(); }
    @Override public String payloadSha256() { return validation.authorityPayloadSha256(); }
    @Override public String subjectName() {
        return textOneOf(document, "/repository_identity/name",
                "/repository_identity/subject_name");
    }
    @Override public String repositoryKey() {
        return textOneOf(document, "/repository_identity/repository_key",
                "/repository_identity/canonical_identity");
    }
    String canonicalRepositoryIdentity() {
        String value = document.at("/repository_identity/canonical_identity").asText();
        return value.isBlank() ? repositoryKey() : value;
    }
    @Override public String subjectCommit() { return text("/repository_identity/revision"); }
    @Override public String subjectGitTree() { return text("/repository_identity/git_tree"); }
    @Override public String analyzerDistribution() {
        return buildSystem() == BuildSystem.MAVEN
                ? text("/build_closure/toolchain/java_distribution")
                : text("/language_runtime/analyzer_runtime/distribution");
    }
    @Override public String analyzerJavaVersion() {
        return buildSystem() == BuildSystem.MAVEN
                ? javaVersion()
                : text("/language_runtime/analyzer_runtime/version");
    }
    @Override public String encoding() { return ENCODING; }
    @Override public AnalysisMode requestedAnalysisMode() { return AnalysisMode.FULL; }
    @Override public String requestedResolutionProfile() {
        return buildSystem() == BuildSystem.MAVEN
                ? MAVEN_RESOLUTION_PROFILE : GRADLE_RESOLUTION_PROFILE;
    }
    @Override public ScopeManifest scopeManifest() { return scopeManifest; }

    private void validateBoundary() {
        requireEqual("MICROSERVICE_AUTHORITY_APPROVAL_CLOSED", validation.gate(),
                "detached approval gate");
        requireEqual("SCIENTIFIC", text("/authority_classification"), "authority classification");
        requireEqual("2.1", text("/foundation_contracts/schema_version"), "Schema version");
        if (buildSystem() == BuildSystem.GRADLE) {
            requireEqual("Gradle Wrapper 8.13",
                    text("/service_build_boundary/build_units/0/build_system"), "build system");
        } else {
            String declaredBuildSystem = declaredBuildSystem(document);
            if (!declaredBuildSystem.startsWith("Apache Maven")) {
                throw new IllegalArgumentException(
                        "Unsupported Stage 8 build system: " + declaredBuildSystem);
            }
            requirePass("dependency closure", "/authority_validation/dependency_closure",
                    "/dependency_closure/status");
        }
        requirePass("build closure", "/authority_validation/build_closure",
                "/build_closure/status");
        requirePass("source closure", "/authority_validation/source_closure",
                "/source_ownership/status");
        if (document.at("/authority_validation/technical_status").isTextual()) {
            requireEqual("PASS", text("/authority_validation/technical_status"),
                    "technical authority validation");
        }
        if (booleanValue("/execution_controls/analysis_network_access")
                || booleanValue("/execution_controls/application_startup")
                || booleanValue("/execution_controls/mutation_of_subject_checkout")
                || optionalBoolean("/execution_controls/overwrite_allowed", false)) {
            throw new IllegalArgumentException("Stage 8 execution boundary permits a forbidden operation");
        }
        if (!optionalBoolean("/execution_controls/create_once_outputs", true) || repetitions() < 2
                || includedRoots.isEmpty()) {
            throw new IllegalArgumentException("Stage 8 execution/source boundary is incomplete");
        }
        if (!Files.isDirectory(checkoutRoot())) {
            throw new IllegalArgumentException("Stage 8 immutable checkout is absent: " + checkoutRoot());
        }
    }

    private Path authorityPath(String pointer) { return resolve(repositoryRoot, text(pointer)); }

    private CanonicalFileManifestBinding canonicalManifest(String pointer, String role,
                                                            String fileName) {
        JsonNode direct = document.at(pointer);
        if (direct.isObject()) {
            return new CanonicalFileManifestBinding(
                    authorityPath(pointer + "/file"), text(pointer + "/sha256"),
                    integer(pointer + "/entry_count"), longValue(pointer + "/total_bytes"));
        }
        for (JsonNode binding : requiredArray(document, "/canonical_file_manifest/bindings")) {
            String bindingFile = requiredText(binding, "/file");
            if (role.equals(requiredText(binding, "/role")) && bindingFile.endsWith(fileName)) {
                return new CanonicalFileManifestBinding(resolve(repositoryRoot, bindingFile),
                        requiredText(binding, "/sha256"), integer(binding, "/entry_count"),
                        longValue(binding, "/total_bytes"));
            }
        }
        throw new IllegalArgumentException(
                "Stage 8 canonical manifest binding is absent: " + role);
    }

    private String javaVersion() {
        JsonNode version = document.at("/build_closure/toolchain/java_version");
        if (version.isTextual() && !version.textValue().isBlank()) return version.textValue();
        return text("/build_closure/toolchain/java_runtime");
    }

    int languageLevel() { return languageLevel(document); }

    static int languageLevel(JsonNode document) {
        JsonNode declared = document.at("/service_build_boundary/build_unit/java_release");
        if (declared.isIntegralNumber() && declared.canConvertToInt()) return declared.intValue();
        String compilerRelease = optionalText(document,
                "/build_closure/toolchain/compiler_release", "NOT_DECLARED");
        if (!"NOT_DECLARED".equals(compilerRelease)) {
            return positiveLanguageLevel(compilerRelease);
        }
        JsonNode compilerSource = document.at("/build_closure/toolchain/compiler_source");
        if (compilerSource.isTextual() && !compilerSource.textValue().isBlank()) {
            String source = compilerSource.textValue();
            String target = requiredText(document, "/build_closure/toolchain/compiler_target");
            requireEqual(source, target, "Maven compiler source/target");
            return positiveLanguageLevel(source);
        }
        String version = textOneOf(document, "/build_closure/toolchain/java_version",
                "/build_closure/toolchain/java_runtime");
        int dot = version.indexOf('.');
        String major = dot < 0 ? version : version.substring(0, dot);
        try {
            return Integer.parseInt(major);
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException(
                    "Stage 8 Java language level is invalid: " + version, failure);
        }
    }

    private String generatedSourcePolicy() {
        JsonNode policy = document.at("/generated_source_policy/policy");
        if (policy.isTextual() && !policy.textValue().isBlank()) return policy.textValue();
        JsonNode admitted = document.at("/generated_source_policy/generated_sources_admitted");
        if (admitted.isBoolean() && !admitted.booleanValue()) {
            return "EXCLUDED_UNLESS_EXPLICITLY_ADMITTED_AND_REPRODUCIBLE";
        }
        throw new IllegalArgumentException("Stage 8 generated-source policy is absent");
    }

    private String boundHash(String pointer, String runtimeHash, String label) {
        return boundHashOneOf(runtimeHash, label, pointer);
    }

    private String boundHashOneOf(String runtimeHash, String label, String... pointers) {
        for (String pointer : pointers) {
            JsonNode value = document.at(pointer);
            if (!value.isTextual() || value.textValue().isBlank()) continue;
            requireEqual(value.textValue(), runtimeHash, label + " authority binding");
            return value.textValue();
        }
        return runtimeHash;
    }

    static BuildSystem buildSystem(JsonNode document) {
        String value = declaredBuildSystem(document);
        if (value.startsWith("Apache Maven")) return BuildSystem.MAVEN;
        if (value.startsWith("Gradle")) return BuildSystem.GRADLE;
        throw new IllegalArgumentException("Unsupported Stage 8 build system: " + value);
    }

    static List<MavenModuleSpec> mavenModuleSpecs(JsonNode document) {
        JsonNode hardenedModules = document.at("/service_build_boundary/modules");
        if (hardenedModules.isArray()) return hardenedMavenModuleSpecs(document, hardenedModules);

        JsonNode serviceModules = document.at("/service_build_boundary/service_modules");
        if (!serviceModules.isArray()) {
            JsonNode ownership = document.at("/module_ownership/owned_modules");
            if (!ownership.isObject()) {
                throw new IllegalArgumentException("Maven module ownership is absent");
            }
            List<MavenModuleSpec> modules = new ArrayList<>();
            Map<String, JsonNode> services = servicesByModule(document);
            ownership.fields().forEachRemaining(entry -> {
                JsonNode service = services.get(entry.getKey());
                if (service == null) {
                    throw new IllegalArgumentException(
                            "Maven module has no service inventory entry: " + entry.getKey());
                }
                modules.add(new MavenModuleSpec(entry.getKey(), entry.getKey(),
                        requiredText(entry.getValue(), ""),
                        requiredText(service, "/production_source_root"), entry.getKey()));
            });
            return modules.stream().sorted().toList();
        }

        Map<String, JsonNode> services = servicesByModule(document);
        List<MavenModuleSpec> modules = new ArrayList<>();
        for (JsonNode module : serviceModules) {
            String moduleId = requiredText(module, "/module_id");
            JsonNode service = services.get(moduleId);
            if (service == null) {
                throw new IllegalArgumentException(
                        "Maven module has no service inventory entry: " + moduleId);
            }
            String artifact = optionalText(module, "/artifact", moduleId);
            modules.add(new MavenModuleSpec(moduleId,
                    requiredText(module, "/repository_path"), requiredText(module, "/owner"),
                    requiredText(service, "/production_source_root"), artifactId(artifact)));
        }
        return modules.stream().sorted().toList();
    }

    private static List<MavenModuleSpec> hardenedMavenModuleSpecs(
            JsonNode document, JsonNode reactorModules) {
        Map<String, JsonNode> reactor = new java.util.TreeMap<>();
        for (JsonNode module : reactorModules) {
            String id = requiredText(module, "/module_id");
            if (reactor.put(id, module) != null) {
                throw new IllegalArgumentException("Duplicate Maven reactor module: " + id);
            }
        }
        List<MavenModuleSpec> result = new ArrayList<>();
        for (JsonNode service : requiredArray(document, "/service_inventory/services")) {
            String id = requiredText(service, "/module_id");
            String path = requiredText(service, "/module_path");
            requireReactorPath(reactor, id, path);
            result.add(new MavenModuleSpec(id, path, requiredText(service, "/service_id"),
                    requiredText(service, "/source_root"),
                    artifactId(requiredText(service, "/artifact"))));
        }
        for (JsonNode shared : requiredArray(document, "/service_build_boundary/shared_modules")) {
            String id = requiredText(shared, "/module_id");
            String path = requiredText(shared, "/path");
            requireReactorPath(reactor, id, path);
            result.add(new MavenModuleSpec(id, path, "shared-module:" + id,
                    path + "/src/main/java", artifactId(requiredText(shared, "/artifact"))));
        }
        Map<String, MavenModuleSpec> unique = new java.util.TreeMap<>();
        for (MavenModuleSpec module : result) {
            if (unique.put(module.authorityModuleId(), module) != null) {
                throw new IllegalArgumentException(
                        "Duplicate admitted Maven module: " + module.authorityModuleId());
            }
        }
        return List.copyOf(unique.values());
    }

    private static Map<String, JsonNode> servicesByModule(JsonNode document) {
        Map<String, JsonNode> result = new java.util.TreeMap<>();
        for (JsonNode service : requiredArray(document, "/service_inventory/services")) {
            String module = requiredText(service, "/module_id");
            if (result.put(module, service) != null) {
                throw new IllegalArgumentException("Duplicate Maven service module: " + module);
            }
        }
        return Map.copyOf(result);
    }

    private static void requireReactorPath(Map<String, JsonNode> reactor, String id, String path) {
        JsonNode module = reactor.get(id);
        if (module == null) {
            throw new IllegalArgumentException("Admitted Maven module is absent from reactor: " + id);
        }
        requireEqual(path, requiredText(module, "/path"), "Maven reactor module path");
    }

    private static String artifactId(String coordinate) {
        String[] fields = coordinate.split(":", -1);
        return fields.length >= 2 && !fields[1].isBlank() ? fields[1] : coordinate;
    }

    private static String declaredBuildSystem(JsonNode document) {
        return textOneOf(document, "/module_ownership/build_system",
                "/service_build_boundary/build_unit/build_system",
                "/service_build_boundary/build_units/0/build_system",
                "/service_build_boundary/build_system");
    }

    private static String textOneOf(JsonNode document, String... pointers) {
        for (String pointer : pointers) {
            JsonNode value = document.at(pointer);
            if (value.isTextual() && !value.textValue().isBlank()) return value.textValue();
        }
        throw new IllegalArgumentException("Missing Stage 8 text: " + String.join(" or ", pointers));
    }

    private static int positiveLanguageLevel(String value) {
        try {
            int level = Integer.parseInt(value);
            if (level > 0) return level;
        } catch (NumberFormatException ignored) {
            // Report the common closed failure below.
        }
        throw new IllegalArgumentException("Stage 8 Java language level is invalid: " + value);
    }

    record MavenModuleSpec(String authorityModuleId, String repositoryPath, String ownerId,
                           String productionJavaRoot, String mavenArtifactId)
            implements Comparable<MavenModuleSpec> {
        @Override public int compareTo(MavenModuleSpec other) {
            return authorityModuleId.compareTo(other.authorityModuleId);
        }
    }

    private static String optionalText(JsonNode document, String pointer, String defaultValue) {
        JsonNode value = document.at(pointer);
        if (value.isMissingNode() || value.isNull()) return defaultValue;
        if (!value.isTextual() || value.textValue().isBlank()) {
            throw new IllegalArgumentException("Invalid Stage 8 text: " + pointer);
        }
        return value.textValue();
    }

    private void requirePass(String label, String... pointers) {
        for (String pointer : pointers) {
            JsonNode value = document.at(pointer);
            if (value.isTextual()) {
                requireEqual("PASS", value.textValue(), label);
                return;
            }
        }
        throw new IllegalArgumentException("Missing Stage 8 PASS state: " + label);
    }

    private String optionalText(String pointer, String defaultValue) {
        JsonNode value = document.at(pointer);
        if (value.isMissingNode() || value.isNull()) return defaultValue;
        if (!value.isTextual() || value.textValue().isBlank()) {
            throw new IllegalArgumentException("Invalid Stage 8 text: " + pointer);
        }
        return value.textValue();
    }

    private static int integer(JsonNode node, String pointer) {
        JsonNode value = node.at(pointer);
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 0) {
            throw new IllegalArgumentException("Missing Stage 8 authority integer: " + pointer);
        }
        return value.intValue();
    }

    private static long longValue(JsonNode node, String pointer) {
        JsonNode value = node.at(pointer);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 0) {
            throw new IllegalArgumentException("Missing Stage 8 authority long: " + pointer);
        }
        return value.longValue();
    }

    private String text(String pointer) { return requiredText(document, pointer); }

    private int integer(String pointer) {
        JsonNode value = document.at(pointer);
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 0) {
            throw new IllegalArgumentException("Missing Stage 8 authority integer: " + pointer);
        }
        return value.intValue();
    }

    private int optionalInteger(String pointer, int defaultValue) {
        return document.at(pointer).isMissingNode() ? defaultValue : integer(pointer);
    }

    private long longValue(String pointer) {
        JsonNode value = document.at(pointer);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 0) {
            throw new IllegalArgumentException("Missing Stage 8 authority long: " + pointer);
        }
        return value.longValue();
    }

    private long optionalLong(String pointer, long defaultValue) {
        return document.at(pointer).isMissingNode() ? defaultValue : longValue(pointer);
    }

    private boolean booleanValue(String pointer) {
        JsonNode value = document.at(pointer);
        if (!value.isBoolean()) throw new IllegalArgumentException("Missing Stage 8 boolean: " + pointer);
        return value.booleanValue();
    }

    private boolean optionalBoolean(String pointer, boolean defaultValue) {
        return document.at(pointer).isMissingNode() ? defaultValue : booleanValue(pointer);
    }

    private static JsonNode requiredArray(JsonNode root, String pointer) {
        JsonNode value = pointer.isEmpty() ? root : root.at(pointer);
        if (!value.isArray()) throw new IllegalArgumentException("Missing Stage 8 array: " + pointer);
        return value;
    }

    private static String requiredText(JsonNode root, String pointer) {
        JsonNode value = pointer.isEmpty() ? root : root.at(pointer);
        if (!value.isTextual() || value.textValue().isBlank()) {
            throw new IllegalArgumentException("Missing Stage 8 text: " + pointer);
        }
        return value.textValue();
    }

    private static Path resolve(Path root, String relative) {
        Path path = root.resolve(relative.replace('/', java.io.File.separatorChar)).normalize();
        if (!path.startsWith(root)) throw new IllegalArgumentException("Authority path escapes repository: " + relative);
        return path;
    }

    private static void requireEqual(String expected, String actual, String label) {
        if (!expected.equals(actual)) {
            throw new IllegalArgumentException(label + " differs: expected " + expected + " but was " + actual);
        }
    }
}
