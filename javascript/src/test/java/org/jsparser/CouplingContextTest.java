package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import org.jsparser.common.Hashing;
import org.jsparser.identity.Keys;

/** One physical lookup has production and test memberships; only production has a provider. */
class CouplingContextTest {
    static final Path ROOT=TestSupport.root();
    static final Map<String,String> SOURCE=new TreeMap<>(Map.of(
        "lookup.cjs","const mongoose=require('mongoose'); mongoose.model('Item');\n",
        "provider.cjs","const mongoose=require('mongoose'); const schema=new mongoose.Schema({}); mongoose.model('Item',schema);\n",
        "single.cjs","const mongoose=require('mongoose'); mongoose.model('Item');\n"));
    static ObjectNode bundle,sidecar;static Path run;static String hash,production,test;
    static ObjectNode profile(String purpose){return Json.obj("root",".","goal","COMMONJS","jsx",false,"realm","SERVER","purpose",purpose,"extensions",Json.arr(".cjs"),"directory_index",false,"aliases",Json.arr(),"adopt_jsconfig",false,"configuration_evidence",Json.arr());}
    @BeforeAll static void setup()throws Exception {
        run=Files.createTempDirectory(ROOT.resolve("output"),"context-setup-");Path input=Files.createDirectory(run.resolve("input"));ArrayNode rows=Json.arr();
        for(var e:SOURCE.entrySet()){Files.writeString(input.resolve(e.getKey()),e.getValue());rows.add(Json.obj("path",e.getKey(),"kind","FILE","raw_sha256",Hashing.sha256Hex(e.getValue())));}
        ObjectNode policy=Json.obj("route","PROJECT_ROOTS_R9","repository_key","bounded-collection:context-tiny-model","revision","source-defined","input_root",input.toString(),"roots",Json.arr("."),"content_manifest_sha256",Keys.hash(rows),"profiles",Json.arr(profile("PRODUCTION")),"memberships",Json.arr(Json.obj("pattern","lookup.cjs","profile",profile("TEST"))),"exclude",Json.arr(),"upstream",Json.arr(),"boundary","Tiny parser-owned data; no source execution");
        Path request=run.resolve("request.json");Json.writeNew(request,policy);
        var output=new DevelopmentAnalysis(ROOT,TestSupport.node()).analyze(new ProjectInventory(request));bundle=output.bundle();R4CoreTest.validate(bundle);
        hash=Hashing.sha256Hex(Json.bytes(bundle));sidecar=CouplingEvidence.create(bundle,hash);
        for(JsonNode c:R10CorrectionsTest.catalog(bundle).path("contexts")){if(c.path("purpose").asText().equals("PRODUCTION"))production=c.path("id").asText();if(c.path("purpose").asText().equals("TEST"))test=c.path("id").asText();}
        Json.writeNew(run.resolve("bundle.json"),bundle);Json.writeNew(run.resolve("coupling-evidence.json"),sidecar);Json.writeNew(run.resolve("input-bindings.json"),output.inputBindings());
        Json.writeNew(run.resolve("expectations.json"),Json.obj("lookup.cjs",Json.obj("PRODUCTION","provider.cjs conditional candidate","TEST","no provider; UNKNOWN activation"),"single.cjs",Json.obj("PRODUCTION","provider.cjs conditional candidate"),"physical_source_files",3,"lookup_memberships",2,"source_evaluation","NOT_EXECUTED"));
        Files.write(ROOT.resolve("target/test-output/context-setup/latest-context.json"),Json.bytes(Json.obj("path",run.toString())));
    }
    static JsonNode occurrence(JsonNode b,JsonNode r){return ComposedTest.find(b.path("invocation_sites"),"id",r.path("occurrence_id").asText());}
    static void associations(JsonNode candidate) {
        int shared=0,single=0;
        for(JsonNode r:candidate.path("records")){
            JsonNode call=occurrence(bundle,r);assertEquals("mongoose.model",call.path("lexical_descriptor").asText());assertEquals(call.path("file_id"),r.path("source_file_id"));assertEquals(call.path("context_id"),r.path("context_id"),"Sidecar must keep this exact invocation's context");
            String file=ComposedTest.find(bundle.path("source_files"),"id",r.path("source_file_id").asText()).path("path").asText();if(file.equals("lookup.cjs"))shared++;else {assertEquals("single.cjs",file);single++;}
            boolean supported=r.path("context_id").asText().equals(production);assertEquals(supported?1:0,r.path("target_candidates").size());assertEquals("UNKNOWN",r.path("runtime_dispatch").asText());assertEquals(supported?"CONDITIONAL":"UNKNOWN",r.path("activation").asText());
            if(supported){
                JsonNode target=r.path("target_candidates").get(0),providerFile=R9ProjectTest.file(bundle,"provider.cjs").path("id");assertEquals(providerFile,target.path("target_file_id"));assertEquals("PARTIAL",r.path("candidate_completeness").asText());assertEquals(1,target.path("evidence_refs").size());
                JsonNode proof=ComposedTest.find(R10CorrectionsTest.catalog(bundle).path("evidence"),"id",target.path("evidence_refs").get(0).asText());assertEquals(providerFile,proof.path("span").path("file_id"));assertEquals(SOURCE.get("provider.cjs").indexOf("mongoose.model"),proof.path("span").path("start_original_byte").asInt());
                JsonNode providerUnit=R4CoreTest.payload(bundle,"provider.cjs").path("parse_units").get(0);assertEquals(production,providerUnit.path("context_id").asText());assertTrue(NativeFinalization.strings(proof.path("input_ids")).contains(providerUnit.path("id").asText()));
            }else {assertEquals(test,r.path("context_id").asText());assertEquals("UNENUMERATED",r.path("candidate_completeness").asText());}
        }
        assertEquals(2,shared);assertEquals(1,single);
    }
    @Test void membershipsKeepTheirOwnOccurrenceAndProviderProof() {
        assertEquals(3,bundle.path("source_files").size());assertEquals(2,R4CoreTest.payload(bundle,"lookup.cjs").path("parse_units").size());assertNotEquals(production,test);associations(sidecar);CouplingEvidence.validate(sidecar,bundle,hash);
    }
    @Test void irrelevantEnumerationOrderCannotSwitchAttribution()throws Exception {
        ObjectNode reversed=bundle.deepCopy();for(JsonNode e:reversed.path("extensions")){JsonNode p=e.path("payload");for(String key:List.of("parse_units","evidence","memberships"))if(p.has(key))reverse((ArrayNode)p.path(key));}reverse((ArrayNode)reversed.path("extensions"));
        ObjectNode other=CouplingEvidence.create(reversed,Hashing.sha256Hex(Json.bytes(reversed)));assertEquals(sidecar.path("records"),other.path("records"));assertEquals(sidecar.path("coverage"),other.path("coverage"));associations(other);
    }
    static void reverse(ArrayNode rows){List<JsonNode> list=new ArrayList<>();rows.forEach(list::add);Collections.reverse(list);rows.removeAll();list.forEach(rows::add);}
    static void reidentify(ObjectNode r){r.put("id","coupling:"+Hashing.sha256Hex(Json.bytes(Json.arr(CouplingEvidence.VERSION,DevelopmentAnalysis.PROFILE,r.path("rule_id"),r.path("context_id"),r.path("occurrence_id"),r.path("kind")))));}
    @Test void wrongExistingContextAndBorrowedProviderEvidenceAreRejected()throws Exception {
        ArrayNode results=Json.arr();
        for(String mutation:List.of("context","occurrence","source-file","provider-context")){
            ObjectNode bad=sidecar.deepCopy();ObjectNode r=(ObjectNode)bad.path("records").get(0);
            if(mutation.equals("context")){r.put("context_id",r.path("context_id").asText().equals(production)?test:production);reidentify(r);}
            else if(mutation.equals("occurrence")){JsonNode other=sidecar.path("records").get(1);r.set("occurrence_id",other.path("occurrence_id"));reidentify(r);}
            else if(mutation.equals("source-file"))r.set("source_file_id",R9ProjectTest.file(bundle,"provider.cjs").path("id"));
            else {ObjectNode unsupported=null;JsonNode supported=null;for(JsonNode row:bad.path("records"))if(row.path("context_id").asText().equals(test))unsupported=(ObjectNode)row;else supported=row;unsupported.set("target_candidates",supported.path("target_candidates").deepCopy());unsupported.put("candidate_completeness","PARTIAL");unsupported.put("activation","CONDITIONAL");}
            var error=assertThrows(IllegalArgumentException.class,()->CouplingEvidence.validate(bad,bundle,hash),mutation);results.add(Json.obj("mutation",mutation,"rejected",true,"cause",error.getMessage()));
        }
        Json.writeNew(run.resolve("negative-results.json"),results);
        ObjectNode missing=bundle.deepCopy();for(JsonNode e:R10CorrectionsTest.catalog(missing).path("evidence"))if(e.path("rule_id").asText().equals("mongoose-model-r3-v1"))Json.removeIf((ArrayNode)e.path("input_ids"),id->id.asText().startsWith("parse-unit:"));
        var error=assertThrows(IllegalArgumentException.class,()->CouplingEvidence.create(missing,Hashing.sha256Hex(Json.bytes(missing))));assertEquals("COUPLING_PARSE_PROVENANCE_UNESTABLISHED",error.getMessage());
        Json.writeNew(run.resolve("missing-provenance.json"),Json.obj("rejected",true,"cause",error.getMessage(),"context_guessed",false));
    }
}
