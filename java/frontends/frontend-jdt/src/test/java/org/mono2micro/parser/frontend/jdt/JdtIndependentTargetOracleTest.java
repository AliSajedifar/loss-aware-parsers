package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.contract.resolution.SymbolReference;

/** Source-authored expected facts, independent of broad MISMATCH-permitting engineering comparisons. */
class JdtIndependentTargetOracleTest {
    @Test void tinyNativeTargetsOwnersAndUnresolvedFactsHaveAnIndependentOracle() {
        String text = "package neutral; class Alpha { static void hit() {} } "
                + "class Beta { static void hit() {} } "
                + "class Caller { void run() { Alpha.hit(); Beta.hit(); missing(); } }";
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:expected-facts", ".", List.of("src/main/java"), List.of());
        var source = JdtTestSupport.source(build, "file:expected-facts", text);
        try (var session = provider.open(JdtTestSupport.context(provider, List.of(build), List.of(source),
                Set.of(), "DECLARED_TARGETS", List.of()))) {
            var observed = JdtTestSupport.parse(session, source);
            var calls = observed.unit().invocations();
            assertThat(calls).hasSize(3);
            long owner = observed.unit().declarations().stream().filter(d -> d.simpleName().equals("run"))
                    .findFirst().orElseThrow().token();
            var alpha = calls.stream().filter(c -> c.span().startUtf8Byte() == text.indexOf("Alpha.hit()"))
                    .findFirst().orElseThrow();
            var beta = calls.stream().filter(c -> c.span().startUtf8Byte() == text.indexOf("Beta.hit()"))
                    .findFirst().orElseThrow();
            assertThat(calls).allSatisfy(c -> assertThat(c.callerToken()).isEqualTo(owner));
            var alphaResolution = observed.resolutions().get(alpha.token());
            var betaResolution = observed.resolutions().get(beta.token());
            expectedTarget(alphaResolution, "neutral.Alpha.hit()");
            expectedTarget(betaResolution, "neutral.Beta.hit()");
            assertThat(alphaResolution.target()).isNotEqualTo(betaResolution.target());
            assertThatThrownBy(() -> expectedTarget(betaResolution, "neutral.Alpha.hit()"))
                    .isInstanceOf(AssertionError.class).hasMessageContaining("neutral.Alpha.hit()");
            var missing = calls.stream().filter(c -> c.lexicalName().equals("missing"))
                    .findFirst().orElseThrow();
            var unresolved = observed.resolutions().get(missing.token());
            assertThat(unresolved.status()).isEqualTo(ResolutionStatus.UNRESOLVED);
            assertThat(unresolved.target()).isNull();
            assertThat(unresolved.causeCode()).isNotBlank();
        }
    }
    private static void expectedTarget(ResolutionResult<SymbolReference> actual, String descriptor) {
        assertThat(actual.status()).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL);
        assertThat(actual.descriptor()).isEqualTo(descriptor);
        assertThat(actual.target()).isInstanceOfSatisfying(SymbolReference.External.class,
                target -> assertThat(target.descriptor()).isEqualTo(descriptor));
    }
}
