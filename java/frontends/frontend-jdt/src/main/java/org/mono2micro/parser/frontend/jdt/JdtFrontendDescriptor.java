package org.mono2micro.parser.frontend.jdt;

import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.frontend.CapabilityClaim;
import org.mono2micro.parser.frontend.CapabilityStatus;
import org.mono2micro.parser.frontend.FrontendArtifact;
import org.mono2micro.parser.frontend.FrontendCapability;
import org.mono2micro.parser.frontend.FrontendDescriptor;

final class JdtFrontendDescriptor {
    static final String PROVIDER_ID = "eclipse-jdt";
    static final String VERSION = "3.46.0";
    static final String LOADER_ID = "jdt-dom-standalone";
    private static final List<ArtifactResource> JDT_RUNTIME_CLOSURE = List.of(
            artifact("org.mono2micro:parser-jdt-standalone:0.1.0-SNAPSHOT",
                    "org/eclipse/jdt/core/JavaCore.class"),
            artifact("org.eclipse.platform:org.eclipse.core.resources:3.24.0",
                    "org/eclipse/core/resources/ResourcesPlugin.class"),
            artifact("org.eclipse.platform:org.eclipse.core.expressions:3.9.600",
                    "org/eclipse/core/expressions/Expression.class"),
            artifact("org.eclipse.platform:org.eclipse.core.filesystem:1.11.400",
                    "org/eclipse/core/filesystem/EFS.class"),
            artifact("org.eclipse.platform:org.eclipse.core.runtime:3.34.200",
                    "org/eclipse/core/runtime/Platform.class"),
            artifact("org.eclipse.platform:org.eclipse.osgi:3.24.200",
                    "org/eclipse/core/runtime/adaptor/EclipseStarter.class"),
            artifact("org.eclipse.platform:org.eclipse.equinox.common:3.20.300",
                    "org/eclipse/core/runtime/IProgressMonitor.class"),
            artifact("org.eclipse.platform:org.eclipse.core.jobs:3.15.700",
                    "org/eclipse/core/runtime/jobs/Job.class"),
            artifact("org.eclipse.platform:org.eclipse.equinox.registry:3.12.600",
                    "org/eclipse/core/runtime/spi/RegistryStrategy.class"),
            artifact("org.eclipse.platform:org.eclipse.equinox.preferences:3.12.100",
                    "org/eclipse/core/runtime/preferences/IEclipsePreferences.class"),
            artifact("org.osgi:org.osgi.service.prefs:1.1.2",
                    "org/osgi/service/prefs/Preferences.class"),
            artifact("org.osgi:osgi.annotation:8.0.1",
                    "org/osgi/annotation/bundle/Attribute.class"),
            artifact("org.eclipse.platform:org.eclipse.core.contenttype:3.9.800",
                    "org/eclipse/core/runtime/content/IContentType.class"),
            artifact("org.eclipse.platform:org.eclipse.equinox.app:1.7.600",
                    "org/eclipse/equinox/app/IApplication.class"),
            artifact("org.eclipse.platform:org.eclipse.text:3.14.700",
                    "org/eclipse/jface/text/Document.class"),
            artifact("org.eclipse.platform:org.eclipse.core.commands:3.12.500",
                    "org/eclipse/core/commands/Command.class"));

    private JdtFrontendDescriptor() { }

    static FrontendDescriptor create() {
        List<FrontendArtifact> artifacts = new ArrayList<>();
        JDT_RUNTIME_CLOSURE.forEach(value -> artifacts.add(checksummedArtifact(value)));
        artifacts.add(new FrontendArtifact("class:" + JdtFrontendProvider.class.getName(),
                checksumClass(JdtFrontendProvider.class)));
        List<Integer> javaVersions = List.of(8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21);
        Map<String, String> semanticOptions = Map.of(
                "system-library-check", "standalone-binary-core-v1",
                "binding-recovery", "true",
                "statement-recovery", "true",
                "doc-comment-support", "true",
                "bootclasspath", "selected-release-ct-sym-or-current-vm-v1",
                "build-unit-binding-clusters", "isolated",
                "annotation-representation", "java-layered-annotation-representation-v1",
                "anonymous-allocation-constructors", "source-owned-binding-v1",
                "enum-implicit-helpers", "jls-8.9.3-source-owned-v1",
                "structural-type-parameters", "owned-native-binding-schema-r3-v1");
        Map<String, String> operationalOptions = Map.of(
                "parallelism", "1",
                "source-materialization", "session-temporary-directory",
                "ast-retention", "callback-only");
        String binding = FrontendDescriptor.configurationBinding(PROVIDER_ID, VERSION, LOADER_ID,
                javaVersions, artifacts, semanticOptions, operationalOptions);
        EnumMap<FrontendCapability, CapabilityClaim> claims = new EnumMap<>(FrontendCapability.class);
        claim(claims, FrontendCapability.SOURCE_DECLARATIONS, CapabilityStatus.SUPPORTED,
                "Public JDT DOM declaration nodes are mapped before callback delivery", binding);
        claim(claims, FrontendCapability.SOURCE_RANGES, CapabilityStatus.SUPPORTED,
                "JDT UTF-16 ranges are reversibly converted through the supplied SourceDocument", binding);
        claim(claims, FrontendCapability.EXECUTABLE_DECLARATIONS, CapabilityStatus.SUPPORTED,
                "MethodDeclaration and annotation-member nodes expose executable syntax", binding);
        claim(claims, FrontendCapability.INVOCATION_OCCURRENCES, CapabilityStatus.SUPPORTED_WITH_RECOVERY,
                "Public DOM invocation nodes remain observable in recovered trees", binding);
        claim(claims, FrontendCapability.DECLARED_TARGET_RESOLUTION, CapabilityStatus.SUPPORTED_WITH_RECOVERY,
                "Public bindings are mapped without treating null or recovered bindings as complete", binding);
        claim(claims, FrontendCapability.TYPE_HIERARCHY, CapabilityStatus.UNSUPPORTED,
                "The current neutral SPI has no type-hierarchy observation record", binding);
        claim(claims, FrontendCapability.DECLARED_TYPE_POSITIONS, CapabilityStatus.UNSUPPORTED,
                "The active SPI and base/extension contracts expose no general declared-type position fact", binding);
        claim(claims, FrontendCapability.ANNOTATIONS, CapabilityStatus.SUPPORTED_WITH_RECOVERY,
                "DOM syntax and IAnnotationBinding values preserve raw, resolved, and default views", binding);
        claim(claims, FrontendCapability.COMMENTS_AND_JAVADOC, CapabilityStatus.SUPPORTED,
                "CompilationUnit.getCommentList exposes line, block, and Javadoc comments", binding);
        claim(claims, FrontendCapability.GENERATED_OR_IMPLICIT_PROVENANCE,
                CapabilityStatus.SUPPORTED_WITH_RECOVERY,
                "Shared language-implicit constructor and record-accessor policies are emitted", binding);
        claim(claims, FrontendCapability.PARSE_DIAGNOSTICS, CapabilityStatus.SUPPORTED,
                "CompilationUnit problems are normalized without native messages in scientific fields", binding);
        claim(claims, FrontendCapability.RESOLUTION_EVIDENCE, CapabilityStatus.SUPPORTED_WITH_RECOVERY,
                "IBinding recovery and absence are kept distinct in normalized resolution evidence", binding);
        claim(claims, FrontendCapability.NATIVE_CANDIDATE_DENOMINATORS, CapabilityStatus.SUPPORTED,
                "Observable DOM candidates are counted before normalization", binding);
        return new FrontendDescriptor(PROVIDER_ID, VERSION, LOADER_ID, javaVersions, artifacts,
                semanticOptions, operationalOptions, claims);
    }

    private static void claim(EnumMap<FrontendCapability, CapabilityClaim> claims,
                              FrontendCapability capability, CapabilityStatus status, String reason,
                              String binding) {
        claims.put(capability, new CapabilityClaim(capability, status, reason,
                "eclipse-jdt-public-api:" + capability.name().toLowerCase(java.util.Locale.ROOT), binding));
    }

    private static ArtifactResource artifact(String coordinate, String resource) {
        return new ArtifactResource(coordinate, resource);
    }

    private static FrontendArtifact checksummedArtifact(ArtifactResource artifact) {
        URL resource = JdtFrontendDescriptor.class.getClassLoader().getResource(artifact.resource());
        if (resource == null)
            throw new IllegalStateException("JDT runtime closure resource is absent: " + artifact.resource());
        try {
            if (!(resource.openConnection() instanceof JarURLConnection jar))
                throw new IllegalStateException("JDT runtime closure resource is not loaded from a jar: "
                        + resource);
            Path location = Path.of(jar.getJarFileURL().toURI());
            if (!Files.isRegularFile(location))
                throw new IllegalStateException("JDT runtime closure artifact is not a regular file: " + location);
            return new FrontendArtifact(artifact.coordinate(), Hashing.sha256Hex(Files.readAllBytes(location)));
        } catch (IOException | URISyntaxException exception) {
            throw new IllegalStateException("Unable to checksum " + artifact.coordinate(), exception);
        }
    }

    private static String checksumClass(Class<?> type) {
        String resource = "/" + type.getName().replace('.', '/') + ".class";
        try (InputStream input = type.getResourceAsStream(resource)) {
            if (input == null) throw new IllegalStateException("Unable to locate " + resource);
            return Hashing.sha256Hex(input.readAllBytes());
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to checksum " + type.getName(), exception);
        }
    }

    private record ArtifactResource(String coordinate, String resource) { }
}
