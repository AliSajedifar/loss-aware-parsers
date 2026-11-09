package org.jsparser;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.*;

/** Data-only preparation of the existing project request format; no target code runs. */
public final class ProjectPrepare {
    private ProjectPrepare() {}
    public static void main(String[] args)throws Exception {
        if(args.length!=3)throw new IllegalArgumentException("ProjectPrepare <configuration.json> <source-root> <new-request.json>");
        Path output=Path.of(args[2]).toAbsolutePath().normalize();
        if(Files.exists(output))throw new FileAlreadyExistsException(output.toString());
        var inventory=ProjectInventory.prepare((ObjectNode)Json.read(Path.of(args[0]),ResourceLimits.manifest()),Path.of(args[1]));
        // Keep derived metadata out of the source collection it describes.
        Path root=Path.of(inventory.policy.path("input_root").asText());
        for(var selected:inventory.policy.path("roots"))
            if(output.getParent().toRealPath().resolve(output.getFileName()).startsWith(root.resolve(selected.asText()).normalize()))
                throw new IllegalArgumentException("REQUEST_MUST_BE_OUTSIDE_SELECTED_SOURCE_ROOTS");
        Json.writeNew(output,inventory.policy);
        System.out.println("PROJECT_REQUEST_PREPARED "+inventory.inventory.size()+" files "+inventory.policy.path("content_manifest_sha256").asText());
    }
}
