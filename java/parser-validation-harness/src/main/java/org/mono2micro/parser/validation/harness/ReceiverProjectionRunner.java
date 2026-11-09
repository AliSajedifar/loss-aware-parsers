package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.serialization.BundleSerializer;
import org.mono2micro.parser.serialization.ValidatedBundleFile;

/** Generic create-once runner for adding receiver projections beside existing declared views. */
public final class ReceiverProjectionRunner {
    private static final List<String> DECLARED_FILES = List.of(
            "project-structure.json", "methods.jsonl", "invocations.jsonl",
            "method-dependencies.jsonl", "class-dependencies.jsonl",
            "package-dependencies.jsonl", "evidence-quality.json");

    private final ObjectMapper json = new ObjectMapper()
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    public static void main(String[] args) throws Exception {
        if (args.length != 3)
            throw new IllegalArgumentException(
                    "Expected <canonical-bundle.json> <declared-derived-directory> <new-output-root>");
        new ReceiverProjectionRunner().execute(Path.of(args[0]), Path.of(args[1]), Path.of(args[2]));
    }

    public ProjectionOutcome execute(Path canonicalInput, Path declaredInput, Path outputInput) throws Exception {
        Path canonical = canonicalInput.toAbsolutePath().normalize();
        Path declared = declaredInput.toAbsolutePath().normalize();
        Path output = outputInput.toAbsolutePath().normalize();
        if (!Files.isRegularFile(canonical)) throw new IllegalArgumentException("Canonical bundle is missing");
        if (!Files.isDirectory(declared)) throw new IllegalArgumentException("Declared projection is missing");
        if (Files.exists(output)) throw new IllegalArgumentException("Create-once output already exists: " + output);

        ReceiverAwareGraphProjector projector = new ReceiverAwareGraphProjector();
        // Two complete independent in-process projections are still produced and still compared,
        // but the first is serialised and released before the second is built, so only one
        // projection and one parsed bundle are resident at a time. Retaining the canonical bytes,
        // a parsed bundle and two projections together does not scale with subject size.
        Path work = repeatabilityWorkRoot(output);
        Files.createDirectories(work);
        Path firstSerialization = Files.createTempFile(work, "first-", ".json");
        Path secondSerialization = null;
        try {
            ProjectionPass first = projectAndSerialize(canonical, firstSerialization, projector);
            secondSerialization = Files.createTempFile(work, "second-", ".json");
            // The second projection reuses the readback-validated bundle that the published counts
            // are read from, so the canonical bundle is parsed and validated twice rather than
            // three times while the two projections stay independent: the first is built from its
            // own parse of the published file.
            ValidatedBundleFile validated = new BundleSerializer().readValidatedFile(canonical);
            ReceiverAwareProjection projection = projector.projectValidated(validated.document());
            writeSerialized(secondSerialization, projection);
            if (!first.sha256().equals(validated.sha256())
                    || first.byteLength() != validated.byteLength())
                throw new IllegalArgumentException("Canonical bundle changed between validated projections");
            if (Files.mismatch(firstSerialization, secondSerialization) != -1L)
                throw new IllegalArgumentException("Repeated in-process projection differs");
            Files.deleteIfExists(firstSerialization);
            Files.deleteIfExists(secondSerialization);
            secondSerialization = null;
            return publish(declared, output, validated, projection);
        } finally {
            if (secondSerialization != null) Files.deleteIfExists(secondSerialization);
            Files.deleteIfExists(firstSerialization);
            deleteIfEmpty(work);
            deleteIfEmpty(work.getParent());
        }
    }

    private ProjectionPass projectAndSerialize(Path canonical, Path target,
                                                ReceiverAwareGraphProjector projector) throws Exception {
        ValidatedBundleFile validated = new BundleSerializer().readValidatedFile(canonical);
        writeSerialized(target, projector.projectValidated(validated.document()));
        return new ProjectionPass(validated.sha256(), validated.byteLength());
    }

    private Path repeatabilityWorkRoot(Path output) {
        return output.getParent().resolve(".work").resolve("receiver-projection-repeatability-"
                + Integer.toUnsignedString(output.toString().hashCode(), 16));
    }

    private void deleteIfEmpty(Path directory) throws Exception {
        if (directory == null || !Files.isDirectory(directory)) return;
        try (var children = Files.list(directory)) {
            if (children.findAny().isEmpty()) Files.deleteIfExists(directory);
        }
    }

    private void writeSerialized(Path target, Object value) throws Exception {
        try (var stream = new java.io.BufferedOutputStream(Files.newOutputStream(target))) {
            json.writeValue(stream, value);
        }
    }

    private ProjectionOutcome publish(Path declared, Path output, ValidatedBundleFile validatedFile,
                                      ReceiverAwareProjection projection) throws Exception {
        JsonNode validated = validatedFile.document();
        String canonicalHash = validatedFile.sha256();

        Path derived = output.resolve("derived");
        Files.createDirectories(derived);
        Map<String, String> declaredHashes = new TreeMap<>();
        for (String name : DECLARED_FILES) {
            Path source = declared.resolve(name);
            if (!Files.isRegularFile(source)) throw new IllegalArgumentException("Missing declared file: " + name);
            String hash = Hashing.sha256HexOfFile(source);
            Files.copy(source, derived.resolve(name), StandardCopyOption.COPY_ATTRIBUTES);
            String copiedHash = Hashing.sha256HexOfFile(derived.resolve(name));
            if (!hash.equals(copiedHash)) throw new IllegalArgumentException("Declared graph copy changed: " + name);
            declaredHashes.put(name, hash);
        }
        new ReceiverAwareProjectionWriter().writeCreateOnce(derived, projection);

        Map<String, Long> resolutionCounts = new TreeMap<>();
        for (JsonNode site : validated.path("invocation_sites"))
            resolutionCounts.merge(site.at("/declared_target/status").asText(), 1L, Long::sum);
        Map<String, Object> counts = new TreeMap<>();
        counts.put("architectural_class_dependencies", projection.architecturalClassDependencies().size());
        counts.put("architectural_dependencies", projection.architecturalDependencies().size());
        counts.put("architectural_package_dependencies", projection.architecturalPackageDependencies().size());
        counts.put("declared_class_dependencies", countLines(declared.resolve("class-dependencies.jsonl")));
        counts.put("declared_method_dependencies", countLines(declared.resolve("method-dependencies.jsonl")));
        counts.put("declared_package_dependencies", countLines(declared.resolve("package-dependencies.jsonl")));
        counts.put("receiver_class_dependencies", projection.receiverClassDependencies().size());
        counts.put("receiver_dependencies", projection.receiverDependencies().size());
        counts.put("receiver_package_dependencies", projection.receiverPackageDependencies().size());

        Map<String, Object> validation = new TreeMap<>();
        validation.put("canonical_bundle_sha256", canonicalHash);
        validation.put("canonical_bundle_unchanged", true);
        validation.put("counts", counts);
        validation.put("declared_file_sha256", declaredHashes);
        validation.put("declared_graph_unchanged", true);
        validation.put("overall_status", "PASS");
        validation.put("projection_repeatability", "BYTE_IDENTICAL_BY_TEST_AND_VALUE_IDENTICAL_IN_PROCESS");
        validation.put("resolution_counts", resolutionCounts);
        validation.put("schema_version", validated.at("/analysis/schema_version").asText());
        validation.put("silent_loss_count", validated.at("/coverage/silent_loss_count").asLong());
        writePretty(output.resolve("projection-validation.json"), validation);
        writeChecksums(output);

        System.out.println("RECEIVER_PROJECTION_SUCCESS");
        counts.forEach((key, value) -> System.out.println(key.toUpperCase() + " " + value));
        System.out.println("CANONICAL_SHA256 " + canonicalHash);
        return new ProjectionOutcome(validated.path("java_types").size(),
                validated.at("/analysis/schema_version").asText(), canonicalHash, Map.copyOf(counts));
    }

    private long countLines(Path path) throws Exception {
        try (var lines = Files.lines(path, StandardCharsets.UTF_8)) {
            return lines.count();
        }
    }

    private void writePretty(Path path, Object value) throws Exception {
        Files.write(path, json.writerWithDefaultPrettyPrinter().writeValueAsBytes(value),
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    private void writeChecksums(Path output) throws Exception {
        List<Path> files;
        try (var stream = Files.walk(output)) {
            files = stream.filter(Files::isRegularFile)
                    .filter(path -> !path.equals(output.resolve("SHA256SUMS")))
                    .sorted(Comparator.comparing(path -> output.relativize(path).toString().replace('\\', '/')))
                    .toList();
        }
        List<String> lines = new ArrayList<>();
        for (Path file : files) lines.add(Hashing.sha256HexOfFile(file) + "  "
                + output.relativize(file).toString().replace('\\', '/'));
        Files.writeString(output.resolve("SHA256SUMS"), String.join("\n", lines) + "\n",
                StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    public record ProjectionOutcome(int includedTypeCount, String schemaVersion,
                                    String canonicalSha256, Map<String, Object> counts) { }

    private record ProjectionPass(String sha256, long byteLength) { }
}
