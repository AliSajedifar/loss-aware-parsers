package org.mono2micro.parser.frontend.fixture;

import java.io.IOException;
import java.io.InputStream;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.frontend.CapabilityClaim;
import org.mono2micro.parser.frontend.CapabilityStatus;
import org.mono2micro.parser.frontend.FrontendArtifact;
import org.mono2micro.parser.frontend.FrontendCapability;
import org.mono2micro.parser.frontend.FrontendDescriptor;
import org.mono2micro.parser.frontend.FrontendRunContext;
import org.mono2micro.parser.frontend.ParserFrontendProvider;
import org.mono2micro.parser.frontend.ParserFrontendSession;

/** Run-scoped provider for the controlled reference fixture frontend. */
public final class FixtureFrontendProvider implements ParserFrontendProvider {
    private static final String PROVIDER_ID = "fixture";
    private static final String FRONTEND_VERSION = "2.0.0";
    private static final String LOADER_ID = "synthetic-fixture-loader";
    private static final FrontendDescriptor DESCRIPTOR = createDescriptor();

    private final Map<String, FixtureDefinition> definitions;

    public FixtureFrontendProvider(Collection<FixtureDefinition> definitions) {
        Objects.requireNonNull(definitions, "definitions");
        Map<String, FixtureDefinition> indexed = new LinkedHashMap<>();
        for (FixtureDefinition definition : definitions) {
            Objects.requireNonNull(definition, "fixture definition");
            definition = FixtureReferenceNormalizer.normalize(definition);
            String sourceId = definition.parsedUnit().sourceId();
            if (indexed.put(sourceId, definition) != null)
                throw new IllegalArgumentException("Duplicate fixture definition for " + sourceId);
        }
        if (indexed.isEmpty()) throw new IllegalArgumentException("At least one fixture definition is required");
        this.definitions = Map.copyOf(indexed);
    }

    public FixtureFrontendProvider(FixtureDefinition definition) {
        this(List.of(definition));
    }

    @Override public FrontendDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override public ParserFrontendSession open(FrontendRunContext context) {
        Objects.requireNonNull(context, "context");
        if (!context.analysisRequest().implementationConfiguration().equals(DESCRIPTOR.implementationConfiguration()))
            throw new IllegalArgumentException("Run implementation configuration does not match fixture descriptor");
        var sourceIds = context.sourceInputs().stream().map(input -> input.source().fileId())
                .collect(java.util.stream.Collectors.toSet());
        if (!sourceIds.equals(definitions.keySet()))
            throw new IllegalArgumentException("Run sources do not match fixture provider definitions");
        return new FixtureFrontend(definitions, DESCRIPTOR);
    }

    static FrontendDescriptor fixtureDescriptor() {
        return DESCRIPTOR;
    }

    private static FrontendDescriptor createDescriptor() {
        var artifacts = List.of(new FrontendArtifact(
                "class:org.mono2micro.parser.frontend.fixture.FixtureFrontend", fixtureClassHash()));
        var javaVersions = List.of(8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21);
        var semanticOptions = Map.<String, String>of();
        var operationalOptions = Map.of("threads", "1");
        String binding = FrontendDescriptor.configurationBinding(PROVIDER_ID, FRONTEND_VERSION, LOADER_ID,
                javaVersions, artifacts, semanticOptions, operationalOptions);
        EnumMap<FrontendCapability, CapabilityClaim> claims = new EnumMap<>(FrontendCapability.class);
        claim(claims, FrontendCapability.SOURCE_DECLARATIONS, CapabilityStatus.SUPPORTED,
                "Controlled declarations are supplied explicitly", binding);
        claim(claims, FrontendCapability.SOURCE_RANGES, CapabilityStatus.SUPPORTED,
                "Controlled byte and line coordinates are supplied explicitly", binding);
        claim(claims, FrontendCapability.EXECUTABLE_DECLARATIONS, CapabilityStatus.SUPPORTED,
                "Controlled executable declarations are supplied explicitly", binding);
        claim(claims, FrontendCapability.INVOCATION_OCCURRENCES, CapabilityStatus.SUPPORTED,
                "Controlled invocation occurrences are supplied explicitly", binding);
        claim(claims, FrontendCapability.DECLARED_TARGET_RESOLUTION, CapabilityStatus.SUPPORTED_WITH_RECOVERY,
                "Controlled resolution outcomes include partial and unresolved states", binding);
        claim(claims, FrontendCapability.TYPE_HIERARCHY, CapabilityStatus.UNSUPPORTED,
                "The fixture double has no type-hierarchy observation channel", binding);
        claim(claims, FrontendCapability.DECLARED_TYPE_POSITIONS, CapabilityStatus.UNSUPPORTED,
                "The fixture double currently supplies declared type syntax but no general position stream", binding);
        claim(claims, FrontendCapability.ANNOTATIONS, CapabilityStatus.SUPPORTED_WITH_RECOVERY,
                "Controlled annotation values support semantic and syntactic modes", binding);
        claim(claims, FrontendCapability.COMMENTS_AND_JAVADOC, CapabilityStatus.SUPPORTED,
                "Controlled comment observations are supplied explicitly", binding);
        claim(claims, FrontendCapability.GENERATED_OR_IMPLICIT_PROVENANCE, CapabilityStatus.UNSUPPORTED,
                "The fixture double models only the frozen constructor policy", binding);
        claim(claims, FrontendCapability.PARSE_DIAGNOSTICS, CapabilityStatus.SUPPORTED,
                "Controlled parse diagnostics are supplied explicitly", binding);
        claim(claims, FrontendCapability.RESOLUTION_EVIDENCE, CapabilityStatus.SUPPORTED,
                "Controlled normalized resolution evidence is supplied explicitly", binding);
        claim(claims, FrontendCapability.NATIVE_CANDIDATE_DENOMINATORS, CapabilityStatus.SUPPORTED,
                "Controlled candidate counts are supplied for every required family", binding);
        return new FrontendDescriptor(PROVIDER_ID, FRONTEND_VERSION, LOADER_ID, javaVersions, artifacts,
                semanticOptions, operationalOptions, claims);
    }

    private static void claim(EnumMap<FrontendCapability, CapabilityClaim> claims,
                              FrontendCapability capability, CapabilityStatus status, String reason,
                              String binding) {
        claims.put(capability, new CapabilityClaim(capability, status, reason,
                "fixture-tck:" + capability.name().toLowerCase(java.util.Locale.ROOT), binding));
    }

    private static String fixtureClassHash() {
        try (InputStream stream = FixtureFrontend.class.getResourceAsStream("FixtureFrontend.class")) {
            if (stream == null) throw new IllegalStateException("Unable to locate loaded FixtureFrontend class bytes");
            return Hashing.sha256Hex(stream.readAllBytes());
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to checksum loaded FixtureFrontend class bytes", exception);
        }
    }
}
