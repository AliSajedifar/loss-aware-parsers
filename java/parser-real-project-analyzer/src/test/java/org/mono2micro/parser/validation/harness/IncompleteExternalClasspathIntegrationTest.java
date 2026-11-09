package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.intake.*;
import org.mono2micro.parser.project.Completeness;
import org.mono2micro.parser.repository.BuildSystem;
import org.mono2micro.parser.serialization.*;
import org.mono2micro.parser.validation.*;
import com.fasterxml.jackson.databind.node.*;

class IncompleteExternalClasspathIntegrationTest {
    // JDT retains a Windows JAR handle until VM exit; preserve the fixture as evidence.
    @TempDir(cleanup = org.junit.jupiter.api.io.CleanupMode.NEVER) Path temp;

    @Test void partialContextPreservesSitesLocalVisibilityAndNativeValidation() throws Exception {
        var request = fixture();
        var intake = new AuthorityBoundGradleIntake().inspect(request).intake();
        assertThat(intake.projectModel().buildUnits().getFirst().environment().completeness()).isEqualTo(Completeness.INCOMPLETE);
        assertThat(intake.buildMetadata().moduleDependencies().values().stream().mapToInt(List::size).sum()).isEqualTo(1);
        var bundle = ResolutionOnlyBuildUnitProjectionIntegrationTest.analyze(intake).bundle();
        assertThat(bundle.sourceFiles()).hasSize(4);
        assertThat(bundle.analysis().achievedMode().name()).isEqualTo("DEGRADED");
        assertThat(bundle.coverage().conserved()).isTrue();
        assertThat(bundle.coverage().silentLossCount()).isZero();
        var sites = bundle.invocationSites();
        assertThat(sites).hasSize(4);
        assertThat(sites).anySatisfy(site -> {
            assertThat(site.exactSourceSlice()).isEqualTo("local.Target.ok()");
            assertThat(site.declaredTarget().status().name()).isEqualTo("RESOLVED_LOCAL");
        });
        assertThat(sites).anySatisfy(site -> {
            assertThat(site.exactSourceSlice()).isEqualTo("hidden.Secret.touch()");
            assertThat(site.declaredTarget().status().name()).isIn("UNRESOLVED", "RECOVERED_PARTIAL");
        });
        assertThat(sites).anySatisfy(site -> {
            assertThat(site.exactSourceSlice()).isEqualTo("vendorCall()");
            assertThat(site.declaredTarget().status().name()).isIn("UNRESOLVED", "RECOVERED_PARTIAL");
        });
        assertThat(sites).anySatisfy(site -> {
            assertThat(site.exactSourceSlice()).isEqualTo("java.util.Arrays.asList(1)");
            assertThat(site.declaredTarget().status().name()).isEqualTo("RESOLVED_EXTERNAL");
        });
        var serializer = new BundleSerializer();
        var published = serializer.serializeTo(bundle, temp.resolve("canonical.json"));
        var json = serializer.readValidated(published.path());
        new SemanticReferentialIntegrityAuditor().validateCanonicalCandidate(published.path());
        ObjectNode missing = json.deepCopy();
        ((ArrayNode) missing.path("invocation_sites")).remove(0);
        assertThat(new JsonSemanticInvariantValidator().validate(missing).errors()).isNotEmpty();
        ObjectNode falseTarget = json.deepCopy();
        for (var site : falseTarget.path("invocation_sites")) if (site.path("exact_source_slice").asText().equals("local.Target.ok()"))
            ((ObjectNode) site.path("declared_target").path("target")).put("stable_id", "method:absent");
        assertThat(new JsonSemanticInvariantValidator().validate(falseTarget).errors()).isNotEmpty();
    }

    @Test void strictPolicyIdentityAndSuppliedArtifactIntegrityRemainFailClosed() throws Exception {
        var request = fixture();
        var context = request.externalDependencyContext();
        assertThatThrownBy(() -> new ExternalDependencyContext(ExternalDependencyContext.STRICT, context.dependencies()))
                .hasMessageContaining("Strict classpath");
        var strict = copy(request, null, request.classpath());
        assertThat(AuthorityBoundBuildRootSliceIntake.semanticKey(strict)).isNotEqualTo(request.semanticKey());
        var dropped = context.dependencies().stream().filter(d -> !d.coordinate().equals("fixture:available-test-api")).toList();
        assertThatThrownBy(() -> copy(request, new ExternalDependencyContext(ExternalDependencyContext.PARTIAL, dropped), request.classpath()))
                .hasMessageContaining("lacks a declaration");
        assertThatThrownBy(() -> copy(request, context, List.of())).isInstanceOf(RuntimeException.class);
        Path realArtifact = request.classpathRoot().resolve(request.classpath().getFirst().relativePath());
        Files.write(realArtifact, new byte[]{0}, StandardOpenOption.APPEND);
        assertThatThrownBy(() -> new AuthorityBoundGradleIntake().inspect(request)).hasMessageContaining("classpath entry differs");
        Files.delete(realArtifact);
        assertThatThrownBy(() -> new AuthorityBoundGradleIntake().inspect(strict)).hasMessageContaining("classpath entry differs");
    }

    private AuthorityBoundBuildRootSliceRequest fixture() throws Exception {
        Path repository=Files.createDirectories(temp.resolve("source"));
        Files.writeString(repository.resolve("settings.gradle"), "include 'app', 'lib', 'hidden-a', 'hidden-b'\n");
        Map<String,String> texts=Map.of(
            "app/src/Caller.java", "class Caller extends vendor.Missing { int run() { local.Target.ok(); hidden.Secret.touch(); java.util.Arrays.asList(1); return vendorCall(); } }",
            "lib/src/local/Target.java", "package local; public class Target { public static int ok() { return 1; } }",
            "hidden-a/src/hidden/Secret.java", "package hidden; public class Secret { public static void touch() {} }",
            "hidden-b/src/hidden/Secret.java", "package hidden; public class Secret { public static void touch() {} }");
        for(var entry:texts.entrySet()) {Path p=repository.resolve(entry.getKey());Files.createDirectories(p.getParent());Files.writeString(p,entry.getValue());}
        git(repository,"init");git(repository,"config","user.name","Fixture");git(repository,"config","user.email","fixture@example.invalid");git(repository,"add",".");git(repository,"commit","-m","fixture");
        Path cp=Files.createDirectories(temp.resolve("classpath"));
        Path actual=Path.of(Test.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        assertThat(Files.isRegularFile(actual)).isTrue();
        Path artifact=Files.copy(actual,cp.resolve(actual.getFileName()));
        var classpath=List.of(new AuthorityBoundBuildRootSliceRequest.ClasspathEntry(0,artifact.getFileName().toString(),Files.size(artifact),Hashing.sha256HexOfFile(artifact),"fixture:available-test-api"));
        var modules=new ArrayList<AuthorityBoundBuildRootSliceRequest.Module>();
        var sources=new ArrayList<AuthorityBoundBuildRootSliceRequest.SealedSource>();
        var dependencies=new ArrayList<ExternalDependencyContext.Dependency>();
        for(String module:List.of("app","lib","hidden-a","hidden-b")) {
            modules.add(new AuthorityBoundBuildRootSliceRequest.Module(module,module,"fixture",List.of(module+"/src"),8,List.of(0)));
            dependencies.add(new ExternalDependencyContext.Dependency(module,"fixture:available-test-api","MATERIALIZED","Actual JUnit API artifact used only by this fixture",List.of(module,"fixture:available-test-api"),"OBSERVED"));
        }
        dependencies.add(new ExternalDependencyContext.Dependency("app","vendor:missing:1","UNAVAILABLE","Explicit fixture missing input",List.of("app","vendor:missing:1"),"UNKNOWN"));
        for(String path:texts.keySet())sources.add(new AuthorityBoundBuildRootSliceRequest.SealedSource(path,path.split("/")[0],Files.size(repository.resolve(path)),Hashing.sha256HexOfFile(repository.resolve(path))));
        Path descriptor=repository.resolve("settings.gradle");
        var provisional=new AuthorityBoundBuildRootSliceRequest(repository,"fixture/source",git(repository,"rev-parse","HEAD"),git(repository,"rev-parse","HEAD^{tree}"),".",BuildSystem.GRADLE,"2.6",8,
            List.of(new AuthorityBoundBuildRootSliceRequest.SealedFile("settings.gradle",Files.size(descriptor),Hashing.sha256HexOfFile(descriptor))),modules,sources,cp,classpath,
            List.of(new AuthorityBoundBuildRootSliceRequest.ModuleDependency("app","lib")),AuthorityBoundBuildRootSliceRequest.GENERATED_SOURCE_POLICY,"0".repeat(64),new ExternalDependencyContext(ExternalDependencyContext.PARTIAL,dependencies));
        return copy(provisional,provisional.externalDependencyContext(),classpath);
    }
    private AuthorityBoundBuildRootSliceRequest copy(AuthorityBoundBuildRootSliceRequest r, ExternalDependencyContext context,List<AuthorityBoundBuildRootSliceRequest.ClasspathEntry> cp) {
        var p=new AuthorityBoundBuildRootSliceRequest(r.repositoryPath(),r.repositoryKey(),r.expectedCommit(),r.expectedGitTree(),r.buildRoot(),r.buildSystem(),r.buildToolVersion(),r.languageLevel(),r.descriptors(),r.modules(),r.sources(),r.classpathRoot(),cp,r.sameBuildDependencies(),r.generatedSourcePolicy(),r.semanticKey(),context);
        return new AuthorityBoundBuildRootSliceRequest(p.repositoryPath(),p.repositoryKey(),p.expectedCommit(),p.expectedGitTree(),p.buildRoot(),p.buildSystem(),p.buildToolVersion(),p.languageLevel(),p.descriptors(),p.modules(),p.sources(),p.classpathRoot(),p.classpath(),p.sameBuildDependencies(),p.generatedSourcePolicy(),AuthorityBoundBuildRootSliceIntake.semanticKey(p),context);
    }
    private String git(Path directory,String... args) throws Exception {
        var command=new ArrayList<String>();command.add("git");command.addAll(List.of(args));
        var process=new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true).start();
        String output=new String(process.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
        if(process.waitFor()!=0)throw new IllegalStateException(output);return output.strip();
    }
}
