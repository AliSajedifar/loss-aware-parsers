package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class BoundedProcessRunnerTest {

    @Test void concurrentlyDrainsOutputWithoutPipeDeadlock() throws Exception {
        BoundedProcessRunner.Result result = BoundedProcessRunner.run(
                child("output", "262144"), Duration.ofSeconds(10), 300_000);
        assertThat(result.exitCode()).isZero();
        assertThat(result.output()).hasSize(262_144);
        assertThat(result.observedOutputBytes()).isEqualTo(262_144L);
        assertThat(result.outputUtf8()).containsOnlyOnce("bounded-child-output");
    }

    @Test void outputLimitTerminatesChildAndRetainsOnlyTheCap() {
        assertThatThrownBy(() -> BoundedProcessRunner.run(
                child("output", "1048576"), Duration.ofSeconds(10), 4096))
                .isInstanceOfSatisfying(BoundedProcessRunner.ProcessFailure.class, failure -> {
                    assertThat(failure.reason())
                            .isEqualTo(BoundedProcessRunner.FailureReason.OUTPUT_LIMIT);
                    assertThat(failure.capturedOutput()).hasSize(4096);
                });
    }

    @Test void timeoutTerminatesChildWithinFiniteGrace() {
        long started = System.nanoTime();
        assertThatThrownBy(() -> BoundedProcessRunner.run(
                child("sleep", "60000"), Duration.ofMillis(200), 4096))
                .isInstanceOfSatisfying(BoundedProcessRunner.ProcessFailure.class, failure ->
                        assertThat(failure.reason())
                                .isEqualTo(BoundedProcessRunner.FailureReason.TIMEOUT));
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(8));
    }

    @Test void timeoutWaitsForCapturedDescendantsToExit() throws Exception {
        BoundedProcessRunner.ProcessFailure failure;
        try {
            BoundedProcessRunner.run(child("spawn", "60000"),
                    Duration.ofSeconds(1), 4096);
            throw new AssertionError("Expected child tree timeout");
        } catch (BoundedProcessRunner.ProcessFailure expected) {
            failure = expected;
        }
        assertThat(failure.reason()).isEqualTo(BoundedProcessRunner.FailureReason.TIMEOUT);
        long descendantPid = Long.parseLong(failure.capturedOutputUtf8().trim());
        assertThat(ProcessHandle.of(descendantPid).filter(ProcessHandle::isAlive)).isEmpty();
    }

    @Test void interruptTerminatesChildAndRestoresInterruptStatus() throws Exception {
        AtomicReference<BoundedProcessRunner.ProcessFailure> observed = new AtomicReference<>();
        AtomicBoolean interruptRestored = new AtomicBoolean();
        Thread caller = Thread.ofPlatform().name("bounded-process-interrupt-test").start(() -> {
            try {
                BoundedProcessRunner.run(child("sleep", "60000"),
                        Duration.ofSeconds(30), 4096);
            } catch (BoundedProcessRunner.ProcessFailure failure) {
                observed.set(failure);
                interruptRestored.set(Thread.currentThread().isInterrupted());
            } catch (Exception unexpected) {
                throw new AssertionError(unexpected);
            }
        });
        Thread.sleep(300L);
        caller.interrupt();
        caller.join(Duration.ofSeconds(8));
        assertThat(caller.isAlive()).isFalse();
        assertThat(observed.get()).isNotNull();
        assertThat(observed.get().reason())
                .isEqualTo(BoundedProcessRunner.FailureReason.INTERRUPTED);
        assertThat(interruptRestored.get()).isTrue();
    }

    private static List<String> child(String mode, String value) {
        Path java = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name", "").toLowerCase().contains("windows")
                        ? "java.exe" : "java");
        String classpath = System.getProperty("surefire.test.class.path",
                System.getProperty("java.class.path"));
        return List.of(java.toString(), "-cp", classpath,
                BoundedProcessRunnerTest.class.getName(), mode, value);
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("Child mode/value are required");
        if ("sleep".equals(args[0])) {
            Thread.sleep(Long.parseLong(args[1]));
            return;
        }
        if ("spawn".equals(args[0])) {
            Process descendant = new ProcessBuilder(child("sleep", args[1])).start();
            System.out.println(descendant.pid());
            System.out.flush();
            Thread.sleep(Long.parseLong(args[1]));
            return;
        }
        if (!"output".equals(args[0])) throw new IllegalArgumentException("Unknown child mode");
        int bytes = Integer.parseInt(args[1]);
        byte[] prefix = "bounded-child-output".getBytes(StandardCharsets.UTF_8);
        System.out.write(prefix);
        byte[] chunk = new byte[8192];
        java.util.Arrays.fill(chunk, (byte) 'x');
        int remaining = bytes - prefix.length;
        while (remaining > 0) {
            int count = Math.min(remaining, chunk.length);
            System.out.write(chunk, 0, count);
            remaining -= count;
        }
        System.out.flush();
    }
}
