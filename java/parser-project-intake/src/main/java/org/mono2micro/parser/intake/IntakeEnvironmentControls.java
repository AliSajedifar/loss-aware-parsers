package org.mono2micro.parser.intake;

import java.nio.file.Files;
import java.nio.file.Path;

/** Operational controls for build-model discovery only; no application or compiler execution is authorized. */
public record IntakeEnvironmentControls(
        Path javaHome,
        Path isolatedMavenRepository,
        Path isolatedMavenUserHome,
        String locale,
        String timezone,
        String filesystemEncoding,
        long timeoutMillis,
        boolean offline,
        PinnedMavenExecution directMaven) {

    public IntakeEnvironmentControls(Path javaHome, Path isolatedMavenRepository,
            Path isolatedMavenUserHome, String locale, String timezone,
            String filesystemEncoding, long timeoutMillis, boolean offline) {
        this(javaHome, isolatedMavenRepository, isolatedMavenUserHome, locale, timezone,
                filesystemEncoding, timeoutMillis, offline, null);
    }

    public IntakeEnvironmentControls {
        javaHome = requireDirectory(javaHome, "javaHome");
        Path java = javaHome.resolve("bin").resolve(IntakePaths.isWindows() ? "java.exe" : "java");
        if (!Files.isRegularFile(java)) throw new IllegalArgumentException("javaHome has no Java executable: " + javaHome);
        isolatedMavenRepository = absolute(isolatedMavenRepository, "isolatedMavenRepository");
        isolatedMavenUserHome = absolute(isolatedMavenUserHome, "isolatedMavenUserHome");
        locale = IntakeText.requireText(locale, "locale");
        timezone = IntakeText.requireText(timezone, "timezone");
        filesystemEncoding = IntakeText.requireText(filesystemEncoding, "filesystemEncoding");
        if (timeoutMillis < 1) throw new IllegalArgumentException("timeoutMillis must be positive");
    }

    private static Path requireDirectory(Path value, String label) {
        Path path = absolute(value, label);
        if (!Files.isDirectory(path)) throw new IllegalArgumentException(label + " is not a directory: " + path);
        return path;
    }

    private static Path absolute(Path value, String label) {
        if (value == null) throw new IllegalArgumentException(label + " is required");
        return value.toAbsolutePath().normalize();
    }
}
