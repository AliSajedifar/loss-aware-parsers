package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.mono2micro.parser.intake.AuthorityBoundBuildRootSliceIntake;
import org.mono2micro.parser.intake.AuthorityBoundBuildRootSliceRequest;
import org.mono2micro.parser.repository.BuildSystem;

/**
 * One immutable, build-neutral public subject boundary shared by semantic analysis and
 * SERVICE_DEPENDENCY. V6 is loaded only through this explicit package-index contract; legacy
 * authorities remain on their explicitly versioned loaders.
 */
public final class Stage8SubjectAuthorityComposite {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path repositoryRoot;
    private final Path packageIndex;
    private final Path authorityFile;
    private final Path validationFile;
    private final Path checkout;
    private final JsonNode source;
    private final JsonNode authority;
    private final List<BuildRoot> buildRoots;
    private final Map<String, ServiceOwnership> services;
    private final Map<String, SourceOwnership> sources;
    private final List<CrossBuildDependency> crossBuildDependencies;
    private final PackageVerification packageVerification;

    private Stage8SubjectAuthorityComposite(
            Path repositoryRoot, Path packageIndex, Path authorityFile, Path validationFile,
            Path checkout, JsonNode source, JsonNode authority, List<BuildRoot> buildRoots,
            Map<String, ServiceOwnership> services, Map<String, SourceOwnership> sources,
            List<CrossBuildDependency> crossBuildDependencies,
            PackageVerification packageVerification) {
        this.repositoryRoot = repositoryRoot;
        this.packageIndex = packageIndex;
        this.authorityFile = authorityFile;
        this.validationFile = validationFile;
        this.checkout = checkout;
        this.source = source;
        this.authority = authority;
        this.buildRoots = List.copyOf(buildRoots);
        this.services = Map.copyOf(services);
        this.sources = Map.copyOf(sources);
        this.crossBuildDependencies = List.copyOf(crossBuildDependencies);
        this.packageVerification = packageVerification;
    }

    public static Stage8SubjectAuthorityComposite load(
            Path repositoryRoot, Path explicitPackageIndex, Path exactCheckout) throws Exception {
        return loadInternal(repositoryRoot, explicitPackageIndex, exactCheckout, null);
    }

    /** Applies a final-campaign scope projection without rewriting any historical package byte. */
    public static Stage8SubjectAuthorityComposite loadProjected(
            Path repositoryRoot, Path explicitPackageIndex, Path exactCheckout,
            Path scopeProjection) throws Exception {
        return loadInternal(repositoryRoot, explicitPackageIndex, exactCheckout, scopeProjection);
    }

    private static Stage8SubjectAuthorityComposite loadInternal(
            Path repositoryRoot, Path explicitPackageIndex, Path exactCheckout,
            Path scopeProjection) throws Exception {
        Path repo = repositoryRoot.toAbsolutePath().normalize();
        Path index = explicitPackageIndex.toAbsolutePath().normalize();
        Path checkout = exactCheckout.toAbsolutePath().normalize();
        PackageVerification verified = validatePackage(repo, index);
        JsonNode source = JSON.readTree(Files.readAllBytes(verified.packageSource()));
        if (scopeProjection != null) {
            source = applyScopeProjection(source, index, scopeProjection);
        }
        JsonNode authority = JSON.readTree(Files.readAllBytes(verified.authority()));
        maximumHeapBytes(authority);
        Path declaredCheckout = Path.of(text(source, "/subject/checkout"))
                .toAbsolutePath().normalize();
        require(checkout.equals(declaredCheckout) && Files.isDirectory(checkout),
                "Exact sealed subject checkout differs");
        equal(text(source, "/subject/revision"), git(checkout, "rev-parse", "HEAD"),
                "subject revision");
        equal(text(source, "/subject/tree"), git(checkout, "rev-parse", "HEAD^{tree}"),
                "subject tree");
        require(git(checkout, "status", "--porcelain", "--untracked-files=no").isBlank(),
                "Subject checkout has tracked changes");

        List<BuildRoot> roots = new ArrayList<>();
        Map<String, ServiceOwnership> services = new TreeMap<>();
        Map<String, SourceOwnership> sourceOwners = new TreeMap<>();
        for (JsonNode value : source.at("/build_model/roots")) {
            String rootPath = text(value, "/path");
            BuildSystem system = BuildSystem.valueOf(text(value, "/system"));
            int rootLanguageLevel = value.path("language_level").canConvertToInt()
                    ? integer(value, "/language_level")
                    : integer(source, "/build_model/language_level");
            List<AuthorityBoundBuildRootSliceRequest.SealedFile> descriptors = new ArrayList<>();
            value.path("descriptors").forEach(file -> descriptors.add(
                    new AuthorityBoundBuildRootSliceRequest.SealedFile(
                            text(file, "/path"), nonNegativeLong(file, "/bytes"),
                            text(file, "/sha256"))));
            List<AuthorityBoundBuildRootSliceRequest.Module> modules = new ArrayList<>();
            value.path("modules").forEach(module -> modules.add(
                    new AuthorityBoundBuildRootSliceRequest.Module(
                            text(module, "/authority_module_id"), text(module, "/repository_path"),
                            text(module, "/service_id"), strings(module.path("source_roots")),
                            module.path("language_level").canConvertToInt()
                                    ? integer(module, "/language_level") : rootLanguageLevel,
                            integers(module.path("classpath_ordinals")))));
            List<AuthorityBoundBuildRootSliceRequest.SealedSource> sealedSources = new ArrayList<>();
            value.path("sources").forEach(file -> sealedSources.add(
                    new AuthorityBoundBuildRootSliceRequest.SealedSource(
                            text(file, "/path"), text(file, "/authority_module_id"),
                            nonNegativeLong(file, "/bytes"), text(file, "/sha256"),
                            text(file, "/provenance"))));
            List<AuthorityBoundBuildRootSliceRequest.ClasspathEntry> classpath = new ArrayList<>();
            value.path("classpath").forEach(file -> classpath.add(
                    new AuthorityBoundBuildRootSliceRequest.ClasspathEntry(
                            integer(file, "/ordinal"), text(file, "/relative_path"),
                            nonNegativeLong(file, "/bytes"), text(file, "/sha256"),
                            text(file, "/coordinate"))));
            List<AuthorityBoundBuildRootSliceRequest.ModuleDependency> sameBuild =
                    new ArrayList<>();
            value.path("same_build_dependencies").forEach(dependency -> sameBuild.add(
                    new AuthorityBoundBuildRootSliceRequest.ModuleDependency(
                            text(dependency, "/source_module_id"),
                            text(dependency, "/target_module_id"))));
            AuthorityBoundBuildRootSliceRequest request = new AuthorityBoundBuildRootSliceRequest(
                    checkout, text(source, "/subject/repository"), text(source, "/subject/revision"),
                    text(source, "/subject/tree"), rootPath, system, text(value, "/version"),
                    rootLanguageLevel, descriptors, modules,
                    sealedSources, Path.of(text(value, "/classpath_root")), classpath, sameBuild,
                    text(value, "/generated_source_policy"), text(value, "/semantic_key"));
            if (scopeProjection != null) request = rekeyProjectedRequest(request);
            BuildRoot buildRoot = new BuildRoot(rootPath, system, text(value, "/classification"),
                    text(value, "/admission"), request);
            roots.add(buildRoot);
            for (var module : modules) {
                if (!module.serviceId().startsWith("resolution-only:")) {
                    if (services.putIfAbsent(module.serviceId(), new ServiceOwnership(
                            module.serviceId(), module.authorityModuleId(), rootPath, system,
                            module.sourceRoots())) != null) {
                        throw new IllegalArgumentException("Duplicate service ownership: "
                                + module.serviceId());
                    }
                }
            }
            for (var file : sealedSources) {
                String service = modules.stream()
                        .filter(module -> module.authorityModuleId().equals(file.authorityModuleId()))
                        .map(AuthorityBoundBuildRootSliceRequest.Module::serviceId).findFirst()
                        .orElseThrow();
                if (sourceOwners.putIfAbsent(file.path(), new SourceOwnership(
                        file.path(), service, file.authorityModuleId(), rootPath)) != null) {
                    throw new IllegalArgumentException("Ambiguous source ownership: " + file.path());
                }
            }
        }
        roots.sort(java.util.Comparator.comparing(BuildRoot::path));
        require(!roots.isEmpty() && !services.isEmpty(), "Subject ownership closure is empty");
        JsonNode declaredRootCount = source.at("/build_model/root_count");
        if (declaredRootCount.isIntegralNumber()) {
            require(declaredRootCount.asInt() == roots.size(),
                    "Declared build-root inventory differs");
        }
        JsonNode declaredMavenCount = source.at("/build_model/maven_root_count");
        if (declaredMavenCount.isIntegralNumber()) {
            require(declaredMavenCount.asInt() == roots.stream()
                            .filter(value -> value.system() == BuildSystem.MAVEN).count(),
                    "Declared Maven-root inventory differs");
        }
        JsonNode declaredGradleCount = source.at("/build_model/gradle_root_count");
        if (declaredGradleCount.isIntegralNumber()) {
            require(declaredGradleCount.asInt() == roots.stream()
                            .filter(value -> value.system() == BuildSystem.GRADLE).count(),
                    "Declared Gradle-root inventory differs");
        }
        List<CrossBuildDependency> cross = new ArrayList<>();
        source.at("/build_model/cross_build_dependencies").forEach(value -> cross.add(
                new CrossBuildDependency(text(value, "/source_module_id"),
                        text(value, "/target_module_id"))));
        return new Stage8SubjectAuthorityComposite(repo, index, verified.authority(),
                verified.validation(), checkout, source, authority, roots, services, sourceOwners,
                cross, verified);
    }

    private static JsonNode applyScopeProjection(JsonNode historicalSource, Path packageIndex,
                                                 Path projectionFile) throws Exception {
        Path projectionPath = projectionFile.toAbsolutePath().normalize();
        require(Files.isRegularFile(projectionPath, LinkOption.NOFOLLOW_LINKS)
                        && !Files.isSymbolicLink(projectionPath),
                "Final-campaign scope projection is absent or linked");
        JsonNode projection = JSON.readTree(Files.readAllBytes(projectionPath));
        equal("final-campaign-composite-scope-projection-v1",
                text(projection, "/projection_contract"), "scope projection contract");
        equal(SubjectAuthorityApprovalV2Codec.sha256Hex(Files.readAllBytes(packageIndex)),
                text(projection, "/historical_package_index/sha256"),
                "scope projection package-index hash");
        equal(text(historicalSource, "/subject/id"), text(projection, "/subject/id"),
                "scope projection subject id");
        equal(text(historicalSource, "/subject/revision"),
                text(projection, "/subject/revision"), "scope projection revision");
        equal(text(historicalSource, "/subject/tree"), text(projection, "/subject/tree"),
                "scope projection tree");
        int languageLevel = integer(projection, "/language_level");
        require(languageLevel >= 8, "Scope projection language level is invalid");
        ObjectNode projected = historicalSource.deepCopy();
        ObjectNode buildModel = (ObjectNode) projected.at("/build_model");
        require(!buildModel.isMissingNode(), "Historical build model is absent");
        JsonNode historicalLevel = buildModel.get("language_level");
        if (historicalLevel == null) buildModel.put("language_level", languageLevel);
        else require(historicalLevel.canConvertToInt()
                        && historicalLevel.intValue() == languageLevel,
                "Scope projection changes an existing language level");

        Map<String, Integer> projectedUnits = new TreeMap<>();
        JsonNode units = projection.path("build_units");
        require(units.isArray(), "Scope projection build units are absent");
        units.forEach(value -> {
            String id = text(value, "/id");
            int level = integer(value, "/language_level");
            require(projectedUnits.putIfAbsent(id, level) == null,
                    "Scope projection build unit is duplicated");
        });
        Set<String> observed = new HashSet<>();
        for (JsonNode root : projected.at("/build_model/roots")) {
            ObjectNode mutableRoot = (ObjectNode) root;
            JsonNode rootLevel = mutableRoot.get("language_level");
            if (rootLevel == null) mutableRoot.put("language_level", languageLevel);
            else require(rootLevel.canConvertToInt(), "Build-root language level is malformed");
            List<Integer> rootClasspathOrdinals = new ArrayList<>();
            root.path("classpath").forEach(value -> {
                projectClasspathCoordinate((ObjectNode) value);
                rootClasspathOrdinals.add(integer(value, "/ordinal"));
            });
            boolean singleModuleRoot = root.path("modules").size() == 1;
            for (JsonNode module : root.path("modules")) {
                String id = text(module, "/authority_module_id");
                Integer expected = projectedUnits.get(id);
                require(expected != null, "Scope projection build unit is absent: " + id);
                int actual = projectLanguageLevel((ObjectNode) module, expected, id);
                require(expected == actual,
                        "Scope projection build-unit language level differs: " + id);
                projectClasspathOrdinals((ObjectNode) module, rootClasspathOrdinals,
                        singleModuleRoot, id);
                observed.add(id);
            }
            root.path("sources").forEach(value ->
                    projectSourceProvenance((ObjectNode) value));
        }
        equal(projectedUnits.keySet(), observed, "scope projection build-unit inventory");
        return projected;
    }

    static int projectLanguageLevel(ObjectNode module, int projectedLevel, String moduleId) {
        JsonNode historical = module.get("language_level");
        if (historical == null) {
            module.put("language_level", projectedLevel);
            return projectedLevel;
        }
        require(historical.canConvertToInt(),
                "Build-unit language level is malformed: " + moduleId);
        return historical.intValue();
    }

    static void projectClasspathOrdinals(ObjectNode module, List<Integer> rootOrdinals,
                                         boolean singleModuleRoot, String moduleId) {
        JsonNode historical = module.get("classpath_ordinals");
        if (historical != null) {
            require(historical.isArray(),
                    "Build-unit classpath ordinals are malformed: " + moduleId);
            return;
        }
        require(singleModuleRoot,
                "Cannot project a shared build-root classpath onto multiple modules: " + moduleId);
        ArrayNode projected = module.putArray("classpath_ordinals");
        rootOrdinals.forEach(projected::add);
    }

    static void projectSourceProvenance(ObjectNode source) {
        JsonNode historical = source.get("provenance");
        if (historical == null) {
            source.put("provenance", AuthorityBoundBuildRootSliceRequest.SealedSource
                    .AUTHORITY_DECLARED_PRODUCTION);
            return;
        }
        require(historical.isTextual() && !historical.textValue().isBlank(),
                "Source provenance is malformed");
    }

    static void projectClasspathCoordinate(ObjectNode classpathEntry) {
        JsonNode historical = classpathEntry.get("coordinate");
        if (historical == null) {
            classpathEntry.put("coordinate", "content:sha256:"
                    + text(classpathEntry, "/sha256"));
            return;
        }
        require(historical.isTextual() && !historical.textValue().isBlank(),
                "Classpath coordinate is malformed");
    }

    static AuthorityBoundBuildRootSliceRequest rekeyProjectedRequest(
            AuthorityBoundBuildRootSliceRequest historical) {
        String projectedSemanticKey = AuthorityBoundBuildRootSliceIntake.semanticKey(historical);
        if (projectedSemanticKey.equals(historical.semanticKey())) return historical;
        return new AuthorityBoundBuildRootSliceRequest(
                historical.repositoryPath(), historical.repositoryKey(),
                historical.expectedCommit(), historical.expectedGitTree(), historical.buildRoot(),
                historical.buildSystem(), historical.buildToolVersion(), historical.languageLevel(),
                historical.descriptors(), historical.modules(), historical.sources(),
                historical.classpathRoot(), historical.classpath(),
                historical.sameBuildDependencies(), historical.generatedSourcePolicy(),
                projectedSemanticKey);
    }

    public SubjectAuthorityApprovalV2Validator.Expectation approvalExpectation(
            Path independentReview) throws Exception {
        Map<String, String> inventories = new TreeMap<>();
        for (String key : List.of("root_inventory", "service_inventory", "source_ownership",
                "build_inventory", "classpath_inventory", "generated_source_inventory",
                "communication_inventory")) {
            Path file = resolveRepository(text(source, "/scientific_scope/" + key));
            inventories.put(key, SubjectAuthorityApprovalV2Codec.sha256Hex(Files.readAllBytes(file)));
        }
        return new SubjectAuthorityApprovalV2Validator.Expectation(
                subjectId(), authorityId(), authorityVersion(), binding(authorityFile),
                SubjectAuthorityApprovalV2Codec.sha256Hex(
                        SubjectAuthorityApprovalV2Codec.canonicalBytes(authority)),
                binding(packageIndex), binding(validationFile),
                independentReview == null ? null : binding(independentReview.toAbsolutePath().normalize()),
                revision(), tree(), inventories, communicationTypes(), subjectRuleIds());
    }

    private SubjectAuthorityApprovalV2Writer.FileBinding binding(Path file) throws Exception {
        Path normalized = file.toAbsolutePath().normalize();
        require(normalized.startsWith(repositoryRoot) && Files.isRegularFile(normalized),
                "Approval-bound file is absent or outside repository");
        return new SubjectAuthorityApprovalV2Writer.FileBinding(
                repositoryRoot.relativize(normalized).toString().replace('\\', '/'),
                Files.size(normalized),
                SubjectAuthorityApprovalV2Codec.sha256Hex(Files.readAllBytes(normalized)));
    }

    private Path resolveRepository(String relative) {
        Path result = repositoryRoot.resolve(relative.replace('/', java.io.File.separatorChar)).normalize();
        require(result.startsWith(repositoryRoot), "Subject path escapes repository");
        return result;
    }

    public Path repositoryRoot() { return repositoryRoot; }
    public Path packageIndex() { return packageIndex; }
    public Path authorityFile() { return authorityFile; }
    public Path validationFile() { return validationFile; }
    public Path checkout() { return checkout; }
    public String subjectId() { return text(source, "/subject/id"); }
    public String subjectName() { return text(source, "/subject/name"); }
    public String repositoryIdentity() { return text(source, "/subject/repository"); }
    public String revision() { return text(source, "/subject/revision"); }
    public String tree() { return text(source, "/subject/tree"); }
    public String authorityId() { return text(authority, "/authority_id"); }
    public String authorityVersion() { return text(authority, "/authority_version"); }
    public String authorityFileSha256() throws Exception {
        return SubjectAuthorityApprovalV2Codec.sha256Hex(Files.readAllBytes(authorityFile));
    }
    public String authorityPayloadSha256() throws Exception {
        return SubjectAuthorityApprovalV2Codec.sha256Hex(
                SubjectAuthorityApprovalV2Codec.canonicalBytes(authority));
    }
    public String packageIndexSha256() throws Exception {
        return SubjectAuthorityApprovalV2Codec.sha256Hex(Files.readAllBytes(packageIndex));
    }
    public String validationFileSha256() throws Exception {
        return SubjectAuthorityApprovalV2Codec.sha256Hex(Files.readAllBytes(validationFile));
    }
    /** A defensive copy for build-neutral downstream adapters; callers cannot alter custody. */
    public JsonNode packageSourceDocument() { return source.deepCopy(); }
    /** A defensive copy for build-neutral downstream adapters; callers cannot alter custody. */
    public JsonNode authorityDocument() { return authority.deepCopy(); }

    public long maximumHeapBytes() { return maximumHeapBytes(authority); }

    static long maximumHeapBytes(JsonNode authority) {
        JsonNode value = authority.at("/execution_controls/maximum_heap_bytes");
        if (value.isMissingNode()) return 0L;
        require(value.isIntegralNumber() && value.canConvertToLong() && value.longValue() > 0L,
                "Authority maximum_heap_bytes must be a positive integral long");
        return value.longValue();
    }
    public List<String> communicationTypes() { return strings(source.at("/scientific_scope/communication_types")); }
    public List<String> subjectRuleIds() { return strings(source.at("/scientific_scope/subject_rule_ids")); }
    public List<BuildRoot> buildRoots() { return buildRoots; }
    public Map<String, ServiceOwnership> services() { return services; }
    public Map<String, SourceOwnership> sources() { return sources; }
    public List<CrossBuildDependency> crossBuildDependencies() { return crossBuildDependencies; }
    public PackageVerification packageVerification() { return packageVerification; }

    private static PackageVerification validatePackage(Path repo, Path index) throws Exception {
        JsonNode document = JSON.readTree(Files.readAllBytes(index));
        String contract = text(document, "/contract");
        require(contract.equals("stage-8-microservice-subject-authority-package-index-v2")
                        || contract.matches("stage-8-[a-z0-9-]+-authority-package-index-v[0-9]+"),
                "Unsupported exact subject-authority package-index contract");
        require(document.get("root_artifact") == null && document.get("root_path") == null,
                "Generic external package root must not be self-declared");
        equal("EXPLICIT_INVOCATION_PATH", text(document, "/root_model"), "root model");
        JsonNode members = document.path("active_artifacts");
        require(members.isArray() && members.size() == integer(document, "/active_artifact_count"),
                "Generic package membership differs");
        Map<String, JsonNode> active = new TreeMap<>();
        Set<String> exactPaths = new HashSet<>();
        Set<String> foldedPaths = new HashSet<>();
        StringBuilder packageRows = new StringBuilder();
        for (JsonNode member : members) {
            String relative = text(member, "/path").replace('\\', '/');
            require(!relative.startsWith("/") && !relative.matches("^[A-Za-z]:.*")
                            && !relative.contains(".."), "Unsafe member path");
            Path file = repo.resolve(relative).normalize();
            require(file.startsWith(repo)
                            && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                            && !Files.isSymbolicLink(file), "Generic member is absent or linked");
            long bytes = Files.size(file);
            String sha256 = SubjectAuthorityApprovalV2Codec.sha256Hex(Files.readAllBytes(file));
            require(bytes == nonNegativeLong(member, "/bytes")
                            && sha256.equals(text(member, "/sha256")),
                    "Generic member bytes differ");
            require(exactPaths.add(relative)
                            && foldedPaths.add(relative.toLowerCase(Locale.ROOT)),
                    "Duplicate generic member path");
            require(active.putIfAbsent(text(member, "/role") + "\0" + relative, member) == null,
                    "Duplicate generic member");
            packageRows.append(relative).append('\t').append(bytes).append('\t')
                    .append(sha256).append('\n');
        }
        JsonNode packageSet = document.path("package_set_sha256");
        if (packageSet.isTextual()) {
            equal(packageSet.asText(), SubjectAuthorityApprovalV2Codec.sha256Hex(
                    packageRows.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                    "package-set digest");
        }
        Path source = genericSeal(repo, document.path("package_source"), "PACKAGE_SOURCE", active);
        Path authority = genericSeal(repo, document.path("authority"), "SUBJECT_AUTHORITY", active);
        Path validation = genericSeal(repo, document.path("validation"), "TECHNICAL_VALIDATION", active);
        JsonNode sourceDocument = JSON.readTree(Files.readAllBytes(source));
        JsonNode authorityDocument = JSON.readTree(Files.readAllBytes(authority));
        JsonNode validationDocument = JSON.readTree(Files.readAllBytes(validation));
        verifyDeclaredIdentity(document, sourceDocument, authorityDocument);
        verifyNormativeMembership(sourceDocument, exactPaths);
        verifyEmbeddedSeal(repo, authorityDocument.path("package_source"), source);
        verifyEmbeddedSeal(repo, validationDocument.path("package_source"), source);
        verifyEmbeddedSeal(repo, validationDocument.path("authority"), authority);
        List<Path> activeFiles = exactPaths.stream()
                .map(value -> repo.resolve(value.replace('/', java.io.File.separatorChar)).normalize())
                .sorted().toList();
        return new PackageVerification("PASS", source, authority, validation, activeFiles,
                Map.of("ALGORITHM", "STAGE8_CONTRACT_DRIVEN_EXACT_INDEX",
                        "CONTRACT", contract,
                        "ARTIFACTS", Integer.toString(members.size())));
    }

    private static void verifyDeclaredIdentity(
            JsonNode index, JsonNode source, JsonNode authority) {
        for (String field : List.of("id", "revision", "tree")) {
            JsonNode declared = index.path(field.equals("id") ? "subject_id" : field);
            JsonNode sourceValue = source.at("/subject/" + field);
            if (declared.isTextual()) {
                require(sourceValue.isTextual() && declared.asText().equals(sourceValue.asText()),
                        "Package/source subject " + field + " differs");
            }
            JsonNode authorityValue = authority.at("/subject/" + field);
            if (authorityValue.isTextual()) {
                require(sourceValue.isTextual()
                                && authorityValue.asText().equals(sourceValue.asText()),
                        "Authority/source subject " + field + " differs");
            }
        }
    }

    private static void verifyNormativeMembership(JsonNode source, Set<String> activePaths) {
        JsonNode normative = source.at("/package/normative_artifact_paths");
        if (!normative.isArray()) return;
        Set<String> declared = new HashSet<>();
        normative.forEach(value -> {
            require(value.isTextual() && declared.add(value.asText().replace('\\', '/')),
                    "Malformed or duplicate normative artifact path");
        });
        equal(activePaths, declared, "normative artifact membership");
    }

    private static void verifyEmbeddedSeal(Path repo, JsonNode seal, Path expected) {
        if (!seal.isObject() || !seal.path("path").isTextual()) return;
        String relative = text(seal, "/path").replace('\\', '/');
        Path bound = repo.resolve(relative).normalize();
        require(bound.equals(expected), "Embedded package binding path differs");
        JsonNode bytes = seal.path("bytes");
        JsonNode sha256 = seal.path("sha256");
        try {
            if (bytes.isIntegralNumber()) {
                require(bytes.asLong() == Files.size(expected),
                        "Embedded package binding length differs");
            }
            if (sha256.isTextual()) {
                equal(sha256.asText(), SubjectAuthorityApprovalV2Codec.sha256Hex(
                        Files.readAllBytes(expected)), "embedded package binding hash");
            }
        } catch (java.io.IOException exception) {
            throw new IllegalArgumentException("Embedded package binding cannot be read", exception);
        }
    }

    private static Path genericSeal(Path repo, JsonNode seal, String role,
                                    Map<String, JsonNode> active) {
        String relative = text(seal, "/path").replace('\\', '/');
        JsonNode member = active.get(role + "\0" + relative);
        require(member != null && nonNegativeLong(member, "/bytes") == nonNegativeLong(seal, "/bytes")
                        && text(member, "/sha256").equals(text(seal, "/sha256")),
                "Generic bound member differs");
        return repo.resolve(relative).normalize();
    }

    private static List<String> strings(JsonNode values) {
        require(values.isArray(), "Expected an array");
        List<String> result = new ArrayList<>();
        values.forEach(value -> { require(value.isTextual(), "Expected array text"); result.add(value.asText()); });
        return List.copyOf(result);
    }
    private static List<Integer> integers(JsonNode values) {
        require(values.isArray(), "Expected an integer array");
        List<Integer> result = new ArrayList<>();
        values.forEach(value -> { require(value.canConvertToInt(), "Expected array integer"); result.add(value.asInt()); });
        return List.copyOf(result);
    }
    private static String text(JsonNode value, String pointer) {
        JsonNode node = value.at(pointer); require(node.isTextual() && !node.asText().isBlank(), "Missing text: " + pointer); return node.asText();
    }
    private static int integer(JsonNode value, String pointer) {
        JsonNode node = value.at(pointer); require(node.canConvertToInt(), "Missing integer: " + pointer); return node.asInt();
    }
    private static long nonNegativeLong(JsonNode value, String pointer) {
        JsonNode node = value.at(pointer); require(node.isIntegralNumber() && node.asLong() >= 0, "Missing length: " + pointer); return node.asLong();
    }
    private static String git(Path repository, String... arguments) throws Exception {
        List<String> command = new ArrayList<>(); command.add("git"); command.add("-c");
        command.add("safe.directory=" + repository); command.add("-C");
        command.add(repository.toString()); command.addAll(List.of(arguments));
        BoundedProcessRunner.Result result = BoundedProcessRunner.run(command);
        String output = result.outputUtf8().trim();
        if (!result.successful())
            throw new IllegalArgumentException("Git identity failed: " + output);
        return output;
    }
    private static void equal(Object expected, Object actual, String label) {
        if (!expected.equals(actual)) throw new IllegalArgumentException(label + " differs");
    }
    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }

    public record BuildRoot(String path, BuildSystem system, String classification,
                            String admission, AuthorityBoundBuildRootSliceRequest request) { }
    public record ServiceOwnership(String serviceId, String authorityModuleId, String buildRoot,
                                   BuildSystem buildSystem, List<String> sourceRoots) {
        public ServiceOwnership { sourceRoots = List.copyOf(sourceRoots); }
    }
    public record SourceOwnership(String path, String serviceId, String authorityModuleId,
                                  String buildRoot) { }
    public record CrossBuildDependency(String sourceAuthorityModuleId,
                                       String targetAuthorityModuleId) { }
    public record PackageVerification(String status, Path packageSource, Path authority,
                                      Path validation, List<Path> activeFiles,
                                      Map<String, String> normalizedFields) {
        public PackageVerification {
            activeFiles = activeFiles.stream().map(value -> value.toAbsolutePath().normalize())
                    .distinct().sorted().toList();
            normalizedFields = Map.copyOf(normalizedFields);
        }
    }
}
