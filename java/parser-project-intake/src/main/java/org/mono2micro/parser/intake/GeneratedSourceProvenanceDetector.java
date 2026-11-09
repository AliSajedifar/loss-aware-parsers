package org.mono2micro.parser.intake;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.jar.JarFile;
import org.mono2micro.parser.contract.GeneratedSourceProvenanceManifest;
import org.mono2micro.parser.contract.GeneratedSourceProvenanceManifest.ProcessorArtifact;
import org.mono2micro.parser.project.BuildUnit;
import org.mono2micro.parser.repository.BuildSystem;

/** Discovers processor declarations without executing processors or admitting generated Java. */
public final class GeneratedSourceProvenanceDetector {
    private static final String PROCESSOR_SERVICE =
            "META-INF/services/javax.annotation.processing.Processor";

    private GeneratedSourceProvenanceDetector() { }

    public static GeneratedSourceProvenanceManifest inspect(
            SemanticBuildMetadata metadata, JavaPathScopeLedger scopeLedger) throws IOException {
        return inspect(metadata, scopeLedger, metadata.orderedClasspath(),
                metadata.buildSystem(), ".");
    }

    public static GeneratedSourceProvenanceManifest inspect(
            SemanticBuildMetadata metadata, JavaPathScopeLedger scopeLedger,
            BuildUnit buildUnit) throws IOException {
        return inspect(metadata, scopeLedger, buildUnit.environment().classpath(),
                buildUnit.buildSystem(), buildUnit.path());
    }

    private static GeneratedSourceProvenanceManifest inspect(
            SemanticBuildMetadata metadata, JavaPathScopeLedger scopeLedger,
            List<String> operationalClasspath, BuildSystem buildSystem,
            String buildUnitPath) throws IOException {
        return inspect(CanonicalClasspathIdentity.resolve(metadata), operationalClasspath, buildSystem,
                buildUnitPath, generatedSlice(scopeLedger, buildUnitPath));
    }

    private static GeneratedSourceProvenanceManifest inspect(
            Map<String, String> origins, List<String> operationalClasspath, BuildSystem buildSystem,
            String buildUnitPath, GeneratedSlice generatedSlice) throws IOException {
        List<ProcessorArtifact> processors = new ArrayList<>();
        for (String operational : operationalClasspath) {
            Path artifact = Path.of(operational).toAbsolutePath().normalize();
            if (!Files.isRegularFile(artifact, LinkOption.NOFOLLOW_LINKS)
                    || !artifact.getFileName().toString().toLowerCase(java.util.Locale.ROOT)
                    .endsWith(".jar")) continue;
            try (JarFile jar = new JarFile(artifact.toFile(), false)) {
                var service = jar.getJarEntry(PROCESSOR_SERVICE);
                if (service == null) continue;
                List<String> implementations = new ArrayList<>();
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                        jar.getInputStream(service), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        String value = line.replaceFirst("#.*$", "").strip();
                        if (!value.isEmpty()) implementations.add(value);
                    }
                }
                if (!implementations.isEmpty())
                    processors.add(new ProcessorArtifact(origins.get(operational), implementations));
            }
        }
        List<String> generated = generatedSlice.paths();
        List<String> roots = generatedSlice.roots();
        if (!processors.isEmpty() && roots.isEmpty()) {
            String relative = buildSystem == BuildSystem.MAVEN
                    ? "target/generated-sources/annotations"
                    : "build/generated/sources/annotationProcessor/java/main";
            roots = List.of(".".equals(buildUnitPath) ? relative
                    : buildUnitPath.replace('\\', '/') + "/" + relative);
        }
        return GeneratedSourceProvenanceManifest.of(processors, roots, generated);
    }

    /**
     * Prepares immutable ledger work for one serial intake. Mutable classpath artifacts are
     * still inspected afresh on every call; no size/mtime or path-only artifact cache is used.
     */
    public static Prepared prepare(SemanticBuildMetadata metadata, JavaPathScopeLedger scopeLedger,
                                   List<BuildUnit> buildUnits) throws IOException {
        return new Prepared(metadata, scopeLedger, buildUnits);
    }

    public static final class Prepared {
        private final SemanticBuildMetadata metadata;
        private final Map<String, String> declaredOrigins;
        private final GeneratedSlice repositorySlice;
        private final Map<BuildUnit, GeneratedSlice> unitSlices;
        private final Map<BuildUnit, GeneratedSourceProvenanceManifest> immutableManifests =
                new java.util.HashMap<>();

        private Prepared(SemanticBuildMetadata metadata, JavaPathScopeLedger ledger,
                         List<BuildUnit> units) throws IOException {
            this.metadata = metadata;
            // resolve() observes no filesystem bytes only when every origin is declared.
            declaredOrigins = metadata.classpathOrigins().keySet().containsAll(metadata.orderedClasspath())
                    ? CanonicalClasspathIdentity.resolve(metadata) : null;
            repositorySlice = generatedSlice(ledger, ".");
            Map<BuildUnit, GeneratedSlice> slices = new java.util.HashMap<>();
            for (BuildUnit unit : units) slices.put(unit, generatedSlice(ledger, unit.path()));
            unitSlices = Map.copyOf(slices);
        }

        public Map<String, String> canonicalOrigins() throws IOException {
            return declaredOrigins == null ? CanonicalClasspathIdentity.resolve(metadata) : declaredOrigins;
        }

        public GeneratedSourceProvenanceManifest inspectRepository() throws IOException {
            return GeneratedSourceProvenanceDetector.inspect(canonicalOrigins(), metadata.orderedClasspath(),
                    metadata.buildSystem(), ".", repositorySlice);
        }

        public GeneratedSourceProvenanceManifest inspect(BuildUnit unit) throws IOException {
            GeneratedSlice slice = unitSlices.get(unit);
            if (slice == null) throw new IllegalArgumentException("BuildUnit differs from prepared intake");
            // Only this case has no mutable filesystem dependency or fresh origin check to skip.
            if (declaredOrigins != null && unit.environment().classpath().isEmpty()) {
                return immutableManifests.computeIfAbsent(unit, ignored ->
                        GeneratedSourceProvenanceManifest.of(List.of(), slice.roots(), slice.paths()));
            }
            return GeneratedSourceProvenanceDetector.inspect(canonicalOrigins(),
                    unit.environment().classpath(), unit.buildSystem(), unit.path(), slice);
        }
    }

    private record GeneratedSlice(List<String> paths, List<String> roots) { }

    private static GeneratedSlice generatedSlice(JavaPathScopeLedger ledger, String unitPath) {
        List<String> paths = ledger.entries().stream()
                .filter(entry -> entry.terminal() == JavaPathScopeTerminal.EXCLUDED_GENERATED)
                .filter(entry -> withinBuildUnit(entry.path(), unitPath))
                .map(JavaPathScopeEntry::path).toList();
        return new GeneratedSlice(paths, generatedRoots(paths));
    }

    private static List<String> generatedRoots(List<String> paths) {
        return paths.stream().map(path -> GeneratedSourceProvenanceManifest
                .of(List.of(), List.of(path)).generatedSourceRoots().getFirst())
                .distinct().sorted().toList();
    }

    private static boolean withinBuildUnit(String path, String buildUnitPath) {
        String normalized = path.replace('\\', '/');
        String root = buildUnitPath.replace('\\', '/');
        return ".".equals(root) || normalized.equals(root) || normalized.startsWith(root + "/");
    }
}
