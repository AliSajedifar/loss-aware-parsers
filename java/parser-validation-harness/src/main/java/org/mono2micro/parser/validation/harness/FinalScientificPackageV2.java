package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.intake.SemanticModuleVisibilityV1;
import org.mono2micro.parser.representation.AnnotationNormalizedValue;
import org.mono2micro.parser.representation.ArrayAnnotationValue;
import org.mono2micro.parser.representation.ClassLiteralAnnotationValue;
import org.mono2micro.parser.representation.ConstantAnnotationValue;
import org.mono2micro.parser.representation.EnumAnnotationValue;
import org.mono2micro.parser.representation.JavaAnnotationOccurrenceExtension;
import org.mono2micro.parser.representation.JavaStaticSemanticsExtension;
import org.mono2micro.parser.representation.LiteralAnnotationValue;
import org.mono2micro.parser.representation.NestedAnnotationValue;
import org.mono2micro.parser.serialization.BundleSerializer;
import org.mono2micro.parser.serialization.SemanticReferentialIntegrityAuditor;
import org.mono2micro.parser.serialization.SemanticReferentialIntegrityReport;
import org.mono2micro.parser.serialization.SemanticReferentialIntegrityReportCodec;
import org.mono2micro.parser.validation.JavaStaticSemanticsSchemaContract;

/** Complete create-once package assembled and replayed before the atomic publication move. */
public final class FinalScientificPackageV2 {
    public static final String VERSION =
            FinalScientificPackageSealFramingV1.APPLICABLE_PACKAGE_VERSION;
    public static final String MANIFEST = "package-manifest.json";
    public static final String INTEGRITY = "package-integrity.json";
    public static final String EXECUTION_RECORD = "execution-record.json";
    public static final String TELEMETRY = "execution-telemetry.json";
    public static final String JAVA_EXTENSION = "java-static-semantics-extension.json";
    public static final String NATIVE_COVERAGE = "native-coverage-loss-record.json";
    public static final String REFERENTIAL_INTEGRITY = "referential-integrity.json";
    public static final String SEMANTIC_MODULE_VISIBILITY = SemanticModuleVisibilityV1.FILE_NAME;
    private static final String MANIFEST_POLICY =
            FinalScientificPackageSealFramingV1.MANIFEST_POLICY;
    private static final String MANIFEST_DIGEST_POLICY =
            FinalScientificPackageSealFramingV1.MANIFEST_DIGEST_POLICY;
    private static final String PACKAGE_SET_DIGEST_POLICY =
            FinalScientificPackageSealFramingV1.PACKAGE_SET_DIGEST_POLICY;
    public static final Set<String> REQUIRED_SEMANTIC_PHASES = Set.of(
            "source_intake", "jdt", "localization", "serialization", "json_validation",
            "typed_readback", "canonical_comparison", "publication");
    public static final Set<String> REQUIRED_DERIVATION_PHASES = Set.of(
            "subject_validation", "authority_validation", "semantic_predecessor_validation",
            "runtime_validation", "approval_validation", "candidate_enumeration", "derivation",
            "package_assembly", "lifecycle_evidence");
    private static final JsonFactory JSON_FACTORY = JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    private static final ObjectMapper JSON = new ObjectMapper(JSON_FACTORY);
    private static final ObjectMapper TYPED = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .addMixIn(SymbolReference.class, SymbolReferenceMixin.class)
            .addMixIn(AnnotationNormalizedValue.class, AnnotationValueMixin.class);
    private static final String STATIC_NAMESPACE = "org.mono2micro.java.staticsemantics";
    private static final String STATIC_PROVENANCE = "ECLIPSE_JDT_AST_BINDING";
    private static final String ANNOTATION_PROVENANCE =
            "INDEPENDENT_JDT_SOURCE_OCCURRENCE_ASSURANCE";
    private static final Set<String> MANIFEST_FIELDS = Set.of(
            "manifest_version", "digest_policy", "members");
    private static final Set<String> MEMBER_FIELDS = Set.of(
            "path", "role", "bytes", "sha256");
    private static final Set<String> INTEGRITY_FIELDS = Set.of(
            "integrity_version", "content_seal", "custody_seal", "manifest_digest",
            "manifest_digest_policy", "authority_sha256", "approval_sha256",
            "registry_sha256", "source_classpath_runtime_pre_digest",
            "source_classpath_runtime_post_digest", "package_set_digest",
            "package_set_digest_policy",
            "validator_results");
    private static final Set<String> TELEMETRY_FIELDS = Set.of(
            "telemetry_version", "wall_time_nanos", "cpu_time_nanos",
            "peak_heap_bytes", "peak_rss_bytes", "bytes_read", "bytes_written",
            "files_read", "files_hashed", "files_written", "process_id",
            "jvm_identity", "phase_timings_millis", "measurement_sources");

    public Assembly assemble(Path stagingRoot, PublicationContext context,
                             ExecutionTelemetryProbe.Snapshot fallbackTelemetry)
            throws Exception {
        Path root = stagingRoot.toAbsolutePath().normalize();
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(root))
            throw invalid("Scientific staging root is absent or linked");
        if (Files.exists(root.resolve(MANIFEST)) || Files.exists(root.resolve(INTEGRITY)))
            throw invalid("Scientific package-v2 control files already exist");
        requireBaseMembers(root, context.kind());

        ExecutionTelemetryProbe.Snapshot telemetry = fallbackTelemetry;
        Path draft = root.resolve(ExecutionTelemetryProbe.DRAFT_FILE);
        if (Files.exists(draft, LinkOption.NOFOLLOW_LINKS)) {
            telemetry = ExecutionTelemetryProbe.readDraft(draft);
            Files.delete(draft);
        }
        if (telemetry == null) throw invalid("Measured execution telemetry is absent");

        if (context.kind() == FinalCampaignAuthorityPlan.Kind.SEMANTIC) {
            Path canonical = root.resolve("canonical-bundle.json");
            writeExtensionProjection(canonical, root.resolve(JAVA_EXTENSION));
            writeNativeCoverage(canonical, root.resolve(NATIVE_COVERAGE));
            writeReferentialIntegrity(canonical, root.resolve(JAVA_EXTENSION),
                    root.resolve(REFERENTIAL_INTEGRITY), context.executionId());
        }
        writeExecutionRecord(root.resolve(EXECUTION_RECORD), context);
        Inventory beforeTelemetry = inventory(root, Set.of(), false);
        writeTelemetry(root.resolve(TELEMETRY), telemetry,
                beforeTelemetry.members().size() + 1L, context.kind());

        Inventory payload = inventory(root, Set.of(MANIFEST, INTEGRITY), true);
        String contentSeal = digestRows(payload.members());
        ObjectNode manifest = manifest(payload.members());
        byte[] manifestBytes = pretty(manifest);
        Files.write(root.resolve(MANIFEST), manifestBytes, StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE);
        String manifestDigest = FinalScientificPackageSealFramingV1
                .manifestDigest(manifestBytes);

        // The outer control is deliberately written last and excludes only itself. Every row in
        // this package-set digest carries an actual raw file hash; there is no normalized self hash.
        Inventory selfExcludingPackageSet = inventory(root, Set.of(INTEGRITY), true);
        String packageSetDigest = digestRows(selfExcludingPackageSet.members());
        String custodySeal = FinalScientificPackageSealFramingV1.custodySeal(
                custodyFrame(context, contentSeal, manifestDigest, packageSetDigest));
        ObjectNode integrity = integrity(context, contentSeal, custodySeal,
                manifestDigest, packageSetDigest);
        byte[] integrityBytes = pretty(integrity);
        Files.write(root.resolve(INTEGRITY), integrityBytes, StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE);

        Validation validation = validate(root, context.kind(), context);
        return new Assembly(root, validation.manifestSha256(), validation.integritySha256(),
                contentSeal, custodySeal, payload.members().size() + 2);
    }

    public Validation validate(Path packageRoot, FinalCampaignAuthorityPlan.Kind kind,
                               PublicationContext expected) throws Exception {
        Path root = packageRoot.toAbsolutePath().normalize();
        // Enumerate the physical tree before trusting named members. Files.walk does not follow
        // links, so every encountered entry can be classified with NOFOLLOW attributes.
        Inventory physicalPayload = inventory(root, Set.of(MANIFEST, INTEGRITY), true);
        requireBaseMembers(root, kind);
        if (kind == FinalCampaignAuthorityPlan.Kind.SEMANTIC) {
            regular(root.resolve(JAVA_EXTENSION), "Java extension projection");
            regular(root.resolve(NATIVE_COVERAGE), "native coverage record");
            regular(root.resolve(REFERENTIAL_INTEGRITY), "referential-integrity report");
            regular(root.resolve(SEMANTIC_MODULE_VISIBILITY),
                    "semantic-module visibility evidence");
        }
        Path manifestFile = regular(root.resolve(MANIFEST), "package manifest");
        Path integrityFile = regular(root.resolve(INTEGRITY), "package integrity");
        byte[] rawManifest = Files.readAllBytes(manifestFile);
        ObjectNode manifest = object(JSON.readTree(rawManifest),
                "package manifest");
        if (!java.util.Arrays.equals(rawManifest, pretty(manifest)))
            throw invalid("Package manifest bytes are not the deterministic canonical encoding");
        requireFields(manifest, MANIFEST_FIELDS, "package manifest");
        requireEqual(VERSION, text(manifest, "manifest_version"), "manifest version");
        requireEqual(MANIFEST_POLICY, text(manifest, "digest_policy"),
                "manifest digest policy");
        ArrayNode array = array(manifest.get("members"), "manifest members");
        List<Member> declared = new ArrayList<>();
        Set<String> paths = new HashSet<>();
        for (JsonNode value : array) {
            requireFields(value, MEMBER_FIELDS, "manifest member");
            String path = safeRelative(text(value, "path"));
            if (!paths.add(path)) throw invalid("Duplicate package member: " + path);
            long bytes = nonnegative(value, "bytes");
            String sha = sha(value, "sha256");
            String declaredRole = text(value, "role");
            requireEqual(role(path), declaredRole, "package member role for " + path);
            declared.add(new Member(path, declaredRole, bytes, sha));
        }
        List<String> actual = physicalPayload.members().stream()
                .map(Member::path).sorted().toList();
        if (!actual.equals(declared.stream().map(Member::path).sorted().toList()))
            throw invalid("Package manifest membership differs");
        for (Member member : declared) {
            Path file = regular(root.resolve(member.path().replace('/',
                    java.io.File.separatorChar)), "package member");
            if (Files.size(file) != member.bytes())
                throw invalid("Package member byte length differs: " + member.path());
            if (!Hashing.sha256HexOfFile(file).equals(member.sha256())) {
                throw invalid("Package member hash differs: " + member.path());
            }
        }
        byte[] rawIntegrity = Files.readAllBytes(integrityFile);
        ObjectNode integrity = object(JSON.readTree(rawIntegrity),
                "package integrity");
        if (!java.util.Arrays.equals(rawIntegrity, pretty(integrity)))
            throw invalid("Package integrity bytes are not the deterministic canonical encoding");
        requireFields(integrity, INTEGRITY_FIELDS, "package integrity");
        requireEqual(VERSION, text(integrity, "integrity_version"), "integrity version");
        requireEqual(MANIFEST_DIGEST_POLICY, text(integrity, "manifest_digest_policy"),
                "integrity manifest digest policy");
        requireEqual(PACKAGE_SET_DIGEST_POLICY, text(integrity, "package_set_digest_policy"),
                "integrity package-set digest policy");
        String manifestDigest = FinalScientificPackageSealFramingV1
                .manifestDigest(rawManifest);
        requireEqual(manifestDigest, text(integrity, "manifest_digest"),
                "raw package-manifest digest");
        requireEqual(digestRows(declared), text(integrity, "content_seal"), "content seal");
        Inventory selfExcludingPackageSet = inventory(root, Set.of(INTEGRITY), true);
        requireEqual(digestRows(selfExcludingPackageSet.members()),
                text(integrity, "package_set_digest"), "self-excluding package-set digest");
        validatePersistedCustody(root.resolve(EXECUTION_RECORD), integrity);
        if (expected != null) {
            requireEqual(expected.authoritySha256(), text(integrity, "authority_sha256"),
                    "integrity authority hash");
            requireEqual(expected.approvalSha256(), text(integrity, "approval_sha256"),
                    "integrity approval hash");
            requireEqual(expected.registrySha256(), text(integrity, "registry_sha256"),
                    "integrity registry hash");
            requireEqual(expected.inputContentSha256(),
                    text(integrity, "source_classpath_runtime_pre_digest"),
                    "integrity input pre-digest");
            requireEqual(expected.inputContentSha256(),
                    text(integrity, "source_classpath_runtime_post_digest"),
                    "integrity input post-digest");
            String custody = FinalScientificPackageSealFramingV1.custodySeal(
                    custodyFrame(expected, text(integrity, "content_seal"),
                            text(integrity, "manifest_digest"),
                            text(integrity, "package_set_digest")));
            requireEqual(custody, text(integrity, "custody_seal"), "custody seal");
        }
        JsonNode results = integrity.get("validator_results");
        if (results == null || !results.isObject() || results.isEmpty())
            throw invalid("Package validator results are absent");
        Set<String> requiredValidators = new HashSet<>(Set.of(
                "base_scientific_members", "execution_record", "execution_telemetry",
                "input_seals", "pre_publication_membership"));
        if (kind == FinalCampaignAuthorityPlan.Kind.SEMANTIC)
            requiredValidators.add("semantic_referential_integrity");
        if (kind == FinalCampaignAuthorityPlan.Kind.SEMANTIC)
            requiredValidators.add("semantic_module_visibility");
        Set<String> actualValidators = new HashSet<>();
        results.fieldNames().forEachRemaining(actualValidators::add);
        if (!actualValidators.equals(requiredValidators))
            throw invalid("Package validator-result set differs");
        results.fields().forEachRemaining(entry -> {
            if (!entry.getValue().isTextual() || !"PASS".equals(entry.getValue().textValue()))
                throw invalid("Package validator did not pass: " + entry.getKey());
        });
        validateExecutionRecord(root.resolve(EXECUTION_RECORD), expected);
        String referentialIntegritySha = null;
        if (kind == FinalCampaignAuthorityPlan.Kind.SEMANTIC) {
            Path canonical = root.resolve("canonical-bundle.json");
            // A package seal and a self-consistent RI report prove byte custody, not that the
            // governed bundle still satisfies the canonical schema and JSON invariants. Replay
            // the production readback gate before accepting the independently derived RI report.
            JsonNode canonicalDocument = new BundleSerializer()
                    .readValidatedFile(canonical).document();
            validateSemanticPackageContract(canonicalDocument);
            validateSemanticModuleVisibility(canonicalDocument,
                    SemanticModuleVisibilityV1.read(root.resolve(SEMANTIC_MODULE_VISIBILITY)));
            String executionId = executionId(root.resolve(EXECUTION_RECORD));
            SemanticReferentialIntegrityReport report =
                    new SemanticReferentialIntegrityAuditor().replay(
                            canonical, root.resolve(JAVA_EXTENSION),
                            root.resolve(REFERENTIAL_INTEGRITY));
            requireEqual(executionId, report.executionId(),
                    "referential-integrity execution ID");
            referentialIntegritySha = Hashing.sha256HexOfFile(
                    root.resolve(REFERENTIAL_INTEGRITY));
        }
        validateTelemetry(root.resolve(TELEMETRY), kind);
        return new Validation(Hashing.sha256HexOfFile(manifestFile),
                Hashing.sha256HexOfFile(integrityFile), text(integrity, "content_seal"),
                text(integrity, "custody_seal"), declared.size() + 2,
                referentialIntegritySha);
    }

    private static void requireBaseMembers(Path root, FinalCampaignAuthorityPlan.Kind kind) {
        List<String> required = kind == FinalCampaignAuthorityPlan.Kind.SEMANTIC
                ? List.of("canonical-bundle.json", "evidence-sidecar.json",
                        "java-path-scope-ledger.json", SEMANTIC_MODULE_VISIBILITY)
                : List.of("service-dependency.json", "execution-manifest.json",
                        "lifecycle-evidence/readiness-ledger.json");
        for (String member : required) regular(root.resolve(
                member.replace('/', java.io.File.separatorChar)), "scientific member " + member);
    }

    private static void writeExtensionProjection(Path canonical, Path output) throws Exception {
        String canonicalSha = Hashing.sha256HexOfFile(canonical);
        try (JsonParser parser = JSON_FACTORY.createParser(canonical.toFile());
             JsonGenerator generator = JSON_FACTORY.createGenerator(Files.newOutputStream(output,
                     StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE))) {
            generator.writeStartObject();
            generator.writeStringField("extension_version", "java-static-semantics-extension-v1");
            generator.writeStringField("base_canonical_sha256", canonicalSha);
            boolean found = false;
            if (parser.nextToken() != JsonToken.START_OBJECT)
                throw invalid("Canonical bundle must be an object");
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String name = parser.currentName();
                parser.nextToken();
                if ("extensions".equals(name)) {
                    generator.writeFieldName("extensions");
                    generator.copyCurrentStructure(parser);
                    found = true;
                } else parser.skipChildren();
            }
            if (!found) throw invalid("Canonical bundle extensions are absent");
            generator.writeEndObject();
        }
    }

    private static void writeNativeCoverage(Path canonical, Path output) throws Exception {
        var bundle = new BundleSerializer().readStreamingFile(canonical, Set.of());
        ObjectNode record = JSON.createObjectNode();
        record.put("record_version", "native-coverage-loss-record-v1");
        record.put("canonical_bundle_sha256", bundle.sha256());
        record.put("observed_candidates", bundle.observedCandidates());
        record.put("terminal_candidates", bundle.terminalCandidates());
        record.put("silent_loss_count", bundle.silentLossCount());
        record.put("conserved", bundle.observedCandidates() == bundle.terminalCandidates()
                && bundle.silentLossCount() == 0);
        Files.write(output, pretty(record), StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE);
    }

    private static void writeReferentialIntegrity(Path canonical, Path extension,
                                                  Path output, String executionId) {
        SemanticReferentialIntegrityReport report =
                new SemanticReferentialIntegrityAuditor().audit(
                        canonical, extension, executionId);
        new SemanticReferentialIntegrityReportCodec().writeNew(output, report);
        if (!report.passed())
            throw invalid("Semantic referential-integrity publication gate failed: "
                    + report.failureCounts());
    }

    private static void writeExecutionRecord(Path output, PublicationContext context)
            throws Exception {
        ObjectNode record = JSON.createObjectNode();
        record.put("record_version", "final-execution-record-v2");
        record.put("campaign_id", context.campaignId());
        record.put("subject_id", context.subjectId());
        record.put("execution_id", context.executionId());
        record.put("authority_id", context.authorityId());
        record.put("authority_path", context.authorityPath());
        record.put("authority_sha256", context.authoritySha256());
        record.put("approval_path", context.approvalPath());
        record.put("approval_sha256", context.approvalSha256());
        record.put("registry_path", context.registryPath());
        record.put("registry_sha256", context.registrySha256());
        record.put("java_extension_schema_path",
                JavaStaticSemanticsSchemaContract.FINAL_RELATIVE_PATH);
        record.put("java_extension_schema_sha256",
                JavaStaticSemanticsSchemaContract.FINAL_SHA256);
        record.put("java_extension_schema_contract_id",
                JavaStaticSemanticsSchemaContract.FINAL_CONTRACT_ID);
        record.put("lifecycle_state_at_publication", "PUBLISHED");
        record.put("claim_time", context.claimTime());
        record.put("start_time", context.startTime());
        record.put("validation_time", context.validationTime());
        record.put("publication_time", context.publicationTime());
        record.put("create_once_root", context.finalOutputRoot());
        ObjectNode input = record.putObject("input_seal_identities");
        input.put("content_sha256", context.inputContentSha256());
        input.put("custody_sha256", context.inputCustodySha256());
        record.put("final_result", "VALIDATED_FOR_ATOMIC_PUBLICATION");
        record.put("classification", context.classification());
        record.put("campaign_ledger_entry_id", context.validatedLedgerEntryId());
        record.put("campaign_ledger_previous_chain_sha256",
                context.validatedLedgerPreviousSha256());
        record.put("campaign_ledger_entry_sha256", context.validatedLedgerEntrySha256());
        Files.write(output, pretty(record), StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE);
    }

    private static void writeTelemetry(Path output, ExecutionTelemetryProbe.Snapshot telemetry,
                                       long filesHashed,
                                       FinalCampaignAuthorityPlan.Kind kind) throws Exception {
        if (telemetry.peakRssBytes() < 1 || telemetry.peakHeapBytes() < 1
                || telemetry.cpuTimeNanos() < 0)
            throw invalid("Measured CPU, peak heap and peak RSS telemetry are required");
        if (telemetry.peakHeapMeasurement().contains("CURRENT_HEAP")
                || telemetry.peakRssMeasurement().contains("HEAP"))
            throw invalid("Current heap cannot substitute for peak heap or RSS");
        ObjectNode value = JSON.createObjectNode();
        value.put("telemetry_version", "final-execution-telemetry-v2");
        value.put("wall_time_nanos", telemetry.wallTimeNanos());
        value.put("cpu_time_nanos", telemetry.cpuTimeNanos());
        value.put("peak_heap_bytes", telemetry.peakHeapBytes());
        value.put("peak_rss_bytes", telemetry.peakRssBytes());
        value.put("bytes_read", telemetry.bytesRead());
        value.put("bytes_written", telemetry.bytesWritten());
        value.put("files_read", telemetry.filesRead());
        value.put("files_hashed", filesHashed);
        value.put("files_written", telemetry.filesWritten());
        value.put("process_id", telemetry.processId());
        value.put("jvm_identity", telemetry.jvmIdentity());
        ObjectNode phases = value.putObject("phase_timings_millis");
        telemetry.phaseTimingsMillis().forEach(phases::put);
        ObjectNode sources = value.putObject("measurement_sources");
        sources.put("cpu_time", telemetry.cpuMeasurement());
        sources.put("peak_heap", telemetry.peakHeapMeasurement());
        sources.put("peak_rss", telemetry.peakRssMeasurement());
        sources.put("io", telemetry.ioMeasurement());
        sources.put("file_io", telemetry.fileIoMeasurement());
        sources.put("file_hashing", "PACKAGE_ASSEMBLER_RAW_SHA256_PAYLOAD_INVENTORY");
        requirePhases(value.path("phase_timings_millis"), kind);
        Files.write(output, pretty(value), StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE);
    }

    private static ObjectNode integrity(PublicationContext context, String contentSeal,
                                        String custodySeal, String manifestDigest,
                                        String packageSetDigest) {
        ObjectNode value = JSON.createObjectNode();
        value.put("integrity_version", VERSION);
        value.put("content_seal", contentSeal);
        value.put("custody_seal", custodySeal);
        value.put("manifest_digest", manifestDigest);
        value.put("manifest_digest_policy", MANIFEST_DIGEST_POLICY);
        value.put("authority_sha256", context.authoritySha256());
        value.put("approval_sha256", context.approvalSha256());
        value.put("registry_sha256", context.registrySha256());
        value.put("source_classpath_runtime_pre_digest", context.inputContentSha256());
        value.put("source_classpath_runtime_post_digest", context.inputContentSha256());
        value.put("package_set_digest", packageSetDigest);
        value.put("package_set_digest_policy", PACKAGE_SET_DIGEST_POLICY);
        ObjectNode validators = value.putObject("validator_results");
        validators.put("base_scientific_members", "PASS");
        validators.put("execution_record", "PASS");
        validators.put("execution_telemetry", "PASS");
        validators.put("input_seals", "PASS");
        validators.put("pre_publication_membership", "PASS");
        if (context.kind() == FinalCampaignAuthorityPlan.Kind.SEMANTIC)
            validators.put("semantic_referential_integrity", "PASS");
        if (context.kind() == FinalCampaignAuthorityPlan.Kind.SEMANTIC)
            validators.put("semantic_module_visibility", "PASS");
        return value;
    }

    private static ObjectNode manifest(List<Member> members) {
        ObjectNode root = JSON.createObjectNode();
        root.put("manifest_version", VERSION);
        root.put("digest_policy", MANIFEST_POLICY);
        ArrayNode array = root.putArray("members");
        members.stream().sorted(Comparator.comparing(Member::path)).forEach(member -> {
            ObjectNode value = array.addObject();
            value.put("path", member.path());
            value.put("role", member.role());
            value.put("bytes", member.bytes());
            value.put("sha256", member.sha256());
        });
        return root;
    }

    /** The pre-telemetry caller consumes only the member count. All physical checks still run. */
    private static Inventory inventory(Path root, Set<String> excluded, boolean hashContent) throws Exception {
        Path normalizedRoot = root.toAbsolutePath().normalize();
        List<Member> members = new ArrayList<>();
        try (var walk = Files.walk(normalizedRoot)) {
            for (Path path : walk.sorted().toList()) {
                BasicFileAttributes attributes = Files.readAttributes(path,
                        BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (attributes.isSymbolicLink() || attributes.isOther()
                        || isWindowsReparsePoint(path))
                    throw invalid("Linked, reparse, or non-regular package entry: " + path);
                if (attributes.isDirectory()) continue;
                if (!attributes.isRegularFile())
                    throw invalid("Non-regular package entry: " + path);
                // A hard link is an ordinary regular file with the package's own bytes, so the
                // checks above cannot see it. Prove exclusive physical storage with the same
                // primitive the scientific-input custody path already uses.
                ScientificInputSeal.requireExclusivePhysicalStorage(path, "Package member");
                String relative = relative(normalizedRoot, path);
                if (excluded.contains(relative)) continue;
                members.add(new Member(relative, role(relative), Files.size(path),
                        hashContent ? Hashing.sha256HexOfFile(path) : ""));
            }
        }
        long bytes = members.stream().mapToLong(Member::bytes).sum();
        return new Inventory(List.copyOf(members), bytes);
    }

    private static boolean isWindowsReparsePoint(Path path) throws IOException {
        if (!System.getProperty("os.name", "").startsWith("Windows")) return false;
        Object attributes = Files.getAttribute(path, "dos:attributes",
                LinkOption.NOFOLLOW_LINKS);
        if (!(attributes instanceof Integer flags))
            throw invalid("Windows package entry attributes are unavailable: " + path);
        return (flags & 0x00000400) != 0;
    }

    private static String role(String path) {
        return FinalScientificPackageSealFramingV1.roleFor(path);
    }

    private static String digestRows(List<Member> members) {
        return FinalScientificPackageSealFramingV1.memberRowsDigest(members.stream()
                .map(member -> new FinalScientificPackageSealFramingV1.MemberFrame(
                        member.path(), member.role(), member.bytes(), member.sha256()))
                .toList());
    }

    private static FinalScientificPackageSealFramingV1.CustodyFrame custodyFrame(
            PublicationContext context, String contentSeal, String manifestDigest,
            String packageSetDigest) {
        return new FinalScientificPackageSealFramingV1.CustodyFrame(
                context.campaignId(),
                context.subjectId(),
                context.executionId(),
                context.authoritySha256(),
                context.approvalSha256(),
                context.registrySha256(),
                context.inputContentSha256(),
                context.inputCustodySha256(),
                context.validatedLedgerEntryId(),
                context.validatedLedgerEntrySha256(),
                context.finalOutputRoot(),
                contentSeal,
                manifestDigest,
                packageSetDigest);
    }

    private static void validateExecutionRecord(Path path, PublicationContext expected)
            throws Exception {
        JsonNode record = JSON.readTree(Files.readAllBytes(regular(path, "execution record")));
        for (String field : List.of("record_version", "campaign_id", "subject_id",
                "execution_id", "authority_id", "authority_path", "authority_sha256",
                "approval_path", "approval_sha256", "registry_path", "registry_sha256",
                "java_extension_schema_path", "java_extension_schema_sha256",
                "java_extension_schema_contract_id",
                "lifecycle_state_at_publication", "claim_time", "start_time",
                "validation_time", "publication_time", "create_once_root", "final_result",
                "classification", "campaign_ledger_entry_id",
                "campaign_ledger_previous_chain_sha256", "campaign_ledger_entry_sha256"))
            text(record, field);
        requireEqual(JavaStaticSemanticsSchemaContract.FINAL_RELATIVE_PATH,
                text(record, "java_extension_schema_path"),
                "execution record Java extension schema path");
        requireEqual(JavaStaticSemanticsSchemaContract.FINAL_SHA256,
                sha(record, "java_extension_schema_sha256"),
                "execution record Java extension schema hash");
        requireEqual(JavaStaticSemanticsSchemaContract.FINAL_CONTRACT_ID,
                text(record, "java_extension_schema_contract_id"),
                "execution record Java extension schema contract ID");
        Instant.parse(text(record, "claim_time"));
        Instant.parse(text(record, "start_time"));
        Instant.parse(text(record, "validation_time"));
        Instant.parse(text(record, "publication_time"));
        requireEqual("PUBLISHED", text(record, "lifecycle_state_at_publication"),
                "execution record lifecycle state");
        JsonNode input = record.get("input_seal_identities");
        sha(input, "content_sha256");
        sha(input, "custody_sha256");
        if (expected != null) {
            requireEqual(expected.executionId(), text(record, "execution_id"),
                    "execution record id");
            requireEqual(expected.finalOutputRoot(), text(record, "create_once_root"),
                    "execution create-once root");
        }
    }

    private static String executionId(Path path) throws Exception {
        JsonNode record = JSON.readTree(Files.readAllBytes(regular(path, "execution record")));
        return text(record, "execution_id");
    }

    /** Replays the semantic profile from canonical bytes without trusting self-declarations. */
    private static void validateSemanticModuleVisibility(
            JsonNode bundle, SemanticModuleVisibilityV1.Contract visibility) {
        requireEqual(JavaStaticSemanticsExtension.PROFILE_ID, visibility.profileId(),
                "semantic-module visibility profile");
        requireEqual(text(bundle.path("analysis"), "analysis_id"), visibility.baseAnalysisId(),
                "semantic-module visibility analysis");

        Set<String> snapshots = new HashSet<>();
        for (JsonNode snapshot : bundle.path("repository_snapshots"))
            snapshots.add(text(snapshot, "id"));
        if (snapshots.size() != 1 || !snapshots.contains(visibility.repositorySnapshotId()))
            throw invalid("Semantic-module visibility repository snapshot differs");

        Map<String, JsonNode> buildUnits = new HashMap<>();
        for (JsonNode unit : bundle.path("build_units")) {
            String id = text(unit, "id");
            if (buildUnits.putIfAbsent(id, unit) != null)
                throw invalid("Canonical bundle has duplicate BuildUnit identity");
        }
        Map<String, JsonNode> sourceRoots = new HashMap<>();
        for (JsonNode root : bundle.path("source_roots")) {
            String id = text(root, "id");
            if (sourceRoots.putIfAbsent(id, root) != null)
                throw invalid("Canonical bundle has duplicate source-root identity");
        }
        Set<String> parsedFiles = new HashSet<>();
        Map<String, String> rootsByFile = new HashMap<>();
        for (JsonNode file : bundle.path("source_files")) {
            if (!"NOT_ATTEMPTED".equals(text(file, "parse_status"))) {
                String id = text(file, "id");
                parsedFiles.add(id);
                rootsByFile.put(id, text(file, "source_root_id"));
            }
        }
        Set<String> ownedFiles = new HashSet<>();
        Set<String> visibleBuildUnits = new HashSet<>();
        Map<String, Set<String>> visibleClasspathByBuildUnit = new HashMap<>();
        for (SemanticModuleVisibilityV1.SemanticModule module : visibility.modules()) {
            JsonNode unit = buildUnits.get(module.owningBuildUnitId());
            if (unit == null)
                throw invalid("Semantic-module visibility names an unknown BuildUnit");
            visibleBuildUnits.add(module.owningBuildUnitId());
            if (!isWithinBuildUnit(canonicalRelative(text(unit, "module_path")),
                    canonicalRelative(module.modulePath())))
                throw invalid("Semantic-module path is outside its BuildUnit");
            requireEqual(text(unit, "build_system"), module.buildSystem(),
                    "semantic-module build system");
            int compilerLevel = integer(unit, "compiler_level");
            if (module.javaLevel() > compilerLevel || module.compilerLevel() > compilerLevel)
                throw invalid("Semantic-module compiler level exceeds its BuildUnit");
            List<String> canonicalClasspath = stringList(unit, "ordered_classpath");
            List<String> visibilityClasspath = module.externalClasspath().stream()
                    .map(entry -> entry.origin() + "@sha256:" + entry.artifactSha256()).toList();
            if (!new HashSet<>(canonicalClasspath).containsAll(visibilityClasspath))
                throw invalid("Semantic-module classpath is outside its BuildUnit");
            visibleClasspathByBuildUnit.computeIfAbsent(module.owningBuildUnitId(),
                    ignored -> new HashSet<>()).addAll(visibilityClasspath);
            Set<String> admittedRoots = module.admittedSourceRoots().stream()
                    .map(SemanticModuleVisibilityV1.Root::rootId).collect(
                            java.util.stream.Collectors.toSet());
            for (SemanticModuleVisibilityV1.Root admitted : module.admittedSourceRoots()) {
                JsonNode canonicalRoot = sourceRoots.get(admitted.rootId());
                if (canonicalRoot == null)
                    throw invalid("Semantic-module visibility names an unknown source root");
                requireEqual(module.owningBuildUnitId(), text(canonicalRoot, "build_unit_id"),
                        "semantic-module source-root BuildUnit");
                requireEqual(canonicalRelative(text(canonicalRoot, "path")),
                        canonicalRelative(admitted.path()), "semantic-module source-root path");
                requireEqual(text(canonicalRoot, "source_set_role"), admitted.role(),
                        "semantic-module source-root role");
                requireEqual(text(canonicalRoot, "origin"), admitted.origin(),
                        "semantic-module source-root origin");
            }
            for (String file : module.sourceFileIds()) {
                if (!ownedFiles.add(file))
                    throw invalid("Parsed source has duplicate semantic-module ownership");
                if (!admittedRoots.contains(rootsByFile.get(file)))
                    throw invalid("Parsed source is outside its semantic module's admitted roots");
            }
        }
        if (!visibleBuildUnits.equals(buildUnits.keySet()))
            throw invalid("Semantic-module visibility must cover every BuildUnit");
        buildUnits.forEach((id, unit) -> {
            if (!Set.copyOf(stringList(unit, "ordered_classpath")).equals(
                    visibleClasspathByBuildUnit.getOrDefault(id, Set.of())))
                throw invalid("Semantic-module classpath union differs from its BuildUnit");
        });
        if (!ownedFiles.equals(parsedFiles))
            throw invalid("Semantic-module visibility must own every parsed source exactly once");
    }

    private static String canonicalRelative(String value) {
        return value.isEmpty() ? "." : value.replace('\\', '/');
    }

    private static boolean isWithinBuildUnit(String unitPath, String modulePath) {
        return ".".equals(unitPath) || unitPath.equals(modulePath)
                || modulePath.startsWith(unitPath + "/");
    }

    private static int integer(JsonNode object, String field) {
        JsonNode value = object.get(field);
        if (value == null || !value.isIntegralNumber())
            throw invalid("Required integer field is absent: " + field);
        return value.intValue();
    }

    private static List<String> stringList(JsonNode object, String field) {
        JsonNode values = object.get(field);
        if (values == null || !values.isArray())
            throw invalid("Required string-list field is absent: " + field);
        List<String> result = new ArrayList<>();
        for (JsonNode value : values) {
            if (!value.isTextual() || value.textValue().isBlank())
                throw invalid("Invalid string-list value: " + field);
            result.add(value.textValue());
        }
        return List.copyOf(result);
    }

    /** Replays the semantic profile from canonical bytes without trusting self-declarations. */
    private static void validateSemanticPackageContract(JsonNode bundle) {
        JsonNode profiles = bundle.path("analysis").get("active_profiles");
        if (profiles == null || !profiles.isArray())
            throw invalid("Semantic package active profile declaration is absent");
        long profileCount = 0;
        for (JsonNode profile : profiles) {
            if (JavaStaticSemanticsExtension.PROFILE_ID.equals(
                    profile.isTextual() ? profile.textValue() : null)) profileCount++;
        }
        if (profileCount != 1)
            throw invalid("Semantic package requires exactly one "
                    + JavaStaticSemanticsExtension.PROFILE_ID + " active profile declaration");

        String analysisId = text(bundle.path("analysis"), "analysis_id");
        Set<String> parsedFiles = new HashSet<>();
        for (JsonNode file : bundle.path("source_files")) {
            if (!"NOT_ATTEMPTED".equals(text(file, "parse_status")))
                parsedFiles.add(text(file, "id"));
        }
        Map<String, Integer> staticWrappers = new HashMap<>();
        Map<String, Integer> annotationWrappers = new HashMap<>();
        JavaStaticSemanticsSchemaContract.LoadedContract schema =
                JavaStaticSemanticsSchemaContract.loadBundledTypeParameters();
        for (JsonNode extension : bundle.path("extensions")) {
            String namespace = text(extension, "namespace");
            if (STATIC_NAMESPACE.equals(namespace)) {
                JsonNode payload = object(extension.get("payload"),
                        "Java static-semantics payload");
                String source = validateWrapper(extension, payload, analysisId,
                        STATIC_NAMESPACE, JavaStaticSemanticsExtension.SCHEMA_VERSION,
                        STATIC_PROVENANCE, "Java static-semantics");
                staticWrappers.merge(source, 1, Integer::sum);
                List<String> schemaErrors = schema.schema().validate(payload).stream()
                        .map(Object::toString).sorted().toList();
                if (!schemaErrors.isEmpty())
                    throw invalid("Java static-semantics schema-r3 validation failed: "
                            + schemaErrors);
                try {
                    JavaStaticSemanticsExtension typed = TYPED.treeToValue(
                            payload, JavaStaticSemanticsExtension.class);
                    requireEqual(source, typed.sourceFileId(),
                            "typed Java static-semantics source");
                    requireEqual(analysisId, typed.baseAnalysisId(),
                            "typed Java static-semantics analysis");
                } catch (RuntimeException | IOException failure) {
                    throw invalid("Java static-semantics strict typed reconstruction failed: "
                            + failure.getMessage(), failure);
                }
            } else if (JavaAnnotationOccurrenceExtension.NAMESPACE.equals(namespace)) {
                JsonNode payload = object(extension.get("payload"),
                        "Java annotation-occurrence payload");
                String source = validateWrapper(extension, payload, analysisId,
                        JavaAnnotationOccurrenceExtension.NAMESPACE,
                        JavaAnnotationOccurrenceExtension.SCHEMA_VERSION,
                        ANNOTATION_PROVENANCE, "Java annotation-occurrence");
                annotationWrappers.merge(source, 1, Integer::sum);
                try {
                    JavaAnnotationOccurrenceExtension typed = TYPED.treeToValue(
                            payload, JavaAnnotationOccurrenceExtension.class);
                    requireEqual(source, typed.sourceFileId(),
                            "typed Java annotation-occurrence source");
                    requireEqual(analysisId, typed.baseAnalysisId(),
                            "typed Java annotation-occurrence analysis");
                } catch (RuntimeException | IOException failure) {
                    throw invalid("Java annotation-occurrence strict typed reconstruction failed: "
                            + failure.getMessage(), failure);
                }
            }
        }
        requireExactWrapperUniverse(parsedFiles, staticWrappers,
                "Java static-semantics");
        requireExactWrapperUniverse(parsedFiles, annotationWrappers,
                "Java annotation-occurrence");
    }

    private static String validateWrapper(
            JsonNode wrapper, JsonNode payload, String analysisId, String namespace,
            String schemaVersion, String provenance, String label) {
        requireEqual(namespace, text(wrapper, "namespace"), label + " namespace");
        requireEqual("1.0.0", text(wrapper, "version"), label + " wrapper version");
        requireEqual(JavaStaticSemanticsExtension.PROFILE_ID,
                text(wrapper, "profile_id"), label + " wrapper profile");
        requireEqual(provenance, text(wrapper, "provenance"), label + " provenance");
        JsonNode required = wrapper.get("required_semantics");
        if (required == null || !required.isBoolean() || !required.booleanValue())
            throw invalid(label + " required_semantics must be the explicit boolean true");
        String source = text(payload, "source_file_id");
        JsonNode subjects = wrapper.get("subjects");
        if (subjects == null || !subjects.isArray() || subjects.size() != 1
                || !subjects.get(0).isTextual()
                || !source.equals(subjects.get(0).textValue()))
            throw invalid(label + " wrapper must name exactly its payload SourceFile");
        requireEqual(schemaVersion, text(payload, "schema_version"),
                label + " payload schema");
        requireEqual(JavaStaticSemanticsExtension.PROFILE_ID,
                text(payload, "profile_id"), label + " payload profile");
        requireEqual(analysisId, text(payload, "base_analysis_id"),
                label + " payload analysis");
        return source;
    }

    private static void requireExactWrapperUniverse(
            Set<String> parsedFiles, Map<String, Integer> wrappers, String label) {
        if (!wrappers.keySet().equals(parsedFiles)
                || wrappers.values().stream().anyMatch(count -> count != 1))
            throw invalid(label + " wrappers must cover every parsed SourceFile exactly once");
    }

    private static void validatePersistedCustody(Path executionRecord, JsonNode integrity)
            throws Exception {
        JsonNode record = JSON.readTree(Files.readAllBytes(
                regular(executionRecord, "execution record")));
        JsonNode input = record.get("input_seal_identities");
        requireEqual(text(record, "authority_sha256"), text(integrity, "authority_sha256"),
                "persisted custody authority hash");
        requireEqual(text(record, "approval_sha256"), text(integrity, "approval_sha256"),
                "persisted custody approval hash");
        requireEqual(text(record, "registry_sha256"), text(integrity, "registry_sha256"),
                "persisted custody registry hash");
        requireEqual(sha(input, "content_sha256"),
                text(integrity, "source_classpath_runtime_pre_digest"),
                "persisted custody input pre-digest");
        requireEqual(sha(input, "content_sha256"),
                text(integrity, "source_classpath_runtime_post_digest"),
                "persisted custody input post-digest");
        String custody = FinalScientificPackageSealFramingV1.custodySeal(
                new FinalScientificPackageSealFramingV1.CustodyFrame(
                        text(record, "campaign_id"),
                        text(record, "subject_id"),
                        text(record, "execution_id"),
                        text(record, "authority_sha256"),
                        text(record, "approval_sha256"),
                        text(record, "registry_sha256"),
                        sha(input, "content_sha256"),
                        sha(input, "custody_sha256"),
                        text(record, "campaign_ledger_entry_id"),
                        text(record, "campaign_ledger_entry_sha256"),
                        text(record, "create_once_root"),
                        text(integrity, "content_seal"),
                        text(integrity, "manifest_digest"),
                        text(integrity, "package_set_digest")));
        requireEqual(custody, text(integrity, "custody_seal"),
                "persisted package custody seal");
    }

    private static void validateTelemetry(Path path, FinalCampaignAuthorityPlan.Kind kind)
            throws Exception {
        JsonNode value = JSON.readTree(Files.readAllBytes(regular(path, "execution telemetry")));
        requireFields(value, TELEMETRY_FIELDS, "execution telemetry");
        requireEqual("final-execution-telemetry-v2", text(value, "telemetry_version"),
                "telemetry version");
        for (String field : List.of("wall_time_nanos", "peak_heap_bytes",
                "peak_rss_bytes", "files_read", "files_hashed", "files_written", "process_id"))
            positive(value, field);
        for (String field : List.of("cpu_time_nanos", "bytes_read", "bytes_written"))
            nonnegative(value, field);
        text(value, "jvm_identity");
        requirePhases(value.path("phase_timings_millis"), kind);
        JsonNode sources = value.path("measurement_sources");
        requireFields(sources, Set.of("cpu_time", "peak_heap", "peak_rss", "io",
                "file_io", "file_hashing"), "telemetry measurement sources");
        for (String field : List.of("cpu_time", "peak_heap", "peak_rss", "io", "file_io",
                "file_hashing"))
            text(sources, field);
        if (text(sources, "peak_heap").contains("CURRENT_HEAP")
                || text(sources, "peak_rss").contains("HEAP"))
            throw invalid("Fake peak RSS/current-heap substitution is forbidden");
    }

    private static void requirePhases(JsonNode phases, FinalCampaignAuthorityPlan.Kind kind) {
        if (phases == null || !phases.isObject()) throw invalid("Telemetry phase timings are absent");
        Set<String> actual = new HashSet<>();
        phases.fields().forEachRemaining(entry -> {
            actual.add(entry.getKey());
            if (!entry.getValue().canConvertToLong() || entry.getValue().longValue() < 0L)
                throw invalid("Telemetry phase timing is invalid: " + entry.getKey());
        });
        Set<String> required = kind == FinalCampaignAuthorityPlan.Kind.SEMANTIC
                ? REQUIRED_SEMANTIC_PHASES : REQUIRED_DERIVATION_PHASES;
        if (!actual.containsAll(required))
            throw invalid("Telemetry phase timings omit required " + kind + " phases: "
                    + required.stream().filter(value -> !actual.contains(value)).sorted().toList());
    }

    private static byte[] pretty(JsonNode value) throws Exception {
        return JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(sorted(value));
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

    private static ObjectNode object(JsonNode value, String label) {
        if (!(value instanceof ObjectNode object)) throw invalid(label + " must be an object");
        return object;
    }

    private static ArrayNode array(JsonNode value, String label) {
        if (!(value instanceof ArrayNode array)) throw invalid(label + " must be an array");
        return array;
    }

    private static void requireFields(JsonNode value, Set<String> expected, String label) {
        if (value == null || !value.isObject()) throw invalid(label + " must be an object");
        Set<String> actual = new HashSet<>();
        value.fieldNames().forEachRemaining(actual::add);
        if (!actual.equals(expected))
            throw invalid(label + " fields differ: expected " + expected + " but was " + actual);
    }

    private static String text(JsonNode value, String field) {
        JsonNode child = value == null ? null : value.get(field);
        if (child == null || !child.isTextual() || child.textValue().isBlank())
            throw invalid("Missing package field: " + field);
        return child.textValue();
    }

    private static long nonnegative(JsonNode value, String field) {
        JsonNode child = value.get(field);
        if (child == null || !child.canConvertToLong() || child.longValue() < 0)
            throw invalid(field + " must be a nonnegative integer");
        return child.longValue();
    }

    private static long positive(JsonNode value, String field) {
        long result = nonnegative(value, field);
        if (result < 1) throw invalid(field + " must be positive");
        return result;
    }

    private static String sha(JsonNode value, String field) {
        String result = text(value, field);
        if (!result.matches("[0-9a-f]{64}")) throw invalid(field + " must be SHA-256");
        return result;
    }

    private static String safeRelative(String value) {
        Path path = Path.of(value.replace('/', java.io.File.separatorChar)).normalize();
        if (path.isAbsolute() || path.startsWith(".."))
            throw invalid("Unsafe package member path: " + value);
        return value;
    }

    private static String relative(Path root, Path path) {
        Path normalized = path.toAbsolutePath().normalize();
        if (!normalized.startsWith(root)) throw invalid("Package member escaped its root");
        return root.relativize(normalized).toString().replace('\\', '/');
    }

    private static Path regular(Path value, String label) {
        Path path = value.toAbsolutePath().normalize();
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path))
            throw invalid(label + " is absent or linked: " + path);
        return path;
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

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY,
            property = "reference_kind", visible = true)
    @JsonSubTypes({
            @JsonSubTypes.Type(value = SymbolReference.Local.class, name = "LOCAL"),
            @JsonSubTypes.Type(value = SymbolReference.ProjectExcluded.class,
                    name = "PROJECT_EXCLUDED"),
            @JsonSubTypes.Type(value = SymbolReference.External.class, name = "EXTERNAL"),
            @JsonSubTypes.Type(value = SymbolReference.Unresolved.class, name = "UNRESOLVED"),
            @JsonSubTypes.Type(value = SymbolReference.Candidates.class, name = "CANDIDATES")
    })
    private abstract static class SymbolReferenceMixin { }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY,
            property = "kind", visible = true)
    @JsonSubTypes({
            @JsonSubTypes.Type(value = LiteralAnnotationValue.class, name = "LITERAL"),
            @JsonSubTypes.Type(value = EnumAnnotationValue.class, name = "ENUM_CONSTANT"),
            @JsonSubTypes.Type(value = ClassLiteralAnnotationValue.class,
                    name = "CLASS_LITERAL"),
            @JsonSubTypes.Type(value = ArrayAnnotationValue.class, name = "ARRAY"),
            @JsonSubTypes.Type(value = NestedAnnotationValue.class,
                    name = "NESTED_ANNOTATION"),
            @JsonSubTypes.Type(value = ConstantAnnotationValue.class, name = "CONSTANT")
    })
    private abstract static class AnnotationValueMixin { }

    public record PublicationContext(
            FinalCampaignAuthorityPlan.Kind kind,
            String campaignId,
            String subjectId,
            String executionId,
            String authorityId,
            String authorityPath,
            String authoritySha256,
            String approvalPath,
            String approvalSha256,
            String registryPath,
            String registrySha256,
            String claimTime,
            String startTime,
            String validationTime,
            String publicationTime,
            String finalOutputRoot,
            String inputContentSha256,
            String inputCustodySha256,
            String classification,
            String validatedLedgerEntryId,
            String validatedLedgerPreviousSha256,
            String validatedLedgerEntrySha256) { }

    private record Member(String path, String role, long bytes, String sha256) { }
    private record Inventory(List<Member> members, long bytes) { }
    public record Assembly(Path root, String manifestSha256, String integritySha256,
                           String contentSeal, String custodySeal, int memberCount) { }
    public record Validation(String manifestSha256, String integritySha256,
                             String contentSeal, String custodySeal, int memberCount,
                             String referentialIntegritySha256) { }
}
