package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.frontend.CapabilityClaim;
import org.mono2micro.parser.frontend.CapabilityStatus;
import org.mono2micro.parser.frontend.FrontendCapability;
import org.mono2micro.parser.frontend.FrontendDescriptor;
import org.mono2micro.parser.frontend.ParseStatus;
import org.mono2micro.parser.frontend.ParsedUnit;
import org.mono2micro.parser.frontend.fixture.FixtureDefinition;
import org.mono2micro.parser.frontend.fixture.FixtureFrontendProvider;
import org.mono2micro.parser.frontend.tck.FrontendContractAssertions;
import org.mono2micro.parser.frontend.tck.FrontendTckMatrixAssertions;

class FrontendDescriptorCapabilityTest {
    @Test void fixtureDescriptorIsCompleteChecksumBoundAndDerivesImplementationConfiguration() {
        FrontendDescriptor descriptor = descriptor();

        FrontendContractAssertions.assertDescriptorValid(descriptor);
        FrontendTckMatrixAssertions.assertAllCapabilities(descriptor);
        assertThat(descriptor.capabilityClaims()).hasSize(FrontendCapability.values().length);
        assertThat(descriptor.artifacts()).allMatch(artifact -> artifact.sha256().matches("[0-9a-f]{64}"));
        assertThat(descriptor.implementationConfiguration().frontendArtifacts())
                .containsExactlyElementsOf(descriptor.artifacts().stream()
                        .map(org.mono2micro.parser.frontend.FrontendArtifact::configurationValue).toList());
    }

    @Test void omittedCapabilityIsRejectedInsteadOfDefaultingToUnsupported() {
        FrontendDescriptor descriptor = descriptor();
        EnumMap<FrontendCapability, CapabilityClaim> incomplete = new EnumMap<>(descriptor.capabilityClaims());
        incomplete.remove(FrontendCapability.TYPE_HIERARCHY);

        assertThatThrownBy(() -> new FrontendDescriptor(descriptor.providerId(), descriptor.frontendVersion(),
                descriptor.loaderId(), descriptor.supportedJavaVersions(), descriptor.artifacts(),
                descriptor.semanticOptions(), descriptor.operationalOptions(), incomplete))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("explicit claim");
    }

    @Test void unsupportedAndUnobservableRemainDifferentEvidenceBearingClaims() {
        FrontendDescriptor original = descriptor();
        EnumMap<FrontendCapability, CapabilityClaim> changed = new EnumMap<>(original.capabilityClaims());
        FrontendCapability capability = FrontendCapability.TYPE_HIERARCHY;
        CapabilityClaim unsupported = changed.get(capability);
        CapabilityClaim unobservable = new CapabilityClaim(capability, CapabilityStatus.UNOBSERVABLE,
                "Candidate denominator cannot be established", "probe:type-hierarchy-unobservable",
                unsupported.configurationBinding());
        changed.put(capability, unobservable);
        FrontendDescriptor variant = new FrontendDescriptor(original.providerId(), original.frontendVersion(),
                original.loaderId(), original.supportedJavaVersions(), original.artifacts(),
                original.semanticOptions(), original.operationalOptions(), changed);

        assertThat(original.capabilities().claim(capability).status()).isEqualTo(CapabilityStatus.UNSUPPORTED);
        assertThat(variant.capabilities().claim(capability).status()).isEqualTo(CapabilityStatus.UNOBSERVABLE);
        assertThat(variant.descriptorHash()).isNotEqualTo(original.descriptorHash());
        assertThat(variant.configurationBinding()).isEqualTo(original.configurationBinding());
    }

    private FrontendDescriptor descriptor() {
        var unit = new ParsedUnit("file:test", ParseStatus.PARSED_FULL, List.of(), List.of(), List.of(),
                Map.of("declaration", 0L, "invocation", 0L, "annotation", 0L, "comment", 0L));
        return new FixtureFrontendProvider(new FixtureDefinition(unit, Map.of())).descriptor();
    }
}
