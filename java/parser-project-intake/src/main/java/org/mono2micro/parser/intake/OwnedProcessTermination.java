package org.mono2micro.parser.intake;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.concurrent.TimeUnit;

/** Stops the descendants of a process started by this invocation, then its launcher. */
public final class OwnedProcessTermination {
    private OwnedProcessTermination() { }

    public static void terminate(Process process) throws IOException {
        // Capture handles before terminating the launcher, which would otherwise orphan children.
        var owned = new ArrayList<>(process.descendants().toList());
        Collections.reverse(owned);
        owned.add(process.toHandle());
        boolean interrupted = Thread.interrupted();
        try {
            for (ProcessHandle handle : owned) if (handle.isAlive()) handle.destroyForcibly();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            for (ProcessHandle handle : owned) {
                if (!handle.isAlive()) continue;
                try {
                    handle.onExit().get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                } catch (InterruptedException failure) {
                    interrupted = true;
                } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException failure) {
                    throw new IOException("Owned process did not terminate: " + handle.pid(), failure);
                }
            }
            var alive = owned.stream().filter(ProcessHandle::isAlive).map(ProcessHandle::pid).toList();
            if (!alive.isEmpty()) throw new IOException("Owned processes still alive: " + alive);
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
