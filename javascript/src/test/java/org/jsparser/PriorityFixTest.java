package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Tiny authored inputs are parsed, never executed. Expectations are independent of mapper output. */
class PriorityFixTest {
    static final Path ROOT=TestSupport.root();
    static final Map<String,String> SOURCE=new TreeMap<>();
    static final List<String> UPDATES=List.of("exports.run++", "--exports.run", "++module.exports.run", "module.exports['run']--");
    static ObjectNode bundle;
    @BeforeAll static void setup()throws Exception {
        for(int i=0;i<UPDATES.size();i++)pair("case"+i,"exports.run = function original() {};\nexports.keep = function keep() {};\n"+UPDATES.get(i)+";\n");
        pair("whole","module.exports = {run: function original(){}, keep: function keep(){}};\nmodule.exports++;\n");
        pair("detached","module.exports = {run: function original(){}, keep: function keep(){}};\nexports.run++;\n");
        pair("unknown","exports.run = function original() {};\nexports.keep = function keep() {};\nexports[key]++;\n");
        pair("shadow","exports.run = function original() {};\nexports.keep = function keep() {};\nfunction shadow(exports, module) { exports.run++; --module.exports.run; }\n{ const exports={}; exports.run--; }\n{ let module={exports:{}}; ++module.exports.run; }\n");
        List<DevelopmentAnalysis.Input> inputs=new ArrayList<>();
        Path run=Files.createTempDirectory(ROOT.resolve("output"),"priority-f01-");
        for(var e:SOURCE.entrySet()){Files.writeString(run.resolve(e.getKey()),e.getValue());inputs.add(new DevelopmentAnalysis.Input(e.getKey(),e.getValue().getBytes(StandardCharsets.UTF_8),"COMMONJS",false,"."));}
        var out=new DevelopmentAnalysis(ROOT,TestSupport.node()).analyze("priority:tiny-commonjs","source-defined",inputs);
        bundle=out.bundle();R4CoreTest.validate(bundle);Json.writeNew(run.resolve("bundle.json"),bundle);Json.writeNew(run.resolve("input-bindings.json"),out.inputBindings());
        Files.write(ROOT.resolve("target/test-output/priority-fix/latest-f01.json"),Json.bytes(Json.obj("path",run.toString())));
    }
    static void pair(String name,String provider){SOURCE.put(name+".cjs",provider);SOURCE.put(name+"-use.cjs","const {run, keep} = require('./"+name+".cjs');\nrun();\nkeep();\n");}
    static JsonNode call(JsonNode b,String name,String callee){return R10CorrectionsTest.call(b,name+"-use.cjs",callee);}
    static JsonNode entity(JsonNode b,String name,String function){return R10CorrectionsTest.entity(b,name+".cjs","EXECUTABLE",function);}
    static void meanings(JsonNode b) {
        for(int i=0;i<UPDATES.size();i++){
            String name="case"+i;
            R10CorrectionsTest.partial(call(b,name,"run").path("declared_target"),entity(b,name,"original"));
            R10CorrectionsTest.local(call(b,name,"keep").path("declared_target"),entity(b,name,"keep"));
            R9ProjectTest.moduleTarget(b,name+"-use.cjs","./"+name+".cjs",name+".cjs");
            assertEquals("UNKNOWN",call(b,name,"run").path("runtime_dispatch").path("status").asText());
        }
    }
    @Test void updatesInvalidateOnlyWrittenCurrentMembers() {meanings(bundle);}
    @Test void updateObligationsRetainOriginalAnchorsAndReadWriteReferences() {
        for(int i=0;i<UPDATES.size();i++){
            String name="case"+i,update=UPDATES.get(i),source=SOURCE.get(name+".cjs");JsonNode p=R4CoreTest.payload(bundle,name+".cjs");
            List<JsonNode> writes=new ArrayList<>();for(JsonNode m:p.path("module_occurrences"))if(m.path("exact_source_slice").asText().equals(update))writes.add(m);
            assertEquals(1,writes.size(),update);JsonNode write=writes.getFirst();
            assertEquals("COMMONJS_EXPORT_WRITE",write.path("kind").asText());assertEquals(source.indexOf(update),write.path("span").path("start_original_byte").asInt());assertEquals(source.indexOf(update)+update.length(),write.path("span").path("end_original_byte").asInt());
            String member=update.replace("++","").replace("--","");int start=source.indexOf(update)+update.indexOf(member);
            JsonNode ref=R4CoreTest.reference(p,start,start+member.length());assertEquals("READ_WRITE",ref.path("access").asText());assertEquals(ref.path("context_id"),write.path("context_id"));assertEquals(ref.path("enclosing_scope_id"),write.path("owner_id"));
            List<JsonNode> observations=new ArrayList<>();for(JsonNode c:p.path("native_candidate_universe"))if(c.path("family").asText().equals("JS.MODULE")&&c.path("file_id").equals(write.path("file_id"))&&c.path("span").equals(write.path("span")))observations.add(c);
            assertEquals(1,observations.size());assertEquals(Json.arr(write.path("id")),observations.getFirst().path("output_fact_ids"));assertEquals(observations.getFirst().path("id"),R4CoreTest.event(bundle,write.path("id").asText()).path("candidate_id"));
            assertEquals(3,p.path("module_occurrences").size());int invocations=0;for(JsonNode site:bundle.path("invocation_sites"))if(site.path("file_id").equals(R9ProjectTest.file(bundle,name+"-use.cjs").path("id")))invocations++;assertEquals(3,invocations);
        }
    }
    @Test void replacementDetachedComputedAndShadowedUpdatesStayQualified() {
        for(String callee:List.of("run","keep")){
            R10CorrectionsTest.unestablished(call(bundle,"whole",callee).path("declared_target"));
            R10CorrectionsTest.unestablished(call(bundle,"unknown",callee).path("declared_target"));
            for(String name:List.of("detached","shadow"))R10CorrectionsTest.local(call(bundle,name,callee).path("declared_target"),entity(bundle,name,callee.equals("run")?"original":"keep"));
        }
        assertEquals(2,R4CoreTest.payload(bundle,"shadow.cjs").path("module_occurrences").size());
    }
    @Test void independentAssertionsRejectMissingUpdateAndRefreshedStaleTarget()throws Exception {
        ObjectNode stale=bundle.deepCopy();R10CorrectionsTest.stale((ObjectNode)call(stale,"case0","run").path("declared_target"),entity(stale,"case0","original"));NativeFinalization.refresh(stale);R4CoreTest.validate(stale);assertThrows(AssertionError.class,()->meanings(stale));
        ObjectNode missing=bundle.deepCopy();Json.removeIf((ArrayNode)R4CoreTest.payload(missing,"case0.cjs").path("module_occurrences"),m->m.path("exact_source_slice").asText().equals(UPDATES.getFirst()));assertThrows(Exception.class,()->{NativeFinalization.refresh(missing);R4CoreTest.validate(missing);});
    }
}
