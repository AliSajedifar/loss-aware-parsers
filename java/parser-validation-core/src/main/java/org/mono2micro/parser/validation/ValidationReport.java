package org.mono2micro.parser.validation;

import java.util.List;

public record ValidationReport(List<String> errors) {
    public ValidationReport { errors = errors.stream().distinct().sorted().toList(); }
    public boolean valid() { return errors.isEmpty(); }
    public void throwIfInvalid() {
        if (!valid()) throw new BundleValidationException(String.join("; ", errors));
    }
}
