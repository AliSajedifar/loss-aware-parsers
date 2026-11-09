package org.mono2micro.parser.intake;

import java.util.List;
import java.util.Objects;
import org.mono2micro.parser.contract.M2mCanonical;

/** Exact Maven model and compile-classpath evidence required to construct ResolutionEnvironment. */
public record MavenProjectManifest(
        String buildDescriptor,
        String projectCoordinates,
        int languageLevel,
        String mavenVersion,
        String javaRuntimeVersion,
        String javaVendor,
        String wrapperPropertiesSha256,
        String wrapperJarSha256,
        String distributionUrl,
        String distributionSha256,
        String effectivePomSha256,
        String dependencyTreeSha256,
        String mavenModelHash,
        String classpathManifestHash,
        List<MavenArtifactEntry> compileClasspath,
        String resolutionArtifactManifestHash,
        List<MavenResolutionArtifactEntry> resolutionArtifacts,
        PinnedMavenExecution directMaven) {

    public MavenProjectManifest(String buildDescriptor, String projectCoordinates,
            int languageLevel, String mavenVersion, String javaRuntimeVersion, String javaVendor,
            String wrapperPropertiesSha256, String wrapperJarSha256, String distributionUrl,
            String distributionSha256, String effectivePomSha256, String dependencyTreeSha256,
            String mavenModelHash, String classpathManifestHash, List<MavenArtifactEntry> compileClasspath,
            String resolutionArtifactManifestHash, List<MavenResolutionArtifactEntry> resolutionArtifacts) {
        this(buildDescriptor, projectCoordinates, languageLevel, mavenVersion, javaRuntimeVersion,
                javaVendor, wrapperPropertiesSha256, wrapperJarSha256, distributionUrl, distributionSha256,
                effectivePomSha256, dependencyTreeSha256, mavenModelHash, classpathManifestHash,
                compileClasspath, resolutionArtifactManifestHash, resolutionArtifacts, null);
    }

    public MavenProjectManifest {
        buildDescriptor = IntakePaths.requireRelative(buildDescriptor, "buildDescriptor");
        projectCoordinates = IntakeText.requireText(projectCoordinates, "projectCoordinates");
        if (languageLevel < 8 || languageLevel > 21)
            throw new IllegalArgumentException("languageLevel must be 8..21");
        mavenVersion = IntakeText.requireText(mavenVersion, "mavenVersion");
        javaRuntimeVersion = IntakeText.requireText(javaRuntimeVersion, "javaRuntimeVersion");
        javaVendor = IntakeText.requireText(javaVendor, "javaVendor");
        boolean wrapperless = directMaven != null && directMaven.distributionProvenance()
                == PinnedMavenExecution.DistributionProvenance.EXPLICIT_DIRECT;
        if (wrapperless) {
            if (wrapperPropertiesSha256 != null || wrapperJarSha256 != null)
                throw new IllegalArgumentException("Explicit direct provenance cannot contain wrapper hashes");
            if (!directMaven.distributionArchive().toUri().toString().equals(distributionUrl))
                throw new IllegalArgumentException("Explicit direct distribution locator differs");
        } else {
            wrapperPropertiesSha256 = IntakeText.requireSha256(wrapperPropertiesSha256, "wrapperPropertiesSha256");
            if (directMaven == null || wrapperJarSha256 != null)
                wrapperJarSha256 = IntakeText.requireSha256(wrapperJarSha256, "wrapperJarSha256");
        }
        if (directMaven != null && !directMaven.distributionSha256().equals(distributionSha256))
            throw new IllegalArgumentException("Direct Maven distribution hash differs");
        distributionUrl = IntakeText.requireText(distributionUrl, "distributionUrl");
        distributionSha256 = IntakeText.requireSha256(distributionSha256, "distributionSha256");
        effectivePomSha256 = IntakeText.requireSha256(effectivePomSha256, "effectivePomSha256");
        dependencyTreeSha256 = IntakeText.requireSha256(dependencyTreeSha256, "dependencyTreeSha256");
        mavenModelHash = IntakeText.requireSha256(mavenModelHash, "mavenModelHash");
        classpathManifestHash = IntakeText.requireSha256(classpathManifestHash, "classpathManifestHash");
        resolutionArtifactManifestHash = IntakeText.requireSha256(resolutionArtifactManifestHash,
                "resolutionArtifactManifestHash");
        compileClasspath = Objects.requireNonNull(compileClasspath, "compileClasspath").stream().sorted().toList();
        resolutionArtifacts = Objects.requireNonNull(resolutionArtifacts, "resolutionArtifacts").stream()
                .distinct().sorted().toList();
        for (int index = 0; index < compileClasspath.size(); index++) {
            if (compileClasspath.get(index).classpathOrdinal() != index)
                throw new IllegalArgumentException("Compile classpath ordinals must be contiguous");
        }
        if (!resolutionArtifactManifestHash.equals(calculateResolutionArtifactHash(resolutionArtifacts)))
            throw new IllegalArgumentException("Maven resolution artifact manifest hash mismatch");
        if (!mavenModelHash.equals(calculateModelHash(projectCoordinates, languageLevel, mavenVersion,
                javaRuntimeVersion, javaVendor, effectivePomSha256, dependencyTreeSha256,
                resolutionArtifactManifestHash)))
            throw new IllegalArgumentException("Maven model hash mismatch");
        if (!classpathManifestHash.equals(calculateClasspathHash(compileClasspath)))
            throw new IllegalArgumentException("Maven classpath manifest hash mismatch");
    }

    static String calculateModelHash(String coordinates, int languageLevel, String mavenVersion,
                                     String javaRuntimeVersion, String javaVendor,
                                     String effectivePomSha256, String dependencyTreeSha256,
                                     String resolutionArtifactManifestHash) {
        String body = String.join("|",
                M2mCanonical.segment("coordinates", coordinates),
                M2mCanonical.segment("languageLevel", Integer.toString(languageLevel)),
                M2mCanonical.segment("mavenVersion", mavenVersion),
                M2mCanonical.segment("javaRuntimeVersion", javaRuntimeVersion),
                M2mCanonical.segment("javaVendor", javaVendor),
                M2mCanonical.segment("effectivePom", effectivePomSha256),
                M2mCanonical.segment("dependencyTree", dependencyTreeSha256),
                M2mCanonical.segment("resolutionArtifacts", resolutionArtifactManifestHash));
        return M2mCanonical.hash("m2m-real-project-maven-model-v1", body);
    }

    static String calculateClasspathHash(List<MavenArtifactEntry> entries) {
        return M2mCanonical.hash("m2m-real-project-maven-classpath-v1",
                M2mCanonical.list(entries.stream().sorted().map(MavenArtifactEntry::canonicalValue).toList()));
    }

    static String calculateResolutionArtifactHash(List<MavenResolutionArtifactEntry> entries) {
        return M2mCanonical.hash("m2m-real-project-maven-resolution-artifacts-v1",
                M2mCanonical.list(entries.stream().sorted()
                        .map(MavenResolutionArtifactEntry::canonicalValue).toList()));
    }

    public List<String> orderedClasspath() {
        return compileClasspath.stream().map(MavenArtifactEntry::absolutePath).toList();
    }
}
