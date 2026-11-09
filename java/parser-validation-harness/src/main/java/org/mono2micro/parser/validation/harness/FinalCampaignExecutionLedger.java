package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Atomic, crash-evident two-execution ledger for one final-campaign subject. */
public final class FinalCampaignExecutionLedger {
    public static final String VERSION = "final-campaign-execution-ledger-v2";
    public static final String LEGACY_VERSION = "final-java-execution-ledger-v2";
    private static final String UNBOUND = "UNBOUND_LEGACY_TEST_PLAN";
    private static final ObjectMapper JSON = new ObjectMapper(
            com.fasterxml.jackson.core.JsonFactory.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());
    private static final String CONFIG = "execution-plan.json";
    private static final String LOCK = "claim.lock";

    private final Path root;
    private final String ledgerVersion;
    private final String campaignId;
    private final String subjectId;
    private final String authoritySha256;
    private final String profileId;
    private final String approvalScope;
    private final String authorityPlanSha256;
    private final String scientificInputContentSha256;
    private final List<ExecutionSpec> executions;

    private FinalCampaignExecutionLedger(Path root, String ledgerVersion,
                                         String campaignId, String subjectId,
                                         String authoritySha256, String profileId,
                                         String approvalScope, String authorityPlanSha256,
                                         String scientificInputContentSha256,
                                         List<ExecutionSpec> executions) {
        this.root = root;
        this.ledgerVersion = ledgerVersion;
        this.campaignId = campaignId;
        this.subjectId = subjectId;
        this.authoritySha256 = authoritySha256;
        this.profileId = profileId;
        this.approvalScope = approvalScope;
        this.authorityPlanSha256 = authorityPlanSha256;
        this.scientificInputContentSha256 = scientificInputContentSha256;
        this.executions = executions;
    }

    public static FinalCampaignExecutionLedger initialize(Path ledgerRoot, String campaignId,
                                                           String subjectId,
                                                           List<ExecutionSpec> executions)
            throws IOException {
        requireText(campaignId, "campaignId");
        requireText(subjectId, "subjectId");
        validateExecutions(executions);
        return initialize(ledgerRoot, LEGACY_VERSION, campaignId, subjectId,
                UNBOUND, UNBOUND, UNBOUND,
                UNBOUND, UNBOUND, executions);
    }

    static FinalCampaignExecutionLedger initializeAuthorityBound(
            Path ledgerRoot, FinalCampaignAuthorityPlan plan, String authoritySha256,
            ScientificInputSeal scientificInputs, Path outputBase) throws IOException {
        if (plan == null || scientificInputs == null
                || outputBase == null
                || authoritySha256 == null || !authoritySha256.matches("[0-9a-f]{64}"))
            throw invalid("Authority plan, hash and scientific input seal are required");
        List<ExecutionSpec> executions = plan.executionSpecs(outputBase);
        String version = plan.authorityState()
                == FinalCampaignAuthorityPlan.AuthorityState.FINALIZED_PENDING_APPROVAL
                ? VERSION : LEGACY_VERSION;
        return initialize(ledgerRoot, version, plan.campaignId(), plan.subject().subjectId(),
                authoritySha256, plan.profileId(), plan.approvalScope(), plan.planSha256(),
                scientificInputs.contentSha256(), executions);
    }

    private static FinalCampaignExecutionLedger initialize(
            Path ledgerRoot, String ledgerVersion, String campaignId, String subjectId,
            String authoritySha256,
            String profileId, String approvalScope, String authorityPlanSha256,
            String scientificInputContentSha256, List<ExecutionSpec> executions) throws IOException {
        requireText(campaignId, "campaignId");
        requireText(subjectId, "subjectId");
        requireText(authoritySha256, "authoritySha256");
        requireText(profileId, "profileId");
        requireText(approvalScope, "approvalScope");
        requireText(authorityPlanSha256, "authorityPlanSha256");
        requireText(scientificInputContentSha256, "scientificInputContentSha256");
        validateExecutions(executions);
        Path root = ledgerRoot.toAbsolutePath().normalize();
        requireOutsideBuildTrees(root);
        if (Files.exists(root, LinkOption.NOFOLLOW_LINKS))
            throw invalid("Execution ledger root already exists: " + root);
        Path parent = root.getParent();
        if (parent == null || !Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(parent))
            throw invalid("Execution ledger parent is absent or linked: " + root);
        Files.createDirectory(root);
        FinalCampaignExecutionLedger ledger = new FinalCampaignExecutionLedger(root, ledgerVersion,
                campaignId,
                subjectId, authoritySha256, profileId, approvalScope, authorityPlanSha256,
                scientificInputContentSha256, List.copyOf(executions));
        ledger.writePlan();
        Files.write(root.resolve(LOCK), new byte[0], StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE);
        for (ExecutionSpec spec : executions) {
            Path events = Files.createDirectory(ledger.events(spec.executionId()));
            ledger.writeEvent(spec, events.resolve("000-PREPARED.json"), State.PREPARED,
                    "prepared", null, null);
        }
        return ledger;
    }

    public static FinalCampaignExecutionLedger open(Path ledgerRoot) throws IOException {
        Path root = ledgerRoot.toAbsolutePath().normalize();
        Path plan = root.resolve(CONFIG);
        if (!Files.isRegularFile(plan, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(plan))
            throw invalid("Execution plan is absent or linked: " + plan);
        JsonNode value = JSON.readTree(Files.readAllBytes(plan));
        Set<String> fields = fieldNames(value);
        Set<String> expected = Set.of("ledger_version", "campaign_id", "subject_id",
                "authority_sha256", "profile_id", "approval_scope", "authority_plan_sha256",
                "scientific_input_content_sha256", "executions");
        if (!value.isObject() || !fields.equals(expected))
            throw invalid("Execution plan fields differ: " + fields);
        String ledgerVersion = text(value, "ledger_version");
        if (!Set.of(VERSION, LEGACY_VERSION).contains(ledgerVersion))
            throw invalid("Unsupported execution ledger version: " + ledgerVersion);
        String campaign = text(value, "campaign_id");
        String subject = text(value, "subject_id");
        String authority = text(value, "authority_sha256");
        String profile = text(value, "profile_id");
        String scope = text(value, "approval_scope");
        String authorityPlan = text(value, "authority_plan_sha256");
        String scientificInputs = text(value, "scientific_input_content_sha256");
        JsonNode array = value.get("executions");
        if (array == null || !array.isArray()) throw invalid("Execution plan executions are absent");
        List<ExecutionSpec> specs = new ArrayList<>();
        for (JsonNode child : array) {
            Set<String> actual = fieldNames(child);
            if (!child.isObject() || !actual.equals(Set.of("ordinal", "execution_id", "output_root")))
                throw invalid("Execution spec fields differ: " + actual);
            specs.add(new ExecutionSpec(child.path("ordinal").intValue(), text(child, "execution_id"),
                    Path.of(text(child, "output_root"))));
        }
        validateExecutions(specs);
        if (!Files.isRegularFile(root.resolve(LOCK), LinkOption.NOFOLLOW_LINKS))
            throw invalid("Execution ledger claim lock is absent");
        FinalCampaignExecutionLedger ledger = new FinalCampaignExecutionLedger(root, ledgerVersion,
                campaign,
                subject, authority, profile, scope, authorityPlan, scientificInputs,
                List.copyOf(specs));
        for (ExecutionSpec spec : specs) ledger.currentState(spec.executionId());
        return ledger;
    }

    /** Atomically claims a predeclared execution. The second cannot claim before the first publishes. */
    public Claim claim(String executionId, Path requestedOutputRoot) throws IOException {
        ExecutionSpec requested = executions.stream()
                .filter(value -> value.executionId().equals(executionId)).findFirst()
                .orElseThrow(() -> invalid("Third or undeclared execution is forbidden: " + executionId));
        Path output = requestedOutputRoot.toAbsolutePath().normalize();
        if (!requested.outputRoot().equals(output))
            throw invalid("Execution output root differs from its predeclared create-once root");
        return withLock(() -> {
            State state = currentState(executionId);
            if (state != State.PREPARED)
                throw invalid("Duplicate execution claim is forbidden: " + executionId + " is " + state);
            if (requested.ordinal() == 2 && currentState(executions.getFirst().executionId())
                    != State.PUBLISHED)
                throw invalid("Second execution cannot claim before the first is PUBLISHED");
            if (Files.exists(output, LinkOption.NOFOLLOW_LINKS))
                throw invalid("Create-once output root already exists: " + output);
            Path parent = output.getParent();
            if (parent == null || !Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(parent))
                throw invalid("Create-once output parent is absent or linked: " + output);
            EventSnapshot claimed = writeEvent(requested,
                    events(executionId).resolve("001-CLAIMED.json"), State.CLAIMED,
                    "atomic claim", null, null);
            return new Claim(this, requested, claimed);
        });
    }

    public State state(String executionId) throws IOException {
        requireDeclared(executionId);
        return currentState(executionId);
    }

    public String campaignId() { return campaignId; }
    public String ledgerVersion() { return ledgerVersion; }
    public String subjectId() { return subjectId; }
    public String authoritySha256() { return authoritySha256; }
    public String profileId() { return profileId; }
    public String approvalScope() { return approvalScope; }
    public String authorityPlanSha256() { return authorityPlanSha256; }
    public String scientificInputContentSha256() { return scientificInputContentSha256; }
    public boolean authorityBound() { return !UNBOUND.equals(authoritySha256); }
    public Path root() { return root; }
    public List<ExecutionSpec> executions() { return executions; }

    private EventSnapshot transition(ExecutionSpec spec, State expected, State next, String detail,
                                     String packageManifestSha256,
                                     String packageIntegritySha256)
            throws IOException {
        return withLock(() -> {
            State current = currentState(spec.executionId());
            if (current != expected)
                throw invalid("Execution transition differs: expected " + expected + " but was " + current);
            return writeEvent(spec, events(spec.executionId()).resolve(
                    String.format(Locale.ROOT, "%03d-%s.json", next.sequence, next)), next,
                    detail, packageManifestSha256, packageIntegritySha256);
        });
    }

    private void fail(ExecutionSpec spec, Throwable cause) throws IOException {
        withLock(() -> {
            State current = currentState(spec.executionId());
            if (current == State.FAILED_FORENSIC) return null;
            String detail = cause == null ? "unspecified failure"
                    : cause.getClass().getName() + ": " + String.valueOf(cause.getMessage());
            String manifest = hashIfRegular(spec.outputRoot().resolve("package-manifest.json"));
            String integrity = hashIfRegular(spec.outputRoot().resolve("package-integrity.json"));
            writeEvent(spec, events(spec.executionId()).resolve("999-FAILED_FORENSIC.json"),
                    State.FAILED_FORENSIC, detail, manifest, integrity);
            return null;
        });
    }

    private State currentState(String executionId) throws IOException {
        Path events = events(executionId);
        if (!Files.isDirectory(events, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(events))
            throw invalid("Execution event ledger is absent or linked: " + executionId);
        List<Path> files;
        try (var stream = Files.list(events)) {
            files = stream.sorted(Comparator.comparing(path -> path.getFileName().toString())).toList();
        }
        if (files.isEmpty()) throw invalid("Execution event ledger is empty: " + executionId);
        State state = null;
        Set<State> seen = new HashSet<>();
        String previous = "0".repeat(64);
        for (Path file : files) {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(file))
                throw invalid("Execution event is absent or linked: " + file);
            JsonNode event = JSON.readTree(Files.readAllBytes(file));
            if (VERSION.equals(ledgerVersion)) {
                Set<String> expected = Set.of("ledger_version", "entry_id", "sequence",
                        "execution_id", "state", "detail", "recorded_at",
                        "previous_entry_sha256", "package_manifest_sha256",
                        "package_integrity_sha256", "entry_sha256");
                if (!fieldNames(event).equals(expected))
                    throw invalid("Execution event fields differ: " + file);
                requireEqual(VERSION, text(event, "ledger_version"), "event ledger version");
                requireEqual(executionId, text(event, "execution_id"), "event execution id");
                requireEqual(previous, text(event, "previous_entry_sha256"),
                        "event previous-chain hash");
                String observedHash = text(event, "entry_sha256");
                if (!observedHash.matches("[0-9a-f]{64}")
                        || !observedHash.equals(eventSha256(event)))
                    throw invalid("Execution event hash differs: " + file);
                previous = observedHash;
            } else if (!fieldNames(event).equals(Set.of("state", "detail", "recorded_at"))) {
                throw invalid("Legacy execution event fields differ: " + file);
            }
            State next;
            try { next = State.valueOf(text(event, "state")); }
            catch (RuntimeException invalidState) { throw invalid("Unknown execution state: " + file); }
            if (!seen.add(next)) throw invalid("Duplicate execution state event: " + next);
            if (state == null && next != State.PREPARED)
                throw invalid("Execution ledger does not begin PREPARED");
            if (state != null && !validTransition(state, next))
                throw invalid("Invalid execution ledger transition: " + state + " -> " + next);
            state = next;
        }
        return state;
    }

    public EventSnapshot currentEvent(String executionId) throws IOException {
        requireDeclared(executionId);
        currentState(executionId);
        List<Path> files;
        try (var stream = Files.list(events(executionId))) {
            files = stream.sorted(Comparator.comparing(path -> path.getFileName().toString())).toList();
        }
        Path last = files.getLast();
        JsonNode event = JSON.readTree(Files.readAllBytes(last));
        if (VERSION.equals(ledgerVersion)) return new EventSnapshot(
                text(event, "entry_id"), event.path("sequence").intValue(),
                State.valueOf(text(event, "state")), text(event, "recorded_at"),
                text(event, "previous_entry_sha256"), text(event, "entry_sha256"),
                nullableSha(event.get("package_manifest_sha256")),
                nullableSha(event.get("package_integrity_sha256")));
        return new EventSnapshot(last.getFileName().toString(),
                State.valueOf(text(event, "state")).sequence,
                State.valueOf(text(event, "state")), text(event, "recorded_at"),
                null, null, null, null);
    }

    private static boolean validTransition(State from, State to) {
        if (to == State.FAILED_FORENSIC) return from != State.FAILED_FORENSIC;
        return to.sequence == from.sequence + 1;
    }

    private void writePlan() throws IOException {
        ObjectNode plan = JSON.createObjectNode();
        plan.put("ledger_version", ledgerVersion);
        plan.put("campaign_id", campaignId);
        plan.put("subject_id", subjectId);
        plan.put("authority_sha256", authoritySha256);
        plan.put("profile_id", profileId);
        plan.put("approval_scope", approvalScope);
        plan.put("authority_plan_sha256", authorityPlanSha256);
        plan.put("scientific_input_content_sha256", scientificInputContentSha256);
        ArrayNode array = plan.putArray("executions");
        for (ExecutionSpec spec : executions) array.addObject().put("ordinal", spec.ordinal())
                .put("execution_id", spec.executionId())
                .put("output_root", spec.outputRoot().toString());
        writeNew(root.resolve(CONFIG), JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(plan));
    }

    private EventSnapshot writeEvent(ExecutionSpec spec, Path path, State state, String detail,
                                     String packageManifestSha256,
                                     String packageIntegritySha256) throws IOException {
        ObjectNode event = JSON.createObjectNode();
        String recordedAt = Instant.now().toString();
        if (VERSION.equals(ledgerVersion)) {
            EventSnapshot prior = Files.exists(events(spec.executionId()))
                    && hasEventFiles(events(spec.executionId()))
                    ? currentEvent(spec.executionId()) : null;
            String previous = prior == null ? "0".repeat(64) : prior.entrySha256();
            String entryId = safe(spec.executionId()) + ":" + String.format(Locale.ROOT,
                    "%03d", state.sequence);
            event.put("ledger_version", VERSION);
            event.put("entry_id", entryId);
            event.put("sequence", state.sequence);
            event.put("execution_id", spec.executionId());
            event.put("state", state.name());
            event.put("detail", detail);
            event.put("recorded_at", recordedAt);
            event.put("previous_entry_sha256", previous);
            putNullableSha(event, "package_manifest_sha256", packageManifestSha256);
            putNullableSha(event, "package_integrity_sha256", packageIntegritySha256);
            event.put("entry_sha256", eventSha256(event));
            writeNew(path, JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(event));
            return new EventSnapshot(entryId, state.sequence, state, recordedAt, previous,
                    text(event, "entry_sha256"), packageManifestSha256, packageIntegritySha256);
        }
        event.put("state", state.name());
        event.put("detail", detail);
        event.put("recorded_at", recordedAt);
        writeNew(path, JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(event));
        return new EventSnapshot(path.getFileName().toString(), state.sequence, state, recordedAt,
                null, null, null, null);
    }

    private static boolean hasEventFiles(Path events) throws IOException {
        try (var stream = Files.list(events)) { return stream.findAny().isPresent(); }
    }

    private static void putNullableSha(ObjectNode value, String field, String sha256) {
        if (sha256 == null) value.putNull(field);
        else {
            if (!sha256.matches("[0-9a-f]{64}")) throw invalid(field + " is not SHA-256");
            value.put(field, sha256);
        }
    }

    private static String nullableSha(JsonNode value) {
        if (value == null || value.isNull()) return null;
        if (!value.isTextual() || !value.textValue().matches("[0-9a-f]{64}"))
            throw invalid("Package custody reference is not SHA-256");
        return value.textValue();
    }

    private static String hashIfRegular(Path path) throws IOException {
        return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                ? org.mono2micro.parser.contract.Hashing.sha256HexOfFile(path) : null;
    }

    private static String eventSha256(JsonNode value) throws IOException {
        ObjectNode payload = ((ObjectNode) value).deepCopy();
        payload.remove("entry_sha256");
        return org.mono2micro.parser.contract.Hashing.sha256Hex(
                JSON.writeValueAsBytes(sorted(payload)));
    }

    private static JsonNode sorted(JsonNode value) {
        if (value.isObject()) {
            ObjectNode result = JSON.createObjectNode();
            List<String> names = new ArrayList<>();
            value.fieldNames().forEachRemaining(names::add);
            names.sort(Comparator.naturalOrder());
            names.forEach(name -> result.set(name, sorted(value.get(name))));
            return result;
        }
        if (value.isArray()) {
            ArrayNode result = JSON.createArrayNode();
            value.forEach(child -> result.add(sorted(child)));
            return result;
        }
        return value.deepCopy();
    }

    private static void writeNew(Path path, byte[] bytes) throws IOException {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) channel.write(buffer);
            channel.force(true);
        }
    }

    private <T> T withLock(IoSupplier<T> action) throws IOException {
        try (FileChannel channel = FileChannel.open(root.resolve(LOCK), StandardOpenOption.WRITE)) {
            FileLock lock;
            try { lock = channel.tryLock(); }
            catch (OverlappingFileLockException overlap) {
                throw invalid("Concurrent execution claim or transition is forbidden", overlap);
            }
            if (lock == null) throw invalid("Concurrent execution claim or transition is forbidden");
            try (lock) { return action.get(); }
        }
    }

    private Path events(String executionId) {
        return root.resolve("events-" + safe(executionId));
    }

    private void requireDeclared(String executionId) {
        if (executions.stream().noneMatch(value -> value.executionId().equals(executionId)))
            throw invalid("Undeclared execution id: " + executionId);
    }

    private static void validateExecutions(List<ExecutionSpec> executions) {
        if (executions == null || executions.size() != 2)
            throw invalid("Exactly two predeclared execution IDs are required per subject");
        List<ExecutionSpec> sorted = executions.stream().sorted(
                Comparator.comparingInt(ExecutionSpec::ordinal)).toList();
        if (sorted.get(0).ordinal() != 1 || sorted.get(1).ordinal() != 2)
            throw invalid("Execution ordinals must be exactly 1 and 2");
        if (sorted.stream().map(ExecutionSpec::executionId).distinct().count() != 2)
            throw invalid("Execution IDs must be unique");
        if (sorted.stream().map(ExecutionSpec::outputRoot).distinct().count() != 2)
            throw invalid("Execution output roots must be unique");
        for (ExecutionSpec spec : sorted) {
            if (!spec.executionId().startsWith("execution:")
                    && !spec.executionId().startsWith("derive:"))
                throw invalid("Execution id must use the execution: or derive: namespace");
            if (!spec.outputRoot().isAbsolute())
                throw invalid("Execution output root must be absolute");
            requireOutsideBuildTrees(spec.outputRoot());
        }
        boolean semantic = sorted.getFirst().executionId().startsWith("execution:");
        if (sorted.stream().anyMatch(value -> value.executionId().startsWith("execution:") != semantic))
            throw invalid("Execution plan mixes semantic and derivation namespaces");
        if (!sorted.equals(executions))
            throw invalid("Execution specifications must be in serial ordinal order");
    }

    private static void requireOutsideBuildTrees(Path path) {
        for (Path part : path.toAbsolutePath().normalize()) {
            String value = part.toString().toLowerCase(Locale.ROOT);
            if (value.equals("target") || value.equals("build"))
                throw invalid("Final campaign ledgers and outputs must be outside target/ and build/");
        }
    }

    private static String safe(String value) {
        return value.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static Set<String> fieldNames(JsonNode value) {
        Set<String> result = new HashSet<>();
        if (value != null && value.isObject()) value.fieldNames().forEachRemaining(result::add);
        return result;
    }

    private static String text(JsonNode value, String field) {
        JsonNode child = value.get(field);
        if (child == null || !child.isTextual() || child.textValue().isBlank())
            throw invalid("Missing non-blank execution ledger field: " + field);
        return child.textValue();
    }

    private static void requireText(String value, String label) {
        if (value == null || value.isBlank()) throw invalid(label + " must not be blank");
    }

    private static void requireEqual(String expected, String actual, String label) {
        if (!expected.equals(actual)) throw invalid(label + " differs");
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }
    private static IllegalArgumentException invalid(String message, Throwable cause) {
        return new IllegalArgumentException(message, cause);
    }

    @FunctionalInterface private interface IoSupplier<T> { T get() throws IOException; }

    public enum State {
        PREPARED(0), CLAIMED(1), STARTED(2), VALIDATED(3), PUBLISHED(4), FAILED_FORENSIC(999);
        private final int sequence;
        State(int sequence) { this.sequence = sequence; }
    }

    public record ExecutionSpec(int ordinal, String executionId, Path outputRoot) {
        public ExecutionSpec {
            requireText(executionId, "executionId");
            if (outputRoot == null) throw invalid("outputRoot is required");
            outputRoot = outputRoot.toAbsolutePath().normalize();
        }
    }

    public record EventSnapshot(String entryId, int sequence, State state, String recordedAt,
                                String previousEntrySha256, String entrySha256,
                                String packageManifestSha256,
                                String packageIntegritySha256) { }

    public static final class Claim {
        private final FinalCampaignExecutionLedger ledger;
        private final ExecutionSpec spec;
        private final EventSnapshot claimed;
        private Claim(FinalCampaignExecutionLedger ledger, ExecutionSpec spec,
                      EventSnapshot claimed) {
            this.ledger = ledger;
            this.spec = spec;
            this.claimed = claimed;
        }
        public EventSnapshot start() throws IOException {
            return ledger.transition(spec, State.CLAIMED, State.STARTED,
                    "scientific execution started", null, null);
        }
        public EventSnapshot validated() throws IOException {
            return ledger.transition(spec, State.STARTED, State.VALIDATED,
                    "inputs, result and pre-publication package validated", null, null);
        }
        public EventSnapshot published() throws IOException {
            String manifest = hashIfRegular(spec.outputRoot().resolve("package-manifest.json"));
            String integrity = hashIfRegular(spec.outputRoot().resolve("package-integrity.json"));
            return ledger.transition(spec, State.VALIDATED, State.PUBLISHED,
                    "atomic publication and post-publication seal validated", manifest, integrity);
        }
        public void failedForensic(Throwable cause) throws IOException { ledger.fail(spec, cause); }
        public EventSnapshot claimedEvent() { return claimed; }
        public String executionId() { return spec.executionId(); }
        public Path outputRoot() { return spec.outputRoot(); }
    }
}
