package org.mono2micro.parser.validation.harness;

import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.mono2micro.parser.contract.Hashing;

/**
 * Public, versioned framing contract for the composite seals in a final scientific package-v2.
 *
 * <p>The accompanying machine-readable contract is published at {@link #RESOURCE_PATH}. This
 * implementation deliberately preserves the original package-v2 delimiter framing. A different
 * framing or JSON canonicalization requires a new contract and package version.</p>
 */
public final class FinalScientificPackageSealFramingV1 {
    public static final String CONTRACT_VERSION = "final-scientific-package-seal-framing-v1";
    public static final String APPLICABLE_PACKAGE_VERSION = "final-scientific-package-v2";
    public static final String RESOURCE_PATH =
            "/META-INF/mono2micro/contracts/final-scientific-package-seal-framing-v1.json";

    public static final String MANIFEST_POLICY =
            "RAW_SHA256_ALL_PAYLOAD_MEMBERS; PACKAGE_INTEGRITY_IS_SELF_EXCLUDING_OUTER_CONTROL";
    public static final String MANIFEST_DIGEST_POLICY =
            "RAW_SHA256_PACKAGE_MANIFEST_BYTES";
    public static final String PACKAGE_SET_DIGEST_POLICY =
            "RAW_SHA256_PACKAGE_MANIFEST_AND_ALL_PAYLOAD_MEMBERS; PACKAGE_INTEGRITY_EXCLUDED";

    public static final List<String> MEMBER_FIELD_ORDER = List.of(
            "path", "role", "bytes", "sha256");
    public static final List<String> CUSTODY_FIELD_ORDER = List.of(
            "campaign_id",
            "subject_id",
            "execution_id",
            "authority_sha256",
            "approval_sha256",
            "registry_sha256",
            "input_content_sha256",
            "input_custody_sha256",
            "campaign_ledger_entry_id",
            "campaign_ledger_entry_sha256",
            "create_once_root",
            "content_seal",
            "manifest_digest",
            "package_set_digest");

    public static final String DEFAULT_ROLE = "IMMUTABLE_SUPPORTING_EVIDENCE";
    private static final String FIELD_SEPARATOR = "|";
    private static final String RECORD_SEPARATOR = "\n";
    private static final Map<String, String> EXPLICIT_ROLES = Map.of(
            "canonical-bundle.json", "CANONICAL_SCIENTIFIC_PAYLOAD",
            "java-static-semantics-extension.json", "JAVA_STATIC_SEMANTICS_EXTENSION",
            "evidence-sidecar.json", "EVIDENCE_SIDECAR",
            "java-path-scope-ledger.json", "JAVA_PATH_SCOPE_LEDGER",
            "native-coverage-loss-record.json", "NATIVE_COVERAGE_LOSS_RECORD",
            "referential-integrity.json", "SEMANTIC_REFERENTIAL_INTEGRITY_REPORT",
            "execution-record.json", "IMMUTABLE_EXECUTION_RECORD",
            "execution-telemetry.json", "EXECUTION_TELEMETRY",
            "service-dependency.json", "SERVICE_DEPENDENCY_PAYLOAD");

    private FinalScientificPackageSealFramingV1() { }

    /** Returns the exact package-v2 role for a relative member path. */
    public static String roleFor(String path) {
        return EXPLICIT_ROLES.getOrDefault(Objects.requireNonNull(path, "path"), DEFAULT_ROLE);
    }

    /**
     * Returns the exact UTF-8 member-row preimage: path-sorted rows, pipe-separated fields, and
     * LF-separated rows with no terminal LF. Values are not escaped or normalized.
     */
    public static byte[] memberRowsPreimage(List<MemberFrame> members) {
        Objects.requireNonNull(members, "members");
        String framed = members.stream()
                .sorted(Comparator.comparing(MemberFrame::path))
                .map(member -> member.path() + FIELD_SEPARATOR + member.role()
                        + FIELD_SEPARATOR + member.bytes() + FIELD_SEPARATOR + member.sha256())
                .collect(Collectors.joining(RECORD_SEPARATOR));
        return framed.getBytes(StandardCharsets.UTF_8);
    }

    /** Returns SHA-256 in lowercase hexadecimal over {@link #memberRowsPreimage(List)}. */
    public static String memberRowsDigest(List<MemberFrame> members) {
        return Hashing.sha256Hex(memberRowsPreimage(members));
    }

    /** Returns SHA-256 in lowercase hexadecimal over the exact stored manifest bytes. */
    public static String manifestDigest(byte[] rawManifestBytes) {
        return Hashing.sha256Hex(Objects.requireNonNull(rawManifestBytes, "rawManifestBytes"));
    }

    /**
     * Returns the exact UTF-8 custody preimage: the fourteen ordered values separated by LF with
     * no terminal LF. Values are not escaped, normalized, or recomputed.
     */
    public static byte[] custodyPreimage(CustodyFrame frame) {
        Objects.requireNonNull(frame, "frame");
        return String.join(RECORD_SEPARATOR,
                frame.campaignId(),
                frame.subjectId(),
                frame.executionId(),
                frame.authoritySha256(),
                frame.approvalSha256(),
                frame.registrySha256(),
                frame.inputContentSha256(),
                frame.inputCustodySha256(),
                frame.campaignLedgerEntryId(),
                frame.campaignLedgerEntrySha256(),
                frame.createOnceRoot(),
                frame.contentSeal(),
                frame.manifestDigest(),
                frame.packageSetDigest()).getBytes(StandardCharsets.UTF_8);
    }

    /** Returns SHA-256 in lowercase hexadecimal over {@link #custodyPreimage(CustodyFrame)}. */
    public static String custodySeal(CustodyFrame frame) {
        return Hashing.sha256Hex(custodyPreimage(frame));
    }

    public record MemberFrame(String path, String role, long bytes, String sha256) {
        public MemberFrame {
            Objects.requireNonNull(path, "path");
            Objects.requireNonNull(role, "role");
            Objects.requireNonNull(sha256, "sha256");
        }
    }

    public record CustodyFrame(
            String campaignId,
            String subjectId,
            String executionId,
            String authoritySha256,
            String approvalSha256,
            String registrySha256,
            String inputContentSha256,
            String inputCustodySha256,
            String campaignLedgerEntryId,
            String campaignLedgerEntrySha256,
            String createOnceRoot,
            String contentSeal,
            String manifestDigest,
            String packageSetDigest) { }
}
