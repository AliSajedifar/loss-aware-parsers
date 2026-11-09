package org.mono2micro.parser.intake;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.mono2micro.parser.contract.Hashing;

/** One runtime-bound artifact in the deterministic union of Maven module compile classpaths. */
public record AuthorityBoundMavenClasspathEntry(
        int ordinal, String cacheRelativePath, long bytes, String sha256)
        implements Comparable<AuthorityBoundMavenClasspathEntry> {

    public AuthorityBoundMavenClasspathEntry {
        if (ordinal < 0) throw new IllegalArgumentException("Classpath ordinal must be non-negative");
        cacheRelativePath = IntakePaths.requireRelative(cacheRelativePath, "cacheRelativePath");
        if (!cacheRelativePath.endsWith(".jar")) {
            throw new IllegalArgumentException("Maven compile classpath entry must be a JAR");
        }
        if (bytes < 0) throw new IllegalArgumentException("Classpath bytes must be non-negative");
        sha256 = IntakeText.requireSha256(sha256, "sha256");
    }

    @Override public int compareTo(AuthorityBoundMavenClasspathEntry other) {
        return Integer.compare(ordinal, other.ordinal);
    }

    public static String manifestSha256(List<AuthorityBoundMavenClasspathEntry> entries) {
        StringBuilder rows = new StringBuilder();
        entries.stream().sorted().forEach(entry -> rows.append(entry.ordinal()).append('\t')
                .append(entry.cacheRelativePath()).append('\t').append(entry.bytes()).append('\t')
                .append(entry.sha256()).append('\n'));
        return Hashing.sha256Hex(rows.toString().getBytes(StandardCharsets.UTF_8));
    }
}
