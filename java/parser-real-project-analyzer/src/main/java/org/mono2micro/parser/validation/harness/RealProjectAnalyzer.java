package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.mono2micro.decomposition.DecompositionBaselineRunner;
import org.mono2micro.parser.validation.harness.ReceiverProjectionRunner.ProjectionOutcome;

/**
 * Subject-neutral Stage 7 executable. Its only scientific input is one sealed Subject Authority file.
 *
 * <p>With a single argument the whole workflow is produced inside the authority output root, which
 * is the behaviour every earlier subject executed. With an optional second argument one
 * {@link Stage7Checkpoint} is produced on its own: each checkpoint consumes its predecessor
 * read-only, publishes into its own create-once root declared by the authority, and is
 * independently resumable, so a downstream defect never forces the expensive upstream stages to be
 * recomputed. The checkpoint boundary is operational only; it changes no analysed evidence and no
 * produced scientific byte.
 */
public final class RealProjectAnalyzer {
    private static final String ANALYSIS_PACKAGE_DESCRIPTOR = "analysis-package.json";
    private static final String PROJECTION_PACKAGE_DESCRIPTOR = "projection-package.json";
    private static final String DECOMPOSITION_PACKAGE_DESCRIPTOR = "decomposition-package.json";
    private static final String INPUT_MANIFEST = "input-manifest.json";
    private static final String RECEIVER_PROJECTION_DIRECTORY = "receiver-projection";
    private static final String DECOMPOSITION_DIRECTORY = "decomposition-baseline";

    private final ObjectMapper json = new ObjectMapper()
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    private final List<Map<String, Object>> phases = new ArrayList<>();
    private final AuthorityRuntimeVerifier runtimeVerifier;

    public RealProjectAnalyzer() {
        this(new AuthorityRuntimeVerifier());
    }

    RealProjectAnalyzer(AuthorityRuntimeVerifier runtimeVerifier) {
        this.runtimeVerifier = java.util.Objects.requireNonNull(runtimeVerifier, "runtimeVerifier");
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1 || args.length > 2) {
            throw new IllegalArgumentException("Expected one subject authority path and an optional "
                    + "checkpoint name: <subject-authority.yaml> [checkpoint]");
        }
        SubjectAuthority authority = SubjectAuthority.load(Path.of(args[0]));
        RealProjectAnalyzer analyzer = new RealProjectAnalyzer();
        if (args.length == 1) {
            analyzer.run(authority);
            return;
        }
        analyzer.runCheckpoint(authority, Stage7Checkpoint.parse(args[1]));
    }

    void run(Path authorityInput) throws Exception {
        run(SubjectAuthority.load(authorityInput));
    }

    /** Produces the complete workflow inside the single authority output root. */
    void run(SubjectAuthority authority) throws Exception {
        AnalysisPhaseOutcome analyzed = analysisPhase(authority, authority.outputRoot());
        Path output = analyzed.output();
        Path canonical = output.resolve("run-1/canonical-bundle.json");
        Path receiver = output.resolve(RECEIVER_PROJECTION_DIRECTORY);
        ProjectionOutcome projected = projectionPhase(output, canonical, receiver);
        Path decomposition = output.resolve(DECOMPOSITION_DIRECTORY);
        decompositionPhase(receiver, decomposition, projected.includedTypeCount());

        Map<String, Object> summary = new TreeMap<>();
        summary.put("authority_file_sha256", authority.fileSha256());
        summary.put("authority_payload_sha256", authority.payloadSha256());
        summary.put("canonical_bundle", "run-1/canonical-bundle.json");
        summary.put("canonical_bundle_sha256", analyzed.finalization().canonicalSha256());
        summary.put("decomposition_baseline", DECOMPOSITION_DIRECTORY);
        summary.put("decomposition_status", "PASS");
        summary.put("included_type_count", projected.includedTypeCount());
        summary.put("overall_status", "PASS");
        summary.put("receiver_projection", RECEIVER_PROJECTION_DIRECTORY);
        summary.put("receiver_projection_status", "PASS");
        summary.put("repetitions", authority.repetitions());
        summary.put("repository_key", authority.repositoryKey());
        summary.put("schema_version", projected.schemaVersion());
        summary.put("subject_commit", authority.subjectCommit());
        writePretty(output.resolve("execution-summary.json"), summary);
        PackageIntegrity.writeChecksumManifest(output);

        System.out.println("REAL_PROJECT_ANALYZER_SUCCESS");
        System.out.println("OUTPUT_ROOT " + output);
        System.out.println("SCHEMA_VERSION " + projected.schemaVersion());
        System.out.println("INCLUDED_TYPES " + projected.includedTypeCount());
    }

    /** Produces exactly one checkpoint package, consuming its predecessor package read-only. */
    void runCheckpoint(SubjectAuthority authority, Stage7Checkpoint checkpoint) throws Exception {
        switch (checkpoint) {
            case VALIDATED_ANALYSIS_PACKAGE -> analysisCheckpoint(authority);
            case RECEIVER_PROJECTION_PACKAGE -> projectionCheckpoint(authority);
            case DECOMPOSITION_PACKAGE -> decompositionCheckpoint(authority);
            case POST_RUN_INTEGRITY_PACKAGE -> integrityCheckpoint(authority);
        }
    }

    // ---------------------------------------------------------------- checkpoints

    private void analysisCheckpoint(SubjectAuthority authority) throws Exception {
        Path output = authority.checkpointRoot(Stage7Checkpoint.VALIDATED_ANALYSIS_PACKAGE);
        if (!output.equals(authority.outputRoot())) {
            throw new IllegalArgumentException(
                    "The validated analysis package root must equal the authority output root");
        }
        try (CheckpointTransaction transaction = new CheckpointTransaction(output,
                authority.payloadSha256(),
                authority.document().at("/execution_controls/preserve_failed_staging").asBoolean(false))) {
            Path staging = transaction.staging();
            AnalysisPhaseOutcome analyzed = analysisPhase(authority, staging);

            Map<String, Object> descriptor = packageDescriptor(authority,
                    Stage7Checkpoint.VALIDATED_ANALYSIS_PACKAGE, output);
            descriptor.put("canonical_bundle", "run-1/canonical-bundle.json");
            descriptor.put("canonical_bundle_sha256", analyzed.finalization().canonicalSha256());
            descriptor.put("canonical_bundle_bytes", analyzed.finalization().canonicalBytes());
            descriptor.put("included_type_count", analyzed.finalization().includedTypeCount());
            descriptor.put("method_count", analyzed.finalization().methodCount());
            descriptor.put("invocation_count", analyzed.finalization().invocationCount());
            descriptor.put("repetitions", authority.repetitions());
            descriptor.put("repetition_evidence", repetitionEvidence(staging, authority.repetitions()));
            descriptor.put("schema_version", analyzed.finalization().schemaVersion());
            publish(staging, ANALYSIS_PACKAGE_DESCRIPTOR, descriptor);
            transaction.publish();
        }

        System.out.println("CHECKPOINT_SUCCESS " + Stage7Checkpoint.VALIDATED_ANALYSIS_PACKAGE);
        System.out.println("OUTPUT_ROOT " + output);
    }

    private void projectionCheckpoint(SubjectAuthority authority) throws Exception {
        Path analysis = requirePublishedPackage(
                authority.checkpointRoot(Stage7Checkpoint.VALIDATED_ANALYSIS_PACKAGE),
                ANALYSIS_PACKAGE_DESCRIPTOR);
        Map<String, Object> inputManifest = consumeReadOnly(analysis,
                Stage7Checkpoint.VALIDATED_ANALYSIS_PACKAGE, ANALYSIS_PACKAGE_DESCRIPTOR);
        Path output = authority.checkpointRoot(Stage7Checkpoint.RECEIVER_PROJECTION_PACKAGE);
        Path canonical = analysis.resolve("run-1/canonical-bundle.json");
        ProjectionOutcome projected;
        try (CheckpointTransaction transaction = new CheckpointTransaction(output,
                authority.payloadSha256())) {
            Path staging = transaction.staging();
            writePretty(staging.resolve(INPUT_MANIFEST), inputManifest);
            Path receiver = staging.resolve(RECEIVER_PROJECTION_DIRECTORY);
            projected = projectionPhase(analysis, canonical, receiver);

            Map<String, Object> descriptor = packageDescriptor(authority,
                    Stage7Checkpoint.RECEIVER_PROJECTION_PACKAGE, output);
            descriptor.put("canonical_bundle_sha256", projected.canonicalSha256());
            descriptor.put("included_type_count", projected.includedTypeCount());
            descriptor.put("receiver_projection", RECEIVER_PROJECTION_DIRECTORY);
            descriptor.put("receiver_projection_status", "PASS");
            descriptor.put("schema_version", projected.schemaVersion());
            publish(staging, PROJECTION_PACKAGE_DESCRIPTOR, descriptor);
            transaction.publish();
        }

        System.out.println("CHECKPOINT_SUCCESS " + Stage7Checkpoint.RECEIVER_PROJECTION_PACKAGE);
        System.out.println("OUTPUT_ROOT " + output);
        System.out.println("INCLUDED_TYPES " + projected.includedTypeCount());
    }

    private void decompositionCheckpoint(SubjectAuthority authority) throws Exception {
        Path projection = requirePublishedPackage(
                authority.checkpointRoot(Stage7Checkpoint.RECEIVER_PROJECTION_PACKAGE),
                PROJECTION_PACKAGE_DESCRIPTOR);
        Map<String, Object> inputManifest = consumeReadOnly(projection,
                Stage7Checkpoint.RECEIVER_PROJECTION_PACKAGE, PROJECTION_PACKAGE_DESCRIPTOR);
        JsonNode projectionDescriptor = json.readTree(
                Files.readAllBytes(projection.resolve(PROJECTION_PACKAGE_DESCRIPTOR)));
        JsonNode typeCount = projectionDescriptor.path("included_type_count");
        if (!typeCount.isIntegralNumber() || typeCount.asInt() < 1) {
            throw new IllegalArgumentException(
                    "The projection package does not record a usable included type count");
        }
        Path output = authority.checkpointRoot(Stage7Checkpoint.DECOMPOSITION_PACKAGE);
        try (CheckpointTransaction transaction = new CheckpointTransaction(output,
                authority.payloadSha256())) {
            Path staging = transaction.staging();
            writePretty(staging.resolve(INPUT_MANIFEST), inputManifest);
            decompositionPhase(projection.resolve(RECEIVER_PROJECTION_DIRECTORY),
                    staging.resolve(DECOMPOSITION_DIRECTORY), typeCount.asInt());

            Map<String, Object> descriptor = packageDescriptor(authority,
                    Stage7Checkpoint.DECOMPOSITION_PACKAGE, output);
            descriptor.put("decomposition_baseline", DECOMPOSITION_DIRECTORY);
            descriptor.put("decomposition_status", "PASS");
            descriptor.put("included_type_count", typeCount.asInt());
            publish(staging, DECOMPOSITION_PACKAGE_DESCRIPTOR, descriptor);
            transaction.publish();
        }

        System.out.println("CHECKPOINT_SUCCESS " + Stage7Checkpoint.DECOMPOSITION_PACKAGE);
        System.out.println("OUTPUT_ROOT " + output);
    }

    private void integrityCheckpoint(SubjectAuthority authority) throws Exception {
        Map<Stage7Checkpoint, String> descriptors = new LinkedHashMap<>();
        descriptors.put(Stage7Checkpoint.VALIDATED_ANALYSIS_PACKAGE, ANALYSIS_PACKAGE_DESCRIPTOR);
        descriptors.put(Stage7Checkpoint.RECEIVER_PROJECTION_PACKAGE, PROJECTION_PACKAGE_DESCRIPTOR);
        descriptors.put(Stage7Checkpoint.DECOMPOSITION_PACKAGE, DECOMPOSITION_PACKAGE_DESCRIPTOR);

        // Every scientific package is read, hashed, and revalidated before anything is created, so a
        // failed closure never leaves a partially written integrity root behind.
        Map<Stage7Checkpoint, Path> roots = new LinkedHashMap<>();
        Map<Stage7Checkpoint, PackageIntegrity.Inventory> inventories = new LinkedHashMap<>();
        Map<Stage7Checkpoint, List<PackageIntegrity.ManifestReport>> nestedReports =
                new LinkedHashMap<>();
        for (Map.Entry<Stage7Checkpoint, String> entry : descriptors.entrySet()) {
            Stage7Checkpoint checkpoint = entry.getKey();
            Path root = requirePublishedPackage(authority.checkpointRoot(checkpoint), entry.getValue());
            Instant started = Instant.now();
            PackageIntegrity.VerifiedPackage verified = PackageIntegrity.verifyPublishedPackage(root);
            PackageIntegrity.Inventory inventory = verified.inventory();
            List<PackageIntegrity.ManifestReport> nested = verified.nested();
            roots.put(checkpoint, root);
            inventories.put(checkpoint, inventory);
            nestedReports.put(checkpoint, nested);
            recordPhase("post_run_integrity:" + checkpoint.authorityKey(), started, Instant.now(),
                    inventory.fileCount(), inventory.totalBytes());
        }

        Path destination = authority.checkpointRoot(Stage7Checkpoint.POST_RUN_INTEGRITY_PACKAGE);
        Map<String, Object> subjects = new TreeMap<>();
        List<Map<String, Object>> ledger = new ArrayList<>();
        long totalBytes = 0L;
        int totalFiles = 0;
        String largestPath = "";
        long largestBytes = -1L;
        try (CheckpointTransaction transaction = new CheckpointTransaction(destination,
                authority.payloadSha256())) {
            Path output = transaction.staging();
            for (Map.Entry<Stage7Checkpoint, String> entry : descriptors.entrySet()) {
                Stage7Checkpoint checkpoint = entry.getKey();
                Path root = roots.get(checkpoint);
                PackageIntegrity.Inventory inventory = inventories.get(checkpoint);
                List<PackageIntegrity.ManifestReport> nested = nestedReports.get(checkpoint);
                String prefix = checkpoint.authorityKey();
                PackageIntegrity.writeInventory(output.resolve(prefix + "-inventory.tsv"), inventory);
                PackageIntegrity.writeForeignChecksumManifest(
                        output.resolve(prefix + "-SHA256SUMS"), inventory);

                Map<String, Object> subject = new TreeMap<>();
                subject.put("checkpoint", checkpoint.name());
                subject.put("package_root", root.toString().replace('\\', '/'));
                subject.put("opened_read_only", true);
                subject.put("mutated_by_this_package", false);
                subject.put("file_count", inventory.fileCount());
                subject.put("total_bytes", inventory.totalBytes());
                subject.put("largest_file", inventory.largestRelativePath());
                subject.put("largest_file_bytes", inventory.largestBytes());
                subject.put("largest_file_exceeds_max_array_length",
                        inventory.largestBytes() > Integer.MAX_VALUE);
                subject.put("nested_manifest_count", nested.size());
                subject.put("nested_manifest_reports", nested.stream().map(this::manifestReport).toList());
                subject.put("descriptor", entry.getValue());
                subject.put("descriptor_sha256", inventory.require(entry.getValue()).sha256());
                subject.put("inventory_file", prefix + "-inventory.tsv");
                subject.put("checksum_manifest_file", prefix + "-SHA256SUMS");
                subjects.put(prefix, subject);

                JsonNode descriptor = json.readTree(Files.readAllBytes(root.resolve(entry.getValue())));
                for (JsonNode phase : descriptor.path("phases")) {
                    Map<String, Object> record = new TreeMap<>();
                    record.put("package", prefix);
                    phase.fields().forEachRemaining(field ->
                            record.put(field.getKey(), asPlain(field.getValue())));
                    ledger.add(record);
                }
                totalBytes += inventory.totalBytes();
                totalFiles += inventory.fileCount();
                if (inventory.largestBytes() > largestBytes) {
                    largestBytes = inventory.largestBytes();
                    largestPath = prefix + "/" + inventory.largestRelativePath();
                }
            }

            Map<String, Object> closure = new TreeMap<>();
            closure.put("format_version", "stage-7-checkpoint-integrity-closure-v1");
            closure.put("purpose", "Independent read-only integrity closure across the published "
                    + "create-once checkpoint packages of one sealed subject execution. It hashes every "
                    + "published byte by streaming and revalidates every nested checksum manifest "
                    + "without regenerating or altering any scientific output.");
            closure.put("authority_file", authority.source().toString().replace('\\', '/'));
            closure.put("authority_file_sha256", authority.fileSha256());
            closure.put("authority_payload_sha256", authority.payloadSha256());
            closure.put("subject_repository_key", authority.repositoryKey());
            closure.put("subject_commit", authority.subjectCommit());
            closure.put("subject_git_tree", authority.subjectGitTree());
            closure.put("packages", subjects);
            closure.put("total_file_count", totalFiles);
            closure.put("total_bytes", totalBytes);
            closure.put("largest_file", largestPath);
            closure.put("largest_file_bytes", Math.max(largestBytes, 0L));
            closure.put("max_java_array_length", Integer.MAX_VALUE);
            closure.put("hashing", hashingEvidence());
            closure.put("scientific_packages_mutated", false);
            closure.put("integrity_decision", "CHECKPOINT_PACKAGES_INTACT_AND_FULLY_HASHED");
            closure.put("phase_ledger", ledger);
            closure.put("integrity_phases", List.copyOf(phases));
            closure.put("peak_heap_bytes_orchestrator", peakHeapBytes());
            writePretty(output.resolve("integrity-closure.json"), closure);
            PackageIntegrity.writeChecksumManifest(output);
            transaction.publish();
        }

        System.out.println("CHECKPOINT_SUCCESS " + Stage7Checkpoint.POST_RUN_INTEGRITY_PACKAGE);
        System.out.println("OUTPUT_ROOT " + destination);
        System.out.println("FILES " + totalFiles);
        System.out.println("BYTES " + totalBytes);
    }

    // ---------------------------------------------------------------- phases

    private AnalysisPhaseOutcome analysisPhase(SubjectAuthority authority, Path output) throws Exception {
        AuthorityRuntimeVerifier.Verification initialRuntime = verifyRuntimeBeforeWorkerLaunch(authority);
        if (Files.exists(output)) {
            if (!Files.isDirectory(output))
                throw new IllegalArgumentException("Create-once output already exists: " + output);
            try (var entries = Files.list(output)) {
                if (entries.findAny().isPresent())
                    throw new IllegalArgumentException("Create-once output already exists: " + output);
            }
        }
        Path parent = output.getParent();
        if (parent == null) throw new IllegalArgumentException("Output root has no parent: " + output);
        Files.createDirectories(parent);
        if (!Files.exists(output)) Files.createDirectory(output);
        Files.copy(authority.source(), output.resolve("authority.yaml"),
                StandardCopyOption.COPY_ATTRIBUTES);
        runtimeVerifier.writeNew(output.resolve("authority-runtime-verification.json"), initialRuntime);
        Path work = output.resolve(".work");
        Files.createDirectory(work);

        for (int repetition = 1; repetition <= authority.repetitions(); repetition++) {
            Instant started = Instant.now();
            executeRepetition(authority, output, work, repetition);
            recordPhase("analysis_repetition_" + repetition, started, Instant.now(),
                    output.resolve("run-" + repetition));
        }

        Instant finalizationStarted = Instant.now();
        RealProjectAnalysisFinalizer.FinalizationOutcome finalization =
                new RealProjectAnalysisFinalizer().finish(authority, output);
        recordPhase("parent_validation", finalizationStarted, Instant.now(),
                output.resolve("validation"));
        deleteSuccessfulWork(output, work);
        return new AnalysisPhaseOutcome(output, finalization);
    }

    private ProjectionOutcome projectionPhase(Path analysisRoot, Path canonical, Path receiver)
            throws Exception {
        Instant started = Instant.now();
        ProjectionOutcome outcome = new ReceiverProjectionRunner().execute(canonical,
                analysisRoot.resolve("derived"), receiver);
        if (outcome.includedTypeCount() < 1) {
            throw new IllegalArgumentException("Validated bundle contains no included local types");
        }
        recordPhase("receiver_projection", started, Instant.now(), receiver);
        return outcome;
    }

    private record AnalysisPhaseOutcome(Path output,
            RealProjectAnalysisFinalizer.FinalizationOutcome finalization) { }

    private void decompositionPhase(Path receiver, Path decomposition, int expectedTypeCount)
            throws Exception {
        Instant started = Instant.now();
        DecompositionBaselineRunner.main(new String[] {
                receiver.toString(), decomposition.toString(), Integer.toString(expectedTypeCount)
        });
        recordPhase("decomposition_baseline", started, Instant.now(), decomposition);
    }

    // ---------------------------------------------------------------- package plumbing

    static final class CheckpointTransaction implements AutoCloseable {
        private final Path destination;
        private final Path workRoot;
        private final Path staging;
        private boolean published;
        private final boolean preserveFailure;

        private CheckpointTransaction(Path destinationInput, String authorityPayload) throws IOException {
            this(destinationInput, authorityPayload, false);
        }

        CheckpointTransaction(Path destinationInput, String authorityPayload, boolean preserveFailure) throws IOException {
            this.preserveFailure = preserveFailure;
            destination = destinationInput.toAbsolutePath().normalize();
            if (Files.exists(destination))
                throw new IllegalArgumentException("Create-once output already exists: " + destination);
            Path parent = destination.getParent();
            if (parent == null)
                throw new IllegalArgumentException("Output root has no parent: " + destination);
            Files.createDirectories(parent);
            workRoot = parent.resolve(".work").resolve(destination.getFileName() + "-transaction-"
                    + authorityPayload.substring(0, 12)).toAbsolutePath().normalize();
            Files.createDirectories(workRoot);
            staging = Files.createTempDirectory(workRoot, "staging-").toAbsolutePath().normalize();
            if (!staging.startsWith(workRoot))
                throw new IllegalStateException("Checkpoint staging escaped its authority work root");
        }

        Path staging() { return staging; }

        private void publish() throws IOException {
            if (published) throw new IllegalStateException("Checkpoint transaction is already published");
            PackageIntegrity.ManifestReport report = PackageIntegrity.verifyManifest(
                    staging, staging.resolve(PackageIntegrity.CHECKSUM_MANIFEST));
            PackageIntegrity.requireNestedManifestsValid(List.of(report));
            if (Files.exists(destination))
                throw new IllegalArgumentException("Create-once output appeared during staging: " + destination);
            Files.move(staging, destination, StandardCopyOption.ATOMIC_MOVE);
            published = true;
            deleteIfEmpty(workRoot);
            deleteIfEmpty(workRoot.getParent());
        }

        @Override public void close() throws IOException {
            if (!published && Files.exists(staging)) {
                if (preserveFailure) {
                    System.err.println("CHECKPOINT_FAILED_STAGING_RETAINED " + staging);
                    return;
                }
                deleteTree(staging, workRoot);
            }
            deleteIfEmpty(workRoot);
            deleteIfEmpty(workRoot.getParent());
        }

        private static void deleteTree(Path target, Path allowedRoot) throws IOException {
            Path normalized = target.toAbsolutePath().normalize();
            if (!normalized.startsWith(allowedRoot) || normalized.equals(allowedRoot))
                throw new IllegalArgumentException("Refusing to clean unsafe checkpoint staging: " + target);
            try (var stream = Files.walk(normalized)) {
                List<Path> paths = stream.sorted(Comparator.reverseOrder()).toList();
                for (Path path : paths) Files.deleteIfExists(path);
            }
        }

        private static void deleteIfEmpty(Path directory) throws IOException {
            if (directory == null || !Files.isDirectory(directory)) return;
            try (var entries = Files.list(directory)) {
                if (entries.findAny().isEmpty()) Files.deleteIfExists(directory);
            }
        }
    }

    private Path requirePublishedPackage(Path root, String descriptor) {
        if (!Files.isDirectory(root)) {
            throw new IllegalArgumentException("Input package is not a directory: " + root);
        }
        if (!Files.isRegularFile(root.resolve(descriptor))) {
            throw new IllegalArgumentException("Input package was never published: " + root);
        }
        if (!Files.isRegularFile(root.resolve(PackageIntegrity.CHECKSUM_MANIFEST))) {
            throw new IllegalArgumentException("Input package has no checksum manifest: " + root);
        }
        return root;
    }

    private Map<String, Object> consumeReadOnly(Path root, Stage7Checkpoint checkpoint,
                                                String descriptor) throws IOException {
        Instant started = Instant.now();
        PackageIntegrity.VerifiedPackage verified = PackageIntegrity.verifyPublishedPackage(root);
        PackageIntegrity.ManifestReport published = verified.published();
        List<PackageIntegrity.ManifestReport> nested = verified.nested();
        PackageIntegrity.Inventory inventory = verified.inventory();

        Map<String, Object> manifest = PackageIntegrity.inputManifest(root, inventory, nested);
        manifest.put("input_checkpoint", checkpoint.name());
        manifest.put("input_descriptor", descriptor);
        manifest.put("input_descriptor_sha256", inventory.require(descriptor).sha256());
        manifest.put("published_manifest_entries_verified", published.entriesVerified());
        manifest.put("published_manifest_status", published.status());
        manifest.put("published_manifest_sha256",
                inventory.require(PackageIntegrity.CHECKSUM_MANIFEST).sha256());
        recordPhase("input_verification:" + checkpoint.authorityKey(), started, Instant.now(),
                inventory.fileCount(), inventory.totalBytes());
        return manifest;
    }

    private Map<String, Object> packageDescriptor(SubjectAuthority authority,
                                                  Stage7Checkpoint checkpoint, Path output) {
        Map<String, Object> descriptor = new TreeMap<>();
        descriptor.put("authority_file_sha256", authority.fileSha256());
        descriptor.put("authority_payload_sha256", authority.payloadSha256());
        descriptor.put("checkpoint", checkpoint.name());
        descriptor.put("create_once", true);
        descriptor.put("overall_status", "PASS");
        descriptor.put("package_root", output.toString().replace('\\', '/'));
        descriptor.put("repository_key", authority.repositoryKey());
        descriptor.put("subject_commit", authority.subjectCommit());
        descriptor.put("subject_git_tree", authority.subjectGitTree());
        return descriptor;
    }

    private void publish(Path output, String descriptorName, Map<String, Object> descriptor)
            throws Exception {
        PackageIntegrity.Inventory inventory = PackageIntegrity.inventory(output);
        descriptor.put("payload_file_count", inventory.fileCount());
        descriptor.put("payload_bytes", inventory.totalBytes());
        descriptor.put("largest_payload_file", inventory.largestRelativePath());
        descriptor.put("largest_payload_file_bytes", inventory.largestBytes());
        descriptor.put("phases", List.copyOf(phases));
        descriptor.put("peak_heap_bytes_orchestrator", peakHeapBytes());
        descriptor.put("hashing", hashingEvidence());
        writePretty(output.resolve(descriptorName), descriptor);
        PackageIntegrity.Inventory publishedInventory = PackageIntegrity.appendFile(output, inventory,
                output.resolve(descriptorName));
        PackageIntegrity.writeChecksumManifest(output, publishedInventory);
    }

    private List<Map<String, Object>> repetitionEvidence(Path output, int repetitions)
            throws IOException {
        List<Map<String, Object>> evidence = new ArrayList<>();
        for (int repetition = 1; repetition <= repetitions; repetition++) {
            Path run = output.resolve("run-" + repetition);
            Path result = run.resolve("cell-result.json");
            if (!Files.isRegularFile(result)) continue;
            JsonNode node = json.readTree(Files.readAllBytes(result));
            Map<String, Object> record = new TreeMap<>();
            record.put("repetition", repetition);
            record.put("process_id", node.path("processId").asLong());
            record.put("jvm_instance", node.path("jvmInstance").asText());
            record.put("execution_id", node.path("executionId").asText());
            record.put("started_epoch_millis", node.path("startedEpochMillis").asLong());
            record.put("completed_epoch_millis", node.path("completedEpochMillis").asLong());
            // The worker records its own observed heap and timings in the evidence sidecar; the
            // cell result carries identity and outcome only.
            Path sidecar = run.resolve("evidence-sidecar.json");
            if (Files.isRegularFile(sidecar)) {
                JsonNode observed = json.readTree(Files.readAllBytes(sidecar));
                record.put("used_heap_bytes", observed.at("/memory_bytes/used").asLong());
                Map<String, Object> timings = new TreeMap<>();
                observed.path("timings_millis").fields().forEachRemaining(field ->
                        timings.put(field.getKey(), field.getValue().asLong()));
                record.put("worker_timings_millis", timings);
            }
            evidence.add(record);
        }
        return List.copyOf(evidence);
    }

    private Map<String, Object> manifestReport(PackageIntegrity.ManifestReport report) {
        Map<String, Object> record = new TreeMap<>();
        record.put("manifest", report.manifest());
        record.put("entries_verified", report.entriesVerified());
        record.put("failures", report.failures());
        record.put("status", report.status());
        return record;
    }

    private Map<String, Object> hashingEvidence() {
        Map<String, Object> hashing = new TreeMap<>();
        hashing.put("algorithm", "SHA-256");
        hashing.put("mode", "STREAMING_FIXED_BUFFER");
        hashing.put("implementation", "org.mono2micro.parser.contract.Hashing.sha256HexOfFile");
        hashing.put("whole_file_byte_array_used", false);
        hashing.put("java_runtime", Runtime.version().toString());
        return hashing;
    }

    private void recordPhase(String name, Instant started, Instant completed, Path produced)
            throws IOException {
        long files = 0L;
        long bytes = 0L;
        if (Files.isDirectory(produced)) {
            for (Path file : PackageIntegrity.regularFiles(produced)) {
                files++;
                bytes += Files.size(file);
            }
        }
        recordPhase(name, started, completed, files, bytes);
    }

    private void recordPhase(String name, Instant started, Instant completed, long files, long bytes) {
        Map<String, Object> phase = new TreeMap<>();
        phase.put("phase", name);
        phase.put("started_utc", started.toString());
        phase.put("completed_utc", completed.toString());
        phase.put("duration_millis", Duration.between(started, completed).toMillis());
        phase.put("output_file_count", files);
        phase.put("output_bytes", bytes);
        phase.put("peak_heap_bytes_orchestrator", peakHeapBytes());
        phases.add(phase);
    }

    private static long peakHeapBytes() {
        long peak = 0L;
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() == MemoryType.HEAP && pool.getPeakUsage() != null) {
                peak += pool.getPeakUsage().getUsed();
            }
        }
        return peak;
    }

    private static Object asPlain(JsonNode value) {
        if (value.isIntegralNumber()) return value.asLong();
        if (value.isFloatingPointNumber()) return value.asDouble();
        if (value.isBoolean()) return value.asBoolean();
        return value.asText();
    }

    // ---------------------------------------------------------------- repetition execution

    private void executeRepetition(SubjectAuthority authority, Path output, Path work,
                                   int repetition) throws Exception {
        AuthorityRuntimeVerifier.Verification runtime = verifyRuntimeBeforeWorkerLaunch(authority);
        Path run = output.resolve("run-" + repetition);
        Files.createDirectory(run);
        Path intakeWork = work.resolve("intake-" + repetition);
        String executionId = "execution:real-project:" + authority.payloadSha256().substring(0, 16)
                + ":repetition-" + repetition + ":" + UUID.randomUUID();
        Locale locale = Locale.forLanguageTag(authority.locale());
        List<String> command = new ArrayList<>();
        command.add(authority.analyzerJavaExecutable().toString());
        command.add("-Xmx" + authority.maximumHeapBytes());
        command.add("-Dfile.encoding=" + authority.encoding());
        command.add("-Duser.language=" + locale.getLanguage());
        if (!locale.getCountry().isBlank()) command.add("-Duser.country=" + locale.getCountry());
        if (!locale.getVariant().isBlank()) command.add("-Duser.variant=" + locale.getVariant());
        command.add("-Duser.timezone=" + authority.timezone());
        command.add("-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir"));
        command.add("-cp");
        command.add(String.join(java.io.File.pathSeparator, runtime.verifiedRuntimeClasspath()));
        command.add(RealProjectAnalysisWorker.class.getName());
        command.add(authority.source().toString());
        command.add(Integer.toString(repetition));
        command.add(run.toString());
        command.add(intakeWork.toString());
        command.add(executionId);

        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectOutput(run.resolve("stdout.log").toFile());
        builder.redirectError(run.resolve("stderr.log").toFile());
        Process process = builder.start();
        boolean completed;
        try {
            completed = process.waitFor(authority.timeoutMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            org.mono2micro.parser.intake.OwnedProcessTermination.terminate(process);
            throw interrupted;
        }
        if (!completed) {
            org.mono2micro.parser.intake.OwnedProcessTermination.terminate(process);
            throw new IllegalStateException("Analysis repetition timed out: " + repetition);
        }
        if (process.exitValue() != 0) {
            throw new IllegalStateException("Analysis repetition failed with exit "
                    + process.exitValue() + ": " + repetition);
        }
    }

    private AuthorityRuntimeVerifier.Verification verifyRuntimeBeforeWorkerLaunch(SubjectAuthority authority)
            throws Exception {
        AuthorityRuntimeVerifier.Verification verification = runtimeVerifier.verify(authority);
        if (verification.passed()) return verification;
        Path evidence = runtimeFailureEvidence(authority);
        if (!Files.exists(evidence)) runtimeVerifier.writeNew(evidence, verification);
        throw new IllegalStateException("Authority runtime verification failed before worker launch: "
                + verification.failureSummary() + "; lifecycle evidence: " + evidence);
    }

    static Path runtimeFailureEvidence(SubjectAuthority authority) {
        Path output = authority.outputRoot().toAbsolutePath().normalize();
        Path parent = output.getParent();
        if (parent == null) throw new IllegalArgumentException("Output root has no parent: " + output);
        return parent.resolve("authority-runtime-lifecycle")
                .resolve("runtime-verification-" + authority.payloadSha256().substring(0, 16) + "-FAIL.json")
                .toAbsolutePath().normalize();
    }

    private void deleteSuccessfulWork(Path output, Path work) throws Exception {
        Path normalizedOutput = output.toAbsolutePath().normalize();
        Path normalizedWork = work.toAbsolutePath().normalize();
        if (!normalizedWork.equals(normalizedOutput.resolve(".work"))) {
            throw new IllegalArgumentException("Refusing to remove unexpected work path: " + normalizedWork);
        }
        List<Path> paths;
        try (var stream = Files.walk(normalizedWork)) {
            paths = stream.sorted(Comparator.reverseOrder()).toList();
        }
        for (Path path : paths) Files.delete(path);
    }

    private void writePretty(Path path, Object value) throws Exception {
        Files.write(path, json.writerWithDefaultPrettyPrinter().writeValueAsBytes(value),
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }
}
