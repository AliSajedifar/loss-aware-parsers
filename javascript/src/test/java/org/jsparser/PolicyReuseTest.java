package org.jsparser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import org.jsparser.identity.Keys;
import org.jsparser.common.Hashing;

class PolicyReuseTest {
    static final Path ROOT=TestSupport.root();static Path run,request;
    static Path evidence(){return ROOT.resolve(System.getProperty("policy.id.evidence","target/test-output/policy-id-efficiency/development"));}
    static ObjectNode profile(String root,boolean index){return Json.obj("root",root,"goal","COMMONJS","jsx",false,"realm","SERVER","purpose","PRODUCTION","extensions",Json.arr(".cjs",".js"),"directory_index",index,"aliases",Json.arr(Json.obj("match_kind","EXACT","pattern","@pick","replacements",Json.arr(root.equals(".")?"provider.cjs":"pkg/provider.cjs"))),"adopt_jsconfig",true,"configuration_evidence",Json.arr(),"literal_configurations",Json.arr("tiny.config.js"));}
    @BeforeAll static void setup()throws Exception {
        run=Files.createTempDirectory(ROOT.resolve("output"),"policy-reuse-");Path input=Files.createDirectory(run.resolve("input"));
        Map<String,String> files=new TreeMap<>(Map.of("package.json","{\"dependencies\":{\"outside\":\"1\"},\"_moduleAliases\":{\"@manifest\":\"provider.cjs\"}}","entry.cjs","const x=require('@pick'); x();\n","provider.cjs","module.exports=function first() {};\n","pkg/package.json","{\"name\":\"child\"}","pkg/entry.cjs","const x=require('@pick'); x();\n","pkg/provider.cjs","module.exports=function second() {};\n","tiny.config.js","module.exports={resolve:{alias:{'@literal':'./provider.cjs'}}};","jsconfig.json","{\"compilerOptions\":{\"paths\":{\"@js\":[\"provider.cjs\"]}}}"));
        ArrayNode rows=Json.arr();for(var e:files.entrySet()){Path p=input.resolve(e.getKey());Files.createDirectories(p.getParent());Files.writeString(p,e.getValue());rows.add(Json.obj("path",e.getKey(),"kind","FILE","raw_sha256",Hashing.sha256Hex(e.getValue())));}
        ObjectNode policy=Json.obj("route","PROJECT_ROOTS_R9","repository_key","bounded-collection:policy-reuse","revision","tiny-source","input_root",input.toString(),"roots",Json.arr("."),"content_manifest_sha256",Keys.hash(rows),"profiles",Json.arr(profile(".",true),profile("pkg",false)),"memberships",Json.arr(),"exclude",Json.arr(),"upstream",Json.arr());
        request=run.resolve("request.json");Json.writeNew(request,policy);Files.createDirectories(evidence());Files.write(evidence().resolve("fixture-location.json"),Json.bytes(Json.obj("path",run.toString())));
    }
    @Test void exactResolverAndEvidenceValuesUseOneScopedPolicyBuild()throws Exception {
        ArrayNode results=Json.arr();
        for(int count:List.of(4,8,16)){
            ProjectInventory inventory=new ProjectInventory(request);var cache=inventory.computations();ArrayNode sameDestination=Json.arr(),oldDestination=Json.arr();Set<String> known=new HashSet<>();Keys destinationKeys=new Keys();var oldWork=new LegacyResolverReference.Work();
            for(int i=0;i<count;i++){
                String file=i%2==0?"entry.cjs":"pkg/entry.cjs";JsonNode selection=inventory.policy.path("profiles").get(i%2);
                ArrayNode oldEvidence=Json.arr(),actualEvidence=Json.arr();ObjectNode expected=LegacyResolverReference.resolver(inventory,file,selection,new Keys(),oldEvidence,oldWork);
                ObjectNode actual=cache.resolver(file,selection,new Keys(),actualEvidence,new HashSet<>());assertArrayEquals(Json.bytes(expected),Json.bytes(actual));assertArrayEquals(Json.bytes(oldEvidence),Json.bytes(actualEvidence));
                assertTrue(actualEvidence.get(0).path("semantic_key").asText().contains(Json.canonical(inventory.scientific())),"Full scientific anchor text remains published");
                ObjectNode independent=cache.resolver(file,selection,destinationKeys,sameDestination,known);assertEquals(expected,independent);independent.removeAll();actualEvidence.removeAll();actual.removeAll();
                assertEquals(expected,LegacyResolverReference.resolver(inventory,file,selection,new Keys(),oldDestination,oldWork));assertEquals(oldDestination,sameDestination);
                assertEquals(expected,LegacyResolverReference.resolver(inventory,file,selection,new Keys(),Json.arr(),oldWork));
                assertEquals(expected,cache.resolver(file,selection,new Keys(),Json.arr(),new HashSet<>()));
            }
            ObjectNode work=cache.work();assertEquals(1,work.path("scientific_builds").asInt());assertEquals(1,work.path("scientific_canonicalizations").asInt());assertEquals(2,work.path("resolver_misses").asInt());assertEquals(2,work.path("dependency_hash_builds").asInt());assertEquals(3,sameDestination.size());
            assertEquals(count*3,oldWork.resolverBuilds);assertEquals(count*3+2,oldWork.scientificBuilds);
            assertEquals(oldWork.evidenceInsertions,work.path("evidence_insertions").asLong());
            results.add(Json.obj("requests",count,"actual_calls",count*3,"old_measured",oldWork.report(),"new_measured",work,"exact_resolver_and_evidence_bytes_equal",true,"two_bases_and_profiles",true));
        }
        Files.write(evidence().resolve("policy-work.json"),Json.bytes(results));
    }
    @Test void changedInputsRekeyFreshScopesWithoutChangingImporterBytes()throws Exception {
        ProjectInventory inventory=new ProjectInventory(request);String importer=Hashing.sha256Hex(inventory.bytes.get("entry.cjs"));Path physical=run.resolve("input/entry.cjs");var time=Files.getLastModifiedTime(physical);ArrayNode changes=Json.arr();
        var frozenScope=inventory.computations();JsonNode frozenSelection=inventory.selection("entry.cjs").deepCopy();ObjectNode frozenResult=frozenScope.resolver("entry.cjs",frozenSelection,new Keys(),Json.arr(),new HashSet<>()),previous=frozenResult;
        for(String change:List.of("ordered-profile","literal-configuration","manifest","provider-membership")){
            if(change.equals("ordered-profile"))((ArrayNode)inventory.selection("entry.cjs").path("aliases")).insert(0,Json.obj("match_kind","EXACT","pattern","@pick","replacements",Json.arr("pkg/provider.cjs")));
            if(change.equals("literal-configuration"))inventory.bytes.put("tiny.config.js","module.exports={resolve:{alias:{'@literal':'./pkg/provider.cjs'}}};".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            if(change.equals("manifest"))((ObjectNode)inventory.manifests.get(".").path("dependencies")).put("added","2");
            if(change.equals("provider-membership")){inventory.bytes.put("added.cjs","export const added=1;".getBytes());inventory.inventory.add(Json.obj("path","added.cjs","kind","FILE","raw_sha256",Hashing.sha256Hex(inventory.bytes.get("added.cjs")))) ;inventory.policy.put("content_manifest_sha256",Keys.hash(inventory.inventory));}
            var scope=inventory.computations();ArrayNode a=Json.arr(),b=Json.arr();ObjectNode actual=scope.resolver("entry.cjs",inventory.selection("entry.cjs"),new Keys(),a,new HashSet<>()),expected=LegacyResolverReference.resolver(inventory,"entry.cjs",inventory.selection("entry.cjs"),new Keys(),b);
            assertEquals(expected,actual);assertEquals(b,a);assertNotEquals(previous.path("id"),actual.path("id"),change);assertEquals(importer,Hashing.sha256Hex(inventory.bytes.get("entry.cjs")));assertEquals(time,Files.getLastModifiedTime(physical));
            assertEquals(actual,inventory.resolver("entry.cjs",new Keys(),Json.arr()),"Ordinary mutable API must see current inputs");previous=actual;changes.add(Json.obj("change",change,"rekeyed",true,"old_reference_equal",true,"importer_unchanged",true));
            assertEquals(frozenResult,frozenScope.resolver("entry.cjs",frozenSelection,new Keys(),Json.arr(),new HashSet<>()),"An explicit snapshot keeps its captured inputs");
        }
        ObjectNode leaked=inventory.computations().scientific();leaked.removeAll();assertFalse(inventory.scientific().isEmpty());
        Files.write(evidence().resolve("invalidation.json"),Json.bytes(changes));
    }
    @Test void tinyNativeTargetsAndContextInvalidationMatchLiveReference()throws Exception {
        ProjectInventory inventory=new ProjectInventory(request);ArrayNode observations=Json.arr();String originalHash=Hashing.sha256Hex(inventory.bytes.get("entry.cjs"));var stamp=Files.getLastModifiedTime(run.resolve("input/entry.cjs"));String previousContext=null;
        for(int variant=0;variant<2;variant++){
            if(variant==1)((ObjectNode)inventory.selection("entry.cjs").path("aliases").get(0)).set("replacements",Json.arr("pkg/provider.cjs"));
            var output=new DevelopmentAnalysis(ROOT,TestSupport.node()).analyze(inventory);ObjectNode bundle=output.bundle();R4CoreTest.validate(bundle);ProjectValidation.validate(bundle,inventory);
            R9ProjectTest.moduleTarget(bundle,"entry.cjs","@pick",variant==0?"provider.cjs":"pkg/provider.cjs");R9ProjectTest.moduleTarget(bundle,"pkg/entry.cjs","@pick","pkg/provider.cjs");
            JsonNode module=R9ProjectTest.module(bundle,"entry.cjs","@pick");String context=module.path("context_id").asText();if(previousContext!=null)assertNotEquals(previousContext,context);previousContext=context;
            JsonNode catalog=R10CorrectionsTest.catalog(bundle);assertEquals(Json.canonical(inventory.scientific()),catalog.path("scientific_configuration").path("project_policy").asText());int checked=0;ArrayNode checkedRecords=Json.arr();
            for(String file:List.of("entry.cjs","pkg/entry.cjs")){
                ArrayNode evidence=Json.arr();ObjectNode old=LegacyResolverReference.resolver(inventory,file,inventory.selection(file),new Keys(),evidence);
                // The native finalizer sorts declared sets; apply that unchanged stage to reference records.
                NativeValidation.normalizeSets(old);NativeValidation.normalizeSets(evidence);
                assertEquals(old,ComposedTest.find(catalog.path("resolver_profiles"),"id",old.path("id").asText()));for(JsonNode e:evidence)assertEquals(e,ComposedTest.find(catalog.path("evidence"),"id",e.path("id").asText()));checked++;
                checkedRecords.add(Json.obj("file",file,"resolver",old,"evidence",evidence));
            }
            assertEquals(originalHash,Hashing.sha256Hex(inventory.bytes.get("entry.cjs")));assertEquals(stamp,Files.getLastModifiedTime(run.resolve("input/entry.cjs")));
            observations.add(Json.obj("variant",variant,"source_files",bundle.path("source_files").size(),"context",context,"expected_provider",variant==0?"provider.cjs":"pkg/provider.cjs","reference_resolvers_checked",checked,"full_resolver_and_evidence_equal",true,"importer_unchanged",true,"checked_records",checkedRecords,"input_bindings",output.inputBindings()));
        }
        Files.write(evidence().resolve("native-policy-equivalence.json"),Json.bytes(observations));
    }
}
