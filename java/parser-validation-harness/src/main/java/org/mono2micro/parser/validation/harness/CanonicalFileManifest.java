package org.mono2micro.parser.validation.harness;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Candidate-neutral canonical manifest for a caller-supplied set of regular files.
 *
 * <p>Paths are root-relative, Unicode NFC, case-preserving, slash-separated, and sorted by
 * unsigned UTF-8 bytes. Each UTF-8 record is
 * {@code path<TAB>REGULAR_FILE<TAB>byte-length<TAB>content-sha256<LF>}. The manifest digest is
 * SHA-256 over the exact record concatenation. Enumeration order and host-only metadata do not
 * participate.</p>
 */
public final class CanonicalFileManifest {
    public static final String ALGORITHM_ID = "m2m-canonical-file-manifest-v1";
    public static final String ENTRY_KIND = "REGULAR_FILE";
    public static final String PATH_NORMALIZATION =
            "Root-relative logical path; replace backslash with slash; normalize Unicode to NFC; "
                    + "reject empty, absolute, drive-qualified, empty-segment, dot, parent, NUL, "
                    + "TAB, CR, and LF paths.";
    public static final String PATH_SEPARATOR = "/";
    public static final String UNICODE_NORMALIZATION = "NFC";
    public static final String CASE_BEHAVIOR =
            "CASE_SENSITIVE_CASE_PRESERVING_NO_CASE_FOLDING";
    public static final String SORTING_ALGORITHM = "UNSIGNED_LEXICOGRAPHIC_UTF8_BYTES";
    public static final String BYTE_ENCODING = "UTF-8_WITHOUT_BOM";
    public static final String NEWLINE_POLICY =
            "ONE_LF_AFTER_EVERY_RECORD_INCLUDING_LAST; CR_FORBIDDEN";
    public static final String RECORD_FORMAT =
            "path<TAB>REGULAR_FILE<TAB>decimal-byte-length<TAB>"
                    + "lowercase-content-sha256<LF>";
    public static final String FILE_TYPE_HANDLING =
            "REGULAR_FILES_ONLY; directories, devices, sockets, and other types fail closed";
    public static final String SYMLINK_POLICY =
            "FAIL_CLOSED_FOR_ROOT_ENTRY_OR_ANY_PATH_COMPONENT; NEVER_FOLLOW";
    public static final String MISSING_PATH_POLICY = "FAIL_CLOSED";
    public static final String DUPLICATE_PATH_POLICY = "FAIL_CLOSED_AFTER_NORMALIZATION";

    private static final HexFormat HEX = HexFormat.of();
    private static final Comparator<String> UTF8_UNSIGNED =
            (left, right) -> compareUnsigned(
                    left.getBytes(StandardCharsets.UTF_8),
                    right.getBytes(StandardCharsets.UTF_8));

    private CanonicalFileManifest() { }

    /** Creates a canonical manifest for exactly the supplied root-relative paths. */
    public static Manifest create(Path root, Collection<String> relativePaths) throws IOException {
        Path checkedRoot = requireRoot(root);
        if (relativePaths == null) {
            throw invalid("Relative path collection is required");
        }

        List<String> normalizedPaths = new ArrayList<>(relativePaths.size());
        Set<String> uniquePaths = new HashSet<>();
        for (String relativePath : relativePaths) {
            String normalized = normalizeRelativePath(relativePath);
            if (!uniquePaths.add(normalized)) {
                throw invalid("Duplicate normalized manifest path: " + normalized);
            }
            normalizedPaths.add(normalized);
        }
        normalizedPaths.sort(UTF8_UNSIGNED);

        List<Entry> entries = new ArrayList<>(normalizedPaths.size());
        for (String normalizedPath : normalizedPaths) {
            Path file = resolveRegularFile(checkedRoot, normalizedPath);
            long size = Files.size(file);
            entries.add(new Entry(normalizedPath, ENTRY_KIND, size, sha256Hex(file)));
        }
        return canonicalizeEntries(entries);
    }

    /** Reads and strictly validates canonical manifest bytes. */
    public static Manifest read(Path manifestFile) throws IOException {
        if (!Files.isRegularFile(manifestFile, LinkOption.NOFOLLOW_LINKS)) {
            throw invalid("Canonical manifest is missing or not a regular file: " + manifestFile);
        }
        byte[] bytes = Files.readAllBytes(manifestFile);
        if (bytes.length == 0) {
            return canonicalizeEntries(List.of());
        }
        if (bytes[bytes.length - 1] != '\n') {
            throw invalid("Canonical manifest must end every record with LF");
        }
        for (byte value : bytes) {
            if (value == '\r') {
                throw invalid("Canonical manifest must not contain CR bytes");
            }
        }

        String text = new String(bytes, StandardCharsets.UTF_8);
        if (!java.util.Arrays.equals(text.getBytes(StandardCharsets.UTF_8), bytes)) {
            throw invalid("Canonical manifest is not valid canonical UTF-8");
        }
        String[] lines = text.substring(0, text.length() - 1).split("\\n", -1);
        List<Entry> entries = new ArrayList<>(lines.length);
        for (String line : lines) {
            String[] fields = line.split("\\t", -1);
            if (fields.length != 4) {
                throw invalid("Canonical manifest record must contain four tab-separated fields");
            }
            if (!ENTRY_KIND.equals(fields[1])) {
                throw invalid("Unsupported canonical manifest entry kind: " + fields[1]);
            }
            long byteLength;
            try {
                byteLength = Long.parseLong(fields[2]);
            } catch (NumberFormatException exception) {
                throw invalid("Invalid canonical manifest byte length: " + fields[2]);
            }
            entries.add(new Entry(fields[0], fields[1], byteLength, fields[3]));
        }

        Manifest manifest = canonicalizeEntries(entries);
        if (!java.util.Arrays.equals(manifest.canonicalBytes(), bytes)) {
            throw invalid("Manifest records are not in canonical order or canonical form");
        }
        return manifest;
    }

    /** Normalizes a logical relative path independently of the host operating system. */
    public static String normalizeRelativePath(String input) {
        if (input == null) {
            throw invalid("Manifest path is required");
        }
        String slashPath = Normalizer.normalize(input.replace('\\', '/'), Normalizer.Form.NFC);
        if (slashPath.isEmpty() || slashPath.startsWith("/")
                || slashPath.matches("^[A-Za-z]:/.*")) {
            throw invalid("Manifest path must be relative: " + input);
        }
        if (slashPath.indexOf('\t') >= 0 || slashPath.indexOf('\r') >= 0
                || slashPath.indexOf('\n') >= 0 || slashPath.indexOf('\0') >= 0) {
            throw invalid("Manifest path contains a reserved record character: " + input);
        }
        String[] segments = slashPath.split("/", -1);
        for (String segment : segments) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                throw invalid("Manifest path contains an empty, dot, or parent segment: " + input);
            }
        }
        return slashPath;
    }

    static Manifest canonicalizeEntries(Collection<Entry> suppliedEntries) {
        List<Entry> entries = new ArrayList<>(suppliedEntries.size());
        Set<String> paths = new HashSet<>();
        for (Entry supplied : suppliedEntries) {
            String path = normalizeRelativePath(supplied.path());
            if (!path.equals(supplied.path())) {
                throw invalid("Manifest entry path is not normalized: " + supplied.path());
            }
            if (!ENTRY_KIND.equals(supplied.kind())) {
                throw invalid("Manifest entry kind must be " + ENTRY_KIND);
            }
            if (supplied.byteLength() < 0) {
                throw invalid("Manifest entry byte length must be non-negative");
            }
            if (!supplied.contentSha256().matches("[0-9a-f]{64}")) {
                throw invalid("Manifest entry SHA-256 must be 64 lowercase hexadecimal digits");
            }
            if (!paths.add(path)) {
                throw invalid("Duplicate canonical manifest path: " + path);
            }
            entries.add(supplied);
        }
        entries.sort(Comparator.comparing(Entry::path, UTF8_UNSIGNED));

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        long totalBytes = 0;
        for (Entry entry : entries) {
            writeUtf8(bytes, entry.path());
            bytes.write('\t');
            writeUtf8(bytes, entry.kind());
            bytes.write('\t');
            writeUtf8(bytes, Long.toString(entry.byteLength()));
            bytes.write('\t');
            writeUtf8(bytes, entry.contentSha256());
            bytes.write('\n');
            totalBytes = Math.addExact(totalBytes, entry.byteLength());
        }
        byte[] canonicalBytes = bytes.toByteArray();
        return new Manifest(List.copyOf(entries), totalBytes,
                sha256Hex(canonicalBytes), canonicalBytes);
    }

    private static Path requireRoot(Path root) {
        if (root == null) {
            throw invalid("Manifest root is required");
        }
        Path absolute = root.toAbsolutePath().normalize();
        requireNoSymlinkComponents(absolute, "Manifest root");
        if (!Files.isDirectory(absolute, LinkOption.NOFOLLOW_LINKS)) {
            throw invalid("Manifest root is missing, a symlink, or not a directory: " + absolute);
        }
        return absolute;
    }

    private static Path resolveRegularFile(Path root, String normalizedPath) throws IOException {
        Path cursor = root;
        String[] segments = normalizedPath.split("/");
        for (int index = 0; index < segments.length; index++) {
            String segment = segments[index];
            Path matched = null;
            try (DirectoryStream<Path> children = Files.newDirectoryStream(cursor)) {
                for (Path child : children) {
                    String childName = Normalizer.normalize(
                            child.getFileName().toString(), Normalizer.Form.NFC);
                    if (segment.equals(childName)) {
                        if (matched != null) {
                            throw invalid("Duplicate normalized filesystem path: "
                                    + normalizedPath);
                        }
                        matched = child;
                    }
                }
            }
            if (matched == null) {
                throw invalid("Manifest file is missing or has different case: "
                        + normalizedPath);
            }
            if (Files.isSymbolicLink(matched)) {
                throw invalid("Manifest paths must not contain symlinks: " + normalizedPath);
            }
            if (index < segments.length - 1
                    && !Files.isDirectory(matched, LinkOption.NOFOLLOW_LINKS)) {
                throw invalid("Manifest path component is not a directory: " + normalizedPath);
            }
            cursor = matched;
        }
        Path resolved = cursor.toAbsolutePath().normalize();
        if (!resolved.startsWith(root)) {
            throw invalid("Manifest path escapes its root: " + normalizedPath);
        }
        if (!Files.exists(resolved, LinkOption.NOFOLLOW_LINKS)) {
            throw invalid("Manifest file is missing: " + normalizedPath);
        }
        requireSupportedFileType(normalizedPath, Files.isSymbolicLink(resolved),
                Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS));
        return resolved;
    }

    private static void requireNoSymlinkComponents(Path absolute, String label) {
        Path cursor = absolute.getRoot();
        for (Path component : absolute) {
            cursor = cursor == null ? component : cursor.resolve(component);
            if (Files.isSymbolicLink(cursor)) {
                throw invalid(label + " must not contain symlinks: " + absolute);
            }
        }
    }

    static void requireSupportedFileType(String logicalPath, boolean symbolicLink,
                                         boolean regularFile) {
        if (symbolicLink) {
            throw invalid("Manifest paths must not contain symlinks: " + logicalPath);
        }
        if (!regularFile) {
            throw invalid("Manifest entry is not a regular file: " + logicalPath);
        }
    }

    private static String sha256Hex(Path file) throws IOException {
        MessageDigest digest = sha256();
        try (InputStream input = Files.newInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                if (read > 0) {
                    digest.update(buffer, 0, read);
                }
            }
        }
        return HEX.formatHex(digest.digest());
    }

    private static String sha256Hex(byte[] bytes) {
        return HEX.formatHex(sha256().digest(bytes));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required by the Java platform", exception);
        }
    }

    private static int compareUnsigned(byte[] left, byte[] right) {
        int common = Math.min(left.length, right.length);
        for (int index = 0; index < common; index++) {
            int comparison = Integer.compare(Byte.toUnsignedInt(left[index]),
                    Byte.toUnsignedInt(right[index]));
            if (comparison != 0) {
                return comparison;
            }
        }
        return Integer.compare(left.length, right.length);
    }

    private static void writeUtf8(ByteArrayOutputStream output, String value) {
        output.writeBytes(value.getBytes(StandardCharsets.UTF_8));
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }

    /**
     * Generic manifest writer used for reproducible package preparation.
     *
     * <p>Usage: {@code listed ROOT OUTPUT} reads one path per line from standard input, or
     * {@code walk ROOT OUTPUT INCLUDE_REGEX EXCLUDE_REGEX} discovers paths without following
     * symlinks. The manifest algorithm itself is identical for both membership sources.</p>
     */
    public static void main(String[] arguments) throws Exception {
        if (arguments.length < 3) {
            throw invalid("Usage: listed ROOT OUTPUT | walk ROOT OUTPUT INCLUDE_REGEX EXCLUDE_REGEX");
        }
        String command = arguments[0];
        Path root = Path.of(arguments[1]);
        Path output = Path.of(arguments[2]);
        List<String> paths;
        if ("listed".equals(command) && arguments.length == 3) {
            paths = new java.io.BufferedReader(new java.io.InputStreamReader(
                    System.in, StandardCharsets.UTF_8)).lines().toList();
        } else if ("walk".equals(command) && arguments.length == 5) {
            Pattern include = Pattern.compile(arguments[3]);
            Pattern exclude = Pattern.compile(arguments[4]);
            Path checkedRoot = requireRoot(root);
            try (var stream = Files.walk(checkedRoot)) {
                paths = stream.filter(path -> !path.equals(checkedRoot))
                        .filter(path -> !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
                        .map(checkedRoot::relativize)
                        .map(Path::toString)
                        .map(CanonicalFileManifest::normalizeRelativePath)
                        .filter(path -> include.matcher(path).matches())
                        .filter(path -> !exclude.matcher(path).matches())
                        .toList();
            }
        } else {
            throw invalid("Usage: listed ROOT OUTPUT | walk ROOT OUTPUT INCLUDE_REGEX EXCLUDE_REGEX");
        }

        Manifest manifest = create(root, paths);
        Path parent = output.toAbsolutePath().normalize().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.write(output, manifest.canonicalBytes(), StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        System.out.printf("%s entries=%d bytes=%d sha256=%s%n", output,
                manifest.entryCount(), manifest.totalBytes(), manifest.sha256());
    }

    public record Entry(String path, String kind, long byteLength, String contentSha256) { }

    public record Manifest(List<Entry> entries, long totalBytes, String sha256,
                           byte[] canonicalBytes) {
        public Manifest {
            entries = List.copyOf(entries);
            canonicalBytes = canonicalBytes.clone();
        }

        public int entryCount() {
            return entries.size();
        }

        @Override
        public byte[] canonicalBytes() {
            return canonicalBytes.clone();
        }
    }
}
