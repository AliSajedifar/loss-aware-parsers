package org.mono2micro.parser.serialization;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonValue;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadFeature;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.DigestOutputStream;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.mono2micro.parser.representation.RepresentationBundle;
import org.mono2micro.parser.diagnostics.DiagnosticCode;
import org.mono2micro.parser.schema.SchemaRegistry;
import org.mono2micro.parser.validation.SchemaValidator;
import org.mono2micro.parser.validation.SemanticInvariantValidator;
import org.mono2micro.parser.validation.JsonSemanticInvariantValidator;

public final class BundleSerializer {
    private static final String PUBLICATION_TEMP_PREFIX = ".m2m-";
    private static final String PUBLICATION_TEMP_SUFFIX = ".validating";
    private final ObjectMapper mapper;
    private final SchemaValidator schemaValidator;
    private final SemanticInvariantValidator invariantValidator;
    private final JsonSemanticInvariantValidator jsonInvariantValidator;
    private final CanonicalJsonWriter canonicalWriter = new CanonicalJsonWriter();

    public BundleSerializer() {
        mapper = new ObjectMapper();
        mapper.setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
        mapper.setSerializationInclusion(JsonInclude.Include.NON_NULL);
        mapper.enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY);
        mapper.enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
        mapper.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION.mappedFeature());
        mapper.getFactory().disable(com.fasterxml.jackson.core.JsonGenerator.Feature.AUTO_CLOSE_TARGET);
        mapper.addMixIn(DiagnosticCode.class, DiagnosticCodeMixin.class);
        schemaValidator = new SchemaValidator(new SchemaRegistry());
        invariantValidator = new SemanticInvariantValidator();
        jsonInvariantValidator = new JsonSemanticInvariantValidator();
    }

    /**
     * Serializer for an individual source-file bundle before the run-level canonical entity
     * registry exists. All ordinary invariants remain active; only extension foreign keys whose
     * targets are intentionally canonicalized after aggregation are deferred.
     */
    public void validateBeforeRunLevelLocalization(RepresentationBundle bundle) {
        SemanticInvariantValidator.beforeRunLevelLocalization().validate(bundle).throwIfInvalid();
        schemaValidator.validate(mapper.valueToTree(bundle)).throwIfInvalid();
    }

    public SerializedBundle serialize(RepresentationBundle bundle) {
        invariantValidator.validate(bundle).throwIfInvalid();
        JsonNode tree = mapper.valueToTree(bundle);
        schemaValidator.validate(tree).throwIfInvalid();
        jsonInvariantValidator.validate(tree).throwIfInvalid();
        byte[] bytes = canonicalWriter.write(tree);
        return new SerializedBundle(bytes, sha256(bytes));
    }

    /**
     * Serializes a bundle straight into a file and returns its digest and length. The canonical
     * bytes are never held in one array, so a bundle larger than the maximum array length is
     * publishable, and the digest is accumulated over the same byte stream that is written. The
     * Typed semantic invariants are validated before writing. The candidate is written to a
     * private sibling, then strict-JSON and two-pass semantic validation are applied to those exact
     * bytes before a no-clobber atomic directory entry publishes the candidate. The accepted-scale
     * file path does not retain a whole-document JSON tree: its additional memory is bounded by the
     * largest token/record plus the identity and reference indexes needed for cross-record joins.
     * The published directory entry is rehashed and must still identify the audited file before the
     * private sibling name is removed.
     */
    public SerializedBundleFile serializeTo(RepresentationBundle bundle, Path target) {
        invariantValidator.validate(bundle).throwIfInvalid();
        Path absolute = target.toAbsolutePath().normalize();
        Path parent = absolute.getParent();
        if (parent == null) throw new IllegalArgumentException("Canonical bundle target has no parent: " + target);
        if (Files.exists(absolute, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("Canonical bundle target already exists: " + target);
        }
        MessageDigest digest = sha256Digest();
        long length;
        Path candidate = null;
        boolean targetPublished = false;
        try {
            candidate = Files.createTempFile(
                    parent, PUBLICATION_TEMP_PREFIX, PUBLICATION_TEMP_SUFFIX);
            try (OutputStream file = Files.newOutputStream(candidate,
                     StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
             CountingOutputStream counting = new CountingOutputStream(file);
             DigestOutputStream digesting = new DigestOutputStream(counting, digest)) {
                mapper.writeValue(digesting, bundle);
                digesting.flush();
                length = counting.written();
            }
            String writtenHash = HexFormat.of().formatHex(digest.digest());
            FileState auditedState = fileState(candidate);
            requireState(candidate, auditedState, length, "before streaming validation");
            StreamingBundleFile validated = readStreamingFile(candidate, Set.of());
            requireState(candidate, auditedState, length, "after streaming validation");
            String semanticHash = new SemanticReferentialIntegrityAuditor()
                    .validateCanonicalCandidate(candidate);
            requireState(candidate, auditedState, length, "after semantic validation");
            if (validated.byteLength() != length || !validated.sha256().equals(writtenHash)
                    || !semanticHash.equals(writtenHash)) {
                throw new IllegalArgumentException("Canonical candidate changed during validation: " + target);
            }
            publish(candidate, absolute);
            targetPublished = true;
            requireSamePublishedFile(candidate, absolute, auditedState, length);
            FileDigest publishedDigest = digestStableFile(absolute, auditedState, length);
            if (publishedDigest.byteLength() != length
                    || !publishedDigest.sha256().equals(writtenHash)) {
                throw new IOException(
                        "Published canonical target differs from the audited candidate: " + target);
            }
            requireSamePublishedFile(candidate, absolute, auditedState, length);
            SerializedBundleFile result = new SerializedBundleFile(target, length, writtenHash);
            Files.delete(candidate);
            candidate = null;
            targetPublished = false;
            return result;
        } catch (IOException | RuntimeException failure) {
            if (targetPublished && candidate != null) {
                try {
                    rollbackPublishedTarget(candidate, absolute);
                } catch (IOException | RuntimeException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
            }
            if (candidate != null) {
                try {
                    Files.deleteIfExists(candidate);
                } catch (IOException | RuntimeException cleanupFailure) {
                    failure.addSuppressed(cleanupFailure);
                }
            }
            if (failure instanceof IOException ioFailure) {
                throw new IllegalArgumentException(
                        "Canonical bundle could not be written: " + target, ioFailure);
            }
            throw (RuntimeException) failure;
        }
    }

    /** A hard-link directory entry is atomic, same-filesystem, and cannot replace a raced target. */
    private void publish(Path candidate, Path target) throws IOException {
        try {
            Files.createLink(target, candidate);
        } catch (UnsupportedOperationException unsupported) {
            throw new IOException(
                    "Atomic hard-link publication is unsupported for target: " + target,
                    unsupported);
        }
    }

    private void requireSamePublishedFile(
            Path candidate, Path target, FileState auditedState, long expectedLength)
            throws IOException {
        requireState(candidate, auditedState, expectedLength, "at private publication name");
        requireState(target, auditedState, expectedLength, "at public publication name");
        if (!Files.isSameFile(candidate, target)) {
            throw new IOException(
                    "Published canonical target does not identify the audited candidate: " + target);
        }
    }

    private FileDigest digestStableFile(Path file, FileState auditedState, long expectedLength)
            throws IOException {
        requireState(file, auditedState, expectedLength, "before published-target hashing");
        MessageDigest digest = sha256Digest();
        long length;
        try (InputStream source = Files.newInputStream(
                     file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
             CountingInputStream counting = new CountingInputStream(source);
             DigestInputStream digesting = new DigestInputStream(counting, digest);
             InputStream buffered = new BufferedInputStream(digesting, 1 << 16)) {
            buffered.transferTo(OutputStream.nullOutputStream());
            length = counting.bytesRead();
        }
        requireState(file, auditedState, expectedLength, "after published-target hashing");
        return new FileDigest(length, HexFormat.of().formatHex(digest.digest()));
    }

    private void requireState(
            Path file, FileState expected, long expectedLength, String phase) throws IOException {
        FileState observed = fileState(file);
        if (expectedLength != observed.byteLength() || !expected.equals(observed)) {
            throw new IOException("Canonical candidate identity, size, or modification time changed "
                    + phase + ": " + file);
        }
    }

    private FileState fileState(Path file) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(
                file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile() || attributes.isSymbolicLink()) {
            throw new IOException("Canonical publication path is not a regular file: " + file);
        }
        return new FileState(
                attributes.fileKey(), attributes.size(), attributes.lastModifiedTime());
    }

    private void rollbackPublishedTarget(Path candidate, Path target) throws IOException {
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return;
        if (!Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)
                || !Files.isSameFile(candidate, target)) {
            throw new IOException(
                    "Refusing to remove a publication target no longer linked to its candidate: "
                            + target);
        }
        Files.delete(target);
    }

    private record FileState(Object fileKey, long byteLength, FileTime lastModifiedTime) {
        private FileState {
            Objects.requireNonNull(lastModifiedTime, "lastModifiedTime");
        }
    }

    private record FileDigest(long byteLength, String sha256) { }

    /**
     * Bounded-memory readback of a canonical bundle written from a validated typed bundle.
     * Individual JSON tokens are the largest retained payload. The method verifies strict JSON,
     * canonical object-key order, the exact Schema 2.1 root, safe integer/null constraints,
     * native-field exclusion, byte length and SHA-256 while retaining only the small operational
     * index required by publication and sidecar closure.
     */
    public StreamingBundleFile readStreamingFile(Path canonical, Set<String> requiredFactIds) {
        MessageDigest digest = sha256Digest();
        StreamIndex index = new StreamIndex(Set.copyOf(requiredFactIds));
        try (InputStream file = Files.newInputStream(canonical);
             CountingInputStream counting = new CountingInputStream(file);
             DigestInputStream digesting = new DigestInputStream(counting, digest);
             InputStream input = new BufferedInputStream(digesting, 1 << 16);
             JsonParser parser = mapper.getFactory().createParser(new NonClosingInputStream(input))) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw new IllegalArgumentException("Canonical bundle root must be an object");
            }
            scanObject(parser, index, null, true);
            if (parser.nextToken() != null) {
                throw new IllegalArgumentException("Canonical bundle has trailing JSON content");
            }
            input.transferTo(OutputStream.nullOutputStream());
            index.validate();
            return index.result(counting.bytesRead(), HexFormat.of().formatHex(digest.digest()));
        } catch (IOException exception) {
            throw new IllegalArgumentException("Invalid streaming JSON: " + canonical, exception);
        }
    }

    private List<String> scanObject(JsonParser parser, StreamIndex index, String section,
                                    boolean root) throws IOException {
        String previous = null;
        String factId = null;
        String sourceId = null;
        String sourcePath = null;
        String sourceHash = null;
        Long sourceBytes = null;
        List<String> unownedNativeReferences = new ArrayList<>();
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            if (parser.currentToken() != JsonToken.FIELD_NAME) {
                throw new IllegalArgumentException("Canonical object field name is required");
            }
            String field = parser.currentName();
            if (previous != null && previous.compareTo(field) >= 0) {
                throw new IllegalArgumentException("Canonical object keys are not strictly ordered: "
                        + previous + ", " + field);
            }
            previous = field;
            if (root) index.rootFields.add(field);
            String normalized = field.toLowerCase(java.util.Locale.ROOT);
            if (Set.of("native_id", "native_ast", "binding_key", "native_handle")
                    .contains(normalized)) {
                throw new IllegalArgumentException("Raw native field entered canonical JSON: " + field);
            }
            JsonToken value = parser.nextToken();
            if (value == JsonToken.VALUE_NULL) {
                throw new IllegalArgumentException("Canonical JSON cannot contain null: " + field);
            }
            String childSection = root ? field : section;
            if (value == JsonToken.START_OBJECT) {
                unownedNativeReferences.addAll(scanObject(parser, index, childSection, false));
            } else if (value == JsonToken.START_ARRAY) {
                unownedNativeReferences.addAll(scanArray(parser, index, childSection));
            } else if (value == JsonToken.VALUE_STRING) {
                String text = parser.getText();
                if (Set.of("id", "entity_id", "diagnostic_id").contains(field)
                        && !text.isBlank()) {
                    factId = text;
                    if (index.requiredFactIds.contains(text)) index.confirmedFactIds.add(text);
                }
                if ("native_evidence_reference".equals(field) && !text.isBlank()) {
                    unownedNativeReferences.add(text);
                }
                if ("analysis".equals(section)) {
                    if ("analysis_id".equals(field)) index.analysisId = text;
                    if ("schema_version".equals(field)) index.schemaVersion = text;
                    if ("achieved_mode".equals(field)) index.achievedMode = text;
                    if ("implementation_config_hash".equals(field)) index.implementationHash = text;
                }
                if ("source_files".equals(section)) {
                    if ("id".equals(field)) sourceId = text;
                    if ("path".equals(field)) sourcePath = text;
                    if ("original_hash".equals(field)) sourceHash = text;
                }
            } else if (value == JsonToken.VALUE_NUMBER_INT) {
                long number;
                try { number = parser.getLongValue(); }
                catch (com.fasterxml.jackson.core.exc.InputCoercionException overflow) {
                    throw new IllegalArgumentException("Canonical integer exceeds the long domain", overflow);
                }
                if (number < -9_007_199_254_740_991L || number > 9_007_199_254_740_991L) {
                    throw new IllegalArgumentException("Canonical integer exceeds the RFC 8785 safe domain");
                }
                if ("coverage".equals(section)) {
                    if ("observed_candidates".equals(field)) index.observedCandidates = number;
                    if ("terminal_candidates".equals(field)) index.terminalCandidates = number;
                    if ("silent_loss_count".equals(field)) index.silentLoss = number;
                }
                if ("source_files".equals(section) && "original_byte_length".equals(field)) {
                    sourceBytes = number;
                }
            } else if (value == JsonToken.VALUE_NUMBER_FLOAT) {
                throw new IllegalArgumentException("Canonical semantic JSON cannot contain floating numbers");
            } else if (value != JsonToken.VALUE_TRUE && value != JsonToken.VALUE_FALSE) {
                throw new IllegalArgumentException("Unsupported canonical JSON token: " + value);
            }
        }
        if ("source_files".equals(section)) {
            if (sourceId == null || sourcePath == null || sourceHash == null || sourceBytes == null) {
                throw new IllegalArgumentException("Source-file streaming index is incomplete");
            }
            index.sources.add(new StreamingBundleFile.SourceFile(
                    sourceId, sourcePath, sourceHash, sourceBytes));
        }
        if (factId == null) return unownedNativeReferences;
        for (String reference : unownedNativeReferences) {
            index.nativeReferences.computeIfAbsent(reference, ignored -> new HashSet<>()).add(factId);
            index.confirmedFactIds.add(factId);
        }
        return List.of();
    }

    private List<String> scanArray(JsonParser parser, StreamIndex index, String section)
            throws IOException {
        List<String> unowned = new ArrayList<>();
        while (parser.nextToken() != JsonToken.END_ARRAY) {
            if (parser.currentToken() == JsonToken.START_OBJECT) {
                unowned.addAll(scanObject(parser, index, section, false));
            } else if (parser.currentToken() == JsonToken.START_ARRAY) {
                unowned.addAll(scanArray(parser, index, section));
            } else if (parser.currentToken() == JsonToken.VALUE_NULL
                    || parser.currentToken() == JsonToken.VALUE_NUMBER_FLOAT) {
                throw new IllegalArgumentException("Canonical array contains an unsupported value");
            } else if (parser.currentToken() == JsonToken.VALUE_NUMBER_INT) {
                long value = parser.getLongValue();
                if (value < -9_007_199_254_740_991L || value > 9_007_199_254_740_991L) {
                    throw new IllegalArgumentException("Canonical integer exceeds the RFC 8785 safe domain");
                }
            }
        }
        return unowned;
    }

    private static final class StreamIndex {
        private static final Set<String> ROOT = Set.of("analysis", "repository_snapshots",
                "build_units", "source_roots", "scope_decisions", "source_files", "entities",
                "java_types", "executables", "fields", "annotation_facts", "lexical_facts",
                "comment_facts", "invocation_sites", "relations", "diagnostics", "coverage",
                "extensions");
        private final Set<String> requiredFactIds;
        private final Set<String> confirmedFactIds = new HashSet<>();
        private final Set<String> rootFields = new HashSet<>();
        private final List<StreamingBundleFile.SourceFile> sources = new ArrayList<>();
        private final Map<String, Set<String>> nativeReferences = new LinkedHashMap<>();
        private String analysisId;
        private String schemaVersion;
        private String achievedMode;
        private String implementationHash;
        private long observedCandidates = -1;
        private long terminalCandidates = -1;
        private long silentLoss = -1;

        private StreamIndex(Set<String> requiredFactIds) { this.requiredFactIds = requiredFactIds; }

        private void validate() {
            if (!rootFields.equals(ROOT)) throw new IllegalArgumentException("Schema 2.1 root differs");
            if (!"2.1".equals(schemaVersion) || analysisId == null || achievedMode == null
                    || implementationHash == null || observedCandidates < 0 || terminalCandidates < 0
                    || silentLoss < 0) {
                throw new IllegalArgumentException("Canonical streaming metadata is incomplete");
            }
            if (!confirmedFactIds.containsAll(requiredFactIds)) {
                throw new IllegalArgumentException("Canonical stream is missing required evidence fact IDs");
            }
        }

        private StreamingBundleFile result(long bytes, String sha256) {
            Map<String, Set<String>> references = new LinkedHashMap<>();
            nativeReferences.forEach((key, value) -> references.put(key, Set.copyOf(value)));
            return new StreamingBundleFile(bytes, sha256, schemaVersion, analysisId, achievedMode,
                    implementationHash, observedCandidates, terminalCandidates, silentLoss,
                    sources, confirmedFactIds, references);
        }
    }

    public JsonNode readValidated(byte[] bytes) {
        try {
            JsonNode tree = readExactlyOne(new ByteArrayInputStream(bytes));
            schemaValidator.validate(tree).throwIfInvalid();
            jsonInvariantValidator.validate(tree).throwIfInvalid();
            return tree;
        } catch (IOException exception) {
            throw new IllegalArgumentException("Invalid JSON", exception);
        }
    }

    /**
     * Readback validation that parses from the published file instead of from a retained array.
     * The parsed tree and the validation applied to it are the ones {@link #readValidated(byte[])}
     * produces for the same bytes.
     */
    public JsonNode readValidated(Path canonical) {
        return readValidatedFile(canonical).document();
    }

    /** Parses, validates, counts and hashes one canonical file in the same streaming pass. */
    public ValidatedBundleFile readValidatedFile(Path canonical) {
        MessageDigest digest = sha256Digest();
        try (InputStream file = Files.newInputStream(canonical);
             CountingInputStream counting = new CountingInputStream(file);
             DigestInputStream digesting = new DigestInputStream(counting, digest);
             InputStream input = new BufferedInputStream(digesting, 1 << 20)) {
            JsonNode tree = readExactlyOne(input);
            input.transferTo(OutputStream.nullOutputStream());
            schemaValidator.validate(tree).throwIfInvalid();
            jsonInvariantValidator.validate(tree).throwIfInvalid();
            return new ValidatedBundleFile(tree, counting.bytesRead(),
                    HexFormat.of().formatHex(digest.digest()));
        } catch (IOException exception) {
            throw new IllegalArgumentException("Invalid JSON: " + canonical, exception);
        }
    }

    private JsonNode readExactlyOne(InputStream input) throws IOException {
        try (JsonParser parser = mapper.getFactory().createParser(new NonClosingInputStream(input))) {
            JsonNode tree = mapper.readTree(parser);
            if (tree == null) throw new IllegalArgumentException("JSON document is empty");
            if (parser.nextToken() != null)
                throw new IllegalArgumentException("JSON document has trailing JSON content");
            return tree;
        }
    }

    private static final class CountingInputStream extends java.io.FilterInputStream {
        private long read;

        CountingInputStream(InputStream source) { super(source); }

        long bytesRead() { return read; }

        @Override public int read() throws IOException {
            int value = in.read();
            if (value >= 0) read++;
            return value;
        }

        @Override public int read(byte[] values, int offset, int length) throws IOException {
            int count = in.read(values, offset, length);
            if (count > 0) read += count;
            return count;
        }
    }

    /** Jackson closes parser inputs by default; readback must drain and account for the stream. */
    private static final class NonClosingInputStream extends java.io.FilterInputStream {
        NonClosingInputStream(InputStream source) { super(source); }
        @Override public void close() { }
    }

    private static final class CountingOutputStream extends java.io.FilterOutputStream {
        private long written;

        CountingOutputStream(OutputStream target) { super(target); }

        long written() { return written; }

        @Override public void write(int value) throws IOException { out.write(value); written++; }

        @Override public void write(byte[] values, int offset, int length) throws IOException {
            out.write(values, offset, length);
            written += length;
        }
    }

    private String sha256(byte[] bytes) {
        return HexFormat.of().formatHex(sha256Digest().digest(bytes));
    }

    private static MessageDigest sha256Digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private abstract static class DiagnosticCodeMixin {
        @JsonValue abstract String stableCode();
    }
}
