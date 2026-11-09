package org.jsparser;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

class R4CoreTest {
    static final Path ROOT=TestSupport.root();
    static final String ACCESS="let n=0; n=1; n+=2; n++; ++n; n--; --n; const object={}; const key='value'; object[key]+=n; delete object[key]; typeof n; function invoke() {} invoke(); invoke?.(); class Box {} new Box(); object[key]?.(n);";
    static DevelopmentAnalysis.Input input(String path,String text){return new DevelopmentAnalysis.Input(path,text.getBytes(StandardCharsets.UTF_8),"MODULE",false,".");}
    static DevelopmentAnalysis.Output analyze(DevelopmentAnalysis.Input... inputs)throws Exception{return new DevelopmentAnalysis(ROOT,TestSupport.node()).analyze("r4:tiny-controls","source-defined",List.of(inputs));}
    static JsonNode schema()throws Exception{return Json.read(ROOT.resolve("src/main/resources/contracts/rc1/javascript-bundle-0.1.0-rc1.schema.json"),1048576);}
    static ObjectNode payload(JsonNode b,String name){String id=ComposedTest.find(b.path("source_files"),"path",name).path("id").asText();for(JsonNode e:b.path("extensions"))if(e.path("payload").path("source_file_id").asText().equals(id))return (ObjectNode)e.path("payload");throw new AssertionError(name);}
    static void validate(ObjectNode b)throws Exception{NativeValidation.canonicalOrder(b);NativeValidation.validate(b,schema());}
    static JsonNode reference(JsonNode p,int start,int end){for(JsonNode r:p.path("references"))if(r.path("span").path("start_original_byte").asInt()==start&&r.path("span").path("end_original_byte").asInt()==end)return r;throw new AssertionError("Missing reference at "+start+":"+end);}
    static void role(JsonNode p,String operation,String token,String expected){int start=ACCESS.indexOf(operation)+operation.indexOf(token);assertTrue(ACCESS.contains(operation));assertEquals(expected,reference(p,start,start+token.length()).path("access").asText(),operation+" / "+token);}
    @Test void accessRolesFollowPositionAndOperator()throws Exception {
        ObjectNode b=analyze(input("access.js",ACCESS)).bundle();validate(b);JsonNode p=payload(b,"access.js");
        role(p,"n=1","n","WRITE");role(p,"n+=2","n","READ_WRITE");
        for(String op:List.of("n++","++n","n--","--n"))role(p,op,"n","READ_WRITE");
        role(p,"object[key]+=n","object[key]","READ_WRITE");role(p,"object[key]+=n","object","READ");role(p,"object[key]+=n","key","READ");role(p,"object[key]+=n","n","READ");
        role(p,"delete object[key]","object[key]","DELETE");role(p,"typeof n","n","TYPEOF");
        role(p,"invoke();","invoke","CALL");role(p,"invoke?.();","invoke","CALL");role(p,"new Box()","Box","CONSTRUCT");
        role(p,"object[key]?.(n)","object[key]","CALL");role(p,"object[key]?.(n)","object","READ");role(p,"object[key]?.(n)","key","READ");role(p,"object[key]?.(n)","n","READ");
        ObjectNode mutated=p.deepCopy();((ObjectNode)reference(mutated,ACCESS.indexOf("n++"),ACCESS.indexOf("n++")+1)).put("access","READ");assertThrows(AssertionError.class,()->role(mutated,"n++","n","READ_WRITE"));
    }
    @Test void actualParseStatusIsIndependentOfQualification()throws Exception {
        var out=ComposedTest.run("R4CoreTest.actualParseStatusIsIndependentOfQualification");ObjectNode b=out.bundle();validate(b);
        Files.createDirectories(ROOT.resolve("target/test-output/r4"));Files.write(ROOT.resolve("target/test-output/r4/status-test-bindings.json"),Json.bytes(out.inputBindings()));
        assertEquals("DEGRADED",b.path("analysis").path("achieved_mode").asText());
        for(JsonNode f:b.path("source_files"))assertEquals("PARSED_FULL",f.path("parse_status").asText());
        for(JsonNode e:b.path("extensions"))for(JsonNode u:e.path("payload").path("parse_units")) {assertEquals("PARSED_FULL",u.path("parse_status").asText());assertTrue(u.path("coverage_complete").asBoolean(),"R13 discharged the historical blanket process warning; source coverage is complete");}
        JsonNode capture=payload(b,"lib.js").path("captures").get(0);ArrayNode path=Json.arr("scope:z","scope:a","scope:m");((ObjectNode)capture).set("crossed_scope_ids",path.deepCopy());NativeValidation.canonicalOrder(b);assertEquals(path,capture.path("crossed_scope_ids"),"Lexical paths must never be sorted");
        assertEquals("PARTIAL",payload(b,"Widget.vue").path("container_coverage").asText());
    }
    @Test void mixedParseFailureSurvivesNativeValidation()throws Exception {
        ObjectNode b=analyze(input("valid.js","export function keep() { return 1; }"),input("broken.js","export function broken( {")).bundle();validate(b);
        assertNotNull(ComposedTest.executable(b,"keep"));assertEquals("PARSED_FULL",ComposedTest.find(b.path("source_files"),"path","valid.js").path("parse_status").asText());
        JsonNode broken=ComposedTest.find(b.path("source_files"),"path","broken.js"),unit=payload(b,"broken.js").path("parse_units").get(0);
        assertEquals("PARSED_FAILED",broken.path("parse_status").asText());assertEquals("PARSED_FAILED",unit.path("parse_status").asText());assertFalse(unit.has("program_entity_id"));assertFalse(unit.path("diagnostic_ids").isEmpty());
        ObjectNode wrong=b.deepCopy();((ObjectNode)payload(wrong,"broken.js").path("parse_units").get(0)).put("program_entity_id","program:"+"0".repeat(64));assertThrows(Exception.class,()->NativeValidation.validate(wrong,schema()));
        ObjectNode wrongStatus=b.deepCopy();((ObjectNode)payload(wrongStatus,"broken.js").path("parse_units").get(0)).put("parse_status","PARSED_FULL");assertThrows(Exception.class,()->NativeValidation.validate(wrongStatus,schema()));
        for(JsonNode f:payload(b,"broken.js").path("coverage_families"))if(f.path("family").asText().equals("JS.REFERENCE")){assertEquals("PARTIAL",f.path("denominator_status").asText());assertFalse(f.path("unobservable_region_ids").isEmpty());}
    }
    @Test void deferredClassFieldRetainsWrittenSlotAndFollowingMethod()throws Exception {
        ObjectNode b=analyze(input("class.js","class Box { value = 1; read() { return 1; } }")).bundle();validate(b);
        JsonNode p=payload(b,"class.js"),method=ComposedTest.executable(b,"read"),property=ComposedTest.find(p.path("property_occurrences"),"exact_source_slice","read() { return 1; }");
        assertEquals(1,property.path("ordinal").asInt());assertEquals(method.path("owner_id"),property.path("owner_id"));assertEquals(2,p.path("ordered_sequences").get(0).path("member_ids").size());
        assertTrue(p.path("parse_units").get(0).path("coverage_complete").asBoolean(),"R13 process qualification no longer invents source loss");assertEquals("PARSED_FULL",p.path("parse_units").get(0).path("parse_status").asText());assertEquals(1,b.path("fields").size());
        JsonNode field=ComposedTest.find(p.path("property_occurrences"),"exact_source_slice","value = 1;");assertEquals(0,field.path("ordinal").asInt());assertEquals("EMITTED",event(b,field.path("id").asText()).path("terminal_state").asText());assertTrue(event(b,field.path("id").asText()).path("diagnostic_ids").isEmpty());
        ObjectNode broken=b.deepCopy();((ObjectNode)ComposedTest.find(payload(broken,"class.js").path("property_occurrences"),"exact_source_slice","read() { return 1; }")).put("ordinal",0);assertThrows(Exception.class,()->NativeValidation.validate(broken,schema()));
    }
    static JsonNode event(JsonNode b,String fact){for(JsonNode e:b.path("coverage").path("events"))for(JsonNode f:e.path("output_fact_ids"))if(f.asText().equals(fact))return e;throw new AssertionError("No event for "+fact);}
    static void unresolvedEvent(JsonNode b,JsonNode fact,String field){JsonNode e=event(b,fact.path("id").asText());assertEquals("EMITTED_UNRESOLVED",e.path("terminal_state").asText());for(JsonNode d:fact.path(field).path("diagnostic_ids"))assertTrue(e.path("diagnostic_ids").toString().contains(d.asText()));}
    @Test void finalOracleEventsMatchActualStaticResolution()throws Exception {
        ObjectNode b=ComposedTest.run("R4CoreTest.finalOracleEventsMatchActualStaticResolution").bundle();validate(b);
        JsonNode base=payload(b,"lib.js").path("structural_relations").get(0),cjs=ComposedTest.find(payload(b,"legacy.cjs").path("references"),"exact_source_slice","module.exports");
        unresolvedEvent(b,base,"resolution");unresolvedEvent(b,cjs,"resolution");
        for(JsonNode site:b.path("invocation_sites"))if(site.path("exact_callee_slice").asText().equals("callback"))unresolvedEvent(b,site,"declared_target");else {assertEquals("EMITTED",event(b,site.path("id").asText()).path("terminal_state").asText());assertEquals("UNKNOWN",site.path("runtime_dispatch").path("status").asText());}
        ObjectNode callback=(ObjectNode)ComposedTest.find(b.path("invocation_sites"),"exact_callee_slice","callback");
        ObjectNode stale=b.deepCopy();ObjectNode staleEvent=(ObjectNode)event(stale,callback.path("id").asText());staleEvent.put("terminal_state","EMITTED");staleEvent.set("diagnostic_ids",Json.arr());assertThrows(Exception.class,()->NativeValidation.validate(stale,schema()));
        ObjectNode missing=b.deepCopy();((ObjectNode)event(missing,callback.path("id").asText())).set("diagnostic_ids",Json.arr());assertThrows(Exception.class,()->NativeValidation.validate(missing,schema()));
        ObjectNode unsorted=b.deepCopy();((ObjectNode)unsorted.path("source_files").get(0)).set("requirement_refs",Json.arr("JSR-VAL-001","JSR-ID-001","JSR-ID-001"));assertThrows(Exception.class,()->NativeValidation.validate(unsorted,schema()));
        byte[] original=Json.bytes(b);JsonNode unresolved=callback.path("declared_target").deepCopy();String diagnostic=unresolved.path("diagnostic_ids").get(0).asText();JsonNode diagnosticRecord=ComposedTest.find(b.path("diagnostics"),"diagnostic_id",diagnostic).deepCopy();
        JsonNode candidateBefore=event(b,callback.path("id").asText()).path("candidate_id");int denominator=b.path("coverage").path("observed_candidates").asInt();
        ObjectNode resolved=(ObjectNode)unresolved.deepCopy();resolved.put("status","RESOLVED_LOCAL");resolved.put("candidate_completeness","COMPLETE");resolved.remove("cause_code");resolved.set("diagnostic_ids",Json.arr());resolved.set("target",Json.obj("reference_kind","LOCAL","stable_id",ComposedTest.executable(b,"identity").path("id"),"descriptor","identity"));callback.set("declared_target",resolved);
        NativeFinalization.refresh(b);validate(b);assertEquals("EMITTED",event(b,callback.path("id").asText()).path("terminal_state").asText());assertFalse(b.path("diagnostics").toString().contains(diagnostic));assertEquals(candidateBefore,event(b,callback.path("id").asText()).path("candidate_id"));assertEquals(denominator,b.path("coverage").path("observed_candidates").asInt());
        ObjectNode missingMirror=b.deepCopy();Json.removeIf((ArrayNode)missingMirror.path("relations"),r->r.path("source_occurrence_id").equals(callback.path("id")));assertThrows(Exception.class,()->NativeValidation.validate(missingMirror,schema()));
        callback.set("declared_target",unresolved);((ArrayNode)b.path("diagnostics")).add(diagnosticRecord);NativeFinalization.refresh(b);validate(b);unresolvedEvent(b,callback,"declared_target");assertArrayEquals(original,Json.bytes(b),"Round-trip resolution change must leave no stale effects");
    }
    static Path cli(Path base,String name,DevelopmentAnalysis.Input... inputs)throws Exception {
        Path source=Files.createDirectory(base.resolve(name+"-inputs"));ArrayNode files=Json.arr();
        for(var in:inputs){Files.write(source.resolve(in.path()),in.bytes());files.add(Json.obj("path",in.path(),"source_path",in.path(),"sha256",org.jsparser.common.Hashing.sha256Hex(in.bytes()),"goal",in.goal(),"jsx",in.jsx(),"base",in.base()));}
        Path manifest=base.resolve(name+"-manifest.json");Json.writeNew(manifest,Json.obj("repository_key","r4:"+name,"revision","source-defined","input_root",source.toString(),"files",files));return manifest;
    }
    @Test void cliRetainsMixedFactsAndReportsFailureOrNotAttemptedWithoutVacuousSuccess()throws Exception {
        Path base=Files.createTempDirectory(ROOT.resolve("output"),"r4-cli-controls-");
        Path mixed=cli(base,"mixed",input("valid.js","export function keep() { return 1; }"),input("broken.js","export function broken( {"),input("none.vue","<template>no script</template>"));
        Main.main(new String[]{ROOT.toString(),mixed.toString(),base.resolve("mixed").toString()});
        ObjectNode b=(ObjectNode)Json.read(base.resolve("mixed/bundle.json"),WorkerSession.JOB_CAP);validate(b);assertNotNull(ComposedTest.executable(b,"keep"));assertEquals("NOT_ATTEMPTED",ComposedTest.find(b.path("source_files"),"path","none.vue").path("parse_status").asText());
        for(String name:List.of("failed","not-attempted")) {
            Path manifest=name.equals("failed")?cli(base,name,input("broken.js","function {")):cli(base,name,input("none.vue","<template>no script</template>"));
            String expected=name.equals("failed")?"NATIVE_PARSE_FAILED":"NATIVE_PARSE_NOT_ATTEMPTED";
            assertTrue(assertThrows(IllegalStateException.class,()->Main.main(new String[]{ROOT.toString(),manifest.toString(),base.resolve(name).toString()})).getMessage().contains(expected));
            assertFalse(Files.exists(base.resolve(name+"/bundle.json")));JsonNode result=Json.read(base.resolve(name+"/development-result.json"),1048576);assertEquals(expected,result.path("status").asText());assertFalse(result.path("semantic_success").asBoolean());
            JsonNode inventory=Json.read(base.resolve(name+"/source-inventory.json"),WorkerSession.JOB_CAP);assertEquals(1,inventory.path("source_files").size());assertFalse(inventory.path("diagnostics").isEmpty());
        }
        Json.writeNew(base.resolve("checks.json"),Json.obj("mixed","VALIDATED","all_failed","UNSUCCESSFUL","no_admitted_js","NOT_ATTEMPTED","empty_success",false));Files.write(ROOT.resolve("target/test-output/r4/cli-results.json"),Json.bytes(Json.obj("directory",ROOT.relativize(base).toString().replace('\\','/'))));
    }
    @Test void syntaxRecoveryIsPartialEvenWhenProjectionIsOtherwiseUsable()throws Exception {
        var output=analyze(input("recovery.js","export { missing }; const data = [1];" ));ObjectNode b=output.bundle();validate(b);assertEquals("PARSED_PARTIAL",b.path("source_files").get(0).path("parse_status").asText());
        // R5 supports [1]; the recovered export error remains independent parse evidence.
        assertEquals("PARSE_RECOVERED",output.phases().getFirst().completion().path("units").get(0).path("semantic_outcome").asText());assertEquals("PARSED_PARTIAL",output.phases().getFirst().completion().path("units").get(0).path("parse_outcome").asText());
        JsonNode u=payload(b,"recovery.js").path("parse_units").get(0);assertEquals("PARSED_PARTIAL",u.path("parse_status").asText());assertTrue(u.has("program_entity_id"));
    }
}
