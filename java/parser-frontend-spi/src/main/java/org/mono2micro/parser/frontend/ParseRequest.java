package org.mono2micro.parser.frontend;

import java.util.Objects;
import org.mono2micro.parser.project.BuildUnit;
import org.mono2micro.parser.source.SourceDocument;

public record ParseRequest(BuildUnit buildUnit, SourceDocument source) {
    public ParseRequest {
        Objects.requireNonNull(buildUnit, "buildUnit");
        Objects.requireNonNull(source, "source");
    }
}
