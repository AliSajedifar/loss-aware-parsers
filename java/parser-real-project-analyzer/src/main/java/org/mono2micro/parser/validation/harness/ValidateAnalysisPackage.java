package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import org.mono2micro.parser.serialization.BundleSerializer;

/** Read-only package integrity, native schema and referential-integrity readback. */
public final class ValidateAnalysisPackage {
    private ValidateAnalysisPackage() { }

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && "--help".equals(args[0])) {
            System.out.println("Usage: ValidateAnalysisPackage <published-analysis-directory>");
            return;
        }
        if (args.length != 1) throw new IllegalArgumentException("Expected one published analysis directory");
        Path root = Path.of(args[0]).toAbsolutePath().normalize();
        PackageIntegrity.verifyPublishedPackage(root);
        var descriptor = new ObjectMapper().readTree(root.resolve("analysis-package.json").toFile());
        if (!"VALIDATED_ANALYSIS_PACKAGE".equals(descriptor.path("checkpoint").asText())
                || !"PASS".equals(descriptor.path("overall_status").asText()))
            throw new IllegalArgumentException("Not a successful native analysis checkpoint");
        var validated = new BundleSerializer().readValidatedFile(root.resolve("run-1/canonical-bundle.json"));
        if (!validated.sha256().equals(descriptor.path("canonical_bundle_sha256").asText()))
            throw new IllegalArgumentException("Descriptor canonical digest mismatch");
        String audited = new org.mono2micro.parser.serialization.SemanticReferentialIntegrityAuditor()
                .validateCanonicalCandidate(root.resolve("run-1/canonical-bundle.json"));
        if (!validated.sha256().equals(audited))
            throw new IllegalArgumentException("Native readback and referential-integrity audit bytes differ");
        var bundle = validated.document();
        System.out.println("VALID_NATIVE_PACKAGE " + validated.sha256());
        System.out.println("ACHIEVED_MODE " + bundle.at("/analysis/achieved_mode").asText());
        System.out.println("SOURCE_FILES " + bundle.path("source_files").size());
        System.out.println("ENTITIES " + bundle.path("entities").size());
        System.out.println("DIAGNOSTICS " + bundle.path("diagnostics").size());
    }
}
