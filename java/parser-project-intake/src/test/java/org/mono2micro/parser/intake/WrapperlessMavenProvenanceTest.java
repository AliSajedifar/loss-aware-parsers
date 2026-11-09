package org.mono2micro.parser.intake;
import static org.assertj.core.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.scope.SourceRole;

class WrapperlessMavenProvenanceTest {
 @TempDir Path temp;
 private PinnedMavenExecution direct() throws Exception {
   Path home=temp.resolve("distribution with spaces");
   var files=Map.of("bin/mvn.cmd","neutral launcher fixture", "lib/maven-core-1.jar","neutral archive fixture");
   Path archive=temp.resolve("apache-maven-1-bin.zip");
   try(var zip=new ZipOutputStream(Files.newOutputStream(archive))) {
     for(var row:files.entrySet()) {
       Path p=home.resolve(row.getKey());Files.createDirectories(p.getParent());Files.writeString(p,row.getValue());
       zip.putNextEntry(new ZipEntry("apache-maven-1/"+row.getKey()));zip.write(Files.readAllBytes(p));zip.closeEntry();
     }
   }
   Path settings=Files.writeString(temp.resolve("settings.xml"),"<settings/>");
   Path exe=home.resolve("bin/mvn.cmd");
   return new PinnedMavenExecution(exe,Hashing.sha256HexOfFile(exe),archive,Hashing.sha256HexOfFile(archive),
     settings,Hashing.sha256HexOfFile(settings),settings,Hashing.sha256HexOfFile(settings),
     PinnedMavenExecution.DistributionProvenance.EXPLICIT_DIRECT);
 }
 private RepositoryIntakeRequest request(PinnedMavenExecution d) throws Exception {
   Path repo=Files.createDirectories(temp.resolve("repository"));Files.writeString(repo.resolve("pom.xml"),"<project/>");
   return new RepositoryIntakeRequest(repo,"neutral","a".repeat(40),"pom.xml",
     new SourceScope(List.of(new SourceRootSpec("src/main/java",SourceRole.PRODUCTION)),List.of(),"UTF-8"),
     new IntakeEnvironmentControls(Path.of(System.getProperty("java.home")),temp.resolve("cache"),temp.resolve("home"),"en-US","UTC","UTF-8",1000,true,d));
 }
 @Test void wrapperlessEvidenceAndManifestRoundTripWithoutInventedWrapperHashes() throws Exception {
   var d=direct();var evidence=MavenProjectIntake.toolEvidence(request(d));
   assertThat(evidence.wrapperPropertiesSha256()).isNull();assertThat(evidence.wrapperJarSha256()).isNull();
   String h=d.distributionSha256();var artifacts=List.<MavenArtifactEntry>of();var resolution=List.<MavenResolutionArtifactEntry>of();
   String closure=MavenProjectManifest.calculateResolutionArtifactHash(resolution);
   String model=MavenProjectManifest.calculateModelHash("g:a:1",8,"1","21","vendor",h,h,closure);
   var m=new MavenProjectManifest("pom.xml","g:a:1",8,"1","21","vendor",null,null,evidence.distributionUrl(),h,h,h,model,
     MavenProjectManifest.calculateClasspathHash(artifacts),artifacts,closure,resolution,d);
   var json=new com.fasterxml.jackson.databind.ObjectMapper();
   assertThat(json.readValue(json.writeValueAsBytes(m),MavenProjectManifest.class)).isEqualTo(m);
   assertThatThrownBy(()->new MavenProjectManifest("pom.xml","g:a:1",8,"1","21","vendor",h,null,evidence.distributionUrl(),h,h,h,model,
     MavenProjectManifest.calculateClasspathHash(artifacts),artifacts,closure,resolution,d)).hasMessageContaining("cannot contain wrapper hashes");
 }
 @Test void declaredWrapperCannotBeBypassedAndLegacyDirectStillRequiresIt() throws Exception {
   var d=direct();var r=request(d);Path wrapper=r.repositoryPath().resolve(".mvn/wrapper");Files.createDirectories(wrapper);
   Files.writeString(wrapper.resolve("maven-wrapper.properties"),"distributionUrl=https://example.invalid/apache-maven-1-bin.zip\n");
   assertThatThrownBy(()->MavenProjectIntake.toolEvidence(r)).hasMessageContaining("cannot replace declared wrapper");
   var legacy=new PinnedMavenExecution(d.executable(),d.executableSha256(),d.distributionArchive(),d.distributionSha256(),d.userSettings(),d.userSettingsSha256(),d.globalSettings(),d.globalSettingsSha256());
   assertThat(MavenProjectIntake.toolEvidence(request(legacy)).wrapperPropertiesSha256()).isNotNull();
   Files.writeString(wrapper.resolve("maven-wrapper.properties"),"distributionUrl=https://example.invalid/wrong.zip\n");
   assertThatThrownBy(()->MavenProjectIntake.toolEvidence(request(legacy))).hasMessageContaining("differs from the declared");
   Files.delete(wrapper.resolve("maven-wrapper.properties"));
   assertThatThrownBy(()->MavenProjectIntake.toolEvidence(request(legacy))).hasMessageContaining("No pinned Maven wrapper");
 }
 @Test void changedInstalledDistributionAndSettingsAreRejectedBeforeMetadata() throws Exception {
   var d=direct();var r=request(d);
   Files.writeString(d.executable().getParent().getParent().resolve("lib/maven-core-1.jar"),"altered");
   assertThatThrownBy(()->MavenProjectIntake.toolEvidence(r)).hasMessageContaining("distribution bytes differ");
   Files.writeString(d.userSettings(),"changed settings");
   assertThatThrownBy(()->MavenProjectIntake.toolEvidence(r)).hasMessageContaining("hash mismatch");
 }
 @Test void missingOrWrongPinsCannotCreateExplicitDirectProvenance() throws Exception {
   var d=direct();
   assertThatThrownBy(()->new PinnedMavenExecution(d.executable(),"0".repeat(64),d.distributionArchive(),d.distributionSha256(),d.userSettings(),d.userSettingsSha256(),d.globalSettings(),d.globalSettingsSha256(),d.distributionProvenance())).hasMessageContaining("hash mismatch");
   Files.delete(d.distributionArchive());
   assertThatThrownBy(()->MavenProjectIntake.toolEvidence(request(d))).hasMessageContaining("hash mismatch");
 }
 @Test void wrapperLauncherEvidenceStillRequiresItsJarAndExplicitSelectionRejectsExtraFiles() throws Exception {
   var d=direct();var r=request(null);Path wrapper=r.repositoryPath().resolve(".mvn/wrapper");Files.createDirectories(wrapper);
   Files.writeString(wrapper.resolve("maven-wrapper.properties"),"distributionUrl=https://example.invalid/apache-maven-1-bin.zip\n");
   assertThatThrownBy(()->MavenProjectIntake.toolEvidence(r)).hasMessageContaining("wrapper JAR is required");
   Files.writeString(wrapper.resolve("maven-wrapper.jar"),"neutral wrapper fixture");
   assertThat(MavenProjectIntake.toolEvidence(r).wrapperJarSha256()).isNotNull();
   Files.writeString(d.executable().getParent().getParent().resolve("lib/extra.jar"),"unbound fixture");
   assertThatThrownBy(()->MavenProjectIntake.toolEvidence(request(d))).hasMessageContaining("unbound installed files");
 }
 @Test void wrapperlessMetadataDoesNotInheritAnAncestorMavenProject() throws Exception {
   var r=request(direct());Files.createDirectories(temp.resolve(".mvn/wrapper"));
   Files.writeString(temp.resolve(".mvn/wrapper/maven-wrapper.properties"),"unrelated ancestor");
   assertThat(MavenProjectIntake.metadataProjectRoot(r)).isEqualTo(r.repositoryPath());
   assertThat(MavenProjectIntake.toolEvidence(r).wrapperPropertiesSha256()).isNull();
 }
}
