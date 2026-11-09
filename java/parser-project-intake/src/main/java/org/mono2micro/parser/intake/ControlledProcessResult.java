package org.mono2micro.parser.intake;

record ControlledProcessResult(int exitCode, byte[] standardOutput, byte[] standardError) {
    ControlledProcessResult {
        standardOutput = standardOutput.clone();
        standardError = standardError.clone();
    }

    String stdout() { return new String(standardOutput, java.nio.charset.StandardCharsets.UTF_8); }
    String stderr() { return new String(standardError, java.nio.charset.StandardCharsets.UTF_8); }
}
