package org.jsparser;

import java.nio.file.*;
import java.util.*;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Local test setup only; fixture identities and assertions stay unchanged. */
final class TestSupport {
    private static final Map<String, Path> REQUESTS = new HashMap<>();
    static Path root() {
        Path root = Path.of("").toAbsolutePath().normalize();
        try {
            for (String directory : List.of("jobs", "output", "target/test-output", "target/test-output/catalog-closeout/dev", "target/test-output/context-setup", "target/test-output/context-setup/development-setup", "target/test-output/durable-delivery/controls", "target/test-output/finalization-join-closeout", "target/test-output/policy-id-efficiency/development", "target/test-output/priority-fix", "target/test-output/r10", "target/test-output/r11", "target/test-output/r12", "target/test-output/r13", "target/test-output/r14-index-memory", "target/test-output/r14-recovery-20260921/control", "target/test-output/r14-validation-scaling", "target/test-output/r4", "target/test-output/r5", "target/test-output/r6/development", "target/test-output/r7/development", "target/test-output/r8/development", "target/test-output/two-batch")) Files.createDirectories(root.resolve(directory));
        } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        return root;
    }
    static Path node() {
        String configured = System.getProperty("jsparser.node");
        if (configured == null || configured.isBlank())
            throw new IllegalArgumentException("Select Node 24.21.0 with -Djsparser.node=<absolute node.exe path>");
        return Path.of(configured).toAbsolutePath().normalize();
    }
    static synchronized Path request(String name, String fixture) throws Exception {
        Path existing = REQUESTS.get(name);
        if (existing != null) return existing;
        Path root = root();
        ObjectNode request = (ObjectNode) Json.read(root.resolve("src/test/resources/requests").resolve(name), 1048576);
        request.put("input_root", root.resolve("src/test/resources").resolve(fixture).toRealPath().toString());
        Path directory = Files.createTempDirectory(root.resolve("target/test-output"), "fixture-request-");
        Path path = directory.resolve("request.json");
        Json.writeNew(path, request);
        REQUESTS.put(name, path);
        return path;
    }
}
