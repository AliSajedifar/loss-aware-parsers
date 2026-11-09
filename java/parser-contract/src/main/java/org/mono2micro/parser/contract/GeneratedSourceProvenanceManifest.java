package org.mono2micro.parser.contract;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/** Result-neutral declaration of generated-source and annotation-processor provenance. */
public record GeneratedSourceProvenanceManifest(
        String contractVersion,
        String generatedJavaAdmissionPolicy,
        boolean annotationProcessorExecution,
        List<ProcessorArtifact> processorArtifacts,
        List<String> generatedSourceRoots,
        List<String> observedGeneratedJavaPaths,
        int observedGeneratedJavaCount,
        String completenessState,
        String provenanceSha256) {

    public static final String VERSION = "java-generated-source-provenance-v1";
    public static final String NO_GENERATED_JAVA_ADMITTED = "NO_GENERATED_JAVA_ADMITTED";
    public static final String COMPLETE_NO_PROCESSORS = "COMPLETE_NO_PROCESSORS_DECLARED";
    public static final String INCOMPLETE_UNMATERIALIZED =
            "INCOMPLETE_PROCESSORS_DECLARED_NOT_EXECUTED";

    public GeneratedSourceProvenanceManifest {
        require(VERSION.equals(contractVersion), "Unsupported generated-source provenance contract");
        require(NO_GENERATED_JAVA_ADMITTED.equals(generatedJavaAdmissionPolicy),
                "Generated Java admission policy differs");
        require(!annotationProcessorExecution,
                "The validated profile prohibits annotation-processor execution");
        processorArtifacts = Objects.requireNonNull(processorArtifacts, "processorArtifacts")
                .stream().distinct().sorted().toList();
        generatedSourceRoots = Objects.requireNonNull(
                generatedSourceRoots, "generatedSourceRoots").stream()
                .map(GeneratedSourceProvenanceManifest::text).distinct().sorted().toList();
        observedGeneratedJavaPaths = Objects.requireNonNull(
                observedGeneratedJavaPaths, "observedGeneratedJavaPaths").stream()
                .map(GeneratedSourceProvenanceManifest::text).distinct().sorted().toList();
        require(observedGeneratedJavaCount == observedGeneratedJavaPaths.size(),
                "Observed generated-Java count is not derived from paths");
        require(new HashSet<>(processorArtifacts.stream().map(ProcessorArtifact::artifactOrigin)
                .toList()).size() == processorArtifacts.size(),
                "Processor artifacts must have unique content-addressed origins");
        String expectedState = processorArtifacts.isEmpty()
                ? COMPLETE_NO_PROCESSORS : INCOMPLETE_UNMATERIALIZED;
        require(expectedState.equals(completenessState),
                "Generated-source completeness state is not derived from processor evidence");
        String expectedHash = calculate(processorArtifacts, generatedSourceRoots,
                observedGeneratedJavaPaths);
        require(expectedHash.equals(provenanceSha256),
                "Generated-source provenance hash differs from its evidence");
    }

    public static GeneratedSourceProvenanceManifest of(
            List<ProcessorArtifact> processors, List<String> generatedJavaPaths) {
        return of(processors, derivedRoots(generatedJavaPaths), generatedJavaPaths);
    }

    public static GeneratedSourceProvenanceManifest of(
            List<ProcessorArtifact> processors, List<String> generatedRoots,
            List<String> generatedJavaPaths) {
        List<ProcessorArtifact> orderedProcessors = processors.stream().distinct().sorted().toList();
        List<String> orderedRoots = generatedRoots.stream().distinct().sorted().toList();
        List<String> orderedPaths = generatedJavaPaths.stream().distinct().sorted().toList();
        return new GeneratedSourceProvenanceManifest(VERSION, NO_GENERATED_JAVA_ADMITTED, false,
                orderedProcessors, orderedRoots, orderedPaths, orderedPaths.size(),
                orderedProcessors.isEmpty()
                ? COMPLETE_NO_PROCESSORS : INCOMPLETE_UNMATERIALIZED,
                calculate(orderedProcessors, orderedRoots, orderedPaths));
    }

    public static GeneratedSourceProvenanceManifest none() {
        return of(List.of(), List.of());
    }

    public boolean hasUnmaterializedProcessorEffects() {
        return !processorArtifacts.isEmpty();
    }

    /**
     * Returns whether the excluded generated-source inventory supplies target-specific evidence
     * for an unresolved type. Processor presence by itself is deliberately insufficient: only a
     * type whose top-level declaration path is observed beneath a recognized annotation-processor
     * output layout can be attributed to the unavailable generated surface.
     */
    public boolean supportsUnmaterializedTarget(String requestedTarget) {
        if (!hasUnmaterializedProcessorEffects() || requestedTarget == null) return false;
        String target = requestedTarget.strip().replace('$', '.');
        int generic = target.indexOf('<');
        if (generic >= 0) target = target.substring(0, generic);
        while (target.endsWith("[]")) target = target.substring(0, target.length() - 2);
        if (target.indexOf('.') <= 0) return false;
        for (String path : observedGeneratedJavaPaths) {
            String relative = generatedJavaRelativePath(path);
            if (relative == null || !relative.endsWith(".java")) continue;
            String generatedType = relative.substring(0, relative.length() - ".java".length())
                    .replace('/', '.');
            if (target.equals(generatedType) || target.startsWith(generatedType + ".")) return true;
        }
        return false;
    }

    private static String generatedJavaRelativePath(String value) {
        String path = value.replace('\\', '/');
        String marker = "/target/generated-sources/annotations/";
        int offset = path.indexOf(marker);
        if (offset >= 0) return path.substring(offset + marker.length());
        if (path.startsWith("target/generated-sources/annotations/"))
            return path.substring("target/generated-sources/annotations/".length());

        marker = "/build/generated/sources/annotationProcessor/java/";
        offset = path.indexOf(marker);
        String relative = offset >= 0 ? path.substring(offset + marker.length())
                : path.startsWith("build/generated/sources/annotationProcessor/java/")
                ? path.substring("build/generated/sources/annotationProcessor/java/".length()) : null;
        if (relative != null) {
            int sourceSet = relative.indexOf('/');
            return sourceSet < 0 ? null : relative.substring(sourceSet + 1);
        }

        marker = "/build/generated/source/kapt/";
        offset = path.indexOf(marker);
        relative = offset >= 0 ? path.substring(offset + marker.length())
                : path.startsWith("build/generated/source/kapt/")
                ? path.substring("build/generated/source/kapt/".length()) : null;
        if (relative != null) {
            int sourceSet = relative.indexOf('/');
            return sourceSet < 0 ? null : relative.substring(sourceSet + 1);
        }
        return null;
    }

    private static String calculate(List<ProcessorArtifact> processors, List<String> roots,
                                    List<String> paths) {
        return M2mCanonical.hash(VERSION, String.join("|",
                M2mCanonical.segment("policy", NO_GENERATED_JAVA_ADMITTED),
                M2mCanonical.segment("processorExecution", "false"),
                M2mCanonical.segment("processors", M2mCanonical.list(
                        processors.stream().map(ProcessorArtifact::canonical).sorted().toList())),
                M2mCanonical.segment("generatedSourceRoots", M2mCanonical.list(roots)),
                M2mCanonical.segment("generatedJavaPaths", M2mCanonical.list(paths))));
    }

    private static List<String> derivedRoots(List<String> paths) {
        return paths.stream().map(value -> {
            String normalized = text(value).replace('\\', '/');
            int marker = normalized.indexOf("/target/generated-sources/");
            if (marker >= 0) return normalized.substring(0, marker + "/target/generated-sources".length());
            if (normalized.startsWith("target/generated-sources/")) return "target/generated-sources";
            marker = normalized.indexOf("/build/generated/");
            if (marker >= 0) return normalized.substring(0, marker + "/build/generated".length());
            if (normalized.startsWith("build/generated/")) return "build/generated";
            int slash = normalized.lastIndexOf('/');
            return slash < 0 ? "." : normalized.substring(0, slash);
        }).distinct().sorted().toList();
    }

    private static String text(String value) {
        require(value != null && !value.isBlank(), "Generated-source provenance text is required");
        return value;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }

    public record ProcessorArtifact(String artifactOrigin, List<String> processorClasses)
            implements Comparable<ProcessorArtifact> {
        public ProcessorArtifact {
            artifactOrigin = text(artifactOrigin);
            require(artifactOrigin.matches(".+@sha256:[0-9a-f]{64}"),
                    "Processor artifact origin must contain coordinate and SHA-256");
            processorClasses = Objects.requireNonNull(processorClasses, "processorClasses")
                    .stream().map(GeneratedSourceProvenanceManifest::text).distinct().sorted().toList();
            require(!processorClasses.isEmpty(), "Processor artifact must declare an implementation");
        }

        String canonical() {
            return artifactOrigin + "\u0000" + String.join("\u0000", processorClasses);
        }

        @Override public int compareTo(ProcessorArtifact other) {
            return artifactOrigin.compareTo(other.artifactOrigin);
        }
    }
}
