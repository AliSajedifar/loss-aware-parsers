package org.jsparser;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import org.jsparser.identity.Keys;

class R5PatternsArraysTest {
    static final Path ROOT=TestSupport.root();
    static DevelopmentAnalysis.Output output;
    static DevelopmentAnalysis.Output run()throws Exception {
        if(output==null)output=new DevelopmentAnalysis(ROOT,TestSupport.node()).analyze("r5:patterns-arrays","source-defined",List.of(new DevelopmentAnalysis.Input("patterns-arrays.js",Files.readAllBytes(ROOT.resolve("src/test/resources/r5/patterns-arrays.js")),"MODULE",false,"."),new DevelopmentAnalysis.Input("repeated.cjs",Files.readAllBytes(ROOT.resolve("src/test/resources/r5/repeated.cjs")),"COMMONJS",false,".")));
        return output;
    }
    static JsonNode row(JsonNode p,String family,String source){return ComposedTest.find(p.path(family),"exact_source_slice",source);}
    static JsonNode id(JsonNode p,String family,JsonNode id){return ComposedTest.find(p.path(family),"id",id.asText());}
    static void sequence(JsonNode p,String text,String... kinds){JsonNode s=row(p,"ordered_sequences",text);assertEquals(kinds.length,s.path("member_ids").size(),text);for(int i=0;i<kinds.length;i++){JsonNode e=id(p,"array_elements",s.path("member_ids").get(i));assertEquals(kinds[i],e.path("kind").asText());assertEquals(i,e.path("ordinal").asInt());if(kinds[i].equals("ELISION"))assertEquals(",",e.path("exact_source_slice").asText());}}
    static void hole(JsonNode p,String text,int ordinal,int utf16Offset){JsonNode seq=row(p,"ordered_sequences",text),e=id(p,"array_elements",seq.path("member_ids").get(ordinal));assertEquals(seq.path("span").path("start_original_byte").asLong()+text.substring(0,utf16Offset).getBytes(java.nio.charset.StandardCharsets.UTF_8).length,e.path("span").path("start_original_byte").asLong());}
    static JsonNode ref(JsonNode p,String source,String context,String token)throws Exception {int at=source.indexOf(context);assertTrue(at>=0,context);at+=context.indexOf(token);return R4CoreTest.reference(p,source.substring(0,at).getBytes(java.nio.charset.StandardCharsets.UTF_8).length,source.substring(0,at+token.length()).getBytes(java.nio.charset.StandardCharsets.UTF_8).length);}
    @Test void nativeGraphsRolesScopesAndSlotsMatchWrittenExpectations()throws Exception {
        var out=run();ObjectNode b=out.bundle();R4CoreTest.validate(b);JsonNode p=R4CoreTest.payload(b,"patterns-arrays.js");String source=Files.readString(ROOT.resolve("src/test/resources/r5/patterns-arrays.js"));
        assertTrue(b.path("diagnostics").findValuesAsText("code").stream().noneMatch("JS-UNSUPPORTED-SURFACE"::equals));
        JsonNode object=row(p,"patterns","{[prop]: _, nested: [first = outer, , ...others], ...remaining}");assertEquals("DECLARE",object.path("mode").asText());assertEquals(3,object.path("members").size());
        assertEquals("COMPUTED",object.path("members").get(0).path("key").path("kind").asText());assertEquals("REST",object.path("members").get(2).path("kind").asText());
        JsonNode nested=id(p,"patterns",object.path("members").get(1).path("pattern_id"));assertEquals("ARRAY",nested.path("kind").asText());assertEquals("ELISION",nested.path("members").get(1).path("kind").asText());assertEquals("ASSIGNMENT",id(p,"patterns",nested.path("members").get(0).path("pattern_id")).path("kind").asText());
        for(String name:List.of("_","first","others","remaining","caught","extra","local","args")){JsonNode pat=row(p,"patterns",name);assertEquals("DECLARE",pat.path("mode").asText());assertTrue(pat.has("binding_id"));assertFalse(pat.has("reference_id"));}
        assertEquals("READ",ref(p,source,"{[prop]: _","prop").path("access").asText());
        for(String[] control:new String[][]{{"name: renamed = outer","renamed","WRITE"},{"nested: [x, , ...rest]","x","WRITE"},{"...rest]} = source","rest","WRITE"},{"[obj[prop], x","obj[prop]","WRITE"},{"[obj[prop], x","obj","READ"},{"[obj[prop], x","prop","READ"},{"x = outer, ...rest","outer","READ"},{"for ([x] of tail)","x","WRITE"}})assertEquals(control[2],ref(p,source,control[0],control[1]).path("access").asText());
        assertEquals("MEMBER_TARGET",row(p,"patterns","obj[prop]").path("kind").asText());
        JsonNode defaultRef=ref(p,source,"local = outer","outer"),binding=ComposedTest.find(p.path("bindings"),"entity_id",defaultRef.path("resolution").path("target").path("stable_id").asText());assertEquals("CONST",binding.path("binding_kind").asText());
        assertEquals("ORDER_DEPENDENT",ref(p,source,"next = later","later").path("availability").asText());assertEquals("ORDER_DEPENDENT",ref(p,source,"= self)","self").path("availability").asText());
        assertEquals("UNRESOLVED",ref(p,source,"value = bodyOnly","bodyOnly").path("resolution").path("status").asText());
        JsonNode ex=ComposedTest.find(b.path("executables"),"entity_id",ComposedTest.executable(b,"sample").path("id").asText());assertEquals(4,ex.path("parameter_ids").size());assertTrue(ex.path("has_rest_parameter").asBoolean());
        JsonNode param=row(p,"declarations","{name: local = outer} = source");assertEquals("PARAMETER_DETAIL",param.path("kind").asText());assertEquals("ASSIGNMENT",id(p,"patterns",param.path("pattern_id")).path("kind").asText());assertTrue(param.has("parameter_default_span"));
        JsonNode repeated=ComposedTest.find(p.path("bindings"),"identifier","repeated");assertEquals(2,repeated.path("declaration_ids").size());
        sequence(p,"[]");sequence(p,"[x,]","EXPRESSION");sequence(p,"[,]","ELISION");sequence(p,"[x,,]","EXPRESSION","ELISION");sequence(p,"[,,x,...tail]","ELISION","ELISION","EXPRESSION","SPREAD");sequence(p,"[/* comma , */ , 'a,b', [x,,], ...tail,]","ELISION","EXPRESSION","EXPRESSION","SPREAD");
        JsonNode dup=row(p,"ordered_sequences","{same: x, ...source, same: renamed}");assertEquals(3,dup.path("member_ids").size());for(int i=0;i<3;i++)assertEquals(i,id(p,"property_occurrences",dup.path("member_ids").get(i)).path("ordinal").asInt());
        assertEquals("UNRESOLVED",ComposedTest.find(b.path("invocation_sites"),"exact_callee_slice","picked").path("declared_target").path("status").asText());
        assertEquals("ORDER_DEPENDENT",ref(p,source,"= selfLexical}","selfLexical").path("availability").asText());
        assertEquals("ORDER_DEPENDENT",ref(p,source,"=> laterDefault","laterDefault").path("availability").asText());
        assertEquals("ORDER_DEPENDENT",ref(p,source,"= caughtSelf}","caughtSelf").path("availability").asText());
        sequence(p,"['😀',,]","EXPRESSION","ELISION");sequence(p,"[// comment ,\n, x,]","ELISION","EXPRESSION");
        hole(p,"[,]",0,1);hole(p,"[x,,]",1,3);hole(p,"[,,x,...tail]",0,1);hole(p,"[,,x,...tail]",1,2);hole(p,"['😀',,]",1,6);hole(p,"[/* comma , */ , 'a,b', [x,,], ...tail,]",0,15);hole(p,"[// comment ,\n, x,]",0,14);
        JsonNode other=R4CoreTest.payload(b,"repeated.cjs");for(String name:List.of("twice","value"))assertEquals(2,ComposedTest.find(other.path("bindings"),"identifier",name).path("declaration_ids").size());
        assertEquals("ARRAY",id(other,"patterns",row(other,"patterns","...[head, ...tail]").path("target_pattern_id")).path("kind").asText());assertEquals("MEMBER_TARGET",id(other,"patterns",row(other,"patterns","...target.rest").path("target_pattern_id")).path("kind").asText());
        Files.createDirectories(ROOT.resolve("target/test-output/r5"));Files.write(ROOT.resolve("target/test-output/r5/focused-test-assertions.json"),Json.bytes(Json.obj("status","PASS","expected_definition","src/test/resources/r5/EXPECTATIONS_EN.md","source_bytes",Files.size(ROOT.resolve("src/test/resources/r5/patterns-arrays.js")),"production_native_validation",true)));
    }
    @Test void equalCountsWrongRolesOrderAndCyclesAreRejected()throws Exception {
        var out=run();var projection=out.projections().getFirst();Map<String,String> dimensions=new HashMap<>();for(JsonNode f:Json.read(ROOT.resolve("src/main/resources/contracts/rc1/FAMILY_REGISTRY_RC1_EN.json"),1048576).path("family_rules"))dimensions.put(f.path("family").asText(),f.path("dimension").asText());
        for(String kind:List.of("PATTERN","ARRAY_ELEMENT")) {
            List<String> handles=projection.kinds.entrySet().stream().filter(e->e.getValue().equals(kind)).map(Map.Entry::getKey).toList();String a=handles.stream().filter(h->projection.values.get(h).path("kind").asText().equals(kind.equals("PATTERN")?"REST":"ELISION")).findFirst().orElseThrow(),z=handles.stream().filter(h->!h.equals(a)).findFirst().orElseThrow();ObjectNode saved=projection.values.get(a);projection.values.put(a,projection.values.get(z).deepCopy());try{assertThrows(Exception.class,()->CandidateClosure.close(projection,new Keys(),dimensions));}finally{projection.values.put(a,saved);}
        }
        for(String mutation:List.of("role","order","cycle","missing","context","parameter","elision")) {
            ObjectNode b=out.bundle().deepCopy(),p=R4CoreTest.payload(b,"patterns-arrays.js");ObjectNode pattern=(ObjectNode)row(p,"patterns","obj[prop]");
            switch(mutation) {
                case "role" -> ((ObjectNode)id(p,"references",pattern.path("reference_id"))).put("access","READ");
                case "order" -> {ObjectNode seq=(ObjectNode)row(p,"ordered_sequences","[,,x,...tail]");ArrayNode a=(ArrayNode)seq.path("member_ids");JsonNode first=a.get(0);a.set(0,a.get(1));a.set(1,first);}
                case "cycle" -> {ObjectNode rest=(ObjectNode)row(p,"patterns","...remaining");rest.set("target_pattern_id",rest.path("id"));}
                case "missing" -> ((ObjectNode)row(p,"patterns","...remaining")).remove("target_pattern_id");
                case "context" -> ((ObjectNode)row(p,"patterns","...remaining")).put("context_id",b.path("source_files").get(0).path("id").asText());
                case "parameter" -> ((ObjectNode)row(p,"declarations","{name: local = outer} = source")).remove("pattern_id");
                case "elision" -> {ObjectNode seq=(ObjectNode)row(p,"ordered_sequences","[,,x,...tail]");((ObjectNode)id(p,"array_elements",seq.path("member_ids").get(0))).put("kind","EXPRESSION");}
            }
            assertThrows(Exception.class,()->NativeValidation.validate(b,R4CoreTest.schema()),mutation);
        }
    }
}

