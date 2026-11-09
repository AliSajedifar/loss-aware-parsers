package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mono2micro.parser.contract.*;
import org.mono2micro.parser.frontend.jdt.JdtFrontendProvider;
import org.mono2micro.parser.identity.*;
import org.mono2micro.parser.intake.*;
import org.mono2micro.parser.project.*;
import org.mono2micro.parser.representation.*;
import org.mono2micro.parser.repository.BuildSystem;
import org.mono2micro.parser.scope.*;
import org.mono2micro.parser.serialization.BundleSerializer;
import org.mono2micro.parser.validation.*;

class ResolutionOnlyBuildUnitProjectionIntegrationTest {
    @Test void exactAuthorityBoundMavenAndGradleMetadataSurvivesOrdinaryCoreAndPackageValidation(@TempDir Path temp) throws Exception {
        Fixture fixture = fixture(temp, false, false);
        var intake = new Stage8MixedBuildSemanticCoordinator().prepare(fixture.load()).intake();
        var result = analyze(intake);
        var bundle = result.bundle();
        assertThat(intake.projectModel().buildUnits()).hasSize(4);
        assertThat(bundle.buildUnits()).hasSize(4);
        assertThat(bundle.sourceFiles()).hasSize(1);
        assertThat(bundle.sourceRoots()).hasSize(1);
        assertThat(bundle.sourceFiles().getFirst().path()).isEqualTo("application/src/main/java/Example.java");
        Map<String, String> origins = CanonicalClasspathIdentity.resolve(intake.buildMetadata());
        for (BuildUnit unit : intake.projectModel().buildUnits()) {
            var actual = bundle.buildUnits().stream().filter(u -> u.id().equals(unit.id())).findFirst().orElseThrow();
            var key = IdentityKeyBuilders.buildUnit(intake.repositorySnapshot().snapshotId(), unit.buildSystem().name(), unit.path());
            assertThat(actual.id()).isEqualTo(new IdentityService().idFor(key).value());
            assertThat(actual.semanticKey()).isEqualTo(key.canonicalString());
            assertThat(actual.repositorySnapshotId()).isEqualTo(intake.repositorySnapshot().snapshotId());
            assertThat(actual.modulePath()).isEqualTo(unit.path());
            assertThat(actual.buildSystem()).isEqualTo(unit.buildSystem().name());
            assertThat(actual.compilerLevel()).isEqualTo(unit.languageLevel());
            assertThat(actual.compilerOptions()).isEqualTo(unit.environment().compilerOptions());
            var cp = unit.environment().classpath().stream().map(origins::get).toList();
            assertThat(actual.orderedClasspath()).containsExactlyElementsOf(cp);
            assertThat(actual.orderedModulePath()).isEmpty();
            assertThat(actual.environmentHash()).isEqualTo(new ResolutionEnvironment(unit.environment().jdkDescriptor(), cp,
                    List.of(), unit.environment().compilerOptions(), unit.environment().completeness()).hash());
            assertThat(actual.completenessStatus()).isEqualTo("COMPLETE");
            assertThat(actual.diagnosticIds()).isEqualTo(unit.diagnosticIds());
            if (!unit.path().equals("application")) {
                assertThat(unit.sourceRoots()).isEmpty();
                assertThat(bundle.sourceRoots()).noneMatch(r -> r.buildUnitId().equals(unit.id()));
            }
        }
        var units = bundle.buildUnits().stream().collect(java.util.stream.Collectors.toMap(BuildUnitRecord::modulePath, u -> u));
        assertThat(units.get("empty").orderedClasspath()).isEmpty();
        assertThat(units.get("library").orderedClasspath()).hasSize(2).doesNotContainAnyElementsOf(units.get("sibling").orderedClasspath());
        assertThat(units.get("application").dependencyEdges()).containsExactly(units.get("library").id());
        assertThat(units.get("sibling").dependencyEdges()).isEmpty();
        var visibility = SemanticModuleVisibilityV1.produce(JavaStaticSemanticsExtension.PROFILE_ID, bundle.analysis().analysisId(), intake);
        assertThat(visibility.modules()).hasSize(4);
        var application = visibility.modules().stream().filter(m -> m.modulePath().equals("application")).findFirst().orElseThrow();
        var library = visibility.modules().stream().filter(m -> m.modulePath().equals("library")).findFirst().orElseThrow();
        assertThat(application.admittedCrossBuildDependencies()).containsExactly(library.semanticModuleId());
        assertThat(visibility.modules()).filteredOn(m -> !m.modulePath().equals("application")).allSatisfy(m -> {
            assertThat(m.sourceFileIds()).isEmpty(); assertThat(m.admittedSourceRoots()).isEmpty();
        });
        assertThat(new SemanticInvariantValidator().validate(bundle).errors()).isEmpty();
        var serializer = new BundleSerializer();
        byte[] bytes = serializer.serialize(bundle).bytes();
        JsonNode json = serializer.readValidated(bytes);
        assertThat(new JsonSemanticInvariantValidator().validate(json).errors()).isEmpty();
        Path file = temp.resolve("canonical.json"); Files.write(file, bytes);
        assertThat(serializer.readValidatedFile(file).document()).isEqualTo(json);
        validateVisibility(json, visibility);
        assertThat(bundle.coverage().observedCandidates()).isEqualTo(bundle.coverage().terminalCandidates()).isPositive();
        assertThat(bundle.coverage().silentLossCount()).isZero();
        assertThat(bundle.sourceFiles()).extracting(SourceFileRecord::id).containsExactlyElementsOf(intake.sources().stream().map(s -> s.document().fileId()).toList());
        ObjectNode removed = json.deepCopy();
        ArrayNode changed = removed.putArray("build_units");
        json.path("build_units").forEach(u -> { if (!u.path("module_path").asText().equals("library")) changed.add(u); });
        assertThatThrownBy(() -> validateVisibility(removed, visibility)).hasRootCauseMessage("Semantic-module visibility names an unknown BuildUnit");
        ObjectNode substituted = json.deepCopy();
        ((ObjectNode) substituted.path("build_units").get(0)).put("id", "unit:" + "f".repeat(64));
        assertThatThrownBy(() -> validateVisibility(substituted, visibility)).hasRootCauseMessage("Semantic-module visibility names an unknown BuildUnit");
        assertThat(new JsonSemanticInvariantValidator().validate(substituted).errors()).isNotEmpty();
    }

    @Test void generatedSourceDowngradeAndDiagnosticsRemainFromPerFileAnalysis(@TempDir Path temp) throws Exception {
        var fixture = fixture(temp, true, false);
        var intake = new Stage8MixedBuildSemanticCoordinator().prepare(fixture.load()).intake();
        assertThat(intake.projectModel().buildUnits()).allSatisfy(u -> assertThat(u.environment().completeness()).isEqualTo(Completeness.COMPLETE));
        var bundle = analyze(intake).bundle();
        var unit = bundle.buildUnits().stream().filter(u -> u.modulePath().equals("application")).findFirst().orElseThrow();
        assertThat(unit.completenessStatus()).isEqualTo("INCOMPLETE");
        assertThat(unit.diagnosticIds()).isNotEmpty().allSatisfy(id -> assertThat(bundle.diagnostics()).anyMatch(d -> d.diagnosticId().equals(id)
                && d.code() == org.mono2micro.parser.diagnostics.DiagnosticCode.GENERATED_SOURCE_GAP));
        assertThat(bundle.buildUnits()).filteredOn(u -> !u.modulePath().equals("application"))
                .allSatisfy(u -> assertThat(u.completenessStatus()).isEqualTo("COMPLETE"));
        assertThat(new SemanticInvariantValidator().validate(bundle).errors()).isEmpty();
        var json = new BundleSerializer().readValidated(new BundleSerializer().serialize(bundle).bytes());
        validateVisibility(json, SemanticModuleVisibilityV1.produce(JavaStaticSemanticsExtension.PROFILE_ID, bundle.analysis().analysisId(), intake));
    }

    @Test void declaredSourceRootWithoutPerFileObservationFailsClosed(@TempDir Path temp) throws Exception {
        var fixture = fixture(temp, false, true);
        assertThatThrownBy(() -> new Stage8MixedBuildSemanticCoordinator().prepare(fixture.load()))
                .hasMessageContaining("No Java sources selected by authority scope");
        var valid = fixture(temp, false, false);
        var intake = new Stage8MixedBuildSemanticCoordinator().prepare(valid.load()).intake();
        // Deliberately inconsistent post-intake metadata probes the core's own fail-closed guard.
        var units = intake.projectModel().buildUnits().stream().map(unit -> {
            if (!unit.path().equals("empty")) return unit;
            var key = IdentityKeyBuilders.sourceRoot(unit.id(), "empty/src/main/java", "PRODUCTION", "DECLARED_BUILD");
            var root = new SourceRoot(new IdentityService().idFor(key).value(), "empty/src/main/java", SourceRole.PRODUCTION,
                    SourceOrigin.DECLARED_BUILD, ScopeInclusion.INCLUDED);
            return new BuildUnit(unit.id(), unit.path(), unit.buildSystem(), unit.languageLevel(), List.of(root),
                    unit.environment(), unit.dependencyEdges(), unit.diagnosticIds());
        }).toList();
        var inconsistent = new SemanticProjectIntake(intake.repositorySnapshot(), intake.sourceInventory(), intake.javaPathScopeLedger(),
                intake.buildMetadata(), new ProjectModel(units, intake.projectModel().dependencyEdges()), intake.sources());
        assertThatThrownBy(() -> analyze(inconsistent)).hasMessageContaining("source-bearing BuildUnit has no per-file observation");
    }

    static SemanticAnalysisCore.CoreResult analyze(SemanticProjectIntake intake) throws Exception {
        SemanticAnalysisAuthority authority = new SemanticAnalysisAuthority() {
            public String authorityId(){return "neutral-projection";}
            public String fileSha256(){return "1".repeat(64);}
            public String payloadSha256(){return "2".repeat(64);}
            public String subjectName(){return "Neutral projection";}
            public String repositoryKey(){return intake.repositorySnapshot().repositoryKey();}
            public String subjectCommit(){return intake.repositorySnapshot().commit();}
            public String subjectGitTree(){return intake.repositorySnapshot().gitTree();}
            public String analyzerDistribution(){return "running-jdk";}
            public String analyzerJavaVersion(){return "21";}
            public String encoding(){return "UTF-8";}
            public AnalysisMode requestedAnalysisMode(){return AnalysisMode.FULL;}
            public String requestedResolutionProfile(){return "MIXED_BUILD_MODULE_SPECIFIC_CLASSPATHS";}
            public ScopeManifest scopeManifest(){return new ScopeManifest("neutral-projection-v1", intake.projectModel().buildUnits().stream()
                    .flatMap(u -> u.sourceRoots().stream()).map(r -> new ScopeRule(r.path(), ScopeInclusion.INCLUDED, SourceRole.PRODUCTION,
                    "Authority-admitted production root")).toList());}
        };
        return new SemanticAnalysisCore().analyze(authority, intake, new JdtFrontendProvider(), new NativeEvidenceCollector());
    }

    static void validateVisibility(JsonNode bundle, SemanticModuleVisibilityV1.Contract visibility) throws Exception {
        var method = FinalScientificPackageV2.class.getDeclaredMethod("validateSemanticModuleVisibility", JsonNode.class, SemanticModuleVisibilityV1.Contract.class);
        method.setAccessible(true); method.invoke(null, bundle, visibility);
    }

    /** Unsigned neutral package fixture: exact bindings and real intakes, with no approval, key or signature operation. */
    static Fixture fixture(Path parent, boolean processor, boolean unobservedRoot) throws Exception {
        Path root = Files.createDirectories(parent.resolve("neutral-" + System.nanoTime()));
        Path checkout = Files.createDirectories(root.resolve("checkout"));
        for (String name : List.of("application", "library", "sibling", "empty")) {
            write(checkout.resolve(name + (name.equals("library") ? "/build.gradle" : "/pom.xml")), name.equals("library")
                    ? "plugins { id 'java' }\n" : "<project><modelVersion>4.0.0</modelVersion><groupId>neutral</groupId><artifactId>" + name + "</artifactId><version>1</version></project>\n");
        }
        write(checkout.resolve("application/src/main/java/Example.java"), "class Example { int number() { return 1; } }\n");
        write(checkout.resolve("library/src/main/java/Excluded.java"), "class Excluded {}\n");
        if (unobservedRoot) Files.createDirectories(checkout.resolve("empty/src/main/java"));
        git(checkout, "init"); git(checkout, "-c", "user.email=neutral@example.invalid", "-c", "user.name=Neutral Fixture", "add", ".");
        git(checkout, "-c", "user.email=neutral@example.invalid", "-c", "user.name=Neutral Fixture", "-c", "commit.gpgsign=false", "commit", "-m", "Neutral projection fixture");
        String revision = git(checkout, "rev-parse", "HEAD"); String tree = git(checkout, "rev-parse", "HEAD^{tree}");
        Path jars = Files.createDirectories(Path.of("target/resolution-only-classpaths/" + root.getFileName()).toAbsolutePath());
        ObjectMapper json = new ObjectMapper(); ObjectNode source = json.createObjectNode();
        source.putObject("subject").put("id", "neutral-projection").put("name", "Neutral projection").put("repository", "neutral/projection")
                .put("revision", revision).put("tree", tree).put("checkout", checkout.toString());
        ObjectNode build = source.putObject("build_model").put("language_level", 17).put("root_count", 4).put("maven_root_count", 3).put("gradle_root_count", 1);
        ArrayNode roots = build.putArray("roots");
        for (String name : List.of("application", "library", "sibling", "empty")) {
            boolean application = name.equals("application"); boolean gradle = name.equals("library");
            List<String> admitted = application || (name.equals("empty") && unobservedRoot) ? List.of(name + "/src/main/java") : List.of();
            int level = application ? 17 : gradle ? 11 : 8;
            List<AuthorityBoundBuildRootSliceRequest.ClasspathEntry> cp = new ArrayList<>();
            int count = name.equals("empty") ? 0 : gradle ? 2 : 1;
            for (int ordinal = 0; ordinal < count; ordinal++) {
                Path jar = jars.resolve(name + "-" + ordinal + ".jar");
                try (var out = new JarOutputStream(Files.newOutputStream(jar))) {
                    out.putNextEntry(new JarEntry("neutral/" + name + "-" + ordinal + ".txt"));out.write(name.getBytes(java.nio.charset.StandardCharsets.UTF_8));out.closeEntry();
                    if (processor && application) {
                        out.putNextEntry(new JarEntry("META-INF/services/javax.annotation.processing.Processor"));
                        out.write("neutral.Processor\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));out.closeEntry();
                    }
                }
                cp.add(new AuthorityBoundBuildRootSliceRequest.ClasspathEntry(ordinal, jar.getFileName().toString(), Files.size(jar), Hashing.sha256HexOfFile(jar), "neutral:" + name + ":" + ordinal));
            }
            String descriptor = name + (gradle ? "/build.gradle" : "/pom.xml"); Path descriptorFile = checkout.resolve(descriptor);
            var descriptors = List.of(new AuthorityBoundBuildRootSliceRequest.SealedFile(descriptor, Files.size(descriptorFile), Hashing.sha256HexOfFile(descriptorFile)));
            var modules = List.of(new AuthorityBoundBuildRootSliceRequest.Module("neutral:" + name, name,
                    application ? "service:application" : "resolution-only:" + name, admitted, level, cp.stream().map(e -> e.ordinal()).toList()));
            List<AuthorityBoundBuildRootSliceRequest.SealedSource> sources = new ArrayList<>();
            if (application) {String path = "application/src/main/java/Example.java";sources.add(new AuthorityBoundBuildRootSliceRequest.SealedSource(path,
                    "neutral:application", Files.size(checkout.resolve(path)), Hashing.sha256HexOfFile(checkout.resolve(path))));}
            var request = new AuthorityBoundBuildRootSliceRequest(checkout, "neutral/projection", revision, tree, name,
                    gradle ? BuildSystem.GRADLE : BuildSystem.MAVEN, gradle ? "8.13" : "3.9.12", level, descriptors, modules, sources,
                    jars, cp, List.of(), AuthorityBoundBuildRootSliceRequest.GENERATED_SOURCE_POLICY, "0".repeat(64));
            ObjectNode node = roots.addObject().put("path", name).put("system", request.buildSystem().name()).put("version", request.buildToolVersion())
                    .put("language_level", level).put("classification", application ? "APPLICATION_SERVICE" : "DORMANT")
                    .put("admission", application ? "ADMITTED_SERVICE" : "RESOLUTION_ONLY_EXCLUDED").put("classpath_root", jars.toString())
                    .put("generated_source_policy", request.generatedSourcePolicy()).put("semantic_key", AuthorityBoundBuildRootSliceIntake.semanticKey(request));
            node.putArray("descriptors").addObject().put("path", descriptor).put("bytes", Files.size(descriptorFile)).put("sha256", Hashing.sha256HexOfFile(descriptorFile));
            ObjectNode module = node.putArray("modules").addObject().put("authority_module_id", "neutral:" + name).put("repository_path", name)
                    .put("service_id", modules.getFirst().serviceId()).put("language_level", level);
            ArrayNode sourceRoots = module.putArray("source_roots"); admitted.forEach(sourceRoots::add);
            ArrayNode ordinals = module.putArray("classpath_ordinals"); cp.forEach(e -> ordinals.add(e.ordinal()));
            ArrayNode sealedSources = node.putArray("sources"); sources.forEach(e -> sealedSources.addObject().put("path", e.path()).put("authority_module_id", e.authorityModuleId())
                    .put("bytes", e.bytes()).put("sha256", e.sha256()).put("provenance", e.provenance()));
            ArrayNode classpath = node.putArray("classpath"); cp.forEach(e -> classpath.addObject().put("ordinal", e.ordinal()).put("relative_path", e.relativePath())
                    .put("bytes", e.bytes()).put("sha256", e.sha256()).put("coordinate", e.coordinate()));
            node.putArray("same_build_dependencies");
        }
        build.putArray("cross_build_dependencies").addObject().put("source_module_id", "neutral:application").put("target_module_id", "neutral:library");
        Path sourceFile = root.resolve("package-source.json");json.writeValue(sourceFile.toFile(), source);
        Path authority = root.resolve("authority.json");json.writeValue(authority.toFile(), json.createObjectNode().put("authority_id", "neutral-projection").put("authority_version", "v1").put("status", "PREPARED_NOT_APPROVED"));
        Path validation = root.resolve("validation.json");json.writeValue(validation.toFile(), json.createObjectNode().put("status", "PASS").put("execution_authorized", false));
        Fixture fixture = new Fixture(root, checkout, root.resolve("package-index.json"), authority, sourceFile, validation);
        fixture.reseal(); return fixture;
    }
    static void write(Path file, String text) throws Exception {Files.createDirectories(file.getParent());Files.writeString(file, text);}
    static String git(Path checkout, String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "-c", "safe.directory=" + checkout, "-C", checkout.toString()));command.addAll(List.of(args));
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).trim();
        if (process.waitFor() != 0) throw new IllegalStateException(output);return output;
    }
    record Fixture(Path root, Path checkout, Path index, Path authority, Path source, Path validation) {
        Stage8SubjectAuthorityComposite load() throws Exception {return Stage8SubjectAuthorityComposite.load(root, index, checkout);}
        void reseal() throws Exception {
            ObjectMapper json = new ObjectMapper();ObjectNode document = json.createObjectNode().put("contract", "stage-8-microservice-subject-authority-package-index-v2")
                    .put("root_model", "EXPLICIT_INVOCATION_PATH").put("active_artifact_count", 3);
            ArrayNode active = document.putArray("active_artifacts");
            for (var entry : Map.of("package_source", source, "authority", authority, "validation", validation).entrySet()) {
                ObjectNode binding = document.putObject(entry.getKey()).put("path", root.relativize(entry.getValue()).toString().replace('\\', '/'))
                        .put("bytes", Files.size(entry.getValue())).put("sha256", Hashing.sha256HexOfFile(entry.getValue()));
                active.add(binding.deepCopy().put("role", switch(entry.getKey()) {case "package_source" -> "PACKAGE_SOURCE";case "authority" -> "SUBJECT_AUTHORITY";default -> "TECHNICAL_VALIDATION";}));
            }
            json.writeValue(index.toFile(), document);
        }
    }
}
