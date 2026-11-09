package org.mono2micro.parser.validation.harness;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.DosFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.mono2micro.parser.contract.Hashing;

/**
 * A location-bound, recursively content-addressed seal for scientific source, classpath and
 * runtime inputs. Every verification rejects links/reparse points and rechecks the physical parent
 * chain before comparing bounded-buffer file digests.
 */
public final class ScientificInputSeal {
    private static final LinkOption[] NO_FOLLOW = {LinkOption.NOFOLLOW_LINKS};

    private final List<Path> roots;
    private final List<Member> members;
    private final List<Parent> parents;
    private final String contentSha256;
    private final String sealSha256;

    private ScientificInputSeal(List<Path> roots, List<Member> members, List<Parent> parents,
                                String contentSha256, String sealSha256) {
        this.roots = roots;
        this.members = members;
        this.parents = parents;
        this.contentSha256 = contentSha256;
        this.sealSha256 = sealSha256;
    }

    public static ScientificInputSeal capture(List<Path> inputRoots) throws IOException {
        if (inputRoots == null || inputRoots.isEmpty())
            throw new IllegalArgumentException("At least one scientific input root is required");
        List<Path> roots = inputRoots.stream().map(value -> value.toAbsolutePath().normalize())
                .distinct().sorted().toList();
        List<Member> members = new ArrayList<>();
        List<Parent> parents = new ArrayList<>();
        Set<Path> seenParents = new HashSet<>();
        for (int index = 0; index < roots.size(); index++) {
            Path root = roots.get(index);
            requireExistingUnlinked(root, "scientific input root");
            bindParentChain(root, parents, seenParents);
            Path physicalRoot = root.toRealPath(LinkOption.NOFOLLOW_LINKS);
            if (Files.isDirectory(root, NO_FOLLOW)) {
                try (var walk = Files.walk(root)) {
                    for (Path path : walk.sorted(Comparator.comparing(Path::toString)).toList()) {
                        requireExistingUnlinked(path, "scientific input member");
                        Path physical = path.toRealPath(LinkOption.NOFOLLOW_LINKS);
                        if (!physical.startsWith(physicalRoot))
                            throw invalid("Scientific input escapes its physical root: " + path);
                        members.add(member(index, root, path));
                    }
                }
            } else {
                members.add(member(index, root.getParent(), root));
            }
        }
        members.sort(Comparator.comparing(Member::logicalPath));
        parents.sort(Comparator.comparing(value -> value.path().toString()));
        String content = Hashing.sha256Hex(contentRows(members));
        String seal = Hashing.sha256Hex(sealRows(roots, members, parents));
        return new ScientificInputSeal(List.copyOf(roots), List.copyOf(members),
                List.copyOf(parents), content, seal);
    }

    public void verify() throws IOException {
        ScientificInputSeal observed = capture(roots);
        if (!members.equals(observed.members) || !parents.equals(observed.parents)
                || !contentSha256.equals(observed.contentSha256)
                || !sealSha256.equals(observed.sealSha256)) {
            throw invalid("Scientific input or parent-directory seal differs");
        }
    }

    public String contentSha256() {
        return contentSha256;
    }

    public String sealSha256() {
        return sealSha256;
    }

    public List<Path> roots() {
        return roots;
    }

    /** Requires every named input to be covered by an exact sealed root or sealed directory. */
    public void requireCovers(List<Path> requiredInputs) {
        if (requiredInputs == null || requiredInputs.isEmpty())
            throw invalid("Required scientific inputs are absent");
        for (Path value : requiredInputs) {
            Path required = value.toAbsolutePath().normalize();
            boolean covered = roots.stream().anyMatch(root -> root.equals(required)
                    || (Files.isDirectory(root, NO_FOLLOW) && required.startsWith(root)));
            if (!covered) throw invalid("Scientific input seal omits required input: " + required);
        }
    }

    /**
     * Requires the caller's roots to be exactly the production-derived input roots. Redundant
     * descendants of a sealed directory are normalized away, while every unrelated addition is
     * rejected.
     */
    public void requireExactly(List<Path> requiredInputs) {
        List<Path> expected = minimalRoots(requiredInputs);
        List<Path> actual = minimalRoots(roots);
        if (!actual.equals(expected))
            throw invalid("Scientific input seal roots differ from exact production inputs; expected "
                    + expected + " but found " + actual);
    }

    public static List<Path> minimalRoots(List<Path> values) {
        if (values == null || values.isEmpty())
            throw invalid("At least one scientific input root is required");
        List<Path> ordered = values.stream().map(value -> value.toAbsolutePath().normalize())
                .distinct().sorted().toList();
        List<Path> result = new ArrayList<>();
        for (Path candidate : ordered) {
            boolean covered = result.stream().anyMatch(root -> Files.isDirectory(root, NO_FOLLOW)
                    && candidate.startsWith(root));
            if (!covered) result.add(candidate);
        }
        return List.copyOf(result);
    }

    /** Validates physical containment and exclusive, unlinked storage without retaining digests. */
    public static void requireExclusiveUnlinkedTree(Path inputRoot) throws IOException {
        Path root = inputRoot.toAbsolutePath().normalize();
        requireExistingUnlinked(root, "custodied tree root");
        List<Parent> parents = new ArrayList<>();
        bindParentChain(root, parents, new HashSet<>());
        Path physicalRoot = root.toRealPath(LinkOption.NOFOLLOW_LINKS);
        try (var walk = Files.walk(root)) {
            for (Path path : walk.toList()) {
                requireExistingUnlinked(path, "custodied tree member");
                if (!path.toRealPath(LinkOption.NOFOLLOW_LINKS).startsWith(physicalRoot))
                    throw invalid("Custodied tree member escapes its physical root: " + path);
                if (Files.isRegularFile(path, NO_FOLLOW)) requireSingleLink(path);
            }
        }
    }

    /** Creates a read-only, content-addressed snapshot at a fresh root outside build output trees. */
    public static Snapshot createContentAddressedSnapshot(Path source, Path snapshotParent)
            throws IOException {
        Path parent = snapshotParent.toAbsolutePath().normalize();
        requireOutsideBuildTrees(parent);
        requireExistingUnlinked(parent, "snapshot parent");
        if (!Files.isDirectory(parent, NO_FOLLOW))
            throw invalid("Snapshot parent is not a directory: " + parent);
        ScientificInputSeal sourceSeal = capture(List.of(source));
        Path destination = parent.resolve("sha256-" + sourceSeal.contentSha256());
        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS))
            throw invalid("Content-addressed snapshot destination already exists: " + destination);
        Path staging = parent.resolve("." + destination.getFileName() + ".partial-" + UUID.randomUUID());
        if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS))
            throw invalid("Snapshot staging destination already exists: " + staging);
        try {
            copyTree(source.toAbsolutePath().normalize(), staging);
            ScientificInputSeal staged = capture(List.of(staging));
            if (!sourceSeal.contentSha256().equals(staged.contentSha256()))
                throw invalid("Content-addressed snapshot copy differs from its source");
            makeReadOnly(staging);
            Files.move(staging, destination, StandardCopyOption.ATOMIC_MOVE);
            ScientificInputSeal published = capture(List.of(destination));
            if (!sourceSeal.contentSha256().equals(published.contentSha256()))
                throw invalid("Published content-addressed snapshot differs from its source");
            return new Snapshot(destination, published);
        } catch (IOException | RuntimeException failure) {
            if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) deleteTree(staging);
            throw failure;
        }
    }

    private static Member member(int rootIndex, Path root, Path path) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        String logical = rootIndex + "/" + (path.equals(root) ? "."
                : root.relativize(path).toString().replace('\\', '/'));
        String key = requireFileKey(attributes, path);
        if (attributes.isDirectory()) return new Member(logical, "DIRECTORY", 0L, "", key);
        if (!attributes.isRegularFile()) throw invalid("Unsupported scientific input type: " + path);
        requireSingleLink(path);
        return new Member(logical, "FILE", attributes.size(), Hashing.sha256HexOfFile(path), key);
    }

    private static void bindParentChain(Path root, List<Parent> parents, Set<Path> seen)
            throws IOException {
        Path boundary = repositoryBoundary(root);
        Path cursor = root.getParent();
        while (cursor != null) {
            if (seen.add(cursor)) {
                requireExistingUnlinked(cursor, "scientific input parent");
                BasicFileAttributes attributes = Files.readAttributes(cursor,
                        BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!attributes.isDirectory())
                    throw invalid("Scientific input parent is not a directory: " + cursor);
                parents.add(new Parent(cursor, requireFileKey(attributes, cursor)));
            }
            if (cursor.equals(boundary)) break;
            cursor = cursor.getParent();
        }
    }

    /**
     * Bind the physical chain through the repository boundary, but never require privileged
     * identity queries for unrelated ancestors (for example a protected Windows user profile).
     * Scientific inputs without a repository marker retain the historical volume-root boundary.
     */
    private static Path repositoryBoundary(Path root) {
        Path cursor = root.toAbsolutePath().normalize();
        while (cursor != null) {
            if (Files.exists(cursor.resolve(".git"), LinkOption.NOFOLLOW_LINKS)) return cursor;
            cursor = cursor.getParent();
        }
        return root.toAbsolutePath().normalize().getRoot();
    }

    private static void requireExistingUnlinked(Path path, String label) throws IOException {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) throw invalid(label + " is absent: " + path);
        BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        if (Files.isSymbolicLink(path) || attributes.isSymbolicLink() || attributes.isOther())
            throw invalid(label + " is a link/reparse point: " + path);
    }

    private static String requireFileKey(BasicFileAttributes attributes, Path path) throws IOException {
        return ScientificInputIdentityVerifier.verify(path, attributes).stableIdentity();
    }

    /**
     * Proves that {@code file} is stored exclusively, i.e. that no hard link outside the caller's
     * tree names the same physical file.
     *
     * <p>This is the same proof {@link #requireExclusiveUnlinkedTree(Path)} applies to custodied
     * scientific inputs, exposed so the published-package boundary can reuse it instead of growing
     * a second mechanism. Bytes, digests, regular-file flags, reparse attributes and path
     * containment cannot establish this: an external hard link satisfies all of them while still
     * aliasing storage that a later external write can change.
     *
     * <p>Unlike the custody helper, an unprovable platform is an explicit rejection here rather than
     * a silent pass: a published package may not claim exclusive ownership the filesystem cannot
     * demonstrate.
     */
    public static void requireExclusivePhysicalStorage(Path file, String label) throws IOException {
        requireExistingUnlinked(file, label);
        FileStore store = Files.getFileStore(file);
        if (store.supportsFileAttributeView("unix")) {
            Object value = Files.getAttribute(file, "unix:nlink", LinkOption.NOFOLLOW_LINKS);
            if (!(value instanceof Number count))
                throw invalid("Cannot prove exclusive physical storage for " + label + ": " + file);
            if (count.longValue() != 1L)
                throw invalid(label + " shares physical storage with a hard link: " + file);
            return;
        }
        if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
            if (windowsHardLinkCount(file) != 1)
                throw invalid(label + " shares physical storage with a hard link: " + file);
            return;
        }
        throw invalid("Cannot prove exclusive physical storage for " + label
                + " on this filesystem: " + file);
    }

    private static void requireSingleLink(Path file) throws IOException {
        FileStore store = Files.getFileStore(file);
        if (store.supportsFileAttributeView("unix")) {
            Object value = Files.getAttribute(file, "unix:nlink", LinkOption.NOFOLLOW_LINKS);
            if (!(value instanceof Number count) || count.longValue() != 1L)
                throw invalid("Hard-linked scientific input is forbidden: " + file);
            return;
        }
        if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
            int links = windowsHardLinkCount(file);
            if (links != 1) throw invalid("Hard-linked scientific input is forbidden: " + file);
        }
    }

    private static int windowsHardLinkCount(Path file) throws IOException {
        return WindowsFileLinkQuery.linkCount(file);
    }

    private static void requireOutsideBuildTrees(Path path) {
        for (Path part : path) {
            String value = part.toString().toLowerCase(Locale.ROOT);
            if (value.equals("target") || value.equals("build"))
                throw invalid("Scientific snapshots must be outside target/ and build/: " + path);
        }
    }

    private static void copyTree(Path source, Path destination) throws IOException {
        if (Files.isDirectory(source, NO_FOLLOW)) {
            Files.createDirectory(destination);
            try (var walk = Files.walk(source)) {
                for (Path path : walk.sorted(Comparator.comparingInt(Path::getNameCount)).toList()) {
                    if (path.equals(source)) continue;
                    requireExistingUnlinked(path, "snapshot source member");
                    Path target = destination.resolve(source.relativize(path).toString());
                    if (Files.isDirectory(path, NO_FOLLOW)) Files.createDirectory(target);
                    else Files.copy(path, target, StandardCopyOption.COPY_ATTRIBUTES);
                }
            }
        } else {
            Files.createDirectory(destination);
            Files.copy(source, destination.resolve(source.getFileName()), StandardCopyOption.COPY_ATTRIBUTES);
        }
    }

    private static void makeReadOnly(Path root) throws IOException {
        try (var walk = Files.walk(root)) {
            List<Path> paths = walk.sorted(Comparator.reverseOrder()).toList();
            for (Path path : paths) {
                DosFileAttributeView dos = Files.getFileAttributeView(path,
                        DosFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
                if (dos != null) dos.setReadOnly(true);
                PosixFileAttributeView posix = Files.getFileAttributeView(path,
                        PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
                if (posix != null) {
                    Set<PosixFilePermission> permissions = EnumSet.copyOf(posix.readAttributes().permissions());
                    permissions.remove(PosixFilePermission.OWNER_WRITE);
                    permissions.remove(PosixFilePermission.GROUP_WRITE);
                    permissions.remove(PosixFilePermission.OTHERS_WRITE);
                    posix.setPermissions(permissions);
                }
            }
        }
    }

    private static void deleteTree(Path root) throws IOException {
        try (var walk = Files.walk(root)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static String contentRows(List<Member> members) {
        StringBuilder rows = new StringBuilder();
        members.stream().filter(value -> !value.logicalPath().endsWith("/."))
                .forEach(value -> rows.append(value.logicalPath()).append('\t').append(value.kind())
                        .append('\t').append(value.bytes()).append('\t')
                        .append(value.sha256()).append('\n'));
        return rows.toString();
    }

    private static String sealRows(List<Path> roots, List<Member> members, List<Parent> parents) {
        StringBuilder rows = new StringBuilder();
        roots.forEach(value -> rows.append("R\t").append(value).append('\n'));
        members.forEach(value -> rows.append("M\t").append(value.logicalPath()).append('\t')
                .append(value.kind()).append('\t').append(value.bytes()).append('\t')
                .append(value.sha256()).append('\t').append(value.fileKey()).append('\n'));
        parents.forEach(value -> rows.append("P\t").append(value.path()).append('\t')
                .append(value.fileKey()).append('\n'));
        return rows.toString();
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }

    private record Member(String logicalPath, String kind, long bytes, String sha256,
                          String fileKey) { }
    private record Parent(Path path, String fileKey) { }
    public record Snapshot(Path root, ScientificInputSeal seal) { }
}
