package org.mono2micro.parser.validation.harness;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.DosFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.validation.JavaStaticSemanticsSchemaContract;
import org.mono2micro.parser.validation.harness.FinalCampaignApprovalValidator.AuthorizedCampaignApproval;
import org.mono2micro.parser.validation.harness.FinalCampaignApprovalValidator.AuthorizedCampaignApprovalV2;
import org.mono2micro.parser.validation.harness.FinalCampaignApprovalValidator.ApprovalExpectationV2;

/** Public readiness, approval and atomic execution boundary for the final Java campaign. */
public final class FinalCampaignExecutionGate {
    private final FinalCampaignApprovalValidator approvalValidator =
            new FinalCampaignApprovalValidator();

    /** Produces a deliberately non-executable readiness value. */
    public FinalCampaignReadiness prepareReadiness(String campaignId, String subjectId, String scope,
                                                   Path authorityFile, Path registryFile)
            throws IOException {
        requireText(campaignId, "campaignId");
        requireText(subjectId, "subjectId");
        requireText(scope, "scope");
        Path authority = requireRegularUnlinked(authorityFile, "campaign authority");
        Path registryPath = requireRegularUnlinked(registryFile, "trusted reviewer registry");
        FinalCampaignAuthorityPlan authorityPlan = FinalCampaignAuthorityPlan.load(
                authority, subjectId, scope);
        if (!campaignId.equals(authorityPlan.campaignId()))
            throw invalid("Caller campaign differs from signed authority");
        TrustedReviewerRegistry registry = TrustedReviewerRegistry.load(registryPath);
        if (!campaignId.equals(registry.campaignId()))
            throw invalid("Campaign authority and trusted reviewer registry identify different campaigns");
        List<Path> controlFiles = new java.util.ArrayList<>(List.of(authority, registryPath));
        if (authorityPlan.authorityState()
                == FinalCampaignAuthorityPlan.AuthorityState.FINALIZED_PENDING_APPROVAL) {
            requireV2RegistryBinding(authorityPlan, registryPath, registry);
            controlFiles.add(authorityPlan.externalReviewBinding().resolvedPath());
            authorityPlan.predecessorBinding().boundInput()
                    .ifPresent(value -> controlFiles.add(value.resolvedPath()));
        }
        ScientificInputSeal controlSeal = ScientificInputSeal.capture(controlFiles);
        return new FinalCampaignReadiness(campaignId, subjectId, scope, authority, registryPath,
                Hashing.sha256HexOfFile(authority), registry.registrySha256(), authorityPlan,
                controlSeal);
    }

    /** Creates the only approval-eligible ledger shape from the signed authority plan. */
    public FinalCampaignExecutionLedger initializeLedger(FinalCampaignReadiness readiness,
                                                         Path ledgerRoot, Path outputBase,
                                                         ScientificInputSeal scientificInputs)
            throws IOException {
        if (readiness == null || scientificInputs == null)
            throw invalid("Readiness and scientific input seal are required");
        readiness.controlSeal().verify();
        validatePreparedAuthority(readiness);
        scientificInputs.verify();
        scientificInputs.requireCovers(readiness.authorityPlan().boundInputs().stream()
                .map(FinalCampaignAuthorityPlan.BoundInput::resolvedPath).toList());
        return FinalCampaignExecutionLedger.initializeAuthorityBound(ledgerRoot,
                readiness.authorityPlan(), readiness.authoritySha256(), scientificInputs,
                outputBase);
    }

    /** Converts readiness to an executable type only after signature and registry authorization. */
    public ApprovedCampaignExecution approve(FinalCampaignReadiness readiness, Path approvalFile,
                                             FinalCampaignExecutionLedger ledger,
                                             ScientificInputSeal scientificInputs)
            throws IOException {
        if (readiness == null || ledger == null || scientificInputs == null)
            throw invalid("Readiness, execution ledger and scientific input seal are required");
        readiness.controlSeal().verify();
        validatePreparedAuthority(readiness);
        TrustedReviewerRegistry registry = TrustedReviewerRegistry.load(readiness.registryFile());
        CampaignApproval approval;
        if (readiness.authorityPlan().authorityState()
                == FinalCampaignAuthorityPlan.AuthorityState.FINALIZED_PENDING_APPROVAL) {
            requireV2RegistryBinding(readiness.authorityPlan(), readiness.registryFile(), registry);
            var integrity = approvalValidator.verifySignatureV2(
                    repositoryRoot(readiness.authorityFile()), approvalFile);
            AuthorizedCampaignApprovalV2 authorized = approvalValidator.authorizeV2(
                    integrity, registry, approvalExpectation(readiness));
            approval = CampaignApproval.v2(authorized);
        } else {
            var integrity = approvalValidator.verifySignature(approvalFile);
            AuthorizedCampaignApproval authorized = approvalValidator.authorize(integrity, registry,
                    readiness.authoritySha256());
            approval = CampaignApproval.legacy(authorized, readiness.registryFile());
        }
        if (!approval.scope().equals(readiness.scope()))
            throw invalid("Approval scope differs from the prepared campaign scope");
        validateLedger(readiness, ledger, scientificInputs);
        Path approvalPath = requireRegularUnlinked(approvalFile, "campaign approval");
        ScientificInputSeal controls = ScientificInputSeal.capture(List.of(
                readiness.authorityFile(), readiness.registryFile(), approvalPath));
        return new ApprovedCampaignExecution(readiness, approval, ledger, scientificInputs, controls);
    }

    /**
     * Claims, runs, validates and atomically publishes one predeclared execution. All control,
     * source/classpath/runtime and package seals are revalidated inside this method.
     */
    public PublishedExecution execute(ApprovedCampaignExecution approved, String executionId,
                                      ScientificExecution execution,
                                      PostPublicationAudit postPublicationAudit) throws Exception {
        return executeObserved(approved, executionId, execution, postPublicationAudit,
                LifecycleObserver.NO_OP);
    }

    /** Package-visible production lifecycle seam used only by neutral crash/failure tests. */
    public PublishedExecution executeForTesting(ApprovedCampaignExecution approved,
                                                String executionId,
                                                ScientificExecution execution,
                                                PostPublicationAudit postPublicationAudit,
                                                LifecycleObserver observer) throws Exception {
        if (observer == null) throw invalid("Lifecycle observer is required");
        return executeObserved(approved, executionId, execution, postPublicationAudit, observer);
    }

    private PublishedExecution executeObserved(ApprovedCampaignExecution approved,
                                               String executionId,
                                               ScientificExecution execution,
                                               PostPublicationAudit postPublicationAudit,
                                               LifecycleObserver observer) throws Exception {
        if (approved == null || execution == null || postPublicationAudit == null)
            throw invalid("Approved execution, scientific callback and publication audit are required");
        if (approved.readiness().authorityPlan().authorityState()
                == FinalCampaignAuthorityPlan.AuthorityState.FINALIZED_PENDING_APPROVAL)
            return executeV2(approved, executionId, execution, postPublicationAudit, observer);
        if (observer != LifecycleObserver.NO_OP)
            throw invalid("Lifecycle fault injection is available only for campaign-v2");
        return executeLegacy(approved, executionId, execution, postPublicationAudit);
    }

    private PublishedExecution executeLegacy(ApprovedCampaignExecution approved, String executionId,
                                              ScientificExecution execution,
                                              PostPublicationAudit postPublicationAudit)
            throws Exception {
        revalidateApprovalAndControls(approved);
        approved.scientificInputs().verify();
        FinalCampaignExecutionLedger.ExecutionSpec specification = approved.ledger().executions()
                .stream().filter(value -> value.executionId().equals(executionId)).findFirst()
                .orElseThrow(() -> invalid("Undeclared execution id: " + executionId));
        FinalCampaignExecutionLedger.Claim claim = approved.ledger().claim(
                executionId, specification.outputRoot());
        Path output = claim.outputRoot();
        // Keep the operational name short: Windows filesystem identity probes are path-length
        // sensitive, while the final authority-derived output path remains exact and unchanged.
        Path staging = output.resolveSibling(".campaign-" + specification.ordinal() + ".staging");
        try {
            if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS))
                throw invalid("Execution staging root already exists: " + staging);
            Files.createDirectory(staging);
            claim.start();
            execution.run(staging);

            approved.scientificInputs().verify();
            ScientificInputSeal prePublication = ScientificInputSeal.capture(List.of(staging));
            revalidateApprovalAndControls(approved);
            claim.validated();

            Files.move(staging, output, StandardCopyOption.ATOMIC_MOVE);
            ScientificInputSeal postPublication = ScientificInputSeal.capture(List.of(output));
            if (!prePublication.contentSha256().equals(postPublication.contentSha256()))
                throw invalid("Pre-publication and post-publication package seals differ");
            postPublicationAudit.validate(output, postPublication);
            revalidateApprovalAndControls(approved);
            approved.scientificInputs().verify();
            claim.published();
            return new PublishedExecution(executionId, output, prePublication.contentSha256(),
                    postPublication.sealSha256());
        } catch (Exception | Error failure) {
            try { claim.failedForensic(failure); }
            catch (Throwable ledgerFailure) { failure.addSuppressed(ledgerFailure); }
            throw failure;
        }
    }

    /** Complete package-v2 assembly happens before the sole create-once final-root move. */
    private PublishedExecution executeV2(ApprovedCampaignExecution approved, String executionId,
                                          ScientificExecution execution,
                                          PostPublicationAudit postPublicationAudit,
                                          LifecycleObserver observer)
            throws Exception {
        revalidateApprovalAndControls(approved);
        approved.scientificInputs().verify();
        FinalCampaignExecutionLedger.ExecutionSpec specification = approved.ledger().executions()
                .stream().filter(value -> value.executionId().equals(executionId)).findFirst()
                .orElseThrow(() -> invalid("Undeclared execution id: " + executionId));
        observer.observe(LifecyclePhase.BEFORE_CLAIM, specification.outputRoot());
        FinalCampaignExecutionLedger.Claim claim = approved.ledger().claim(
                executionId, specification.outputRoot());
        Path output = claim.outputRoot();
        Path staging = output.resolveSibling(".campaign-" + specification.ordinal() + ".staging");
        long phaseStart = System.nanoTime();
        try (ExecutionTelemetryProbe telemetry = ExecutionTelemetryProbe.start()) {
            observer.observe(LifecyclePhase.AFTER_CLAIM, staging);
            if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS))
                throw invalid("Execution staging root already exists: " + staging);
            Files.createDirectory(staging);
            var started = claim.start();
            observer.observe(LifecyclePhase.AFTER_PROCESS_START, staging);
            execution.run(staging);
            observer.observe(LifecyclePhase.AFTER_SCIENTIFIC_FILES_WRITTEN, staging);
            long scientificDone = System.nanoTime();

            observer.observe(LifecyclePhase.BEFORE_VALIDATION, staging);
            approved.scientificInputs().verify();
            revalidateApprovalAndControls(approved);
            var validated = claim.validated();
            long validationDone = System.nanoTime();
            Map<String, Long> phases = Map.of(
                    "scientific_execution", millis(scientificDone - phaseStart),
                    "prepublication_validation", millis(validationDone - scientificDone));
            ExecutionTelemetryProbe.Snapshot snapshot = telemetry.finish(phases);
            FinalCampaignAuthorityPlan plan = approved.readiness().authorityPlan();
            FinalScientificPackageV2.PublicationContext context =
                    new FinalScientificPackageV2.PublicationContext(
                            plan.kind(), approved.readiness().campaignId(),
                            approved.readiness().subjectId(), executionId, plan.authorityId(),
                            plan.authorityLogicalPath(), approved.readiness().authoritySha256(),
                            approved.approval().approvalPath(),
                            approved.approval().approvalSha256(),
                            plan.registryBinding().logicalPath(),
                            approved.readiness().registrySha256(),
                            claim.claimedEvent().recordedAt(), started.recordedAt(),
                            validated.recordedAt(), Instant.now().toString(), output.toString(),
                            approved.scientificInputs().contentSha256(),
                            approved.scientificInputs().sealSha256(),
                            publicationClassification(plan.kind()),
                            validated.entryId(), validated.previousEntrySha256(),
                            validated.entrySha256());
            FinalScientificPackageV2 packageV2 = new FinalScientificPackageV2();
            FinalScientificPackageV2.Assembly assembly = packageV2.assemble(
                    staging, context, snapshot);
            packageV2.validate(staging, plan.kind(), context);
            observer.observe(LifecyclePhase.AFTER_VALIDATION, staging);
            revalidateApprovalAndControls(approved);
            approved.scientificInputs().verify();

            observer.observe(LifecyclePhase.BEFORE_ATOMIC_PUBLICATION, staging);
            makePublishedTreeReadOnly(staging);
            ScientificInputSeal completeStagingSeal = ScientificInputSeal.capture(List.of(staging));
            publishCreateOnce(staging, output);
            ScientificInputSeal completePublishedSeal = ScientificInputSeal.capture(List.of(output));
            if (!completeStagingSeal.contentSha256().equals(completePublishedSeal.contentSha256()))
                throw invalid("Publication move changed the complete package-v2 byte set");
            FinalScientificPackageV2.Validation postPublication =
                    packageV2.validate(output, plan.kind(), context);
            if (!assembly.manifestSha256().equals(postPublication.manifestSha256())
                    || !assembly.integritySha256().equals(postPublication.integritySha256())
                    || !assembly.contentSeal().equals(postPublication.contentSeal())
                    || !assembly.custodySeal().equals(postPublication.custodySeal()))
                throw invalid("Pre-publication and post-publication package-v2 seals differ");
            postPublicationAudit.validate(output, completePublishedSeal);
            observer.observe(LifecyclePhase.AFTER_PUBLICATION_AUDIT, output);
            FinalScientificPackageV2.Validation audited =
                    packageV2.validate(output, plan.kind(), context);
            if (!assembly.manifestSha256().equals(audited.manifestSha256())
                    || !assembly.integritySha256().equals(audited.integritySha256())
                    || !assembly.contentSeal().equals(audited.contentSeal())
                    || !assembly.custodySeal().equals(audited.custodySeal()))
                throw invalid("Post-publication audit changed package-v2 custody");
            revalidateApprovalAndControls(approved);
            approved.scientificInputs().verify();
            claim.published();
            return new PublishedExecution(executionId, output, completePublishedSeal.contentSha256(),
                    completePublishedSeal.sealSha256());
        } catch (Exception | Error failure) {
            try { claim.failedForensic(failure); }
            catch (Throwable ledgerFailure) { failure.addSuppressed(ledgerFailure); }
            throw failure;
        }
    }

    private static String publicationClassification(FinalCampaignAuthorityPlan.Kind kind) {
        return kind == FinalCampaignAuthorityPlan.Kind.SEMANTIC
                ? FinalSemanticPredecessorIndex
                        .REFERENTIAL_INTEGRITY_COMPLETE_CLASSIFICATION
                : FinalCampaignApprovalValidator.CLASSIFICATION_V2;
    }

    private static void publishCreateOnce(Path staging, Path output) throws IOException {
        if (staging.getParent() == null || output.getParent() == null
                || !staging.getParent().equals(output.getParent()))
            throw invalid("Create-once package publication requires one parent directory");
        // ATOMIC_MOVE has implementation-specific existing-target semantics. A same-parent move
        // without REPLACE_EXISTING is the Java API's no-clobber operation; the complete package
        // seal immediately before and after this move detects any provider that copies on move.
        Files.move(staging, output);
    }

    private void revalidateApprovalAndControls(ApprovedCampaignExecution approved) throws IOException {
        approved.controlSeal().verify();
        FinalCampaignReadiness readiness = approved.readiness();
        TrustedReviewerRegistry registry = TrustedReviewerRegistry.load(readiness.registryFile());
        if (approved.approval().v2()) {
            requireV2RegistryBinding(readiness.authorityPlan(), readiness.registryFile(), registry);
            var signature = approvalValidator.verifySignatureV2(repositoryRoot(
                    readiness.authorityFile()), approved.approval().approvalFile());
            AuthorizedCampaignApprovalV2 observed = approvalValidator.authorizeV2(
                    signature, registry, approvalExpectation(readiness));
            if (!observed.approvalSha256().equals(approved.approval().approvalSha256()))
                throw invalid("Approved campaign approval bytes differ");
        } else {
            var signature = approvalValidator.verifySignature(approved.approval().approvalFile());
            AuthorizedCampaignApproval observed = approvalValidator.authorize(signature, registry,
                    readiness.authoritySha256());
            if (!observed.approvalSha256().equals(approved.approval().approvalSha256()))
                throw invalid("Approved campaign approval bytes differ");
        }
        String authorityHash = Hashing.sha256HexOfFile(readiness.authorityFile());
        if (!authorityHash.equals(readiness.authoritySha256()))
            throw invalid("Frozen campaign authority differs");
        validatePreparedAuthority(readiness);
        validateLedger(readiness, approved.ledger(), approved.scientificInputs());
    }

    private static void validatePreparedAuthority(FinalCampaignReadiness readiness)
            throws IOException {
        FinalCampaignAuthorityPlan observedPlan = FinalCampaignAuthorityPlan.load(
                readiness.authorityFile(), readiness.subjectId(), readiness.scope());
        if (!observedPlan.planSha256().equals(readiness.authorityPlan().planSha256()))
            throw invalid("Frozen campaign authority plan differs");
    }

    private static void validateLedger(FinalCampaignReadiness readiness,
                                       FinalCampaignExecutionLedger ledger,
                                       ScientificInputSeal scientificInputs) throws IOException {
        scientificInputs.requireCovers(readiness.authorityPlan().boundInputs().stream()
                .map(FinalCampaignAuthorityPlan.BoundInput::resolvedPath).toList());
        FinalCampaignExecutionLedger persisted = FinalCampaignExecutionLedger.open(ledger.root());
        if (!persisted.executions().equals(ledger.executions())
                || !persisted.campaignId().equals(ledger.campaignId())
                || !persisted.subjectId().equals(ledger.subjectId())
                || !persisted.authoritySha256().equals(ledger.authoritySha256())
                || !persisted.profileId().equals(ledger.profileId())
                || !persisted.approvalScope().equals(ledger.approvalScope())
                || !persisted.authorityPlanSha256().equals(ledger.authorityPlanSha256())
                || !persisted.scientificInputContentSha256().equals(
                        ledger.scientificInputContentSha256())
                || !persisted.ledgerVersion().equals(ledger.ledgerVersion())
                || !ledger.authorityBound()
                || !ledger.campaignId().equals(readiness.campaignId())
                || !ledger.subjectId().equals(readiness.subjectId())
                || !ledger.authoritySha256().equals(readiness.authoritySha256())
                || !ledger.profileId().equals(readiness.authorityPlan().profileId())
                || !ledger.approvalScope().equals(readiness.scope())
                || !ledger.authorityPlanSha256().equals(readiness.authorityPlan().planSha256())
                || !ledger.scientificInputContentSha256().equals(scientificInputs.contentSha256()))
            throw invalid("Execution ledger is not bound to the prepared authority and inputs");
        readiness.authorityPlan().verifyExecutionSpecs(persisted.executions());
    }

    private static void requireV2RegistryBinding(FinalCampaignAuthorityPlan plan,
                                                 Path registryFile,
                                                 TrustedReviewerRegistry registry) {
        if (!registry.isV2()) throw invalid("Finalized v2 authority requires registry v2");
        FinalCampaignAuthorityPlan.RegistryBinding binding = plan.registryBinding();
        Path actual = registryFile.toAbsolutePath().normalize();
        if (!actual.equals(binding.resolvedPath()))
            throw invalid("Loaded registry path differs from the authority-bound registry path");
        if (!registry.registrySha256().equals(binding.sha256()))
            throw invalid("Loaded registry hash differs from the authority-bound registry hash");
        if (!registry.campaignId().equals(binding.campaignId())
                || !plan.campaignId().equals(binding.campaignId())
                || !FinalCampaignAuthorityPlan.PROFILE_ID.equals(binding.requiredProfile())
                || !FinalCampaignAuthorityPlan.EXTERNAL_REVIEWER_ROLE.equals(
                        binding.requiredReviewerRole()))
            throw invalid("Loaded registry authorization differs from the typed authority binding");
    }

    private static ApprovalExpectationV2 approvalExpectation(FinalCampaignReadiness readiness) {
        FinalCampaignAuthorityPlan plan = readiness.authorityPlan();
        FinalCampaignAuthorityPlan.BoundInput schema = uniqueInput(plan,
                "/schema/2.1/bundle.schema.json", "Schema 2.1");
        FinalCampaignAuthorityPlan.BoundInput extension = uniqueInput(plan,
                "/java-static-semantics-extension-v1-schema-r2.json",
                "Java extension");
        if (!JavaStaticSemanticsSchemaContract.FINAL_SHA256.equals(extension.sha256()))
            throw invalid("Authority-bound Java extension schema-r2 hash differs from the corrected contract");
        String indexKind;
        String indexPath;
        String indexSha;
        if (plan.kind() == FinalCampaignAuthorityPlan.Kind.SEMANTIC) {
            indexKind = FinalCampaignApprovalValidator.SUBJECT_INDEX;
            indexPath = plan.authorityLogicalPath();
            indexSha = readiness.authoritySha256();
        } else {
            indexKind = FinalCampaignApprovalValidator.SEMANTIC_PREDECESSOR_INDEX;
            indexPath = plan.predecessorBinding().logicalPath();
            indexSha = plan.predecessorBinding().sha256();
        }
        return new ApprovalExpectationV2(readiness.campaignId(), plan.profileId(),
                plan.authorityFamily(), plan.authorityId(), plan.authorityVersion(),
                plan.authorityLogicalPath(), readiness.authoritySha256(),
                plan.authorityCanonicalPayloadSha256(), plan.registryBinding().logicalPath(),
                plan.registryBinding().sha256(), plan.externalReviewBinding().logicalPath(),
                plan.externalReviewBinding().sha256(), plan.implementationCommit(),
                plan.implementationTree(), schema.sha256(), extension.sha256(), indexKind,
                indexPath, indexSha, plan.campaignPlanSha256(),
                plan.approvalBinding().logicalPath(), plan.approvalScope(),
                FinalCampaignApprovalValidator.CLASSIFICATION_V2);
    }

    private static FinalCampaignAuthorityPlan.BoundInput uniqueInput(
            FinalCampaignAuthorityPlan plan, String suffix, String label) {
        List<FinalCampaignAuthorityPlan.BoundInput> matches = plan.boundInputs().stream()
                .filter(value -> ("/" + value.logicalPath().replace('\\', '/')).endsWith(suffix))
                .toList();
        if (matches.size() != 1) throw invalid(label + " binding must occur exactly once");
        return matches.getFirst();
    }

    private static Path repositoryRoot(Path path) {
        Path cursor = path.toAbsolutePath().normalize().getParent();
        while (cursor != null) {
            if (Files.exists(cursor.resolve(".git"), LinkOption.NOFOLLOW_LINKS)) return cursor;
            cursor = cursor.getParent();
        }
        throw invalid("Campaign authority is not inside a repository");
    }

    private static long millis(long nanos) { return Math.max(0L, nanos / 1_000_000L); }

    private static void makePublishedTreeReadOnly(Path root) throws IOException {
        List<Path> paths;
        try (var walk = Files.walk(root)) {
            paths = walk.sorted(java.util.Comparator.reverseOrder()).toList();
        }
        for (Path path : paths) {
            DosFileAttributeView dos = Files.getFileAttributeView(path,
                    DosFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (dos != null) {
                dos.setReadOnly(true);
                continue;
            }
            PosixFileAttributeView posix = Files.getFileAttributeView(path,
                    PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (posix == null)
                throw invalid("Published package filesystem cannot enforce read-only custody");
            EnumSet<PosixFilePermission> permissions = EnumSet.noneOf(PosixFilePermission.class);
            permissions.addAll(posix.readAttributes().permissions());
            permissions.remove(PosixFilePermission.OWNER_WRITE);
            permissions.remove(PosixFilePermission.GROUP_WRITE);
            permissions.remove(PosixFilePermission.OTHERS_WRITE);
            posix.setPermissions(permissions);
        }
    }

    private static Path requireRegularUnlinked(Path value, String label) {
        Path path = value.toAbsolutePath().normalize();
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path))
            throw invalid(label + " is absent or linked: " + path);
        return path;
    }

    private static void requireText(String value, String label) {
        if (value == null || value.isBlank()) throw invalid(label + " must not be blank");
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }

    @FunctionalInterface public interface ScientificExecution {
        void run(Path stagingOutputRoot) throws Exception;
    }

    @FunctionalInterface public interface PostPublicationAudit {
        void validate(Path publishedOutputRoot, ScientificInputSeal postPublicationSeal)
                throws Exception;
    }

    public enum LifecyclePhase {
        BEFORE_CLAIM,
        AFTER_CLAIM,
        AFTER_PROCESS_START,
        AFTER_SCIENTIFIC_FILES_WRITTEN,
        BEFORE_VALIDATION,
        AFTER_VALIDATION,
        BEFORE_ATOMIC_PUBLICATION,
        AFTER_PUBLICATION_AUDIT
    }

    @FunctionalInterface public interface LifecycleObserver {
        LifecycleObserver NO_OP = (phase, path) -> { };
        void observe(LifecyclePhase phase, Path activeRoot) throws Exception;
    }

    public record FinalCampaignReadiness(String campaignId, String subjectId, String scope,
                                         Path authorityFile, Path registryFile,
                                         String authoritySha256, String registrySha256,
                                         FinalCampaignAuthorityPlan authorityPlan,
                                         ScientificInputSeal controlSeal) { }

    public record ApprovedCampaignExecution(FinalCampaignReadiness readiness,
                                            CampaignApproval approval,
                                            FinalCampaignExecutionLedger ledger,
                                            ScientificInputSeal scientificInputs,
                                            ScientificInputSeal controlSeal) { }

    public record CampaignApproval(Path approvalFile, String approvalSha256,
                                   String approvalPath, String registryPath,
                                   String registrySha256, String reviewerId,
                                   String reviewerKeySha256, String scope, boolean v2) {
        static CampaignApproval legacy(AuthorizedCampaignApproval value, Path registryFile) {
            return new CampaignApproval(value.approvalFile(), value.approvalSha256(),
                    value.approvalFile().toString(), registryFile.toAbsolutePath().normalize().toString(),
                    value.registrySha256(), value.reviewerId(), value.reviewerKeySha256(),
                    value.scope(), false);
        }
        static CampaignApproval v2(AuthorizedCampaignApprovalV2 value) {
            ApprovalExpectationV2 expected = value.expectation();
            return new CampaignApproval(value.approvalFile(), value.approvalSha256(),
                    expected.approvalPath(), expected.registryPath(), expected.registrySha256(),
                    value.reviewerId(), value.reviewerKeySha256(), expected.scope(), true);
        }
    }

    public record PublishedExecution(String executionId, Path outputRoot,
                                     String contentSha256, String custodySealSha256) { }
}
