package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.frontend.ParserFrontendProvider;
import org.mono2micro.parser.frontend.CapabilityStatus;
import org.mono2micro.parser.frontend.FrontendCapability;
import org.mono2micro.parser.frontend.ResolutionQuery;
import org.mono2micro.parser.frontend.SemanticResolver;
import org.mono2micro.parser.frontend.tck.FrontendContractAssertions;
import org.mono2micro.parser.frontend.tck.FrontendTckMatrixAssertions;

class JdtDescriptorLifecycleTest {
    @Test void descriptorIsCompleteChecksummedAndDiscoverable() {
        var provider = new JdtFrontendProvider();
        var descriptor = provider.descriptor();

        FrontendTckMatrixAssertions.assertAllCapabilities(descriptor);
        assertThat(descriptor.providerId()).isEqualTo("eclipse-jdt");
        assertThat(descriptor.frontendVersion()).isEqualTo("3.46.0");
        assertThat(descriptor.supportedJavaVersions()).containsExactly(
                8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21);
        assertThat(descriptor.artifacts()).hasSize(17)
                .allSatisfy(artifact -> assertThat(artifact.sha256()).matches("[0-9a-f]{64}"));
        assertThat(descriptor.artifacts().stream().map(value -> value.coordinate()).toList())
                .contains("org.mono2micro:parser-jdt-standalone:0.1.0-SNAPSHOT",
                        "org.eclipse.platform:org.eclipse.core.resources:3.24.0",
                        "org.eclipse.platform:org.eclipse.core.runtime:3.34.200",
                        "org.eclipse.platform:org.eclipse.osgi:3.24.200",
                        "org.osgi:org.osgi.service.prefs:1.1.2",
                        "org.osgi:osgi.annotation:8.0.1",
                        "class:" + JdtFrontendProvider.class.getName());
        assertThat(descriptor.artifacts().stream().map(value -> value.coordinate()).toList())
                .doesNotContain("org.eclipse.jdt:org.eclipse.jdt.core:3.46.0", "org.eclipse.jdt:ecj:3.46.0");
        assertThat(descriptor.semanticOptions()).containsEntry("system-library-check", "standalone-binary-core-v1");
        assertThat(ServiceLoader.load(ParserFrontendProvider.class).stream()
                .map(ServiceLoader.Provider::type)).contains(JdtFrontendProvider.class);
        FrontendContractAssertions.assertToolNeutralProviderApi(JdtFrontendProvider.class,
                Set.of("org.eclipse.jdt", "com.sun.tools.javac", "com.github.javaparser", "spoon", "org.openrewrite"));

        descriptor.capabilityClaims().forEach((capability, claim) -> {
            assertThat(claim.capability()).isEqualTo(capability);
            assertThat(claim.reason()).isNotBlank();
            assertThat(claim.evidenceReference()).startsWith("eclipse-jdt-public-api:");
            assertThat(claim.configurationBinding()).isEqualTo(descriptor.configurationBinding());
        });
        assertThat(descriptor.capabilityClaims().get(FrontendCapability.TYPE_HIERARCHY).status())
                .isEqualTo(CapabilityStatus.UNSUPPORTED).isNotEqualTo(CapabilityStatus.UNOBSERVABLE);
        assertThat(descriptor.capabilityClaims().get(FrontendCapability.DECLARED_TYPE_POSITIONS).status())
                .isEqualTo(CapabilityStatus.UNSUPPORTED).isNotEqualTo(CapabilityStatus.UNOBSERVABLE);
        assertThat(descriptor.capabilityClaims().get(FrontendCapability.DECLARED_TYPE_POSITIONS).reason())
                .isEqualTo("The active SPI and base/extension contracts expose no general "
                        + "declared-type position fact");
    }

    @Test void sessionOwnsCallbacksAndClosesDeterministically() {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:life", ".", List.of("src/main/java"), List.of());
        var source = JdtTestSupport.source(build, "file:life", "class Life { void run() { toString(); } }");
        var context = JdtTestSupport.context(provider, List.of(build), List.of(source), Set.of(),
                "DECLARED_TARGETS", List.of());

        FrontendContractAssertions.assertLifecycle(provider, context);
        var session = provider.open(context);
        var leaked = new AtomicReference<SemanticResolver>();
        var observation = session.withParsedUnit(source, (unit, resolver) -> {
            leaked.set(resolver);
            return unit;
        });
        FrontendContractAssertions.assertCallbackTokenIsolation(observation);
        FrontendContractAssertions.assertSourceCoordinates(source.source(), observation);
        FrontendContractAssertions.assertToolNeutralPublicApi(session.getClass(),
                Set.of("org.eclipse.jdt", "com.sun.tools.javac", "com.github.javaparser", "spoon", "org.openrewrite"));
        assertThat(session.getClass().getConstructors()).as("session construction is provider-owned").isEmpty();
        assertThatThrownBy(() -> leaked.get().resolve(new ResolutionQuery(1, "DECLARED_TARGET")))
                .isInstanceOf(IllegalStateException.class);

        session.close();
        assertThatThrownBy(() -> session.withParsedUnit(source, (unit, resolver) -> unit))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(session::close).isInstanceOf(IllegalStateException.class);
    }
}
