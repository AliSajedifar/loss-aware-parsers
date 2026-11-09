package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.lang.management.ManagementFactory;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.frontend.FrontendDescriptor;
import org.mono2micro.parser.frontend.jdt.JdtFrontendProvider;
import org.mono2micro.parser.intake.IntakeEnvironmentControls;
import org.mono2micro.parser.intake.IntakeSource;
import org.mono2micro.parser.intake.MavenAnalysisIntakeAdapter;
import org.mono2micro.parser.intake.RepositoryIntakeRequest;
import org.mono2micro.parser.intake.SemanticProjectIntake;
import org.mono2micro.parser.intake.SourceScope;
import org.mono2micro.parser.representation.RepresentationBundle;
import org.mono2micro.parser.serialization.BundleSerializer;
import org.mono2micro.parser.serialization.StreamingBundleFile;

/** Fresh-process worker used only by {@link RealProjectAnalyzer}. */
public final class RealProjectAnalysisWorker {
    private RealProjectAnalysisWorker() { }

    public static void main(String[] args) throws Exception {
        if (args.length == 1
                && SealedRuntimeClasspathLauncher.READINESS_MODE.equals(args[0])) {
            runRuntimeClassloadProbeOnly();
            return;
        }
        if (args.length == 3
                && SealedRuntimeClasspathLauncher.READINESS_MODE.equals(args[0])) {
            runRuntimeClassloadReadiness(Path.of(args[1]), Path.of(args[2]));
            return;
        }
        if (args.length != 5 && args.length != 12 && args.length != 13) {
            throw new IllegalArgumentException(
                    "Internal worker expected <authority> <repetition> <run-dir> <intake-work> "
                            + "<execution-id> [FINAL_CAMPAIGN <published-output> "
                            + "<campaign-authority-sha256> <plan-sha256> <approval-sha256> "
                            + "<ledger-root> <package-v2> [final-subject-capsule]]");
        }
        SubjectAuthority authority = SubjectAuthority.load(Path.of(args[0]));
        int repetition = Integer.parseInt(args[1]);
        Path runDirectory = Path.of(args[2]).toAbsolutePath().normalize();
        Path intakeWork = Path.of(args[3]).toAbsolutePath().normalize();
        String executionId = args[4];
        if (repetition < 1 || repetition > authority.repetitions()) {
            throw new IllegalArgumentException("Repetition is outside Subject Authority: " + repetition);
        }
        boolean finalCampaign = args.length >= 12;
        Path publishedOutput = finalCampaign
                ? Path.of(args[6]).toAbsolutePath().normalize() : null;
        if (finalCampaign && !"FINAL_CAMPAIGN".equals(args[5]))
            throw new IllegalArgumentException("Unknown worker campaign mode");
        if (!(finalCampaign ? finalCampaignRunDirectory(runDirectory, publishedOutput, repetition)
                : authorityBoundRunDirectory(authority, runDirectory, repetition))) {
            throw new IllegalArgumentException("Run directory is outside the authority-bound output layout");
        }
        if (!Files.isDirectory(runDirectory)) {
            throw new IllegalArgumentException("Run directory is absent: " + runDirectory);
        }
        if (Files.exists(intakeWork)) {
            throw new IllegalArgumentException("Intake work directory already exists: " + intakeWork);
        }
        if (!executionId.startsWith("execution:")) {
            throw new IllegalArgumentException("Execution id must use the execution: namespace");
        }
        Map<String, String> campaignEvidence = finalCampaign ? Map.of(
                "finalCampaignAuthoritySha256", requiredSha256(args[7], "campaign authority"),
                "finalCampaignAuthorityPlanSha256", requiredSha256(args[8], "campaign plan"),
                "finalCampaignApprovalSha256", requiredSha256(args[9], "campaign approval"),
                "finalCampaignLedgerRoot", Path.of(args[10]).toAbsolutePath().normalize().toString())
                : Map.of();
        FinalSubjectExecutionCapsule capsule = args.length == 13
                ? FinalSubjectExecutionCapsule.load(repositoryRoot(Path.of(args[12])),
                        Path.of(args[12])) : null;
        if (capsule != null) {
            capsule.runtimeSnapshot().verifyCurrentProcess();
            if (!capsule.routePath("subject_authority").equals(authority.source()))
                throw new IllegalArgumentException(
                        "Stage 7 worker authority differs from final-subject capsule");
        }
        if (finalCampaign && Boolean.parseBoolean(args[11])) {
            try (ExecutionTelemetryProbe telemetry = ExecutionTelemetryProbe.start()) {
                new RealProjectAnalysisWorker().execute(authority, repetition, runDirectory,
                        intakeWork, executionId, campaignEvidence, capsule, true);
                EvidenceSidecar sidecar = new EvidenceSidecarReader().readValidated(
                        runDirectory.resolve("evidence-sidecar.json"));
                telemetry.finishAndWrite(runDirectory, sidecar.timingsMillis());
            }
        } else {
            new RealProjectAnalysisWorker().execute(authority, repetition, runDirectory,
                    intakeWork, executionId, campaignEvidence, capsule, false);
        }
    }

    private static void runRuntimeClassloadProbeOnly() throws Exception {
        Class.forName("com.fasterxml.jackson.databind.ObjectMapper", false,
                RealProjectAnalysisWorker.class.getClassLoader());
        printRuntimeClassloadReadiness();
    }

    private static void runRuntimeClassloadReadiness(Path repositoryRoot, Path capsuleFile)
            throws Exception {
        FinalSubjectExecutionCapsule capsule = FinalSubjectExecutionCapsule.load(
                repositoryRoot, capsuleFile);
        if (capsule.route() != FinalCampaignAuthorityPlan.ExecutionRoute.STAGE7_MONOLITH
                || !RealProjectAnalysisWorker.class.getName().equals(
                        capsule.runtime().entryPoint()))
            throw new IllegalArgumentException("Stage 7 runtime readiness capsule differs");
        capsule.runtimeSnapshot().verifyCurrentProcess();
        Class.forName("com.fasterxml.jackson.databind.ObjectMapper", false,
                RealProjectAnalysisWorker.class.getClassLoader());
        printRuntimeClassloadReadiness();
    }

    private static void printRuntimeClassloadReadiness() {
        System.out.println("MODE " + SealedRuntimeClasspathLauncher.READINESS_MODE);
        System.out.println("SEALED_CLASSPATH PASS");
        System.out.println("MAIN_CLASS PASS");
        System.out.println("CHILD_JVM_CLASSLOAD PASS");
        System.out.println("JDT NOT_RUN");
        System.out.println("SEMANTIC_ANALYSIS NOT_RUN");
        System.out.println("EXECUTION_ID NOT_CLAIMED");
        System.out.println("SCIENTIFIC_ROOT ABSENT");
    }

    private static boolean finalCampaignRunDirectory(Path staging, Path output, int ordinal) {
        if (staging == null || output == null || ordinal < 1) return false;
        return staging.equals(output.resolveSibling(".campaign-" + ordinal + ".staging"));
    }

    private static String requiredSha256(String value, String label) {
        if (value == null || !value.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("Invalid " + label + " hash");
        return value;
    }

    private static boolean authorityBoundRunDirectory(SubjectAuthority authority, Path runDirectory,
                                                      int repetition) {
        Path output = authority.outputRoot().toAbsolutePath().normalize();
        if (runDirectory.equals(output.resolve("run-" + repetition))) return true;
        Path outputParent = output.getParent();
        Path staging = runDirectory.getParent();
        if (outputParent == null || staging == null || staging.getParent() == null) return false;
        Path workRoot = outputParent.resolve(".work").toAbsolutePath().normalize();
        return runDirectory.getFileName().toString().equals("run-" + repetition)
                && staging.startsWith(workRoot)
                && staging.getFileName().toString().startsWith("staging-")
                && staging.getParent().getFileName().toString()
                        .startsWith(output.getFileName() + "-transaction-");
    }

    private void execute(SubjectAuthority authority, int repetition, Path runDirectory,
                         Path intakeWork, String executionId,
                         Map<String, String> finalCampaignEvidence,
                         FinalSubjectExecutionCapsule capsule, boolean finalPackage) throws Exception {
        if (capsule == null) preflightRuntime(authority);
        JdtFrontendProvider provider = new JdtFrontendProvider();
        FrontendDescriptor descriptor = provider.descriptor();
        if (capsule == null) validateDescriptor(authority, descriptor);
        else if (!descriptor.supportedJavaVersions().contains(authority.expectedLanguageLevel()))
            throw new IllegalArgumentException(
                    "Current capsule JDT runtime does not support the subject language level");
        String workerClassHash = classHash(RealProjectAnalysisWorker.class);
        Map<String, String> controls = executionControls(authority, workerClassHash);
        Stage7ExecutionManifest manifest = Stage7ExecutionManifest.create(authority.fileSha256(), "JDT",
                descriptor, authority.subjectName(), authority.checkoutRoot().toString(),
                authority.subjectCommit(), repetition, executionId, controls, authority.timeoutMillis());
        new Stage7ExecutionManifestLoader().writeNew(
                runDirectory.resolve("execution-manifest.json"), manifest);

        long started = System.currentTimeMillis();
        Stage7CellResult cellResult;
        int exit = 0;
        NativeEvidenceCollector nativeEvidence = new NativeEvidenceCollector();
        try {
            long intakeStarted = System.currentTimeMillis();
            RepositoryIntakeRequest request = new RepositoryIntakeRequest(authority.checkoutRoot(),
                    authority.repositoryKey(), authority.subjectCommit(), authority.buildDescriptor(),
                    new SourceScope(authority.includedRoots(), authority.excludedPaths(), authority.encoding()),
                    new IntakeEnvironmentControls(authority.subjectJavaHome(), authority.mavenRepository(),
                            authority.mavenUserHome(), authority.locale(), authority.timezone(),
                            authority.encoding(), authority.timeoutMillis(), true, authority.directMaven()));
            Files.createDirectories(intakeWork);
            var slice = authority.sealedBuildRootSlice();
            SemanticProjectIntake intake;
            if (slice == null) {
                if (authority.buildSystem() != org.mono2micro.parser.repository.BuildSystem.MAVEN)
                    throw new IllegalArgumentException("Non-Maven input requires its existing sealed build-root route");
                intake = new MavenAnalysisIntakeAdapter().inspect(request, intakeWork);
            } else {
                intake = new org.mono2micro.parser.intake.SealedBuildRootAnalysisIntakeAdapter().inspect(
                        slice, authority.checkoutRoot(), authority.repositoryKey(), authority.subjectCommit(),
                        authority.subjectGitTree(), authority.buildDescriptor(), authority.buildSystem(), request.sourceScope());
            }
            long intakeCompleted = System.currentTimeMillis();
            validateIntake(intake, authority);

            long analysisStarted = System.currentTimeMillis();
            SemanticAnalysisCore.CoreResult core = new SemanticAnalysisCore().analyze(
                    new Stage7EmbeddedAuthorityAdapter(authority), intake, provider, nativeEvidence);
            RepresentationBundle bundle = core.bundle();
            Map<String, Long> coreTimings = core.phaseTimingsMillis();
            core = null;
            long analysisCompleted = System.currentTimeMillis();

            BundleSerializer serializer = new BundleSerializer();
            // The canonical bundle is streamed into the run directory under a staged name and is
            // only given its published name once readback validation has passed, so a repetition
            // still publishes canonical-bundle.json if and only if that file validated. Streaming
            // it removes the three whole-document copies the array form retained.
            Path staged = runDirectory.resolve("canonical-bundle.json.partial");
            Path canonicalFile = runDirectory.resolve("canonical-bundle.json");
            long serializationStarted = System.nanoTime();
            var serialized = serializer.serializeTo(bundle, staged);
            long serializationCompleted = System.nanoTime();
            String analysisId = bundle.analysis().analysisId();
            long executableCount = bundle.executables().size();
            long invocationSiteCount = bundle.invocationSites().size();
            boolean coverageConserved = bundle.coverage().conserved();
            long silentLossCount = bundle.coverage().silentLossCount();
            bundle = null;

            long jsonValidationStarted = System.nanoTime();
            var syntaxValidation = serializer.readStreamingFile(staged, Set.of());
            long jsonValidationCompleted = System.nanoTime();
            long typedReadbackStarted = System.nanoTime();
            var validated = serializer.readStreamingFile(
                    staged, nativeEvidence.requiredCanonicalFactIds());
            long typedReadbackCompleted = System.nanoTime();
            long canonicalComparisonStarted = System.nanoTime();
            if (!serialized.resultHash().equals(validated.sha256())
                    || !syntaxValidation.sha256().equals(validated.sha256())
                    || serialized.byteLength() != validated.byteLength()
                    || syntaxValidation.byteLength() != validated.byteLength()) {
                throw new IllegalStateException("Canonical write and validated readback evidence differ");
            }
            validateSourceInventoryClosure(intake, validated);
            if (finalPackage) {
                org.mono2micro.parser.intake.SemanticModuleVisibilityV1.writeNew(
                        runDirectory.resolve(org.mono2micro.parser.intake.SemanticModuleVisibilityV1.FILE_NAME),
                        org.mono2micro.parser.intake.SemanticModuleVisibilityV1.produceSingleMavenUnit(
                                SemanticAnalysisAuthority.FINAL_PROFILE_ID, analysisId, intake));
            }
            if (!coverageConserved || silentLossCount != 0) {
                throw new IllegalStateException("Coverage conservation or silent-loss requirement failed");
            }
            long canonicalComparisonCompleted = System.nanoTime();
            var scopeArtifact = JavaPathScopePackageArtifact.write(runDirectory, analysisId,
                    authority.fileSha256(), intake.sourceInventory().manifestHash(),
                    validated.sha256(), intake.javaPathScopeLedger());

            long publicationStarted = System.nanoTime();
            Files.move(staged, canonicalFile, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            long publicationCompleted = System.nanoTime();
            nativeEvidence.attachCanonicalReferences(validated.nativeEvidenceReferences());
            List<EvidenceRecord> records = new ArrayList<>(nativeEvidence.evidenceRecords());
            records.add(EvidenceRecord.create(EvidenceKind.LOG,
                    "Subject-neutral real-project analysis repetition completed", List.of(),
                    Map.of("worker", RealProjectAnalysisWorker.class.getName(),
                            "worker_class_sha256", workerClassHash,
                            "authority_payload_sha256", authority.payloadSha256())));
            long completed = System.currentTimeMillis();
            long usedMemory = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
            Map<String, String> executionInformation = new TreeMap<>();
            executionInformation.put("authorityFileSha256", authority.fileSha256());
            executionInformation.put("authorityPayloadSha256", authority.payloadSha256());
            executionInformation.put("classpathManifestHash",
                    intake.buildMetadata().classpathManifestHash());
            executionInformation.put("descriptorHash", descriptor.descriptorHash());
            executionInformation.put("filesystemEncoding", Charset.defaultCharset().name());
            executionInformation.put("javaVersion", Runtime.version().toString());
            executionInformation.put("jvmInstance", ManagementFactory.getRuntimeMXBean().getName());
            executionInformation.put("locale", Locale.getDefault().toLanguageTag());
            executionInformation.put("manifestHash", manifest.manifestHash());
            executionInformation.put("mavenModelHash", intake.buildMetadata().buildModelHash());
            executionInformation.put("processId", Long.toString(ProcessHandle.current().pid()));
            executionInformation.put("resolutionArtifactManifestHash",
                    intake.buildMetadata().dependencyClosureHash());
            executionInformation.put("scientificInputHash", manifest.scientificInputHash());
            executionInformation.put("sourceInventoryHash", intake.sourceInventory().manifestHash());
            executionInformation.put("javaPathScopeArtifactSha256", scopeArtifact.artifactSha256());
            executionInformation.put("javaPathScopeLedgerSha256", scopeArtifact.ledgerSha256());
            executionInformation.put("javaPathScopeDiscovered",
                    Long.toString(scopeArtifact.discoveredJavaPaths()));
            executionInformation.put("subjectCommit", intake.repositorySnapshot().commit());
            executionInformation.put("timezone", ZoneId.systemDefault().getId());
            executionInformation.put("workerClassSha256", workerClassHash);
            executionInformation.putAll(finalCampaignEvidence);
            EvidenceSidecar sidecar = EvidenceSidecar.create(analysisId, executionId,
                    "JDT", descriptor, records,
                    phaseTimings(intakeCompleted - intakeStarted, coreTimings,
                            serializationStarted, serializationCompleted,
                            jsonValidationStarted, jsonValidationCompleted,
                            typedReadbackStarted, typedReadbackCompleted,
                            canonicalComparisonStarted, canonicalComparisonCompleted,
                            publicationStarted, publicationCompleted,
                            analysisCompleted - analysisStarted, completed - started),
                    Map.of("used", usedMemory), executionInformation);
            sidecar.validateAgainst(descriptor);
            sidecar.validateReferences(validated.confirmedFactIds());
            new NativeEvidenceLeakageGuard().validate(canonicalFile, sidecar);
            new EvidenceSidecarWriter().writeNew(runDirectory.resolve("evidence-sidecar.json"), sidecar);
            new EvidenceSidecarReader().readValidated(runDirectory.resolve("evidence-sidecar.json"));

            cellResult = new Stage7CellResult(manifest.manifestHash(), manifest.scientificInputHash(),
                    executionId, ProcessHandle.current().pid(), ManagementFactory.getRuntimeMXBean().getName(),
                    Stage7CellOutcome.SUCCESS, analysisId, serialized.resultHash(),
                    validated.sha256(), started, completed, null, null);
            System.out.println("REAL_PROJECT_REPETITION_SUCCESS " + repetition);
            System.out.println("ANALYSIS_ID " + analysisId);
            System.out.println("RESULT_HASH " + serialized.resultHash());
            System.out.println("CANONICAL_BYTES " + serialized.byteLength());
            System.out.println("METHODS " + executableCount);
            System.out.println("INVOCATIONS " + invocationSiteCount);
            System.out.println("SILENT_LOSS " + silentLossCount);
            System.out.println("JAVA_PATH_SCOPE_LEDGER " + scopeArtifact.ledgerSha256());
        } catch (Throwable failure) {
            printNativeFailures(nativeEvidence, System.err);
            failure.printStackTrace(System.err);
            if (!authority.document().at("/execution_controls/preserve_failed_staging").asBoolean(false))
                Files.deleteIfExists(runDirectory.resolve("canonical-bundle.json.partial"));
            cellResult = new Stage7CellResult(manifest.manifestHash(), manifest.scientificInputHash(),
                    executionId, ProcessHandle.current().pid(), ManagementFactory.getRuntimeMXBean().getName(),
                    Stage7CellOutcome.FAILURE, null, null, null, started, System.currentTimeMillis(),
                    failure.getClass().getName(), failure.getMessage() == null
                    ? "No failure message" : failure.getMessage());
            exit = 20;
        }
        ObjectMapper json = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
        Files.write(runDirectory.resolve("cell-result.json"),
                json.writerWithDefaultPrettyPrinter().writeValueAsBytes(cellResult),
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        if (exit != 0) System.exit(exit);
    }

    /** Keep already-collected bounded operational causes visible when publication never occurs. */
    static void printNativeFailures(NativeEvidenceCollector evidence, java.io.PrintStream output) {
        evidence.evidenceRecords().stream().filter(row -> row.kind() == EvidenceKind.FAILURE)
                .limit(3).forEach(row -> output.println("NATIVE_FAILURE "
                        + row.content().substring(0, Math.min(row.content().length(), 2048))));
    }

    private static Path repositoryRoot(Path capsuleFile) {
        Path path = capsuleFile.toAbsolutePath().normalize();
        for (Path cursor = path.getParent(); cursor != null; cursor = cursor.getParent()) {
            if (Files.exists(cursor.resolve(".git"))) return cursor;
        }
        throw new IllegalArgumentException("Cannot locate repository root for capsule");
    }

    private Map<String, String> executionControls(SubjectAuthority authority, String workerClassHash) {
        Map<String, String> controls = new TreeMap<>();
        controls.put("filesystemEncoding", authority.encoding());
        controls.put("locale", authority.locale());
        controls.put("parallelism", "SERIAL_SINGLE_THREAD");
        controls.put("processIsolation", "FRESH_PROCESS_PER_CELL");
        controls.put("resourcePolicy", "HEAP_" + authority.maximumHeapBytes()
                + "_TIMEOUT_" + authority.timeoutMillis() + "_OFFLINE");
        controls.put("timezone", authority.timezone());
        controls.put("subjectCommit", authority.subjectCommit());
        controls.put("sourceInventoryHash", authority.text(
                "/project_intake/source_inventory/semantic_hash"));
        controls.put("classpathManifestHash", authority.text(
                "/project_intake/dependency_discovery/classpath_semantic_hash"));
        controls.put("mavenModelHash", authority.text(
                "/project_intake/dependency_discovery/maven_model_hash"));
        controls.put("resolutionArtifactManifestHash", authority.text(
                "/project_intake/dependency_discovery/resolution_artifact_manifest_hash"));
        controls.put("authorityPayloadSha256", authority.payloadSha256());
        controls.put("workerClassSha256", workerClassHash);
        return controls;
    }

    private void validateDescriptor(SubjectAuthority authority, FrontendDescriptor descriptor) {
        requireEqual(authority.text("/jdt_adapter/descriptor_hash"), descriptor.descriptorHash(),
                "JDT descriptor hash");
        requireEqual(authority.text("/jdt_adapter/provider_id"), descriptor.providerId(),
                "JDT provider id");
        requireEqual(authority.text("/jdt_adapter/frontend_version"), descriptor.frontendVersion(),
                "JDT frontend version");
        if (descriptor.artifacts().size()
                != authority.integer("/jdt_adapter/checksum_bound_artifact_count")) {
            throw new IllegalArgumentException("JDT artifact count differs from Subject Authority");
        }
    }

    private void validateIntake(SemanticProjectIntake intake, SubjectAuthority authority) {
        requireEqual(authority.subjectCommit(), intake.repositorySnapshot().commit(), "subject commit");
        requireEqual(authority.subjectGitTree(), intake.repositorySnapshot().gitTree(), "subject Git tree");
        requireEqual(authority.text("/subject_repository/content_manifest/semantic_hash"),
                intake.repositorySnapshot().contentManifestHash(), "content manifest");
        requireEqual(authority.text("/subject_repository/content_manifest/snapshot_id"),
                intake.repositorySnapshot().snapshotId(), "snapshot id");
        requireEqual(authority.text("/project_intake/source_inventory/semantic_hash"),
                intake.sourceInventory().manifestHash(), "source inventory");
        requireEqual(authority.text("/project_intake/dependency_discovery/maven_model_hash"),
                intake.buildMetadata().buildModelHash(), "Maven model");
        requireEqual(authority.text("/project_intake/dependency_discovery/classpath_semantic_hash"),
                intake.buildMetadata().classpathManifestHash(), "compile classpath");
        requireEqual(authority.text(
                        "/project_intake/dependency_discovery/resolution_artifact_manifest_hash"),
                intake.buildMetadata().dependencyClosureHash(), "resolution artifact manifest");
        if (intake.sources().size() != authority.expectedSourceCount()) {
            throw new IllegalArgumentException("Included source count differs from Subject Authority");
        }
        if (intake.buildMetadata().dependencyArtifactCount() != authority.expectedClasspathCount()) {
            throw new IllegalArgumentException("Compile classpath count differs from Subject Authority");
        }
        if (intake.buildMetadata().resolutionArtifactCount()
                != authority.expectedResolutionArtifactCount()) {
            throw new IllegalArgumentException("Resolution artifact count differs from Subject Authority");
        }
        if (!intake.repositorySnapshot().cleanWorktree()) {
            throw new IllegalArgumentException("Subject worktree is not clean");
        }
        if (intake.projectModel().buildUnits().size() != 1
                || intake.projectModel().buildUnits().getFirst().languageLevel()
                != authority.expectedLanguageLevel()) {
            throw new IllegalArgumentException("ProjectModel differs from authority-bound build unit");
        }
    }

    private void validateSourceInventoryClosure(SemanticProjectIntake intake,
                                                StreamingBundleFile bundle) {
        Map<String, IntakeSource> expected = new TreeMap<>();
        intake.sources().forEach(source -> expected.put(source.repositoryRelativePath(), source));
        Set<String> seen = new HashSet<>();
        for (StreamingBundleFile.SourceFile file : bundle.sourceFiles()) {
            String path = file.path();
            IntakeSource source = expected.get(path);
            if (source == null) throw new IllegalArgumentException("Bundle source is outside inventory: " + path);
            if (!seen.add(path)) throw new IllegalArgumentException("Duplicate bundle source: " + path);
            requireEqual(source.document().fileId(), file.id(), "source file id");
            requireEqual(source.document().contentHash(), file.originalHash(), "source hash");
            if (source.document().originalBytes().length != file.originalByteLength()) {
                throw new IllegalArgumentException("Source byte length differs: " + path);
            }
        }
        if (!seen.equals(expected.keySet())) {
            throw new IllegalArgumentException("Source inventory closure failed");
        }
    }

    private void preflightRuntime(SubjectAuthority authority) throws Exception {
        if (!Locale.getDefault().toLanguageTag().equalsIgnoreCase(authority.locale())) {
            throw new IllegalArgumentException("Child JVM locale differs from Subject Authority");
        }
        if (!ZoneId.systemDefault().getId().equals(authority.timezone())) {
            throw new IllegalArgumentException("Child JVM timezone differs from Subject Authority");
        }
        if (!Charset.defaultCharset().name().equalsIgnoreCase(authority.encoding())) {
            throw new IllegalArgumentException("Child JVM charset differs from Subject Authority");
        }
        Path command = Path.of(ProcessHandle.current().info().command().orElseThrow())
                .toAbsolutePath().normalize();
        requireEqual(authority.text("/environment/analyzer_runtime/java_executable_sha256"),
                Hashing.sha256Hex(Files.readAllBytes(command)), "analyzer Java executable hash");
        requireEqual(authority.text("/environment/analyzer_runtime/release_file_sha256"),
                Hashing.sha256Hex(Files.readAllBytes(authority.analyzerJavaHome().resolve("release"))),
                "analyzer Java release-file hash");
    }

    private Map<String, Long> phaseTimings(long sourceIntake,
                                           Map<String, Long> coreTimings,
                                           long serializationStarted, long serializationCompleted,
                                           long jsonValidationStarted, long jsonValidationCompleted,
                                           long typedReadbackStarted, long typedReadbackCompleted,
                                           long canonicalComparisonStarted,
                                           long canonicalComparisonCompleted,
                                           long publicationStarted, long publicationCompleted,
                                           long analysis, long total) {
        TreeMap<String, Long> phases = new TreeMap<>();
        phases.put("source_intake", sourceIntake);
        phases.putAll(coreTimings);
        phases.put("serialization", elapsedMillis(serializationStarted, serializationCompleted));
        phases.put("json_validation", elapsedMillis(jsonValidationStarted, jsonValidationCompleted));
        phases.put("typed_readback", elapsedMillis(typedReadbackStarted, typedReadbackCompleted));
        phases.put("canonical_comparison",
                elapsedMillis(canonicalComparisonStarted, canonicalComparisonCompleted));
        phases.put("publication", elapsedMillis(publicationStarted, publicationCompleted));
        phases.put("analysis_total", analysis);
        phases.put("total", total);
        return Map.copyOf(phases);
    }

    private long elapsedMillis(long started, long completed) {
        return Math.max(0L, java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(completed - started));
    }

    private String classHash(Class<?> type) throws Exception {
        String resource = "/" + type.getName().replace('.', '/') + ".class";
        try (var input = type.getResourceAsStream(resource)) {
            if (input == null) throw new IllegalArgumentException("Worker class resource is absent");
            return Hashing.sha256Hex(input.readAllBytes());
        }
    }

    private void requireEqual(String expected, String actual, String label) {
        if (!expected.equals(actual)) {
            throw new IllegalArgumentException(label + " differs: expected " + expected
                    + " but found " + actual);
        }
    }
}
