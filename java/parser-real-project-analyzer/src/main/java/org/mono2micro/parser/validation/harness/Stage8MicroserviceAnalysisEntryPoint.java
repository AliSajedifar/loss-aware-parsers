package org.mono2micro.parser.validation.harness;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.mono2micro.parser.frontend.jdt.JdtFrontendProvider;
import org.mono2micro.parser.intake.AuthorityBoundGradleIntake;
import org.mono2micro.parser.intake.AuthorityBoundMavenIntake;
import org.mono2micro.parser.intake.IntakeSource;
import org.mono2micro.parser.intake.SemanticProjectIntake;
import org.mono2micro.parser.intake.SemanticModuleVisibilityV1;
import org.mono2micro.parser.repository.BuildSystem;
import org.mono2micro.parser.scope.ScopeManifest;
import org.mono2micro.parser.scope.ScopeInclusion;
import org.mono2micro.parser.scope.ScopeRule;
import org.mono2micro.parser.scope.SourceRole;
import org.mono2micro.parser.contract.AnalysisMode;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.serialization.BundleSerializer;
import org.mono2micro.parser.serialization.StreamingBundleFile;
import org.mono2micro.parser.validation.harness.FinalCampaignExecutionGate.ApprovedCampaignExecution;
import org.mono2micro.parser.validation.harness.FinalCampaignExecutionGate.PublishedExecution;

/**
 * Reviewed Stage 8 boundary that admits an authority only as the unchanged authority plus its
 * detached approval, validates the bound runtime, and produces the shared semantic input.
 */
public final class Stage8MicroserviceAnalysisEntryPoint {
    public static final String PRE_JDT_READINESS_MODE = "STAGE8_PRE_JDT_READINESS";
    private final Stage8AnalysisRuntimeBindingValidator runtimeValidator;
    private final AuthorityBoundGradleIntake gradleIntake;
    private final AuthorityBoundMavenIntake mavenIntake;
    private final SemanticAnalysisCore semanticCore;
    private final Stage8MixedBuildSemanticCoordinator mixedBuildCoordinator;
    private final SubjectAuthorityApprovalV2Validator subjectApprovalV2Validator;

    public Stage8MicroserviceAnalysisEntryPoint() {
        this(new Stage8AnalysisRuntimeBindingValidator(), new AuthorityBoundGradleIntake(),
                new AuthorityBoundMavenIntake(), new SemanticAnalysisCore(),
                new Stage8MixedBuildSemanticCoordinator(),
                new SubjectAuthorityApprovalV2Validator());
    }

    Stage8MicroserviceAnalysisEntryPoint(Stage8AnalysisRuntimeBindingValidator runtimeValidator,
                                         AuthorityBoundGradleIntake gradleIntake,
                                         SemanticAnalysisCore semanticCore) {
        this(runtimeValidator, gradleIntake, new AuthorityBoundMavenIntake(), semanticCore);
    }

    Stage8MicroserviceAnalysisEntryPoint(Stage8AnalysisRuntimeBindingValidator runtimeValidator,
                                         AuthorityBoundGradleIntake gradleIntake,
                                         AuthorityBoundMavenIntake mavenIntake,
                                         SemanticAnalysisCore semanticCore) {
        this(runtimeValidator, gradleIntake, mavenIntake, semanticCore,
                new Stage8MixedBuildSemanticCoordinator(),
                new SubjectAuthorityApprovalV2Validator());
    }

    private Stage8MicroserviceAnalysisEntryPoint(
            Stage8AnalysisRuntimeBindingValidator runtimeValidator,
            AuthorityBoundGradleIntake gradleIntake,
            AuthorityBoundMavenIntake mavenIntake,
            SemanticAnalysisCore semanticCore,
            Stage8MixedBuildSemanticCoordinator mixedBuildCoordinator,
            SubjectAuthorityApprovalV2Validator subjectApprovalV2Validator) {
        this.runtimeValidator = runtimeValidator;
        this.gradleIntake = gradleIntake;
        this.mavenIntake = mavenIntake;
        this.semanticCore = semanticCore;
        this.mixedBuildCoordinator = mixedBuildCoordinator;
        this.subjectApprovalV2Validator = subjectApprovalV2Validator;
    }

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
        if (args.length == 2 && PRE_JDT_READINESS_MODE.equals(args[0])) {
            runPreJdtStagingReadiness(Path.of(args[1]));
            return;
        }
        if (args.length >= 2 && "FINAL_CAMPAIGN_WORKER".equals(args[0])) {
            runFinalCampaignWorker(args);
            return;
        }
        if (args.length == 7 && "SEMANTIC_READINESS".equals(args[0])) {
            PreparedSubjectAnalysis prepared = new Stage8MicroserviceAnalysisEntryPoint()
                    .prepareSubjectAnalysis(
                            Path.of(args[1]), Path.of(args[2]), Path.of(args[3]),
                            Path.of(args[4]), Path.of(args[5]), Path.of(args[6]));
            printSemanticReadiness(prepared);
            return;
        }
        if (args.length == 6 && "SUBJECT_READINESS".equals(args[0])) {
            PreparedSubjectAnalysis prepared = new Stage8MicroserviceAnalysisEntryPoint()
                    .prepareSubjectApprovalReadiness(
                            Path.of(args[1]), Path.of(args[2]), Path.of(args[3]),
                            Path.of(args[4]), Path.of(args[5]));
            printSubjectReadiness(prepared);
            return;
        }
        if (args.length == 4 && "SUBJECT_READINESS".equals(args[0])) {
            PreparedSubjectAnalysis prepared = new Stage8MicroserviceAnalysisEntryPoint()
                    .prepareSubjectReadiness(Path.of(args[1]), Path.of(args[2]), Path.of(args[3]));
            printSubjectReadiness(prepared);
            return;
        }
        if (args.length == 5 && "ENGINEERING_READINESS".equals(args[0])) {
            PreparedSubjectAnalysis prepared = new Stage8MicroserviceAnalysisEntryPoint()
                    .prepareEngineeringReadiness(Path.of(args[1]), Path.of(args[2]),
                            Path.of(args[3]), Path.of(args[4]));
            System.out.println("MODE ENGINEERING_READINESS");
            System.out.println("PACKAGE PASS");
            System.out.println("AUTHORITY PASS");
            System.out.println("VALIDATION PASS");
            System.out.println("BUILD_ROOTS " + prepared.mixedBuild().rootExecutions().size());
            System.out.println("MAVEN_ROOTS " + prepared.mixedBuild().mavenRootCount());
            System.out.println("GRADLE_ROOTS " + prepared.mixedBuild().gradleRootCount());
            System.out.println("BUILD_UNITS PASS");
            System.out.println("MODULE_IDENTITIES PASS");
            System.out.println("MODULE_CLASSPATHS PASS");
            System.out.println("RUNTIME_BINDING_WRITER PASS");
            System.out.println("PRODUCTION_ANALYSIS_ROUTE_REACHABLE PASS");
            System.out.println("SEMANTIC_CORE NOT_RUN");
            System.out.println("SUBJECT_JDT NOT_RUN");
            System.out.println("SCIENTIFIC_ROOT ABSENT");
            return;
        }
        if (args.length == 9 && "ANALYZE".equals(args[0])) {
            Stage8MicroserviceAnalysisEntryPoint entryPoint =
                    new Stage8MicroserviceAnalysisEntryPoint();
            PreparedSubjectAnalysis prepared = entryPoint.prepareSubjectAnalysis(
                    Path.of(args[1]), Path.of(args[2]), Path.of(args[3]), Path.of(args[4]),
                    Path.of(args[5]), Path.of(args[6]));
            AnalysisOutput output = entryPoint.executeOnce(
                    prepared, Path.of(args[7]), args[8]);
            System.out.println("STAGE8_ANALYSIS_REPETITION_COMPLETE");
            System.out.println("ANALYSIS_ID " + output.analysisId());
            System.out.println("RESULT_HASH " + output.canonicalBundleSha256());
            System.out.println("SILENT_LOSS " + output.silentLossCount());
            return;
        }
        if (args.length != 5 && args.length != 8) {
            throw new IllegalArgumentException("Expected SUBJECT_READINESS, ENGINEERING_READINESS, "
                    + "ANALYZE <repository-root> <package-index> <checkout> <review> <approval> "
                    + "<runtime-binding> <output> <execution-id>, or legacy "
                    + "<repository-root> <authority.yaml> "
                    + "<detached-approval.json> <runtime-binding.json> <build-support-path> "
                    + "[ANALYZE <create-once-output-directory> <execution-id>]");
        }
        Stage8MicroserviceAnalysisEntryPoint entryPoint = new Stage8MicroserviceAnalysisEntryPoint();
        PreparedSubjectAnalysis prepared = entryPoint.prepare(
                Path.of(args[0]), Path.of(args[1]), Path.of(args[2]), Path.of(args[3]),
                Path.of(args[4]));
        if (args.length == 8) {
            if (!"ANALYZE".equals(args[5])) {
                throw new IllegalArgumentException("The only Stage 8 execution mode is ANALYZE");
            }
            AnalysisOutput output = entryPoint.executeOnce(prepared, Path.of(args[6]), args[7]);
            System.out.println("STAGE8_ANALYSIS_REPETITION_COMPLETE");
            System.out.println("ANALYSIS_ID " + output.analysisId());
            System.out.println("RESULT_HASH " + output.canonicalBundleSha256());
            System.out.println("SILENT_LOSS " + output.silentLossCount());
            return;
        }
        System.out.println("STAGE8_ANALYSIS_INPUT_READY");
        System.out.println("AUTHORITY " + prepared.authorityId());
        System.out.println("AUTHORITY_PAYLOAD_SHA256 " + prepared.authorityPayloadSha256());
        System.out.println("DETACHED_APPROVAL_SHA256 " + prepared.approvalFileSha256());
        System.out.println("RUNTIME_BINDING_SHA256 " + prepared.runtimeBindingFileSha256());
        System.out.println("BUILD_SYSTEM " + prepared.intake().buildMetadata().buildSystem());
        System.out.println("SOURCES " + prepared.intake().sources().size());
        System.out.println("DEPENDENCIES "
                + prepared.intake().buildMetadata().dependencyArtifactCount());
        System.out.println("SCIENTIFIC_ANALYSIS NOT_RUN");
    }

    private static void runRuntimeClassloadProbeOnly() throws Exception {
        Class.forName("com.fasterxml.jackson.databind.ObjectMapper", false,
                Stage8MicroserviceAnalysisEntryPoint.class.getClassLoader());
        printRuntimeClassloadReadiness();
    }

    private static void runRuntimeClassloadReadiness(Path repositoryRoot, Path capsuleFile)
            throws Exception {
        FinalSubjectExecutionCapsule capsule = FinalSubjectExecutionCapsule.load(
                repositoryRoot, capsuleFile);
        if ((capsule.route() != FinalCampaignAuthorityPlan.ExecutionRoute.STAGE8_LEGACY
                && capsule.route() != FinalCampaignAuthorityPlan.ExecutionRoute.STAGE8_COMPOSITE)
                || !Stage8MicroserviceAnalysisEntryPoint.class.getName().equals(
                        capsule.runtime().entryPoint()))
            throw new IllegalArgumentException("Stage 8 runtime readiness capsule differs");
        capsule.runtimeSnapshot().verifyCurrentProcess();
        Class.forName("com.fasterxml.jackson.databind.ObjectMapper", false,
                Stage8MicroserviceAnalysisEntryPoint.class.getClassLoader());
        printRuntimeClassloadReadiness();
    }

    private static void runPreJdtStagingReadiness(Path scientificStaging) throws Exception {
        Path staging = scientificStaging.toAbsolutePath().normalize();
        requireEmptyPreJdtStaging(staging);
        Class.forName("com.fasterxml.jackson.databind.ObjectMapper", false,
                Stage8MicroserviceAnalysisEntryPoint.class.getClassLoader());
        System.out.println("MODE " + PRE_JDT_READINESS_MODE);
        System.out.println("STAGING_EMPTY_AT_WORKER_ENTRY PASS");
        System.out.println("PRE_JDT_BOUNDARY PASS");
        System.out.println("JDT NOT_RUN");
        System.out.println("SEMANTIC_ANALYSIS NOT_RUN");
        System.out.println("EXECUTION_ID NOT_CLAIMED");
        System.out.println("SCIENTIFIC_ROOT ABSENT");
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

    /** Exact production-path readiness. It deliberately stops before approval and JDT. */
    public PreparedSubjectAnalysis prepareSubjectReadiness(
            Path repositoryRoot, Path explicitPackageIndex, Path exactCheckout) throws Exception {
        return prepareComposite(repositoryRoot, explicitPackageIndex, exactCheckout,
                null, null, null, "NOT_REQUIRED");
    }

    /** Public approval-qualified readiness; stops after signature/binding and before JDT. */
    public PreparedSubjectAnalysis prepareSubjectApprovalReadiness(
            Path repositoryRoot, Path explicitPackageIndex, Path exactCheckout,
            Path independentReview, Path detachedApproval) throws Exception {
        return prepareComposite(repositoryRoot, explicitPackageIndex, exactCheckout,
                independentReview, detachedApproval, null,
                "MICROSERVICE_SUBJECT_AUTHORITY_APPROVAL_V2_CLOSED");
    }

    private static void printSubjectReadiness(PreparedSubjectAnalysis prepared) {
        System.out.println("MODE SUBJECT_READINESS");
        System.out.println("PACKAGE_INDEX PASS");
        System.out.println("AUTHORITY PASS");
        System.out.println("VALIDATION PASS");
        System.out.println("REPOSITORY PASS");
        System.out.println("BUILD_ROOTS " + prepared.mixedBuild().rootExecutions().size() + " PASS");
        System.out.println("MAVEN_ROOTS " + prepared.mixedBuild().mavenRootCount() + " PASS");
        System.out.println("GRADLE_ROOTS " + prepared.mixedBuild().gradleRootCount() + " PASS");
        System.out.println("BUILD_UNITS PASS");
        System.out.println("MODULE_IDENTITIES PASS");
        System.out.println("MODULE_CLASSPATHS PASS");
        System.out.println("MIXED_BUILD_PRODUCTION_PATH PASS");
        System.out.println("SUBJECT_APPROVAL " + prepared.approvalStatus());
        System.out.println("SEMANTIC_ANALYSIS NOT_RUN");
        System.out.println("SUBJECT_JDT NOT_RUN");
        System.out.println("SCIENTIFIC_ROOT ABSENT");
    }

    private static void printSemanticReadiness(PreparedSubjectAnalysis prepared) {
        System.out.println("MODE SEMANTIC_READINESS");
        System.out.println("PACKAGE PASS");
        System.out.println("AUTHORITY PASS");
        System.out.println("SUBJECT_APPROVAL " + prepared.approvalStatus());
        System.out.println("RUNTIME PASS");
        System.out.println("BUILD_ROOTS " + prepared.mixedBuild().rootExecutions().size() + " PASS");
        System.out.println("MAVEN_ROOTS " + prepared.mixedBuild().mavenRootCount() + " PASS");
        System.out.println("GRADLE_ROOTS " + prepared.mixedBuild().gradleRootCount() + " PASS");
        System.out.println("MODULE_CLASSPATHS PASS");
        System.out.println("SEMANTIC_ANALYSIS NOT_RUN");
        System.out.println("SUBJECT_JDT NOT_RUN");
        System.out.println("SCIENTIFIC_ROOT ABSENT");
    }

    /** Same production preparation and binding path as ANALYZE, stopped before semantic JDT. */
    public PreparedSubjectAnalysis prepareEngineeringReadiness(
            Path repositoryRoot, Path explicitPackageIndex, Path exactCheckout,
            Path runtimeBindingOutput) throws Exception {
        return prepareComposite(repositoryRoot, explicitPackageIndex, exactCheckout,
                null, null, runtimeBindingOutput, "NOT_REQUIRED");
    }

    /** Approval-qualified mixed-build production preparation used by the public ANALYZE route. */
    public PreparedSubjectAnalysis prepareSubjectAnalysis(
            Path repositoryRoot, Path explicitPackageIndex, Path exactCheckout,
            Path independentReview, Path detachedApproval, Path runtimeBindingOutput)
            throws Exception {
        return prepareComposite(repositoryRoot, explicitPackageIndex, exactCheckout,
                independentReview, detachedApproval, runtimeBindingOutput,
                "MICROSERVICE_SUBJECT_AUTHORITY_APPROVAL_V2_CLOSED");
    }

    private PreparedSubjectAnalysis prepareComposite(
            Path repositoryRoot, Path explicitPackageIndex, Path exactCheckout,
            Path independentReview, Path detachedApproval, Path runtimeBindingOutput,
            String approvalStatus) throws Exception {
        long intakeStarted = System.nanoTime();
        Stage8SubjectAuthorityComposite subject = Stage8SubjectAuthorityComposite.load(
                repositoryRoot, explicitPackageIndex, exactCheckout);
        SubjectAuthorityApprovalV2Validator.Validation approval = null;
        if (detachedApproval != null) {
            approval = subjectApprovalV2Validator.validate(repositoryRoot, detachedApproval,
                    subject.approvalExpectation(independentReview));
        } else if (!"NOT_REQUIRED".equals(approvalStatus)) {
            throw new IllegalArgumentException("Detached subject approval v2 is required");
        }
        Stage8MixedBuildSemanticCoordinator.Execution mixed = mixedBuildCoordinator.prepare(subject);
        String approvalHash = approval == null ? "NOT_REQUIRED" : approval.approvalSha256();
        Stage8AnalysisRuntimeBindingWriter.MixedBinding binding = runtimeBindingOutput == null
                ? null : Files.exists(runtimeBindingOutput.toAbsolutePath().normalize())
                ? Stage8AnalysisRuntimeBindingWriter.verifyMixed(
                        runtimeBindingOutput, subject, mixed, approvalHash)
                : Stage8AnalysisRuntimeBindingWriter.writeMixed(
                        runtimeBindingOutput, subject, mixed, approvalHash);
        Stage8AnalysisRuntimeBindingValidator.RuntimeObservation observed =
                Stage8AnalysisRuntimeBindingValidator.RuntimeObservation.current();
        SemanticAnalysisAuthority semanticAuthority = new CompositeSemanticAuthority(subject,
                binding == null ? javaDistribution(observed.javaReleaseFile())
                        : binding.javaDistribution(),
                binding == null ? observed.javaVersion() : binding.javaVersion(), mixed.intake());
        Stage8IntakeEvidence evidence = new Stage8IntakeEvidence(
                mixed.intake().sources().size(), mixed.intake().sources().size(),
                mixed.intake().buildMetadata().dependencyArtifactCount(),
                mixed.intake().buildMetadata().resolutionArtifactCount(),
                mixed.intake().buildMetadata().moduleOwnership().size(),
                mixed.mavenRootCount() == 0 ? "NOT_APPLICABLE" : "PASS");
        return new PreparedSubjectAnalysis(subject.authorityId(), subject.authorityFileSha256(),
                subject.authorityPayloadSha256(), approvalHash,
                binding == null ? "NOT_WRITTEN" : binding.sha256(), mixed.intake(), evidence,
                null, subject, mixed, approval, approvalStatus, "NOT_RUN", semanticAuthority,
                semanticCore, elapsedMillis(intakeStarted, System.nanoTime()),
                new ExecutionRuntime(observed.runtimeArtifacts(), observed.javaExecutable(),
                        observed.javaReleaseFile(), null),
                PreparationRequest.composite(repositoryRoot, explicitPackageIndex, exactCheckout,
                        independentReview, detachedApproval, runtimeBindingOutput));
    }

    /**
     * Future approved v6 semantic preparation. Approval v2 is mandatory here, and the method uses
     * the exact coordinator exercised by readiness. It performs no JDT execution itself.
     */
    /** Compatibility name retained for callers; it now returns the one production model. */
    public PreparedSubjectAnalysis prepareV6(
            Path repositoryRoot, Path explicitPackageIndex, Path exactCheckout,
            Path independentReview, Path detachedApproval) throws Exception {
        return prepareComposite(repositoryRoot, explicitPackageIndex, exactCheckout,
                independentReview, detachedApproval, null,
                "MICROSERVICE_SUBJECT_AUTHORITY_APPROVAL_V2_CLOSED");
    }

    /** Compatibility readiness name; no separate PreparedV6Analysis type exists. */
    public PreparedSubjectAnalysis prepareV6Readiness(
            Path repositoryRoot, Path explicitPackageIndex, Path exactCheckout) throws Exception {
        return prepareSubjectReadiness(repositoryRoot, explicitPackageIndex, exactCheckout);
    }

    public PreparedSubjectAnalysis prepare(Path repositoryRoot, Path authorityFile, Path approvalFile,
                                    Path runtimeBindingFile, Path buildSupportPath) throws Exception {
        long intakeStarted = System.nanoTime();
        Stage8DetachedAuthorityAdapter authority = Stage8DetachedAuthorityAdapter.load(
                repositoryRoot, authorityFile, approvalFile);
        Stage8AnalysisRuntimeBindingValidator.Verification runtime = runtimeValidator.validate(
                repositoryRoot, runtimeBindingFile, authority);
        if (!"PASS".equals(runtime.status())) {
            throw new IllegalArgumentException("Stage 8 runtime binding did not pass");
        }
        SemanticProjectIntake intake;
        Stage8IntakeEvidence intakeEvidence;
        if (authority.buildSystem() == BuildSystem.MAVEN) {
            AuthorityBoundMavenIntake.Execution execution = mavenIntake.inspect(
                    authority.mavenRequest(runtime.mavenRuntime()));
            intake = execution.intake();
            var evidence = execution.evidence();
            intakeEvidence = new Stage8IntakeEvidence(evidence.admittedJavaFileCount(),
                    evidence.admittedJavaFileCount(), evidence.dependencyArtifactCount(),
                    evidence.resolutionArtifactCount(), evidence.ownedModuleCount(),
                    evidence.mavenValidationStatus());
        } else {
            AuthorityBoundGradleIntake.Execution execution = gradleIntake.inspect(
                    authority.gradleRequest(buildSupportPath));
            intake = execution.intake();
            var evidence = execution.evidence();
            intakeEvidence = new Stage8IntakeEvidence(evidence.admittedFileCount(),
                    evidence.admittedJavaFileCount(), evidence.dependencyArtifactCount(),
                    evidence.dependencyArtifactCount(), evidence.ownedModuleCount(), "NOT_APPLICABLE");
        }
        SemanticAnalysisAuthority semanticAuthority = new RuntimeBoundStage8Authority(authority,
                runtime.javaDistribution(), runtime.javaVersion());
        return new PreparedSubjectAnalysis(authority.authorityId(), authority.fileSha256(),
                authority.payloadSha256(), authority.approvalFileSha256(),
                runtime.bindingFileSha256(), intake, intakeEvidence, authority, null, null, null,
                "LEGACY_DETACHED_APPROVAL_CLOSED", "NOT_RUN", semanticAuthority, semanticCore,
                elapsedMillis(intakeStarted, System.nanoTime()),
                new ExecutionRuntime(runtime.verifiedRuntimeArtifacts(), runtime.javaExecutable(),
                        runtime.javaReleaseFile(), null),
                PreparationRequest.legacy(repositoryRoot, authorityFile, approvalFile,
                        runtimeBindingFile, buildSupportPath));
    }

    /** Common final-capsule preparation. It stops before JDT and never promotes old runtime bytes. */
    public PreparedSubjectAnalysis prepareFinalCapsule(Path repositoryRoot, Path capsuleFile)
            throws Exception {
        FinalSubjectExecutionCapsule capsule = FinalSubjectExecutionCapsule.load(
                repositoryRoot, capsuleFile);
        capsule.verifyRouteFileBindings();
        FinalSubjectRuntimeSnapshot.Snapshot snapshot = capsule.runtimeSnapshot();
        return switch (capsule.route()) {
            case STAGE8_LEGACY -> prepareFinalCapsuleLegacy(capsule, snapshot);
            case STAGE8_COMPOSITE -> prepareFinalCapsuleComposite(capsule, snapshot);
            default -> throw new IllegalArgumentException(
                    "Stage 8 capsule route is not a Stage 8 semantic route");
        };
    }

    private PreparedSubjectAnalysis prepareFinalCapsuleLegacy(
            FinalSubjectExecutionCapsule capsule,
            FinalSubjectRuntimeSnapshot.Snapshot snapshot) throws Exception {
        long intakeStarted = System.nanoTime();
        Path root = capsule.routePath("repository_root");
        Path authorityFile = capsule.routePath("subject_authority");
        Path approvalFile = capsule.routePath("subject_approval");
        Path historicalRuntime = capsule.routePath("historical_runtime_evidence");
        Path buildSupport = capsule.routePath("build_support_path");
        Stage8DetachedAuthorityAdapter authority = Stage8DetachedAuthorityAdapter.load(
                root, authorityFile, approvalFile);
        requireEqual(capsule.authorityId(), authority.authorityId(),
                "capsule subject authority id");
        requireEqual(capsule.authorityVersion(), authority.authorityVersion(),
                "capsule subject authority version");
        requireEqual(capsule.repository().revision(), authority.subjectCommit(),
                "capsule subject revision");
        requireEqual(capsule.repository().tree(), authority.subjectGitTree(),
                "capsule subject tree");
        Stage8AnalysisRuntimeBindingValidator.HistoricalEvidence historical =
                runtimeValidator.validateHistoricalSubjectEvidence(historicalRuntime, authority);
        SemanticProjectIntake intake;
        Stage8IntakeEvidence intakeEvidence;
        if (authority.buildSystem() == BuildSystem.MAVEN) {
            AuthorityBoundMavenIntake.Execution execution = mavenIntake.inspect(
                    authority.mavenRequest(historical.mavenRuntime()));
            intake = execution.intake();
            var evidence = execution.evidence();
            intakeEvidence = new Stage8IntakeEvidence(evidence.admittedJavaFileCount(),
                    evidence.admittedJavaFileCount(), evidence.dependencyArtifactCount(),
                    evidence.resolutionArtifactCount(), evidence.ownedModuleCount(),
                    evidence.mavenValidationStatus());
        } else {
            AuthorityBoundGradleIntake.Execution execution = gradleIntake.inspect(
                    authority.gradleRequest(buildSupport));
            intake = execution.intake();
            var evidence = execution.evidence();
            intakeEvidence = new Stage8IntakeEvidence(evidence.admittedFileCount(),
                    evidence.admittedJavaFileCount(), evidence.dependencyArtifactCount(),
                    evidence.dependencyArtifactCount(), evidence.ownedModuleCount(),
                    "NOT_APPLICABLE");
        }
        SemanticAnalysisAuthority semanticAuthority = new RuntimeBoundStage8Authority(authority,
                snapshot.javaDistribution(), snapshot.javaVersion());
        return new PreparedSubjectAnalysis(authority.authorityId(), authority.fileSha256(),
                authority.payloadSha256(), authority.approvalFileSha256(),
                snapshot.manifestSha256(), intake, intakeEvidence, authority, null, null, null,
                "LEGACY_DETACHED_APPROVAL_CLOSED", "NOT_RUN", semanticAuthority, semanticCore,
                elapsedMillis(intakeStarted, System.nanoTime()),
                new ExecutionRuntime(snapshot.artifactPaths(), snapshot.javaExecutable(),
                        snapshot.javaReleaseFile(), snapshot),
                PreparationRequest.capsule(capsule.repositoryRoot(), capsule.source()));
    }

    private PreparedSubjectAnalysis prepareFinalCapsuleComposite(
            FinalSubjectExecutionCapsule capsule,
            FinalSubjectRuntimeSnapshot.Snapshot snapshot) throws Exception {
        long intakeStarted = System.nanoTime();
        Path evidenceRoot = capsule.routePath("evidence_repository_root");
        Path packageIndex = capsule.routePath("package_index");
        Path checkout = capsule.routePath("exact_checkout");
        Path review = capsule.routePath("independent_review");
        Path approvalFile = capsule.routePath("subject_approval");
        Path projection = capsule.routePath("scope_projection");
        Stage8SubjectAuthorityComposite subject = Stage8SubjectAuthorityComposite.loadProjected(
                evidenceRoot, packageIndex, checkout, projection);
        requireEqual(capsule.authorityId(), subject.authorityId(),
                "capsule subject authority id");
        requireEqual(capsule.authorityVersion(), subject.authorityVersion(),
                "capsule subject authority version");
        requireEqual(capsule.repository().revision(), subject.revision(),
                "capsule subject revision");
        requireEqual(capsule.repository().tree(), subject.tree(), "capsule subject tree");
        SubjectAuthorityApprovalV2Validator.Validation approval = subjectApprovalV2Validator
                .validate(evidenceRoot, approvalFile, subject.approvalExpectation(review));
        Stage8MixedBuildSemanticCoordinator.Execution mixed = mixedBuildCoordinator.prepare(subject);
        SemanticAnalysisAuthority semanticAuthority = new CompositeSemanticAuthority(subject,
                snapshot.javaDistribution(), snapshot.javaVersion(), mixed.intake());
        Stage8IntakeEvidence evidence = new Stage8IntakeEvidence(
                mixed.intake().sources().size(), mixed.intake().sources().size(),
                mixed.intake().buildMetadata().dependencyArtifactCount(),
                mixed.intake().buildMetadata().resolutionArtifactCount(),
                mixed.intake().buildMetadata().moduleOwnership().size(),
                mixed.mavenRootCount() == 0 ? "NOT_APPLICABLE" : "PASS");
        return new PreparedSubjectAnalysis(subject.authorityId(), subject.authorityFileSha256(),
                subject.authorityPayloadSha256(), approval.approvalSha256(),
                snapshot.manifestSha256(), mixed.intake(), evidence, null, subject, mixed,
                approval, "MICROSERVICE_SUBJECT_AUTHORITY_APPROVAL_V2_CLOSED", "NOT_RUN",
                semanticAuthority, semanticCore,
                elapsedMillis(intakeStarted, System.nanoTime()),
                new ExecutionRuntime(snapshot.artifactPaths(), snapshot.javaExecutable(),
                        snapshot.javaReleaseFile(), snapshot),
                PreparationRequest.capsule(capsule.repositoryRoot(), capsule.source()));
    }

    /**
     * One fresh-process repetition. The caller remains responsible for the authority-required two
     * process invocations and cross-repetition package closure.
     */
    public AnalysisOutput executeOnce(PreparedSubjectAnalysis prepared, Path outputDirectory,
                                      String executionId) throws Exception {
        return executeInto(prepared, outputDirectory, executionId, false, Map.of());
    }

    /**
     * Executes the real Stage 8 semantic path under the signed final-campaign approval and its
     * authority-bound atomic ledger. The caller cannot choose an output root: it is derived from
     * the approved plan and the exact predeclared execution id.
     */
    public FinalCampaignAnalysisOutput executeFinalCampaign(
            ApprovedCampaignExecution approved, PreparedSubjectAnalysis prepared,
            String executionId) throws Exception {
        if (approved == null || prepared == null)
            throw new IllegalArgumentException("Final semantic execution requires approved inputs");
        FinalCampaignAuthorityPlan plan = approved.readiness().authorityPlan();
        if (plan.kind() != FinalCampaignAuthorityPlan.Kind.SEMANTIC)
            throw new IllegalArgumentException("Derivation authority cannot execute semantic analysis");
        List<Path> exactInputs = preflightFinalCampaign(plan, prepared);
        if (!plan.subject().executionIds().contains(executionId))
            throw new IllegalArgumentException("Execution id is absent from the final semantic authority");
        approved.scientificInputs().requireExactly(exactInputs);
        FinalCampaignExecutionLedger.ExecutionSpec specification = approved.ledger().executions()
                .stream().filter(value -> value.executionId().equals(executionId)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "Execution id is absent from the approved final semantic ledger"));
        AtomicLong workerPid = new AtomicLong(-1L);
        PublishedExecution publication = new FinalCampaignExecutionGate().execute(
                approved, executionId,
                staging -> workerPid.set(launchFinalCampaignWorker(
                        approved, prepared, specification, staging, executionId)),
                (published, seal) -> validateFinalSemanticPublication(
                        published, executionId, workerPid.get()));
        Path root = publication.outputRoot();
        StreamingBundleFile bundle = new BundleSerializer().readStreamingFile(
                root.resolve("canonical-bundle.json"), Set.of());
        return new FinalCampaignAnalysisOutput(publication,
                new AnalysisOutput(bundle.analysisId(), bundle.sha256(),
                        bundle.byteLength(), bundle.silentLossCount(),
                        root.resolve("canonical-bundle.json"),
                        root.resolve("evidence-sidecar.json"),
                        root.resolve(JavaPathScopePackageArtifact.FILE_NAME)), workerPid.get());
    }

    /** Actual Stage 8 source, classpath, control and runtime roots opened by a worker. */
    public List<Path> requiredProductionScientificInputs(PreparedSubjectAnalysis prepared)
            throws Exception {
        if (prepared == null || !prepared.preparationRequest().complete())
            throw new IllegalArgumentException("Final Stage 8 preparation inputs are incomplete");
        List<Path> requestPaths = prepared.preparationRequest().paths();
        List<Path> inputs = new ArrayList<>(requestPaths.subList(1, requestPaths.size()));
        if (prepared.subject() != null) {
            inputs.add(prepared.subject().checkout());
            inputs.add(prepared.subject().packageIndex());
            inputs.addAll(prepared.subject().packageVerification().activeFiles());
        } else {
            inputs.add(prepared.authority().source());
            inputs.add(prepared.authority().approval());
            inputs.add(prepared.authority().checkoutRoot());
            if (prepared.authority().buildSystem() == BuildSystem.MAVEN)
                inputs.add(prepared.authority().dependencyCachePath());
        }
        prepared.intake().buildMetadata().orderedClasspath().forEach(value -> inputs.add(Path.of(value)));
        inputs.addAll(prepared.executionRuntime().artifacts());
        inputs.add(prepared.executionRuntime().javaExecutable());
        inputs.add(prepared.executionRuntime().javaReleaseFile());
        return ScientificInputSeal.minimalRoots(inputs);
    }

    /** Resolves and verifies either signed Stage 8 preparation form without running JDT. */
    public List<Path> preflightFinalCampaign(FinalCampaignAuthorityPlan plan,
                                             PreparedSubjectAnalysis prepared) throws Exception {
        if (plan == null || prepared == null
                || plan.kind() != FinalCampaignAuthorityPlan.Kind.SEMANTIC)
            throw new IllegalArgumentException("Final Stage 8 semantic plan is required");
        if (prepared.preparationRequest().route() == PreparationRoute.CAPSULE) {
            FinalSubjectExecutionCapsule capsule = FinalSubjectExecutionCapsule.load(
                    prepared.preparationRequest().paths().get(0),
                    prepared.preparationRequest().paths().get(1));
            validateFinalCampaignCapsuleRoute(plan, prepared, capsule);
        } else validateFinalCampaignRoute(plan, prepared);
        List<Path> exactInputs = new ArrayList<>(plan.boundInputs().stream()
                .map(FinalCampaignAuthorityPlan.BoundInput::resolvedPath).toList());
        exactInputs.addAll(requiredProductionScientificInputs(prepared));
        if (prepared.preparationRequest().route() == PreparationRoute.CAPSULE) {
            FinalSubjectExecutionCapsule capsule = FinalSubjectExecutionCapsule.load(
                    prepared.preparationRequest().paths().get(0),
                    prepared.preparationRequest().paths().get(1));
            exactInputs.addAll(capsule.exactEvidencePaths());
        }
        return ScientificInputSeal.minimalRoots(exactInputs);
    }

    private AnalysisOutput executeInto(PreparedSubjectAnalysis prepared, Path outputDirectory,
                                       String executionId, boolean preparedOutputRoot,
                                       Map<String, String> finalCampaignEvidence) throws Exception {
        if (prepared == null) throw new IllegalArgumentException("Prepared Stage 8 analysis is required");
        if (executionId == null || !executionId.startsWith("execution:")) {
            throw new IllegalArgumentException("Execution id must use the execution: namespace");
        }
        Path output = outputDirectory.toAbsolutePath().normalize();
        if (preparedOutputRoot) {
            requireEmptyPreJdtStaging(output);
        } else {
            if (Files.exists(output)) {
                throw new IllegalArgumentException("Stage 8 output already exists: " + output);
            }
            Path parent = output.getParent();
            if (parent == null || !Files.isDirectory(parent)) {
                throw new IllegalArgumentException("Stage 8 output parent is absent: " + output);
            }
            Files.createDirectory(output);
            requireEmptyPreJdtStaging(output);
        }
        long started = System.currentTimeMillis();
        NativeEvidenceCollector evidence = new NativeEvidenceCollector();
        SemanticAnalysisCore.CoreResult core = analyze(prepared, evidence);
        var bundle = core.bundle();
        var descriptor = core.descriptor();
        Map<String, Long> coreTimings = core.phaseTimingsMillis();
        core = null;
        String analysisId = bundle.analysis().analysisId();
        long silentLoss = bundle.coverage().silentLossCount();
        if (!bundle.coverage().conserved() || silentLoss != 0) {
            throw new IllegalStateException("Stage 8 coverage conservation or silent loss failed");
        }

        BundleSerializer serializer = new BundleSerializer();
        Path partial = output.resolve("canonical-bundle.json.partial");
        Path canonicalFile = output.resolve("canonical-bundle.json");
        long serializationStarted = System.nanoTime();
        var serialized = serializer.serializeTo(bundle, partial);
        long serializationCompleted = System.nanoTime();
        bundle = null;
        long jsonValidationStarted = System.nanoTime();
        var syntaxValidation = serializer.readStreamingFile(partial, Set.of());
        long jsonValidationCompleted = System.nanoTime();
        long typedReadbackStarted = System.nanoTime();
        var validated = serializer.readStreamingFile(
                partial, evidence.requiredCanonicalFactIds());
        long typedReadbackCompleted = System.nanoTime();
        long canonicalComparisonStarted = System.nanoTime();
        if (!serialized.resultHash().equals(validated.sha256())
                || !syntaxValidation.sha256().equals(validated.sha256())
                || serialized.byteLength() != validated.byteLength()
                || syntaxValidation.byteLength() != validated.byteLength()) {
            throw new IllegalStateException("Stage 8 canonical write/readback evidence differs");
        }
        validateSourceInventoryClosure(prepared.intake(), validated);
        long canonicalComparisonCompleted = System.nanoTime();
        var scopeArtifact = JavaPathScopePackageArtifact.write(output, analysisId,
                prepared.authorityFileSha256(), prepared.intake().sourceInventory().manifestHash(),
                validated.sha256(), prepared.intake().javaPathScopeLedger());
        SemanticModuleVisibilityV1.writeNew(
                output.resolve(SemanticModuleVisibilityV1.FILE_NAME),
                SemanticModuleVisibilityV1.produce(SemanticAnalysisAuthority.FINAL_PROFILE_ID,
                        analysisId, prepared.intake()));
        long publicationStarted = System.nanoTime();
        Files.move(partial, canonicalFile, StandardCopyOption.ATOMIC_MOVE);
        long publicationCompleted = System.nanoTime();

        evidence.attachCanonicalReferences(validated.nativeEvidenceReferences());
        List<EvidenceRecord> records = new ArrayList<>(evidence.evidenceRecords());
        records.add(EvidenceRecord.create(EvidenceKind.LOG,
                "Stage 8 authority-bound semantic repetition completed", List.of(),
                Map.of("authority_payload_sha256", prepared.authorityPayloadSha256(),
                        "runtime_binding_sha256", prepared.runtimeBindingFileSha256(),
                        "build_system", prepared.intake().buildMetadata().buildSystem().name())));
        long completed = System.currentTimeMillis();
        Map<String, String> executionInformation = new java.util.TreeMap<>();
        executionInformation.put("authorityFileSha256", prepared.authorityFileSha256());
        executionInformation.put("authorityPayloadSha256", prepared.authorityPayloadSha256());
        executionInformation.put("detachedApprovalSha256", prepared.approvalFileSha256());
        executionInformation.put("runtimeBindingSha256", prepared.runtimeBindingFileSha256());
        executionInformation.put("sourceInventoryHash", prepared.intake().sourceInventory().manifestHash());
        executionInformation.put("classpathManifestHash",
                prepared.intake().buildMetadata().classpathManifestHash());
        executionInformation.put("javaPathScopeArtifactSha256", scopeArtifact.artifactSha256());
        executionInformation.put("javaPathScopeLedgerSha256", scopeArtifact.ledgerSha256());
        executionInformation.put("javaPathScopeDiscovered",
                Long.toString(scopeArtifact.discoveredJavaPaths()));
        executionInformation.put("processId", Long.toString(ProcessHandle.current().pid()));
        executionInformation.put("jvmInstance", ManagementFactory.getRuntimeMXBean().getName());
        executionInformation.putAll(finalCampaignEvidence);
        EvidenceSidecar sidecar = EvidenceSidecar.create(analysisId, executionId, "JDT",
                descriptor, records, phaseTimings(prepared, coreTimings,
                        serializationStarted, serializationCompleted,
                        jsonValidationStarted, jsonValidationCompleted,
                        typedReadbackStarted, typedReadbackCompleted,
                        canonicalComparisonStarted, canonicalComparisonCompleted,
                        publicationStarted, publicationCompleted, completed - started),
                Map.of("used", Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()),
                executionInformation);
        sidecar.validateAgainst(descriptor);
        sidecar.validateReferences(validated.confirmedFactIds());
        new NativeEvidenceLeakageGuard().validate(canonicalFile, sidecar);
        Path sidecarFile = output.resolve("evidence-sidecar.json");
        new EvidenceSidecarWriter().writeNew(sidecarFile, sidecar);
        new EvidenceSidecarReader().readValidated(sidecarFile);
        return new AnalysisOutput(analysisId, validated.sha256(), serialized.byteLength(),
                silentLoss, canonicalFile, sidecarFile, scopeArtifact.path());
    }

    private static void validateFinalCampaignRoute(FinalCampaignAuthorityPlan plan,
                                                   PreparedSubjectAnalysis prepared)
            throws Exception {
        FinalCampaignAuthorityPlan.ExecutionRoute expected = prepared.subject() == null
                ? FinalCampaignAuthorityPlan.ExecutionRoute.STAGE8_LEGACY
                : FinalCampaignAuthorityPlan.ExecutionRoute.STAGE8_COMPOSITE;
        if (plan.subject().executionRoute() != expected)
            throw new IllegalArgumentException("Prepared Stage 8 form differs from signed execution route");
        Path primary;
        String primaryHash;
        if (prepared.subject() != null) {
            Stage8SubjectAuthorityComposite subject = prepared.subject();
            requireEqual(plan.subject().subjectId(), subject.subjectId(), "final campaign subject id");
            requireEqual(plan.subject().revision(), subject.revision(), "final campaign revision");
            requireEqual(plan.subject().tree(), subject.tree(), "final campaign tree");
            primary = subject.packageIndex();
            primaryHash = subject.packageIndexSha256();
        } else {
            requireEqual(plan.subject().revision(), prepared.authority().subjectCommit(),
                    "final campaign revision");
            requireEqual(plan.subject().tree(), prepared.authority().subjectGitTree(),
                    "final campaign tree");
            primary = prepared.authority().source();
            primaryHash = prepared.authority().fileSha256();
        }
        plan.requireBoundInput(primary, primaryHash, "Stage 8 subject execution input");
        if (!plan.subject().executionInput().resolvedPath().equals(primary.toAbsolutePath().normalize()))
            throw new IllegalArgumentException("Stage 8 route input differs from signed subject input");
    }

    private static void validateFinalCampaignCapsuleRoute(
            FinalCampaignAuthorityPlan plan, PreparedSubjectAnalysis prepared,
            FinalSubjectExecutionCapsule capsule) throws Exception {
        FinalCampaignAuthorityPlan.ExecutionRoute expected = prepared.subject() == null
                ? FinalCampaignAuthorityPlan.ExecutionRoute.STAGE8_LEGACY
                : FinalCampaignAuthorityPlan.ExecutionRoute.STAGE8_COMPOSITE;
        if (plan.subject().executionRoute() != expected || capsule.route() != expected)
            throw new IllegalArgumentException("Capsule Stage 8 route differs from campaign route");
        requireEqual(plan.subject().subjectId(), capsule.subjectId(),
                "final campaign capsule subject id");
        requireEqual(plan.subject().revision(), capsule.repository().revision(),
                "final campaign capsule revision");
        requireEqual(plan.subject().tree(), capsule.repository().tree(),
                "final campaign capsule tree");
        requireEqual(plan.implementationCommit(), capsule.runtime().implementationCommit(),
                "final campaign capsule implementation commit");
        requireEqual(plan.implementationTree(), capsule.runtime().implementationTree(),
                "final campaign capsule implementation tree");
        plan.requireBoundInput(capsule.source(), capsule.sha256(),
                "Stage 8 final-subject execution capsule");
        if (!plan.subject().executionInput().resolvedPath().equals(capsule.source()))
            throw new IllegalArgumentException("Stage 8 capsule differs from signed subject input");
    }

    private static long launchFinalCampaignWorker(
            ApprovedCampaignExecution approved, PreparedSubjectAnalysis prepared,
            FinalCampaignExecutionLedger.ExecutionSpec specification, Path staging,
            String executionId) throws Exception {
        long maximumHeapBytes = finalCampaignWorkerMaximumHeapBytes(prepared.authority(), prepared.subject());
        List<String> jvmOptions = List.of("-Xmx" + maximumHeapBytes, "-Dfile.encoding=UTF-8",
                "-Duser.language=en", "-Duser.country=US", "-Duser.timezone=UTC");
        List<String> workerArguments = new ArrayList<>();
        workerArguments.add("FINAL_CAMPAIGN_WORKER");
        workerArguments.add(prepared.preparationRequest().route().name());
        prepared.preparationRequest().paths().forEach(
                value -> workerArguments.add(value.toString()));
        workerArguments.add(staging.toString());
        workerArguments.add(specification.outputRoot().toString());
        workerArguments.add(executionId);
        workerArguments.add(approved.readiness().authoritySha256());
        workerArguments.add(approved.readiness().authorityPlan().planSha256());
        workerArguments.add(approved.approval().approvalSha256());
        workerArguments.add(approved.ledger().root().toString());
        workerArguments.add(Boolean.toString(approved.approval().v2()));
        FinalCampaignLauncherScratch.Session launcherScratch =
                FinalCampaignLauncherScratch.create(staging, executionId);
        if (prepared.executionRuntime().snapshot() != null) {
            var launch = SealedRuntimeClasspathLauncher.launch(
                    prepared.executionRuntime().snapshot(),
                    Stage8MicroserviceAnalysisEntryPoint.class.getName(), jvmOptions,
                    workerArguments, launcherScratch.root(), launcherScratch.stdout(),
                    launcherScratch.stderr(), java.time.Duration.ofHours(2));
            launcherScratch.recordSealedLaunch(launch);
            launcherScratch.copyWorkerStreamsIntoScientificStaging();
            return launch.processId();
        }
        List<String> command = new ArrayList<>();
        command.add(prepared.executionRuntime().javaExecutable().toString());
        command.addAll(jvmOptions);
        command.add("-cp");
        command.add(String.join(java.io.File.pathSeparator,
                prepared.executionRuntime().artifacts().stream().map(Path::toString).toList()));
        command.add(Stage8MicroserviceAnalysisEntryPoint.class.getName());
        command.addAll(workerArguments);
        long processId = FreshJvmProcess.run(command, launcherScratch.stdout(),
                launcherScratch.stderr(), java.time.Duration.ofHours(2).toMillis());
        launcherScratch.recordDirectLaunch(processId);
        launcherScratch.copyWorkerStreamsIntoScientificStaging();
        return processId;
    }

    /** Uses the active sealed subject control, retaining the historical absent-control default. */
    static long finalCampaignWorkerMaximumHeapBytes(Stage8DetachedAuthorityAdapter authority) {
        return finalCampaignWorkerMaximumHeapBytes(authority, null);
    }

    static long finalCampaignWorkerMaximumHeapBytes(Stage8DetachedAuthorityAdapter authority,
                                                    Stage8SubjectAuthorityComposite subject) {
        if (authority != null && subject != null)
            throw new IllegalArgumentException("Ambiguous legacy and composite heap authorities");
        long sealedDefault = 536_870_912L;
        long signedMaximum = subject != null ? subject.maximumHeapBytes()
                : authority != null ? authority.maximumHeapBytes() : 0L;
        return signedMaximum > 0L ? signedMaximum : sealedDefault;
    }

    private static void runFinalCampaignWorker(String[] args) throws Exception {
        boolean packageV2 = Boolean.parseBoolean(args[args.length - 1]);
        try (ExecutionTelemetryProbe telemetry = packageV2
                ? ExecutionTelemetryProbe.start() : null) {
            PreparationRoute route = PreparationRoute.valueOf(args[1]);
            int cursor;
            if (route == PreparationRoute.COMPOSITE) {
                if (args.length != 16) throw new IllegalArgumentException(
                        "Composite final worker argument closure differs");
                cursor = 8;
            } else if (route == PreparationRoute.LEGACY) {
                if (args.length != 15) throw new IllegalArgumentException(
                        "Legacy final worker argument closure differs");
                cursor = 7;
            } else {
                if (args.length != 12) throw new IllegalArgumentException(
                        "Capsule final worker argument closure differs");
                cursor = 4;
            }
            Path staging = Path.of(args[cursor]).toAbsolutePath().normalize();
            Path published = Path.of(args[cursor + 1]).toAbsolutePath().normalize();
            requireFinalWorkerStaging(staging, published);
            requireEmptyPreJdtStaging(staging);

            Stage8MicroserviceAnalysisEntryPoint entry =
                    new Stage8MicroserviceAnalysisEntryPoint();
            PreparedSubjectAnalysis prepared;
            if (route == PreparationRoute.COMPOSITE) {
                prepared = entry.prepareSubjectAnalysis(Path.of(args[2]), Path.of(args[3]),
                        Path.of(args[4]), Path.of(args[5]), Path.of(args[6]), Path.of(args[7]));
            } else if (route == PreparationRoute.LEGACY) {
                prepared = entry.prepare(Path.of(args[2]), Path.of(args[3]), Path.of(args[4]),
                        Path.of(args[5]), Path.of(args[6]));
            } else {
                Path repositoryRoot = Path.of(args[2]);
                Path capsuleFile = Path.of(args[3]);
                FinalSubjectExecutionCapsule capsule = FinalSubjectExecutionCapsule.load(
                        repositoryRoot, capsuleFile);
                capsule.runtimeSnapshot().verifyCurrentProcess();
                prepared = entry.prepareFinalCapsule(repositoryRoot, capsuleFile);
            }
            String executionId = args[cursor + 2];
            Map<String, String> evidence = Map.of(
                    "finalCampaignAuthoritySha256", requiredSha256(
                            args[cursor + 3], "authority"),
                    "finalCampaignAuthorityPlanSha256", requiredSha256(
                            args[cursor + 4], "plan"),
                    "finalCampaignApprovalSha256", requiredSha256(
                            args[cursor + 5], "approval"),
                    "finalCampaignLedgerRoot",
                    Path.of(args[cursor + 6]).toAbsolutePath().normalize().toString());
            if (packageV2) {
                entry.executeInto(prepared, staging, executionId, true, evidence);
                EvidenceSidecar sidecar = new EvidenceSidecarReader().readValidated(
                        staging.resolve("evidence-sidecar.json"));
                telemetry.finishAndWrite(staging, sidecar.timingsMillis());
            } else entry.executeInto(prepared, staging, executionId, true, evidence);
        }
    }

    private static void requireFinalWorkerStaging(Path staging, Path published) {
        String name = staging.getFileName().toString();
        if (!name.matches("\\.campaign-[1-9][0-9]*\\.staging")
                || !staging.equals(published.resolveSibling(name)))
            throw new IllegalArgumentException("Final worker staging root differs from claimed output");
    }

    /** Shared final stop point: readiness returns here; scientific execution invokes JDT next. */
    private static void requireEmptyPreJdtStaging(Path staging) throws Exception {
        if (!Files.isDirectory(staging))
            throw new IllegalArgumentException("Campaign staging output is absent: " + staging);
        try (var members = Files.list(staging)) {
            if (members.findAny().isPresent())
                throw new IllegalArgumentException(
                        "Campaign staging output is not empty at the pre-JDT boundary: " + staging);
        }
    }

    private static String requiredSha256(String value, String label) {
        if (value == null || !value.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("Invalid final campaign " + label + " hash");
        return value;
    }

    private static void validateFinalSemanticPublication(Path published, String executionId,
                                                         long workerPid) throws Exception {
        Path canonical = published.resolve("canonical-bundle.json");
        Path sidecar = published.resolve("evidence-sidecar.json");
        Path scope = published.resolve(JavaPathScopePackageArtifact.FILE_NAME);
        if (!Files.isRegularFile(canonical) || !Files.isRegularFile(sidecar)
                || !Files.isRegularFile(scope))
            throw new IllegalArgumentException("Final semantic package closure is incomplete");
        StreamingBundleFile bundle = new BundleSerializer().readStreamingFile(canonical, Set.of());
        if (bundle.silentLossCount() != 0 || bundle.observedCandidates() != bundle.terminalCandidates())
            throw new IllegalArgumentException("Final semantic publication is not lossless");
        EvidenceSidecar evidence = new EvidenceSidecarReader().readValidated(sidecar);
        requireEqual(executionId, evidence.executionId(), "Stage 8 sidecar execution id");
        String sidecarPid = evidence.executionInformation().get("processId");
        if (!Long.toString(workerPid).equals(sidecarPid)
                || workerPid == ProcessHandle.current().pid())
            throw new IllegalArgumentException("Stage 8 worker PID is not the claimed fresh JVM");
        if (!JavaPathScopePackageArtifact.read(scope).ledger().conserved())
            throw new IllegalArgumentException("Final semantic Java path scope is not conserved");
    }

    private static SemanticAnalysisCore.CoreResult analyze(PreparedSubjectAnalysis prepared,
                                                           NativeEvidenceCollector evidence) throws Exception {
        if (prepared == null || evidence == null) {
            throw new IllegalArgumentException("Prepared Stage 8 analysis and evidence collector are required");
        }
        return prepared.semanticCore().analyze(prepared.semanticAuthority(), prepared.intake(),
                new JdtFrontendProvider(), evidence);
    }

    private static void validateSourceInventoryClosure(SemanticProjectIntake intake,
                                                       StreamingBundleFile bundle) {
        Map<String, IntakeSource> expected = new java.util.TreeMap<>();
        intake.sources().forEach(source -> expected.put(source.repositoryRelativePath(), source));
        Set<String> seen = new HashSet<>();
        for (StreamingBundleFile.SourceFile file : bundle.sourceFiles()) {
            String path = file.path();
            IntakeSource source = expected.get(path);
            if (source == null || !seen.add(path)) {
                throw new IllegalArgumentException("Stage 8 bundle source closure differs: " + path);
            }
            requireEqual(source.document().fileId(), file.id(), "source file id");
            requireEqual(source.document().contentHash(), file.originalHash(), "source hash");
            if (source.document().originalBytes().length != file.originalByteLength()) {
                throw new IllegalArgumentException("Stage 8 source byte length differs: " + path);
            }
        }
        if (!seen.equals(expected.keySet())) {
            throw new IllegalArgumentException("Stage 8 source inventory closure failed");
        }
    }

    private static Map<String, Long> phaseTimings(
            PreparedSubjectAnalysis prepared, Map<String, Long> coreTimings,
            long serializationStarted, long serializationCompleted,
            long jsonValidationStarted, long jsonValidationCompleted,
            long typedReadbackStarted, long typedReadbackCompleted,
            long canonicalComparisonStarted, long canonicalComparisonCompleted,
            long publicationStarted, long publicationCompleted, long total) {
        java.util.TreeMap<String, Long> phases = new java.util.TreeMap<>();
        phases.put("source_intake", prepared.sourceIntakeMillis());
        phases.putAll(coreTimings);
        phases.put("serialization", elapsedMillis(serializationStarted, serializationCompleted));
        phases.put("json_validation", elapsedMillis(jsonValidationStarted, jsonValidationCompleted));
        phases.put("typed_readback", elapsedMillis(typedReadbackStarted, typedReadbackCompleted));
        phases.put("canonical_comparison",
                elapsedMillis(canonicalComparisonStarted, canonicalComparisonCompleted));
        phases.put("publication", elapsedMillis(publicationStarted, publicationCompleted));
        phases.put("total", total);
        return Map.copyOf(phases);
    }

    private static long elapsedMillis(long started, long completed) {
        return Math.max(0L, java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(completed - started));
    }

    private static void requireEqual(String expected, String actual, String label) {
        if (!expected.equals(actual)) {
            throw new IllegalArgumentException(label + " differs: expected " + expected + " but was " + actual);
        }
    }

    public record AnalysisOutput(String analysisId, String canonicalBundleSha256,
                                 long canonicalBundleBytes, long silentLossCount,
                                 Path canonicalBundle, Path evidenceSidecar,
                                  Path javaPathScopeLedger) { }

    public record FinalCampaignAnalysisOutput(PublishedExecution publication,
                                              AnalysisOutput analysis, long workerPid) { }

    public record PreparedSubjectAnalysis(String authorityId, String authorityFileSha256,
                                   String authorityPayloadSha256, String approvalFileSha256,
                                   String runtimeBindingFileSha256, SemanticProjectIntake intake,
                                   Stage8IntakeEvidence intakeEvidence,
                                   Stage8DetachedAuthorityAdapter authority,
                                   Stage8SubjectAuthorityComposite subject,
                                   Stage8MixedBuildSemanticCoordinator.Execution mixedBuild,
                                   SubjectAuthorityApprovalV2Validator.Validation approval,
                                   String approvalStatus, String semanticAnalysisStatus,
                                   SemanticAnalysisAuthority semanticAuthority,
                                   SemanticAnalysisCore semanticCore, long sourceIntakeMillis,
                                   ExecutionRuntime executionRuntime,
                                   PreparationRequest preparationRequest) {
        public PreparedSubjectAnalysis {
            if (authorityId == null || authorityFileSha256 == null
                    || authorityPayloadSha256 == null || approvalFileSha256 == null
                    || runtimeBindingFileSha256 == null || intake == null || intakeEvidence == null
                    || approvalStatus == null || semanticAnalysisStatus == null
                    || semanticAuthority == null || semanticCore == null
                    || executionRuntime == null || preparationRequest == null
                    || sourceIntakeMillis < 0
                    || (authority == null) == (subject == null)) {
                throw new IllegalArgumentException("Prepared Stage 8 analysis is incomplete");
            }
        }
    }

    public record ExecutionRuntime(List<Path> artifacts, Path javaExecutable,
                                   Path javaReleaseFile,
                                   FinalSubjectRuntimeSnapshot.Snapshot snapshot) {
        public ExecutionRuntime {
            if (artifacts == null || artifacts.isEmpty() || javaExecutable == null
                    || javaReleaseFile == null)
                throw new IllegalArgumentException("Stage 8 execution runtime is incomplete");
            artifacts = artifacts.stream().map(value -> value.toAbsolutePath().normalize())
                    .toList();
            if (artifacts.stream().distinct().count() != artifacts.size())
                throw new IllegalArgumentException("Stage 8 execution runtime is duplicated");
            javaExecutable = javaExecutable.toAbsolutePath().normalize();
            javaReleaseFile = javaReleaseFile.toAbsolutePath().normalize();
        }
    }

    public enum PreparationRoute { LEGACY, COMPOSITE, CAPSULE }

    public record PreparationRequest(PreparationRoute route, List<Path> paths,
                                     boolean complete) {
        public PreparationRequest {
            if (route == null || paths == null) throw new IllegalArgumentException(
                    "Stage 8 preparation request is incomplete");
            paths = paths.stream().map(value -> value.toAbsolutePath().normalize()).toList();
            int expected = switch (route) {
                case COMPOSITE -> 6;
                case LEGACY -> 5;
                case CAPSULE -> 2;
            };
            if (complete != (paths.size() == expected))
                throw new IllegalArgumentException("Stage 8 preparation request arity differs");
        }

        static PreparationRequest composite(Path repositoryRoot, Path packageIndex,
                                            Path checkout, Path review, Path approval,
                                            Path runtimeBinding) {
            return create(PreparationRoute.COMPOSITE, repositoryRoot, packageIndex, checkout,
                    review, approval, runtimeBinding);
        }

        static PreparationRequest legacy(Path repositoryRoot, Path authority, Path approval,
                                         Path runtimeBinding, Path buildSupport) {
            return create(PreparationRoute.LEGACY, repositoryRoot, authority, approval,
                    runtimeBinding, buildSupport);
        }

        static PreparationRequest capsule(Path repositoryRoot, Path capsule) {
            return create(PreparationRoute.CAPSULE, repositoryRoot, capsule);
        }

        private static PreparationRequest create(PreparationRoute route, Path... values) {
            List<Path> paths = java.util.Arrays.stream(values)
                    .filter(java.util.Objects::nonNull).toList();
            return new PreparationRequest(route, paths, paths.size() == values.length);
        }
    }

    public record Stage8IntakeEvidence(int admittedFileCount, int admittedJavaFileCount,
                                      int dependencyArtifactCount, int resolutionArtifactCount,
                                      int ownedModuleCount, String mavenValidationStatus) { }

    private record RuntimeBoundStage8Authority(Stage8DetachedAuthorityAdapter delegate,
                                               String runtimeDistribution,
                                               String runtimeJavaVersion)
            implements SemanticAnalysisAuthority {
        @Override public String authorityId() { return delegate.authorityId(); }
        @Override public String fileSha256() { return delegate.fileSha256(); }
        @Override public String payloadSha256() { return delegate.payloadSha256(); }
        @Override public String subjectName() { return delegate.subjectName(); }
        @Override public String repositoryKey() { return delegate.repositoryKey(); }
        @Override public String subjectCommit() { return delegate.subjectCommit(); }
        @Override public String subjectGitTree() { return delegate.subjectGitTree(); }
        @Override public String analyzerDistribution() { return runtimeDistribution; }
        @Override public String analyzerJavaVersion() { return runtimeJavaVersion; }
        @Override public String encoding() { return delegate.encoding(); }
        @Override public AnalysisMode requestedAnalysisMode() { return delegate.requestedAnalysisMode(); }
        @Override public String requestedResolutionProfile() {
            return delegate.requestedResolutionProfile();
        }
        @Override public ScopeManifest scopeManifest() { return delegate.scopeManifest(); }
    }

    private record CompositeSemanticAuthority(
            Stage8SubjectAuthorityComposite subject, String runtimeDistribution,
            String runtimeJavaVersion, SemanticProjectIntake intake)
            implements SemanticAnalysisAuthority {
        @Override public String authorityId() { return subject.authorityId(); }
        @Override public String fileSha256() {
            try { return subject.authorityFileSha256(); }
            catch (Exception exception) { throw new IllegalStateException(exception); }
        }
        @Override public String payloadSha256() {
            try { return subject.authorityPayloadSha256(); }
            catch (Exception exception) { throw new IllegalStateException(exception); }
        }
        @Override public String subjectName() { return subject.subjectName(); }
        @Override public String repositoryKey() { return subject.repositoryIdentity(); }
        @Override public String subjectCommit() { return subject.revision(); }
        @Override public String subjectGitTree() { return subject.tree(); }
        @Override public String analyzerDistribution() { return runtimeDistribution; }
        @Override public String analyzerJavaVersion() { return runtimeJavaVersion; }
        @Override public String encoding() { return Stage8DetachedAuthorityAdapter.ENCODING; }
        @Override public AnalysisMode requestedAnalysisMode() { return AnalysisMode.FULL; }
        @Override public String requestedResolutionProfile() {
            return "MIXED_BUILD_MODULE_SPECIFIC_CLASSPATHS";
        }
        @Override public ScopeManifest scopeManifest() {
            List<ScopeRule> rules = intake.projectModel().buildUnits().stream()
                    .flatMap(unit -> unit.sourceRoots().stream())
                    .map(root -> new ScopeRule(root.path(), ScopeInclusion.INCLUDED,
                            SourceRole.PRODUCTION,
                            "Authority-admitted production source root"))
                    .distinct().toList();
            return new ScopeManifest("stage8-subject-composite-scope-v1", rules);
        }
    }

    private static String javaDistribution(Path releaseFile) throws Exception {
        String implementor = "UNKNOWN";
        String version = "UNKNOWN";
        for (String line : Files.readAllLines(releaseFile)) {
            if (line.startsWith("IMPLEMENTOR=\"")) implementor = unquote(line);
            if (line.startsWith("IMPLEMENTOR_VERSION=\"")) version = unquote(line);
        }
        return implementor + " " + version;
    }

    private static String unquote(String line) {
        String value = line.substring(line.indexOf('=') + 1);
        return value.startsWith("\"") && value.endsWith("\"")
                ? value.substring(1, value.length() - 1) : value;
    }
}
