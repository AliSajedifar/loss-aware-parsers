package org.mono2micro.parser.validation.harness;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Bounded child-JVM launcher shared by final semantic campaign routes. */
final class FreshJvmProcess {
    private FreshJvmProcess() { }

    static long run(List<String> command, Path stdout, Path stderr, long timeoutMillis)
            throws Exception {
        if (command == null || command.isEmpty() || timeoutMillis < 1)
            throw new IllegalArgumentException("Fresh JVM launch controls are incomplete");
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectOutput(stdout.toFile());
        builder.redirectError(stderr.toFile());
        Process process = builder.start();
        long pid = process.pid();
        boolean completed = process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS);
        if (!completed) {
            process.destroy();
            if (!process.waitFor(Duration.ofSeconds(5).toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                if (!process.waitFor(Duration.ofSeconds(5).toMillis(), TimeUnit.MILLISECONDS))
                    throw new IllegalStateException(
                            "Final campaign child JVM could not be terminated: " + pid);
            }
            throw new IllegalStateException("Final campaign child JVM timed out: " + pid);
        }
        if (process.exitValue() != 0)
            throw new IllegalStateException("Final campaign child JVM failed with exit "
                    + process.exitValue() + ": " + pid);
        return pid;
    }
}
