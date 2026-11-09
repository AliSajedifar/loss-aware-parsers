package org.mono2micro.parser.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ControlledProcessRunnerTest {
    @TempDir Path temporary;

    @Test void timeoutTerminatesLauncherAndItsActualJavaChildAndRetainsDiagnostics() throws Exception {
        Path pid = temporary.resolve("child.pid");
        assertThatThrownBy(() -> new ControlledProcessRunner().run(temporary,
                command("parent", pid.toString()), Map.of(), Duration.ofSeconds(4)))
                .isInstanceOf(java.io.IOException.class).hasMessageContaining("timed out")
                .hasMessageContaining("owned-child-started");
        long child = Long.parseLong(Files.readString(pid));
        assertThat(ProcessHandle.of(child).map(ProcessHandle::isAlive).orElse(false)).isFalse();
    }

    @Test void normalCompletionPreservesExitAndOutput() throws Exception {
        var result = new ControlledProcessRunner().run(temporary, command("success", "unused"),
                Map.of(), Duration.ofSeconds(10));
        assertThat(result.exitCode()).isZero();
    }

    private static List<String> command(String mode, String file) {
        String executable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        return List.of(Path.of(System.getProperty("java.home"), "bin", executable).toString(),
                "-cp", System.getProperty("java.class.path"), Child.class.getName(), mode, file);
    }

    public static class Child {
        public static void main(String[] args) throws Exception {
            if (args[0].equals("success")) { System.out.println("success"); return; }
            if (args[0].equals("parent")) {
                Process child = new ProcessBuilder(command("child", args[1])).inheritIO().start();
                Files.writeString(Path.of(args[1]), Long.toString(child.pid()));
                System.out.println("owned-child-started");
            }
            Thread.sleep(60_000);
        }
    }
}
