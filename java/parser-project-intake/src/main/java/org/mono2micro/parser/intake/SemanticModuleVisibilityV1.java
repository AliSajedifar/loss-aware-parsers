package org.mono2micro.parser.intake;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.project.BuildUnit;
import org.mono2micro.parser.project.SourceRoot;

/**
 * Relocatable, build-tool-neutral evidence for the exact visibility used by every semantic module.
 * Operational classpath paths are deliberately absent: only coordinate/content identities enter
 * this scientific member.
 */
public final class SemanticModuleVisibilityV1 {
    public static final String FILE_NAME = "semantic-module-visibility-v1.json";
    public static final String VERSION = "semantic-module-visibility-v1";
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES);

    private SemanticModuleVisibilityV1() { }

    /**
     * Creates visibility evidence for a repository-neutral, one-module qualification fixture.
     * The all-zero revision/tree are explicit non-scientific sentinels, never accepted subject
     * identities. Canonical payload and extension bytes still come from the real frontend path.
     */
    public static Contract neutralFixture(String profileId, String analysisId, String snapshotId,
                                          String buildUnitId, String modulePath, int javaLevel,
                                          List<Root> roots, List<String> sourceFileIds,
                                          String fixtureContentSha256) {
        requireSha256(fixtureContentSha256, "fixtureContentSha256");
        String moduleId = "semantic-module:" + Hashing.sha256Hex(
                snapshotId + "\n" + buildUnitId + "\n" + modulePath);
        List<String> provenance = List.of(
                "build-model@sha256:" + fixtureContentSha256,
                "classpath-manifest@sha256:" + Hashing.sha256Hex("neutral-empty-classpath"),
                "dependency-closure@sha256:" + Hashing.sha256Hex("neutral-no-dependencies"),
                "repository-content@sha256:" + fixtureContentSha256).stream().sorted().toList();
        SemanticModule unsigned = new SemanticModule(moduleId, "pending", buildUnitId,
                relative(modulePath, "modulePath"), "MANUAL", javaLevel, javaLevel,
                roots.stream().sorted(java.util.Comparator.comparing(Root::rootId)).toList(),
                List.of(), sourceFileIds.stream().distinct().sorted().toList(), List.of(),
                List.of(), List.of(), provenance);
        Contract contract = new Contract(VERSION, profileId, analysisId, snapshotId,
                "0".repeat(40), "0".repeat(40),
                List.of(unsigned.withSemanticKey(moduleKey(unsigned))));
        validate(contract);
        return contract;
    }

    public static Contract produce(String profileId, String analysisId,
                                   SemanticProjectIntake intake) throws IOException {
        requireText(profileId, "profileId");
        requireText(analysisId, "analysisId");
        Objects.requireNonNull(intake, "intake");
        SemanticBuildMetadata metadata = intake.buildMetadata();
        if (metadata.moduleOwnership().isEmpty())
            throw invalid("Semantic module inventory is empty");
        if (!metadata.moduleClasspaths().keySet().equals(metadata.moduleOwnership().keySet()))
            throw invalid("Exact module classpaths do not cover the semantic module inventory");

        Map<String, String> artifactIdentities = CanonicalClasspathIdentity.resolve(metadata);
        Map<String, BuildUnit> units = new TreeMap<>();
        intake.projectModel().buildUnits().forEach(unit -> {
            if (units.putIfAbsent(unit.id(), unit) != null)
                throw invalid("Duplicate BuildUnit ID: " + unit.id());
        });
        Map<String, SourceInventoryEntry> sources = new HashMap<>();
        intake.sourceInventory().entries().forEach(source -> sources.put(source.sourceId(), source));

        List<SemanticModule> modules = new ArrayList<>();
        for (String moduleId : metadata.moduleOwnership().keySet().stream().sorted().toList()) {
            String unitId = metadata.moduleBuildUnits().get(moduleId);
            if (unitId == null && units.size() == 1) unitId = units.keySet().iterator().next();
            BuildUnit unit = units.get(unitId);
            if (unit == null) throw invalid("Semantic module has no owning BuildUnit: " + moduleId);
            String modulePath = metadata.modulePaths().get(moduleId);
            if (modulePath == null && metadata.moduleOwnership().size() == 1) modulePath = unit.path();
            modulePath = relative(modulePath, "module path");

            Set<String> declaredRootPaths = new HashSet<>(metadata.moduleSourceRoots()
                    .getOrDefault(moduleId, List.of()));
            if (declaredRootPaths.isEmpty()) {
                metadata.sourceOwnership().forEach((sourceId, owner) -> {
                    if (moduleId.equals(owner)) {
                        SourceInventoryEntry source = sources.get(sourceId);
                        if (source == null) throw invalid("Source ownership is stale: " + sourceId);
                        declaredRootPaths.add(source.sourceRootPath());
                    }
                });
            }
            Map<String, SourceRoot> unitRoots = new TreeMap<>();
            unit.sourceRoots().forEach(root -> unitRoots.put(root.path(), root));
            List<Root> admittedRoots = declaredRootPaths.stream().sorted().map(path -> {
                SourceRoot root = unitRoots.get(path);
                if (root == null) throw invalid("Module source root is outside its BuildUnit: " + path);
                return new Root(root.id(), relative(root.path(), "source root"), root.role().name(),
                        root.origin().name());
            }).toList();
            List<String> sourceFileIds = metadata.sourceOwnership().entrySet().stream()
                    .filter(entry -> moduleId.equals(entry.getValue())).map(Map.Entry::getKey)
                    .sorted().toList();
            for (String sourceFileId : sourceFileIds) {
                SourceInventoryEntry source = sources.get(sourceFileId);
                if (source == null || !declaredRootPaths.contains(source.sourceRootPath()))
                    throw invalid("Source is not owned by exactly one module root: " + sourceFileId);
            }

            List<String> sameBuild = new ArrayList<>();
            List<String> crossBuild = new ArrayList<>();
            for (String dependency : metadata.moduleDependencies().getOrDefault(moduleId, List.of())) {
                String dependencyUnit = metadata.moduleBuildUnits().get(dependency);
                if (dependencyUnit == null && units.size() == 1) dependencyUnit = unitId;
                if (unitId.equals(dependencyUnit)) sameBuild.add(dependency);
                else crossBuild.add(dependency);
            }
            List<String> declaredCross = metadata.crossBuildDependencies()
                    .getOrDefault(moduleId, List.of());
            if (!declaredCross.isEmpty() && !Set.copyOf(declaredCross).equals(Set.copyOf(crossBuild)))
                throw invalid("Admitted cross-build dependency evidence differs: " + moduleId);

            List<ClasspathEntry> classpath = new ArrayList<>();
            List<String> operational = metadata.moduleClasspaths().get(moduleId);
            Set<String> seen = new HashSet<>();
            for (int ordinal = 0; ordinal < operational.size(); ordinal++) {
                String entry = operational.get(ordinal);
                if (!seen.add(entry)) throw invalid("Duplicate module classpath entry: " + moduleId);
                String identity = artifactIdentities.get(entry);
                if (identity == null) throw invalid("Module classpath entry lacks identity: " + moduleId);
                int marker = identity.lastIndexOf("@sha256:");
                String origin = identity.substring(0, marker);
                String sha256 = identity.substring(marker + "@sha256:".length());
                classpath.add(new ClasspathEntry(ordinal, origin, sha256));
            }
            int javaLevel = metadata.moduleLanguageLevels().getOrDefault(moduleId, unit.languageLevel());
            List<String> provenance = List.of(
                    "build-model@sha256:" + metadata.buildModelHash(),
                    "classpath-manifest@sha256:" + metadata.classpathManifestHash(),
                    "dependency-closure@sha256:" + metadata.dependencyClosureHash(),
                    "repository-content@sha256:" + intake.repositorySnapshot().contentManifestHash());
            SemanticModule unsigned = new SemanticModule(moduleId, "pending", unitId, modulePath,
                    unit.buildSystem().name(), javaLevel, javaLevel, admittedRoots,
                    admittedRoots.isEmpty() ? List.of(modulePath) : List.of(), sourceFileIds,
                    sameBuild.stream().distinct().sorted().toList(),
                    crossBuild.stream().distinct().sorted().toList(), List.copyOf(classpath),
                    provenance);
            modules.add(unsigned.withSemanticKey(moduleKey(unsigned)));
        }
        Contract contract = new Contract(VERSION, profileId, analysisId,
                intake.repositorySnapshot().snapshotId(), intake.repositorySnapshot().commit(),
                intake.repositorySnapshot().gitTree(), List.copyOf(modules));
        validate(contract);
        return contract;
    }

    /**
     * Visibility for the Stage 7 intake's declared single Maven build unit. This is an explicit
     * assembly route, not an empty-inventory fallback in produce() or a modification of the
     * intake used for parsing. Multi-module/project-union inputs must use produce().
     */
    public static Contract produceSingleMavenUnit(String profileId, String analysisId,
                                                  SemanticProjectIntake intake) throws IOException {
        var metadata = intake.buildMetadata();
        if (intake.projectModel().buildUnits().size() != 1
                || !intake.projectModel().dependencyEdges().isEmpty()
                || !metadata.moduleOwnership().isEmpty() || !metadata.sourceOwnership().isEmpty()
                || !metadata.dependencyOwnership().isEmpty()
                || !metadata.moduleDependencies().isEmpty() || !metadata.moduleClasspaths().isEmpty())
            throw invalid("Single Maven visibility requires the exact legacy single-unit inventory");
        BuildUnit unit = intake.projectModel().buildUnits().getFirst();
        if (unit.buildSystem() != org.mono2micro.parser.repository.BuildSystem.MAVEN
                || metadata.buildSystem() != unit.buildSystem() || !unit.dependencyEdges().isEmpty()
                || unit.languageLevel() != metadata.languageLevel()
                || !unit.environment().classpath().equals(metadata.orderedClasspath())
                || !unit.environment().modulePath().isEmpty())
            throw invalid("Single Maven visibility differs from the declared build environment");
        Map<String, SourceRoot> roots = new TreeMap<>();
        for (SourceRoot root : unit.sourceRoots()) {
            if (root.inclusion() != org.mono2micro.parser.scope.ScopeInclusion.INCLUDED
                    || roots.putIfAbsent(root.path(), root) != null)
                throw invalid("Single Maven visibility requires exact admitted roots");
        }
        for (SourceInventoryEntry source : intake.sourceInventory().entries()) {
            SourceRoot root = roots.get(source.sourceRootPath());
            if (root == null || source.role() != root.role())
                throw invalid("Single Maven source is outside its declared root: " + source.sourceId());
        }
        List<Root> admitted = roots.values().stream().map(root -> new Root(root.id(), root.path(),
                root.role().name(), root.origin().name())).toList();
        Map<String,String> identities = CanonicalClasspathIdentity.resolve(metadata);
        List<ClasspathEntry> classpath = new ArrayList<>();
        for (String entry : metadata.orderedClasspath()) {
            String identity = identities.get(entry);
            int marker = identity.lastIndexOf("@sha256:");
            classpath.add(new ClasspathEntry(classpath.size(), identity.substring(0, marker),
                    identity.substring(marker + "@sha256:".length())));
        }
        String moduleId = new org.mono2micro.parser.identity.CanonicalProjectIdentities(
                new org.mono2micro.parser.identity.IdentityService()).buildModuleId(unit.id(), unit.path());
        List<String> provenance = List.of("build-model@sha256:" + metadata.buildModelHash(),
                "classpath-manifest@sha256:" + metadata.classpathManifestHash(),
                "dependency-closure@sha256:" + metadata.dependencyClosureHash(),
                "repository-content@sha256:" + intake.repositorySnapshot().contentManifestHash())
                .stream().sorted().toList();
        SemanticModule unsigned = new SemanticModule(moduleId, "pending", unit.id(), unit.path(),
                unit.buildSystem().name(), unit.languageLevel(), unit.languageLevel(), admitted,
                admitted.isEmpty() ? List.of(unit.path()) : List.of(),
                intake.sourceInventory().entries().stream().map(SourceInventoryEntry::sourceId).sorted().toList(),
                List.of(), List.of(), classpath, provenance);
        Contract contract = new Contract(VERSION, profileId, analysisId,
                intake.repositorySnapshot().snapshotId(), intake.repositorySnapshot().commit(),
                intake.repositorySnapshot().gitTree(), List.of(unsigned.withSemanticKey(moduleKey(unsigned))));
        validate(contract);
        return contract;
    }

    public static void writeNew(Path path, Contract contract) throws IOException {
        validate(contract);
        Path target = path.toAbsolutePath().normalize();
        if (target.getParent() != null) Files.createDirectories(target.getParent());
        Files.write(target, bytes(contract), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    public static byte[] bytes(Contract contract) throws IOException {
        validate(contract);
        return JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(contract);
    }

    public static Contract read(Path path) throws IOException {
        Path input = path.toAbsolutePath().normalize();
        if (!Files.isRegularFile(input, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(input))
            throw invalid("Semantic-module visibility member is absent or linked: " + input);
        byte[] raw = Files.readAllBytes(input);
        Contract contract = JSON.readValue(raw, Contract.class);
        validate(contract);
        if (!java.util.Arrays.equals(raw, bytes(contract)))
            throw invalid("Semantic-module visibility bytes are not deterministic");
        return contract;
    }

    public static void validate(Contract contract) {
        Objects.requireNonNull(contract, "contract");
        if (!VERSION.equals(contract.contractVersion())) throw invalid("Visibility version differs");
        requireText(contract.profileId(), "profileId");
        requireText(contract.baseAnalysisId(), "baseAnalysisId");
        requireText(contract.repositorySnapshotId(), "repositorySnapshotId");
        requireSha1(contract.repositoryCommit(), "repositoryCommit");
        requireSha1(contract.repositoryTree(), "repositoryTree");
        if (contract.modules() == null || contract.modules().isEmpty())
            throw invalid("Semantic-module visibility has no modules");
        List<String> moduleIds = contract.modules().stream().map(SemanticModule::semanticModuleId)
                .toList();
        if (new HashSet<>(moduleIds).size() != moduleIds.size()
                || !moduleIds.equals(moduleIds.stream().sorted().toList()))
            throw invalid("Semantic-module rows must be unique and sorted");
        Set<String> knownModules = Set.copyOf(moduleIds);
        Set<String> sourceFiles = new HashSet<>();
        for (SemanticModule module : contract.modules()) {
            requireText(module.semanticModuleId(), "semanticModuleId");
            requireText(module.owningBuildUnitId(), "owningBuildUnitId");
            relative(module.modulePath(), "modulePath");
            requireText(module.buildSystem(), "buildSystem");
            if (module.javaLevel() < 8 || module.javaLevel() > 21
                    || module.compilerLevel() < 8 || module.compilerLevel() > 21)
                throw invalid("Unsupported module Java/compiler level");
            requireUniqueSorted(module.sourceFileIds(), "source-file ownership");
            for (String source : module.sourceFileIds())
                if (!sourceFiles.add(source)) throw invalid("Source file has multiple module owners: " + source);
            requireUniqueSorted(module.directSameBuildDependencies(), "same-build dependencies");
            requireUniqueSorted(module.admittedCrossBuildDependencies(), "cross-build dependencies");
            if (!knownModules.containsAll(module.directSameBuildDependencies())
                    || !knownModules.containsAll(module.admittedCrossBuildDependencies()))
                throw invalid("Module dependency targets an unknown module");
            validateRoots(module.admittedSourceRoots());
            requireUniqueSorted(module.resolutionOnlyRoots(), "resolution-only roots");
            module.resolutionOnlyRoots().forEach(value -> relative(value, "resolution-only root"));
            for (int index = 0; index < module.externalClasspath().size(); index++) {
                ClasspathEntry entry = module.externalClasspath().get(index);
                if (entry.ordinal() != index) throw invalid("Classpath ordinals are not exact");
                requireText(entry.origin(), "classpath origin");
                if (looksAbsolute(entry.origin())) throw invalid("Absolute classpath origin is forbidden");
                requireSha256(entry.artifactSha256(), "artifactSha256");
            }
            requireUniqueSorted(module.provenanceReferences(), "provenance references");
            module.provenanceReferences().forEach(value -> {
                if (!value.matches("[a-z-]+@sha256:[0-9a-f]{64}"))
                    throw invalid("Invalid provenance reference: " + value);
            });
            if (!moduleKey(module).equals(module.semanticKey()))
                throw invalid("Semantic-module key differs: " + module.semanticModuleId());
        }
    }

    private static void validateRoots(List<Root> roots) {
        if (roots == null) throw invalid("Admitted source roots are absent");
        List<String> ids = roots.stream().map(Root::rootId).toList();
        if (new HashSet<>(ids).size() != ids.size()) throw invalid("Duplicate admitted source root");
        for (Root root : roots) {
            requireText(root.rootId(), "rootId");
            relative(root.path(), "root path");
            requireText(root.role(), "root role");
            requireText(root.origin(), "root origin");
        }
    }

    private static String moduleKey(SemanticModule value) {
        StringBuilder rows = new StringBuilder();
        rows.append(value.semanticModuleId()).append('\n')
                .append(value.owningBuildUnitId()).append('\n').append(value.modulePath()).append('\n')
                .append(value.buildSystem()).append('\n').append(value.javaLevel()).append('\n')
                .append(value.compilerLevel()).append('\n');
        value.admittedSourceRoots().forEach(root -> rows.append("R\t").append(root.rootId())
                .append('\t').append(root.path()).append('\t').append(root.role()).append('\t')
                .append(root.origin()).append('\n'));
        value.resolutionOnlyRoots().forEach(root -> rows.append("O\t").append(root).append('\n'));
        value.sourceFileIds().forEach(source -> rows.append("S\t").append(source).append('\n'));
        value.directSameBuildDependencies().forEach(dependency -> rows.append("D\t")
                .append(dependency).append('\n'));
        value.admittedCrossBuildDependencies().forEach(dependency -> rows.append("X\t")
                .append(dependency).append('\n'));
        value.externalClasspath().forEach(entry -> rows.append("C\t").append(entry.ordinal())
                .append('\t').append(entry.origin()).append('\t').append(entry.artifactSha256())
                .append('\n'));
        value.provenanceReferences().forEach(reference -> rows.append("P\t")
                .append(reference).append('\n'));
        return "semantic-module:" + Hashing.sha256Hex(rows.toString());
    }

    private static void requireUniqueSorted(List<String> values, String label) {
        if (values == null) throw invalid(label + " are absent");
        values.forEach(value -> requireText(value, label));
        if (new HashSet<>(values).size() != values.size()
                || !values.equals(values.stream().sorted().toList()))
            throw invalid(label + " must be unique and sorted");
    }

    private static String relative(String value, String label) {
        requireText(value, label);
        String canonical = value.replace('\\', '/');
        if (".".equals(canonical)) return canonical;
        Path path = Path.of(canonical).normalize();
        if (path.isAbsolute() || canonical.matches("^[A-Za-z]:.*") || path.startsWith("..")
                || canonical.startsWith("/") || !canonical.equals(path.toString().replace('\\', '/')))
            throw invalid(label + " must be canonical and repository-relative: " + value);
        return canonical;
    }

    private static boolean looksAbsolute(String value) {
        return value.startsWith("/") || value.startsWith("\\")
                || value.matches("^[A-Za-z]:[\\\\/].*");
    }

    private static String requireText(String value, String label) {
        if (value == null || value.isBlank()) throw invalid(label + " is required");
        return value;
    }

    private static String requireSha1(String value, String label) {
        if (value == null || !value.matches("[0-9a-f]{40}")) throw invalid(label + " must be SHA-1");
        return value;
    }

    private static String requireSha256(String value, String label) {
        if (value == null || !value.matches("[0-9a-f]{64}")) throw invalid(label + " must be SHA-256");
        return value;
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }

    public record Contract(String contractVersion, String profileId, String baseAnalysisId,
                           String repositorySnapshotId, String repositoryCommit,
                           String repositoryTree, List<SemanticModule> modules) {
        public Contract {
            modules = modules == null ? null : List.copyOf(modules);
        }
    }

    public record SemanticModule(String semanticModuleId, String semanticKey,
                                 String owningBuildUnitId, String modulePath, String buildSystem,
                                 int javaLevel, int compilerLevel, List<Root> admittedSourceRoots,
                                 List<String> resolutionOnlyRoots, List<String> sourceFileIds,
                                 List<String> directSameBuildDependencies,
                                 List<String> admittedCrossBuildDependencies,
                                 List<ClasspathEntry> externalClasspath,
                                 List<String> provenanceReferences) {
        public SemanticModule {
            admittedSourceRoots = copy(admittedSourceRoots);
            resolutionOnlyRoots = copy(resolutionOnlyRoots);
            sourceFileIds = copy(sourceFileIds);
            directSameBuildDependencies = copy(directSameBuildDependencies);
            admittedCrossBuildDependencies = copy(admittedCrossBuildDependencies);
            externalClasspath = copy(externalClasspath);
            provenanceReferences = copy(provenanceReferences);
        }

        private SemanticModule withSemanticKey(String key) {
            return new SemanticModule(semanticModuleId, key, owningBuildUnitId, modulePath,
                    buildSystem, javaLevel, compilerLevel, admittedSourceRoots,
                    resolutionOnlyRoots, sourceFileIds, directSameBuildDependencies,
                    admittedCrossBuildDependencies, externalClasspath, provenanceReferences);
        }
    }

    public record Root(String rootId, String path, String role, String origin) { }
    public record ClasspathEntry(int ordinal, String origin, String artifactSha256) { }

    private static <T> List<T> copy(List<T> values) {
        return values == null ? null : List.copyOf(values);
    }
}
