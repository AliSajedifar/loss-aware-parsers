package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import org.jsparser.common.Hashing;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class DirectCalleeTest {
    static final Path ROOT=TestSupport.root(),FIXTURE=ROOT.resolve("src/test/resources/call-evidence-repair");
    static ObjectNode bundle;static Path run;
    static DirectCallee resolver(JsonNode b){return new DirectCallee(b.path("entities"),b.path("executables"),b.path("source_files"),NativeFinalization.payloads(b));}
    static JsonNode call(JsonNode b,String file,String callee){String fid=ComposedTest.find(b.path("source_files"),"path",file).path("id").asText();for(JsonNode s:b.path("invocation_sites"))if(s.path("file_id").asText().equals(fid)&&s.path("lexical_descriptor").asText().equals(callee))return s;throw new AssertionError(callee);}
    static JsonNode callAt(JsonNode b,String file,int start){String fid=ComposedTest.find(b.path("source_files"),"path",file).path("id").asText();for(JsonNode s:b.path("invocation_sites"))if(s.path("file_id").asText().equals(fid)&&s.path("span").path("start_original_byte").asInt()==start)return s;throw new AssertionError(file+":"+start);}
    static JsonNode named(JsonNode b,String name){for(JsonNode e:b.path("entities"))if(e.path("kind").asText().equals("EXECUTABLE")&&e.path("name").asText().equals(name))return e;throw new AssertionError(name);}
    @BeforeAll static void prepare()throws Exception {
        run=Path.of(System.getProperty("repair.evidence",ROOT.resolve("output/direct-callee-tests").toString()));Files.createDirectories(run);
        byte[] real=Files.readAllBytes(FIXTURE.resolve("transition.js"));JsonNode expected=Json.read(FIXTURE.resolve("real-expectations.json"),16384);
        assertEquals(expected.path("sha256").asText(),Hashing.sha256Hex(real));
        ArrayNode frozen=Json.arr();for(String f:List.of("direct.js","provider.js","consumer.js","transition.js","real-expectations.json","EXPECTATIONS_EN.md")){byte[] bytes=Files.readAllBytes(FIXTURE.resolve(f));frozen.add(Json.obj("path",f,"bytes",bytes.length,"sha256",Hashing.sha256Hex(bytes)));}
        Json.writeNew(run.resolve("source-expectations.json"),frozen);
        var output=new DevelopmentAnalysis(ROOT,TestSupport.node()).analyze("call-evidence-repair:scoped-controls","source-expectations-v1",List.of(
            new DevelopmentAnalysis.Input("direct.js",Files.readAllBytes(FIXTURE.resolve("direct.js")),"MODULE",false,"."),
            new DevelopmentAnalysis.Input("provider.js",Files.readAllBytes(FIXTURE.resolve("provider.js")),"MODULE",false,"."),
            new DevelopmentAnalysis.Input("consumer.js",Files.readAllBytes(FIXTURE.resolve("consumer.js")),"MODULE",false,"."),
            new DevelopmentAnalysis.Input("transition.js",real,"SCRIPT",false,".")));
        bundle=output.bundle();Json.writeNew(run.resolve("control-native.json"),bundle);Json.writeNew(run.resolve("input-bindings.json"),output.inputBindings());
    }
    @Test void importedAndObjectMemberSiblingsRemainExact() {
        JsonNode target=named(bundle,"untouched");for(String callee:List.of("alias","object.run"))assertEquals(target.path("id"),call(bundle,"consumer.js",callee).path("declared_target").path("target").path("stable_id"));
    }
    @Test void ordinaryProducerResolvesExactSourceTargetsAndPreservesUncertainty()throws Exception {
        for(String name:List.of("exact","inner")){JsonNode e=named(bundle,name);JsonNode s=call(bundle,"direct.js",name.equals("exact")?"(function exact() { return 2; })":"(function inner() { return 4; })");assertEquals(e.path("id"),s.path("declared_target").path("target").path("stable_id"));assertEquals("UNKNOWN",s.path("runtime_dispatch").path("status").asText());assertEquals(e.path("context_id"),s.path("context_id"));}
        JsonNode optional=call(bundle,"direct.js","(() => 3)");assertTrue(optional.path("optional_chain").asBoolean());assertTrue(resolver(bundle).evaluate(optional).proved());
        assertEquals(named(bundle,"ordinary").path("id"),callAt(bundle,"direct.js",41).path("declared_target").path("target").path("stable_id"));
        for(String callee:List.of("(flag ? function left() {} : function right() {})","(function receiver() {}).call","stale"))assertNotEquals("RESOLVED_LOCAL",call(bundle,"direct.js",callee).path("declared_target").path("status").asText());
        long uncertainShadow=0;for(JsonNode s:bundle.path("invocation_sites"))if(s.path("lexical_descriptor").asText().equals("ordinary")&&!s.path("declared_target").path("status").asText().equals("RESOLVED_LOCAL"))uncertainShadow++;assertEquals(1,uncertainShadow);
        NativeValidation.validate(bundle,R4CoreTest.schema());NativeFinalization.validate(bundle);
    }
    @Test void realSourceAndStoredReloadKeepExactIdentity()throws Exception {
        JsonNode fid=ComposedTest.find(bundle.path("source_files"),"path","transition.js").path("id"),site=null;
        for(JsonNode s:bundle.path("invocation_sites"))if(s.path("file_id").equals(fid)&&s.path("span").path("start_original_byte").asInt()==435)site=s;
        assertNotNull(site);assertEquals("RESOLVED_LOCAL",site.path("declared_target").path("status").asText());
        JsonNode target=ComposedTest.find(bundle.path("entities"),"id",site.path("declared_target").path("target").path("stable_id").asText());assertEquals(435,target.path("span").path("start_original_byte").asInt());assertEquals(1821,target.path("span").path("end_original_byte").asInt());assertEquals(site.path("caller_id"),target.path("owner_id"));
        assertNotEquals("RESOLVED_LOCAL",call(bundle,"transition.js","setTimeout").path("declared_target").path("status").asText());
        ObjectNode reloaded=(ObjectNode)Json.read(run.resolve("control-native.json"),64*1024*1024);assertEquals(resolver(bundle).evaluate(site),resolver(reloaded).evaluate(site));NativeValidation.validate(reloaded,R4CoreTest.schema());
        Json.writeNew(run.resolve("compact-real-control.json"),Json.obj("scope","one complete saved 1831-byte source; fresh scoped identities are not historical IDs","positive_site",site,"target",target,"retained_uncertain",call(bundle,"transition.js","setTimeout")));
    }
    @Test void validWrongContextAndIncompleteClosureNeverPromote() {
        JsonNode site=call(bundle,"direct.js","(function exact() { return 2; })");assertTrue(resolver(bundle).evaluate(site).proved());
        ObjectNode wrong=site.deepCopy();wrong.set("context_id",call(bundle,"transition.js","setTimeout").path("context_id"));assertNotEquals(site.path("context_id"),wrong.path("context_id"));assertFalse(resolver(bundle).evaluate(wrong).proved());
        ObjectNode missing=bundle.deepCopy();for(JsonNode p:NativeFinalization.payloads(missing))((ObjectNode)p).remove("parse_units");var result=resolver(missing).evaluate(site);assertEquals("PARTIAL",result.status());assertTrue(result.missing().contains("COMPLETE_PARSE_UNIT_REQUIRED"));
        ObjectNode noWitness=bundle.deepCopy();for(JsonNode p:NativeFinalization.payloads(noWitness))if(p.path("evidence").isArray())Json.removeIf((ArrayNode)p.path("evidence"),ev->ev.path("rule_id").asText().equals("DIRECT_FUNCTION_CALLEE_SYNTAX_V1"));assertFalse(resolver(noWitness).evaluate(site).proved());
        ObjectNode duplicate=bundle.deepCopy();JsonNode target=ComposedTest.find(duplicate.path("entities"),"id",site.path("declared_target").path("target").path("stable_id").asText());ObjectNode other=target.deepCopy();other.put("id",named(bundle,"ordinary").path("id").asText());((ArrayNode)duplicate.path("entities")).add(other);assertFalse(resolver(duplicate).evaluate(site).proved());
        ObjectNode changed=bundle.deepCopy();JsonNode e=ComposedTest.find(changed.path("entities"),"id",target.path("id").asText());((ObjectNode)e).put("owner_id",named(bundle,"ordinary").path("id").asText());assertFalse(resolver(changed).evaluate(site).proved());
    }
}
