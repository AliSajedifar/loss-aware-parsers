package org.mono2micro.parser.frontend.tck;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.mono2micro.parser.frontend.FrontendCapability;
import org.mono2micro.parser.frontend.FrontendDescriptor;
import org.mono2micro.parser.frontend.FrontendRunContext;
import org.mono2micro.parser.frontend.ParsedUnit;
import org.mono2micro.parser.frontend.ParserFrontend;
import org.mono2micro.parser.frontend.ParserFrontendProvider;
import org.mono2micro.parser.source.SourceDocument;
import org.mono2micro.parser.source.SourceSpan;

public final class FrontendContractAssertions {
    private FrontendContractAssertions() { }

    public static void assertToolNeutralPublicApi(Class<? extends ParserFrontend> providerType,
                                                   Set<String> forbiddenPackagePrefixes) {
        assertToolNeutralType(providerType, forbiddenPackagePrefixes);
    }

    public static void assertToolNeutralProviderApi(Class<? extends ParserFrontendProvider> providerType,
                                                    Set<String> forbiddenPackagePrefixes) {
        assertToolNeutralType(providerType, forbiddenPackagePrefixes);
    }

    public static void assertDescriptorValid(FrontendDescriptor descriptor) {
        if (descriptor == null) throw new AssertionError("Provider descriptor is null");
        if (!descriptor.descriptorHash().matches("[0-9a-f]{64}"))
            throw new AssertionError("Descriptor hash is not a lowercase SHA-256 value");
        if (!descriptor.configurationBinding().matches("[0-9a-f]{64}"))
            throw new AssertionError("Descriptor configuration binding is invalid");
        if (!descriptor.implementationConfiguration().frontendId().equals(descriptor.providerId())
                || !descriptor.implementationConfiguration().frontendVersion().equals(descriptor.frontendVersion())
                || !descriptor.implementationConfiguration().projectLoaderId().equals(descriptor.loaderId()))
            throw new AssertionError("ImplementationConfiguration was not derived faithfully from descriptor");
        assertCapabilityCompleteness(descriptor);
    }

    public static void assertCapabilityCompleteness(FrontendDescriptor descriptor) {
        if (!descriptor.capabilityClaims().keySet().equals(Set.of(FrontendCapability.values())))
            throw new AssertionError("Descriptor must explicitly claim every FrontendCapability");
        descriptor.capabilityClaims().forEach((capability, claim) -> {
            if (claim.capability() != capability)
                throw new AssertionError("Capability claim key mismatch: " + capability);
            if (!claim.configurationBinding().equals(descriptor.configurationBinding()))
                throw new AssertionError("Capability claim configuration mismatch: " + capability);
            if (claim.reason().isBlank() || claim.evidenceReference().isBlank())
                throw new AssertionError("Capability reason/evidence is missing: " + capability);
        });
    }

    /** Opens once, verifies session/descriptor congruence, and proves the closed session is unusable. */
    public static void assertLifecycle(ParserFrontendProvider provider, FrontendRunContext context) {
        assertDescriptorValid(provider.descriptor());
        var session = provider.open(context);
        if (!provider.descriptor().equals(session.descriptor()))
            throw new AssertionError("Session descriptor differs from provider descriptor");
        session.close();
        try {
            session.withParsedUnit(context.sourceInputs().getFirst(), (unit, resolver) -> null);
            throw new AssertionError("Closed frontend session accepted another parse request");
        } catch (IllegalStateException expected) {
            // Required lifecycle rejection.
        }
    }

    /** Callback tokens must be unique where owned and every callback-local reference must close. */
    public static void assertCallbackTokenIsolation(ParsedUnit unit) {
        Set<Long> declarationTokens = new HashSet<>();
        unit.declarations().forEach(value -> {
            if (!declarationTokens.add(value.token()))
                throw new AssertionError("Duplicate declaration callback token: " + value.token());
        });
        unit.declarations().forEach(value -> requireToken(value.ownerToken(), declarationTokens, "declaration owner"));
        Set<Long> invocationTokens = new HashSet<>();
        unit.invocations().forEach(value -> {
            if (!invocationTokens.add(value.token()))
                throw new AssertionError("Duplicate invocation callback token: " + value.token());
            requireToken(value.callerToken(), declarationTokens, "invocation caller");
        });
        unit.annotations().forEach(value -> requireToken(value.targetToken(), declarationTokens,
                "annotation target"));
        unit.lexicalFacts().forEach(value -> requireToken(value.targetToken(), declarationTokens,
                "lexical target"));
        unit.comments().forEach(value -> {
            requireToken(value.containmentOwnerToken(), declarationTokens, "comment containment owner");
            requireToken(value.docTargetToken(), declarationTokens, "comment doc target");
            value.adjacencyTargetTokens().forEach(token -> requireToken(token, declarationTokens,
                    "comment adjacency target"));
        });
    }

    /** Every reported coordinate must exactly round-trip through the supplied source bytes. */
    public static void assertSourceCoordinates(SourceDocument source, ParsedUnit unit) {
        if (!source.fileId().equals(unit.sourceId()))
            throw new AssertionError("Parsed unit source does not match supplied source");
        unit.declarations().forEach(value -> {
            if (value.span() != null) assertSpan(source, value.span());
            if (value.bodySpan() != null) assertSpan(source, value.bodySpan());
        });
        unit.invocations().forEach(value -> {
            assertSpan(source, value.span());
            if (value.receiverSpan() != null) assertSpan(source, value.receiverSpan());
        });
        unit.annotations().forEach(value -> assertSpan(source, value.span()));
        unit.comments().forEach(value -> assertSpan(source, value.span()));
        unit.lexicalFacts().forEach(value -> assertSpan(source, value.span()));
    }

    private static void assertToolNeutralType(Class<?> providerType, Set<String> forbiddenPackagePrefixes) {
        for (Method method : providerType.getMethods()) {
            assertAllowed(method.getReturnType(), method.toString(), forbiddenPackagePrefixes);
            for (Class<?> parameter : method.getParameterTypes())
                assertAllowed(parameter, method.toString(), forbiddenPackagePrefixes);
        }
    }

    private static void assertSpan(SourceDocument source, SourceSpan span) {
        if (!source.fileId().equals(span.fileId())) throw new AssertionError("Span belongs to another source");
        try {
            int start = source.coordinates().utf16OffsetFromUtf8(Math.toIntExact(span.startUtf8Byte()));
            int end = source.coordinates().utf16OffsetFromUtf8(Math.toIntExact(span.endUtf8Byte()));
            SourceSpan expected = source.coordinates().spanFromUtf16(source.fileId(), start, end);
            if (!expected.equals(span)) throw new AssertionError("Source coordinate does not round-trip: " + span);
            source.slice(span);
        } catch (RuntimeException exception) {
            throw new AssertionError("Invalid source coordinate: " + span, exception);
        }
    }

    private static void requireToken(Long token, Set<Long> declarations, String role) {
        if (token != null && !declarations.contains(token))
            throw new AssertionError(role + " does not resolve inside the callback: " + token);
    }

    private static void assertAllowed(Class<?> type, String method, Set<String> prefixes) {
        for (String prefix : prefixes) {
            if (type.getName().startsWith(prefix))
                throw new AssertionError("Vendor type escaped public API: " + method);
        }
    }
}
