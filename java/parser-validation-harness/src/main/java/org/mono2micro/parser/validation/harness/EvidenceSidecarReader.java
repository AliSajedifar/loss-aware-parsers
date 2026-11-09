package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Schema-validating reader that also replays the sidecar's constructor-level integrity hash. */
public final class EvidenceSidecarReader {
    private final ObjectMapper mapper = EvidenceSidecarWriter.mapper();
    private final EvidenceSidecarSchema schema = new EvidenceSidecarSchema();

    public EvidenceSidecar readValidated(Path path) throws IOException {
        var tree = mapper.readTree(Files.readAllBytes(path.toAbsolutePath().normalize()));
        schema.validate(tree);
        try {
            return mapper.treeToValue(tree, EvidenceSidecar.class);
        } catch (com.fasterxml.jackson.databind.JsonMappingException mapping) {
            Throwable cause = mapping.getCause();
            if (cause instanceof IllegalArgumentException invalid) throw invalid;
            throw mapping;
        }
    }
}
