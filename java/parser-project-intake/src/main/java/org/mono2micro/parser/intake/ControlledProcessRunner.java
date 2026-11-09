package org.mono2micro.parser.intake;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

final class ControlledProcessRunner {
    ControlledProcessResult run(Path directory, List<String> command, Map<String, String> environment,
                                Duration timeout) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(directory.toFile());
        builder.redirectInput(ProcessBuilder.Redirect.PIPE);
        builder.environment().putAll(environment);
        Process process = builder.start();
        try { process.getOutputStream().close(); } catch (IOException ignored) { }
        CompletableFuture<byte[]> stdout = drain(process.getInputStream());
        CompletableFuture<byte[]> stderr = drain(process.getErrorStream());
        boolean complete;
        try {
            complete = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            OwnedProcessTermination.terminate(process);
            throw new IOException("Interrupted while waiting for controlled process", interrupted);
        }
        if (!complete) {
            OwnedProcessTermination.terminate(process);
            throw new IOException("Controlled process timed out after " + timeout.toMillis() + " ms: "
                    + command.getFirst() + "; stdout=" + diagnostic(stdout) + "; stderr=" + diagnostic(stderr));
        }
        return new ControlledProcessResult(process.exitValue(), join(stdout), join(stderr));
    }

    private String diagnostic(CompletableFuture<byte[]> output) {
        try {
            String value = new String(output.get(5, TimeUnit.SECONDS), java.nio.charset.StandardCharsets.UTF_8);
            return value.substring(Math.max(0, value.length() - 8192));
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            return "[capture interrupted]";
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException failure) {
            return "[capture unavailable: " + failure.getClass().getSimpleName() + "]";
        }
    }

    private CompletableFuture<byte[]> drain(java.io.InputStream input) {
        return CompletableFuture.supplyAsync(() -> {
            try (input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                input.transferTo(output);
                return output.toByteArray();
            } catch (IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        });
    }

    private byte[] join(CompletableFuture<byte[]> value) throws IOException {
        try { return value.join(); }
        catch (java.util.concurrent.CompletionException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof java.io.UncheckedIOException io) throw io.getCause();
            throw new IOException("Unable to capture controlled process output", cause);
        }
    }
}
