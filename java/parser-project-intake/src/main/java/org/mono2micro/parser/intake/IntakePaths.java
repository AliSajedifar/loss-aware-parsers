package org.mono2micro.parser.intake;

import java.nio.file.Path;

final class IntakePaths {
    private IntakePaths() { }

    static String requireRelative(String value, String label) {
        value = IntakeText.requireText(value, label).replace('\\', '/');
        if (value.equals(".")) return value;
        Path path = Path.of(value).normalize();
        if (path.isAbsolute() || value.startsWith("/") || value.equals("..") || value.startsWith("../")
                || value.contains("/../") || path.toString().isBlank())
            throw new IllegalArgumentException(label + " must be a safe repository-relative path: " + value);
        return path.toString().replace('\\', '/');
    }

    static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
    }
}
