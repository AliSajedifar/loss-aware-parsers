package org.mono2micro.parser.validation;

import java.util.HashMap;
import java.util.Map;

/** Method-local validation state; no source material survives a completed validator call. */
final class ValidationContext {
    private final Map<String, SourceFileValidation> sources = new HashMap<>();

    void put(String fileId, SourceFileValidation source) {
        sources.put(fileId, source);
    }

    SourceFileValidation source(String fileId) {
        SourceFileValidation source = sources.get(fileId);
        if (source == null) throw new IllegalArgumentException("Source validation is unavailable: " + fileId);
        return source;
    }
}
