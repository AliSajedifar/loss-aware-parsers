package org.mono2micro.parser.intake;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.mono2micro.parser.contract.Hashing;

/** Separates operational classpath locations from canonical coordinate/content identities. */
public final class CanonicalClasspathIdentity {
    private CanonicalClasspathIdentity() { }

    public static Map<String, String> resolve(SemanticBuildMetadata metadata) throws IOException {
        Map<String, String> result = new TreeMap<>();
        for (String operational : metadata.orderedClasspath()) {
            String declared = metadata.classpathOrigins().get(operational);
            String canonical = declared == null ? contentIdentity(Path.of(operational)) : declared;
            if (!canonical.matches(".+@sha256:[0-9a-f]{64}")) {
                throw new IllegalArgumentException(
                        "Classpath origin is not coordinate/content-addressed: " + canonical);
            }
            if (result.put(operational, canonical) != null)
                throw new IllegalArgumentException("Duplicate operational classpath entry");
        }
        return Map.copyOf(result);
    }

    private static String contentIdentity(Path value) throws IOException {
        Path path = value.toAbsolutePath().normalize();
        if (Files.isSymbolicLink(path) || !Files.exists(path, LinkOption.NOFOLLOW_LINKS))
            throw new IllegalArgumentException("Classpath entry is absent or linked: " + path);
        if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            return "artifact:" + path.getFileName() + "@sha256:" + Hashing.sha256HexOfFile(path);
        }
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
            throw new IllegalArgumentException("Unsupported classpath entry: " + path);
        List<String> rows = new ArrayList<>();
        try (var walk = Files.walk(path)) {
            for (Path member : walk.sorted().toList()) {
                if (member.equals(path)) continue;
                if (Files.isSymbolicLink(member))
                    throw new IllegalArgumentException("Classpath directory contains a link: " + member);
                String relative = path.relativize(member).toString().replace('\\', '/');
                if (Files.isDirectory(member, LinkOption.NOFOLLOW_LINKS)) rows.add("D\t" + relative);
                else if (Files.isRegularFile(member, LinkOption.NOFOLLOW_LINKS)) rows.add("F\t" + relative
                        + "\t" + Files.size(member) + "\t" + Hashing.sha256HexOfFile(member));
                else throw new IllegalArgumentException("Unsupported classpath member: " + member);
            }
        }
        String hash = Hashing.sha256Hex(String.join("\n", rows));
        return "directory:" + hash + "@sha256:" + hash;
    }
}
