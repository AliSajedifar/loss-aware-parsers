package org.mono2micro.parser.intake;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.mono2micro.parser.contract.Hashing;

/** Explicit, content-bound direct Maven launcher for metadata-only discovery. */
public record PinnedMavenExecution(Path executable, String executableSha256,
        Path distributionArchive, String distributionSha256,
        Path userSettings, String userSettingsSha256,
        Path globalSettings, String globalSettingsSha256,
        DistributionProvenance distributionProvenance) {
    public enum DistributionProvenance { WRAPPER_DECLARED, EXPLICIT_DIRECT }

    public PinnedMavenExecution(Path executable, String executableSha256,
            Path distributionArchive, String distributionSha256,
            Path userSettings, String userSettingsSha256,
            Path globalSettings, String globalSettingsSha256) {
        this(executable, executableSha256, distributionArchive, distributionSha256,
                userSettings, userSettingsSha256, globalSettings, globalSettingsSha256,
                DistributionProvenance.WRAPPER_DECLARED);
    }

    public PinnedMavenExecution {
        if (distributionProvenance == null) distributionProvenance = DistributionProvenance.WRAPPER_DECLARED;
        executable = verify(executable, executableSha256);
        distributionArchive = verify(distributionArchive, distributionSha256);
        userSettings = verify(userSettings, userSettingsSha256);
        globalSettings = verify(globalSettings, globalSettingsSha256);
        if (distributionProvenance == DistributionProvenance.EXPLICIT_DIRECT)
            verifyDistribution(executable, distributionArchive);
    }

    /** A wrapperless selection binds the real installed distribution, not merely a launcher name. */
    private static void verifyDistribution(Path executable, Path archive) {
        Path home = executable.getParent().getParent();
        if (!executable.getParent().getFileName().toString().equals("bin"))
            throw new IllegalArgumentException("Direct Maven executable must be under distribution bin");
        boolean launcher = false, core = false;
        var expectedFiles = new java.util.HashSet<Path>();
        try (var zip = new java.util.zip.ZipFile(archive.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                int slash = entry.getName().indexOf('/');
                if (slash < 1) throw new IllegalArgumentException("Invalid Maven distribution archive layout");
                String relative = entry.getName().substring(slash + 1);
                if (!(relative.startsWith("bin/") || relative.startsWith("boot/")
                        || relative.startsWith("lib/") || relative.startsWith("conf/"))) continue;
                Path installed = home.resolve(relative).normalize();
                if (!expectedFiles.add(installed))
                    throw new IllegalArgumentException("Duplicate Maven distribution entry: " + relative);
                if (!installed.startsWith(home) || !Files.isRegularFile(installed))
                    throw new IllegalArgumentException("Direct Maven distribution file missing: " + relative);
                try (var input = zip.getInputStream(entry)) {
                    if (!Hashing.sha256Hex(input.readAllBytes()).equals(Hashing.sha256HexOfFile(installed)))
                        throw new IllegalArgumentException("Direct Maven distribution bytes differ: " + relative);
                }
                launcher |= installed.equals(executable);
                core |= relative.matches("lib/maven-core-[^/]+\\.jar");
            }
            var actualFiles = new java.util.HashSet<Path>();
            for (String directory : java.util.List.of("bin", "boot", "lib", "conf")) {
                Path root = home.resolve(directory);
                if (Files.isDirectory(root)) try (var stream = Files.walk(root)) {
                    stream.filter(Files::isRegularFile).forEach(actualFiles::add);
                }
            }
            if (!actualFiles.equals(expectedFiles))
                throw new IllegalArgumentException("Direct Maven distribution has unbound installed files");
        } catch (IOException failure) {
            throw new IllegalArgumentException("Cannot verify direct Maven distribution", failure);
        }
        if (!launcher || !core) throw new IllegalArgumentException("Incomplete direct Maven distribution");
    }

    private static Path verify(Path input, String expected) {
        if (input == null) throw new IllegalArgumentException("Pinned Maven file is required");
        Path path = input.toAbsolutePath().normalize();
        IntakeText.requireSha256(expected, "Pinned Maven file hash");
        try {
            if (!Files.isRegularFile(path) || !Hashing.sha256HexOfFile(path).equals(expected))
                throw new IllegalArgumentException("Pinned Maven file hash mismatch: " + path);
        } catch (IOException failure) {
            throw new IllegalArgumentException("Cannot verify pinned Maven file: " + path, failure);
        }
        return path;
    }
}
