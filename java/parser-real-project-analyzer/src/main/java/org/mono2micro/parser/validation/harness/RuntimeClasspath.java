package org.mono2micro.parser.validation.harness;

import java.io.File;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

/** Resolves the current thin executable and its manifest-bound runtime JARs for child processes. */
final class RuntimeClasspath {
    private RuntimeClasspath() { }

    static String current() throws Exception {
        return String.join(File.pathSeparator, entries().stream().map(Path::toString).toList());
    }

    static String productionCurrent() throws Exception {
        return String.join(File.pathSeparator,
                productionEntries().stream().map(Path::toString).toList());
    }

    /** Main analyzer classes plus its packaged runtime dependencies, excluding test harnesses. */
    static List<Path> productionEntries() throws Exception {
        Path executable = executable();
        if (!Files.isDirectory(executable)) return entries();
        List<Path> result = new ArrayList<>();
        result.add(executable);
        Path target = executable.getParent();
        Path library = target == null ? null : target.resolve("lib");
        if (library != null && Files.isDirectory(library)) {
            try (var files = Files.list(library)) {
                result.addAll(files.filter(Files::isRegularFile)
                        .filter(value -> value.getFileName().toString().endsWith(".jar"))
                        .map(value -> value.toAbsolutePath().normalize()).sorted().toList());
            }
        }
        if (result.size() == 1)
            throw new IllegalStateException("Packaged analyzer runtime dependencies are absent");
        return List.copyOf(result);
    }

    static Path executable() throws Exception {
        URI location = RealProjectAnalyzer.class.getProtectionDomain().getCodeSource().getLocation().toURI();
        return Path.of(location).toAbsolutePath().normalize();
    }

    static List<Path> entries() throws Exception {
        LinkedHashSet<Path> entries = new LinkedHashSet<>();
        String configured = System.getProperty("java.class.path", "");
        for (String value : configured.split(java.util.regex.Pattern.quote(File.pathSeparator))) {
            if (!value.isBlank()) entries.add(Path.of(value).toAbsolutePath().normalize());
        }
        Path executable = executable();
        entries.add(executable);
        if (Files.isRegularFile(executable) && executable.getFileName().toString().endsWith(".jar")) {
            try (JarFile jar = new JarFile(executable.toFile())) {
                Manifest manifest = jar.getManifest();
                String classPath = manifest == null ? null
                        : manifest.getMainAttributes().getValue(Attributes.Name.CLASS_PATH);
                if (classPath != null) {
                    URI base = executable.getParent().toUri();
                    for (String value : classPath.trim().split("\\s+")) {
                        if (!value.isBlank()) entries.add(Path.of(base.resolve(value)).toAbsolutePath().normalize());
                    }
                }
            }
        }
        List<Path> existing = new ArrayList<>();
        for (Path entry : entries) {
            if (Files.exists(entry)) existing.add(entry);
        }
        if (existing.isEmpty()) throw new IllegalStateException("Analyzer runtime classpath is empty");
        return List.copyOf(existing);
    }
}
