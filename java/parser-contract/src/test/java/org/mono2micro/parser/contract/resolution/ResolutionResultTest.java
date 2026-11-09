package org.mono2micro.parser.contract.resolution;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.List;
import org.junit.jupiter.api.Test;

class ResolutionResultTest {
    @Test
    void resolvedStatusRequiresOneTarget() {
        assertThatThrownBy(() -> new ResolutionResult<String>(true, true,
                ResolutionStatus.RESOLVED_LOCAL, null, List.of(), "x", null, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void failedStatusRequiresDiagnostic() {
        assertThatThrownBy(() -> new ResolutionResult<String>(true, true,
                ResolutionStatus.FAILED, null, List.of(), "x", "TOOL_FAILURE", List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
