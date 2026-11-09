package org.mono2micro.parser.validation.harness;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.TreeSet;
import java.util.TreeMap;
import org.mono2micro.parser.contract.Hashing;

/**
 * Streaming recursive integrity support for published create-once packages.
 *
 * <p>Every digest is produced with a fixed buffer and every manifest is written incrementally. A
 * published package may hold artifacts longer than the maximum Java array length, so no operation
 * here may read a whole file into one array or accumulate a whole manifest in memory.
 */
final class PackageIntegrity {
    static final String CHECKSUM_MANIFEST = "SHA256SUMS";

    private PackageIntegrity() { }

    record FileEntry(String relativePath, long length, String sha256) { }

    record Inventory(List<FileEntry> entries, long totalBytes, String largestRelativePath,
                     long largestBytes) {
        int fileCount() {
            return entries.size();
        }

        FileEntry require(String relativePath) {
            return entries.stream().filter(entry -> entry.relativePath().equals(relativePath))
                    .findFirst().orElseThrow(() -> new IllegalArgumentException(
                            "Digest ledger has no entry for " + relativePath));
        }
    }

    record ManifestReport(String manifest, int entriesVerified, List<String> failures) {
        String status() {
            return failures.isEmpty() ? "OK" : "FAILED";
        }
    }

    record ManifestVerification(ManifestReport report, Inventory inventory) { }

    record VerifiedPackage(Inventory inventory, ManifestReport published,
                           List<ManifestReport> nested) { }

    /** Lists every regular file below the root in stable relative-path order. */
    static List<Path> regularFiles(Path root) throws IOException {
        ScientificInputSeal.requireExclusiveUnlinkedTree(root);
        try (var stream = Files.walk(root)) {
            return stream.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    .sorted(Comparator.comparing(path -> relative(root, path)))
                    .toList();
        }
    }

    static String relative(Path root, Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    /** Streams a recursive inventory with relative path, byte length, and SHA-256 for every file. */
    static Inventory inventory(Path root) throws IOException {
        List<FileEntry> entries = new ArrayList<>();
        long totalBytes = 0L;
        String largestPath = "";
        long largestBytes = -1L;
        for (Path file : regularFiles(root)) {
            String path = relative(root, file);
            long length = Files.size(file);
            entries.add(new FileEntry(path, length, Hashing.sha256HexOfFile(file)));
            totalBytes += length;
            if (length > largestBytes) {
                largestBytes = length;
                largestPath = path;
            }
        }
        return new Inventory(List.copyOf(entries), totalBytes, largestPath, Math.max(largestBytes, 0L));
    }

    /** Writes a create-once checksum manifest covering every file below the root except itself. */
    static void writeChecksumManifest(Path root) throws IOException {
        Path manifest = root.resolve(CHECKSUM_MANIFEST);
        List<Path> files = new ArrayList<>();
        for (Path file : regularFiles(root)) {
            if (!file.equals(manifest)) files.add(file);
        }
        writeManifestLines(manifest, files, root);
    }

    /** Writes a manifest from an already-computed digest ledger without re-reading payloads. */
    static void writeChecksumManifest(Path root, Inventory inventory) throws IOException {
        writeManifestEntries(root.resolve(CHECKSUM_MANIFEST), inventory.entries(), true);
    }

    /** Writes a create-once checksum manifest for an immutable foreign root into another package. */
    static void writeForeignChecksumManifest(Path manifest, Path subjectRoot) throws IOException {
        writeManifestLines(manifest, regularFiles(subjectRoot), subjectRoot);
    }

    static void writeForeignChecksumManifest(Path manifest, Inventory inventory) throws IOException {
        writeManifestEntries(manifest, inventory.entries(), false);
    }

    static Inventory appendFile(Path root, Inventory inventory, Path file) throws IOException {
        String relative = relative(root, file);
        if (inventory.entries().stream().anyMatch(entry -> entry.relativePath().equals(relative)))
            throw new IllegalArgumentException("Digest ledger already contains " + relative);
        List<FileEntry> entries = new ArrayList<>(inventory.entries());
        long length = Files.size(file);
        entries.add(new FileEntry(relative, length, Hashing.sha256HexOfFile(file)));
        entries.sort(Comparator.comparing(FileEntry::relativePath));
        long total = inventory.totalBytes() + length;
        String largestPath = inventory.largestRelativePath();
        long largestBytes = inventory.largestBytes();
        if (length > largestBytes) {
            largestPath = relative;
            largestBytes = length;
        }
        return new Inventory(List.copyOf(entries), total, largestPath, largestBytes);
    }

    /** Writes a create-once tab-separated inventory with relative path, length, and digest. */
    static void writeInventory(Path target, Inventory inventory) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(target, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            writer.write("relative_path\tlength_bytes\tsha256\n");
            for (FileEntry entry : inventory.entries()) {
                writer.write(entry.relativePath());
                writer.write('\t');
                writer.write(Long.toString(entry.length()));
                writer.write('\t');
                writer.write(entry.sha256());
                writer.write('\n');
            }
        }
    }

    /** Re-verifies one checksum manifest against the files it names, streaming each digest. */
    static ManifestReport verifyManifest(Path root, Path manifest) throws IOException {
        return verifyManifestWithInventory(root, manifest).report();
    }

    static ManifestVerification verifyManifestWithInventory(Path root, Path manifest)
            throws IOException {
        List<String> failures = new ArrayList<>();
        List<FileEntry> entries = new ArrayList<>();
        Set<String> declared = new TreeSet<>();
        Set<String> caseFolded = new HashSet<>();
        int verified = 0;
        Path normalizedRoot = root.toAbsolutePath().normalize();
        Path normalizedManifest = manifest.toAbsolutePath().normalize();
        try (BufferedReader reader = Files.newBufferedReader(manifest, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) continue;
                if (!line.matches("[0-9a-f]{64}  .+")) {
                    failures.add("Malformed manifest line: " + line);
                    continue;
                }
                int separator = 64;
                String expected = line.substring(0, separator).trim();
                String relativePath = line.substring(separator + 2);
                Path file;
                try {
                    Path declaredPath = Path.of(relativePath);
                    if (relativePath.contains("\\") || declaredPath.isAbsolute()
                            || !declaredPath.normalize().toString().replace('\\', '/').equals(relativePath)
                            || relativePath.equals(".")) {
                        failures.add("Unsafe manifest path: " + relativePath);
                        continue;
                    }
                    file = normalizedRoot.resolve(declaredPath).normalize();
                } catch (RuntimeException invalidPath) {
                    failures.add("Unsafe manifest path: " + relativePath);
                    continue;
                }
                if (!file.startsWith(normalizedRoot) || file.equals(normalizedRoot)) {
                    failures.add("Manifest path escapes package: " + relativePath);
                    continue;
                }
                if (!declared.add(relativePath)) {
                    failures.add("Duplicate manifest path: " + relativePath);
                    continue;
                }
                if (!caseFolded.add(relativePath.toLowerCase(java.util.Locale.ROOT))) {
                    failures.add("Case-colliding manifest path: " + relativePath);
                    continue;
                }
                if (!Files.isRegularFile(file)) {
                    failures.add("Missing manifest entry: " + relativePath);
                    continue;
                }
                verified++;
                long length = Files.size(file);
                String actual = Hashing.sha256HexOfFile(file);
                entries.add(new FileEntry(relativePath, length, actual));
                if (!expected.equals(actual)) {
                    failures.add("Digest changed: " + relativePath);
                }
            }
        }
        Set<String> actualPaths = new TreeSet<>();
        for (Path file : regularFiles(normalizedRoot)) {
            if (file.toAbsolutePath().normalize().equals(normalizedManifest)) continue;
            actualPaths.add(relative(normalizedRoot, file));
        }
        for (String unexpected : actualPaths) {
            if (!declared.contains(unexpected)) failures.add("Unexpected unmanifested file: " + unexpected);
        }
        for (String missing : declared) {
            if (!actualPaths.contains(missing)) failures.add("Manifest names absent file: " + missing);
        }
        entries.sort(Comparator.comparing(FileEntry::relativePath));
        Inventory inventory = inventoryOf(entries);
        return new ManifestVerification(new ManifestReport(relative(normalizedRoot, normalizedManifest),
                verified, List.copyOf(failures)), inventory);
    }

    /** Re-verifies every nested checksum manifest inside a package, relative to its own directory. */
    static List<ManifestReport> verifyNestedManifests(Path root) throws IOException {
        List<ManifestReport> reports = new ArrayList<>();
        for (Path file : regularFiles(root)) {
            if (!CHECKSUM_MANIFEST.equals(file.getFileName().toString())) continue;
            ManifestReport report = verifyManifest(file.getParent(), file);
            reports.add(new ManifestReport(relative(root, file), report.entriesVerified(),
                    report.failures()));
        }
        return List.copyOf(reports);
    }

    static VerifiedPackage verifyPublishedPackage(Path root) throws IOException {
        Path manifest = root.resolve(CHECKSUM_MANIFEST);
        ManifestVerification verification = verifyManifestWithInventory(root, manifest);
        Inventory full = appendFile(root, verification.inventory(), manifest);
        List<ManifestReport> nested = verifyNestedManifests(root, full);
        requireNestedManifestsValid(List.of(verification.report()));
        requireNestedManifestsValid(nested);
        return new VerifiedPackage(full, verification.report(), nested);
    }

    private static List<ManifestReport> verifyNestedManifests(Path root, Inventory inventory)
            throws IOException {
        List<ManifestReport> reports = new ArrayList<>();
        Path published = root.resolve(CHECKSUM_MANIFEST).toAbsolutePath().normalize();
        for (FileEntry entry : inventory.entries()) {
            if (!entry.relativePath().endsWith("/" + CHECKSUM_MANIFEST)
                    && !entry.relativePath().equals(CHECKSUM_MANIFEST)) continue;
            Path manifest = root.resolve(entry.relativePath()).toAbsolutePath().normalize();
            if (manifest.equals(published)) continue;
            reports.add(verifyManifestAgainstLedger(root, manifest, inventory));
        }
        return List.copyOf(reports);
    }

    private static ManifestReport verifyManifestAgainstLedger(Path packageRoot, Path manifest,
                                                               Inventory inventory) throws IOException {
        List<String> failures = new ArrayList<>();
        Set<String> declared = new TreeSet<>();
        Set<String> folded = new HashSet<>();
        int verified = 0;
        Path base = manifest.getParent();
        try (BufferedReader reader = Files.newBufferedReader(manifest, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) continue;
                if (!line.matches("[0-9a-f]{64}  .+")) {
                    failures.add("Malformed manifest line: " + line);
                    continue;
                }
                String expected = line.substring(0, 64);
                String child = line.substring(66);
                Path resolved = base.resolve(child).normalize();
                if (child.contains("\\") || Path.of(child).isAbsolute() || !resolved.startsWith(base)) {
                    failures.add("Unsafe manifest path: " + child);
                    continue;
                }
                String packageRelative = relative(packageRoot, resolved);
                if (!declared.add(child)) failures.add("Duplicate manifest path: " + child);
                else if (!folded.add(child.toLowerCase(java.util.Locale.ROOT)))
                    failures.add("Case-colliding manifest path: " + child);
                else {
                    FileEntry ledgerEntry;
                    try { ledgerEntry = inventory.require(packageRelative); }
                    catch (IllegalArgumentException absent) {
                        failures.add("Missing manifest entry: " + child);
                        continue;
                    }
                    verified++;
                    if (!expected.equals(ledgerEntry.sha256())) failures.add("Digest changed: " + child);
                }
            }
        }
        Set<String> actual = new TreeSet<>();
        for (FileEntry entry : inventory.entries()) {
            Path file = packageRoot.resolve(entry.relativePath()).normalize();
            if (file.startsWith(base) && !file.equals(manifest)) actual.add(relative(base, file));
        }
        for (String path : actual) if (!declared.contains(path))
            failures.add("Unexpected unmanifested file: " + path);
        return new ManifestReport(relative(packageRoot, manifest), verified, List.copyOf(failures));
    }

    /** Fails closed when any nested manifest does not revalidate. */
    static void requireNestedManifestsValid(List<ManifestReport> reports) {
        List<String> failed = new ArrayList<>();
        for (ManifestReport report : reports) {
            if (!report.failures().isEmpty()) failed.add(report.manifest());
        }
        if (!failed.isEmpty()) {
            throw new IllegalStateException("Nested checksum manifests did not revalidate: " + failed);
        }
    }

    /** Describes an immutable input package by its recursive inventory and its nested manifests. */
    static Map<String, Object> inputManifest(Path packageRoot, Inventory inventory,
                                             List<ManifestReport> nested) {
        int entriesVerified = 0;
        boolean allValid = true;
        for (ManifestReport report : nested) {
            entriesVerified += report.entriesVerified();
            allValid = allValid && report.failures().isEmpty();
        }
        Map<String, Object> digests = new TreeMap<>();
        for (FileEntry entry : inventory.entries()) digests.put(entry.relativePath(), entry.sha256());
        Map<String, Object> manifest = new TreeMap<>();
        manifest.put("consumed_read_only", true);
        manifest.put("file_count", inventory.fileCount());
        manifest.put("largest_file", inventory.largestRelativePath());
        manifest.put("largest_file_bytes", inventory.largestBytes());
        manifest.put("mutated_by_this_package", false);
        manifest.put("nested_manifest_count", nested.size());
        manifest.put("nested_manifest_entries_verified", entriesVerified);
        manifest.put("nested_manifest_status", allValid ? "ALL_OK" : "FAILED");
        manifest.put("package_root", packageRoot.toString().replace('\\', '/'));
        manifest.put("per_file_sha256", digests);
        manifest.put("total_bytes", inventory.totalBytes());
        return manifest;
    }

    private static void writeManifestLines(Path manifest, List<Path> files, Path base)
            throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(manifest, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            for (Path file : files) {
                writer.write(Hashing.sha256HexOfFile(file));
                writer.write("  ");
                writer.write(relative(base, file));
                writer.write('\n');
            }
        }
    }

    private static void writeManifestEntries(Path manifest, List<FileEntry> entries,
                                             boolean skipRootManifest) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(manifest, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            for (FileEntry entry : entries) {
                if (skipRootManifest && entry.relativePath().equals(CHECKSUM_MANIFEST)) continue;
                writer.write(entry.sha256());
                writer.write("  ");
                writer.write(entry.relativePath());
                writer.write('\n');
            }
        }
    }

    private static Inventory inventoryOf(List<FileEntry> entries) {
        long total = 0L;
        long largest = -1L;
        String largestPath = "";
        for (FileEntry entry : entries) {
            total += entry.length();
            if (entry.length() > largest) {
                largest = entry.length();
                largestPath = entry.relativePath();
            }
        }
        return new Inventory(List.copyOf(entries), total, largestPath, Math.max(0L, largest));
    }
}
