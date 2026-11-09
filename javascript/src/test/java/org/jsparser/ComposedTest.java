package org.jsparser;

import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import org.jsparser.identity.Keys;

class ComposedTest {
    static Path root=TestSupport.root();
    static List<DevelopmentAnalysis.Input> inputs()throws Exception {
        List<DevelopmentAnalysis.Input> list=new ArrayList<>();for(String name:List.of("lib.js","main.js","legacy.cjs","Widget.vue"))list.add(new DevelopmentAnalysis.Input(name,Files.readAllBytes(root.resolve("src/test/resources/oracle").resolve(name)),name.endsWith(".cjs")?"COMMONJS":"MODULE",false,"."));return list;
    }
    static DevelopmentAnalysis.Output run(String consumer)throws Exception{return ComposedFixture.copy(consumer);}
    @Test void canonicalBundleSatisfiesIndependentOracleAndRejectsMutations()throws Exception {
        var output=run("ComposedTest.canonicalBundleSatisfiesIndependentOracleAndRejectsMutations");ObjectNode b=output.bundle();JsonNode schema=Json.read(root.resolve("src/main/resources/contracts/rc1/javascript-bundle-0.1.0-rc1.schema.json"),1048576);
        NativeValidation.canonicalOrder(b);NativeValidation.validate(b,schema);
        assertEquals(4,b.path("source_files").size());int bytes=0;for(JsonNode file:b.path("source_files"))bytes+=file.path("original_byte_length").asInt();assertEquals(570,bytes);
        JsonNode identity=executable(b,"identity"),read=executable(b,"read"),echo=executable(b,"echo");
        JsonNode clazz=find(b.path("entities"),"id",read.path("owner_id").asText());assertEquals("CLASS",clazz.path("kind").asText());assertEquals("ANONYMOUS",clazz.path("name_status").asText());assertFalse(clazz.has("name"));
        assertEquals("OBJECT",find(b.path("entities"),"id",echo.path("owner_id").asText()).path("kind").asText());
        int identityCalls=0;JsonNode callback=null;for(JsonNode site:b.path("invocation_sites")) {
            assertEquals("UNKNOWN",site.path("runtime_dispatch").path("status").asText());
            if(site.path("exact_callee_slice").asText().equals("identity")){assertEquals(identity.path("id"),site.path("declared_target").path("target").path("stable_id"));identityCalls++;}
            if(site.path("exact_callee_slice").asText().equals("callback"))callback=site;
        }
        assertEquals(2,identityCalls);assertNotNull(callback);assertEquals("UNRESOLVED",callback.path("declared_target").path("status").asText());assertFalse(callback.path("declared_target").path("diagnostic_ids").isEmpty());
        String lib=find(b.path("source_files"),"path","lib.js").path("id").asText();int imports=0;boolean seed=false,vueSpan=false;
        for(JsonNode ex:b.path("extensions")) {JsonNode p=ex.path("payload");if(!p.path("payload_kind").asText().equals("SOURCE_SEMANTICS"))continue;
            for(JsonNode region:p.path("regions"))for(JsonNode decision:region.path("scope_decision_ids"))assertEquals(region.path("admission").asText().equals("INCLUDED")?"INCLUDED":"UNRESOLVED",find(b.path("scope_decisions"),"id",decision.asText()).path("inclusion_state").asText());
            for(JsonNode m:p.path("module_occurrences"))if(m.path("kind").asText().equals("IMPORT_STATIC")){assertEquals(lib,m.path("module_resolution").path("target").path("stable_id").asText());imports++;if(m.path("exact_source_slice").asText().equals("import { identity } from './lib.js';")){assertEquals(53,m.path("span").path("start_original_byte").asInt());assertEquals(89,m.path("span").path("end_original_byte").asInt());assertEquals(50,m.path("span").path("start_utf8_byte").asInt());assertEquals(3,m.path("span").path("start_position").path("line").asInt());vueSpan=true;}}
            for(JsonNode capture:p.path("captures"))if(capture.path("capturing_executable_id").equals(read.path("id"))){JsonNode binding=find(b.path("entities"),"id",capture.path("binding_id").asText());if(binding.path("name").asText().equals("seed"))seed=true;}
        }
        assertEquals(2,imports);assertTrue(seed);assertTrue(vueSpan);
        for(JsonNode e:b.path("executables"))assertNotEquals("CONSTRUCTOR",e.path("executable_kind").asText());
        // Same number of facts with one occurrence replaced must fail keyed closure.
        var projection=output.projections().getFirst();String first=projection.kinds.entrySet().stream().filter(e->e.getValue().equals("REFERENCE")).findFirst().orElseThrow().getKey();
        ObjectNode original=projection.values.get(first);ObjectNode wrong=original.deepCopy();wrong.put("owner_id",identity.path("id").asText());projection.values.put(first,wrong);
        Map<String,String> dimensions=new HashMap<>();for(JsonNode f:Json.read(root.resolve("src/main/resources/contracts/rc1/FAMILY_REGISTRY_RC1_EN.json"),1048576).path("family_rules"))dimensions.put(f.path("family").asText(),f.path("dimension").asText());
        assertThrows(Exception.class,()->CandidateClosure.close(projection,new Keys(),dimensions));projection.values.put(first,original);
        String second=projection.kinds.entrySet().stream().filter(e->e.getValue().equals("REFERENCE")&&!e.getKey().equals(first)).findFirst().orElseThrow().getKey();
        projection.values.put(first,projection.values.get(second).deepCopy());assertThrows(Exception.class,()->CandidateClosure.close(projection,new Keys(),dimensions));projection.values.put(first,original);
        ObjectNode corrupt=b.deepCopy();((ObjectNode)corrupt.path("invocation_sites").get(0).path("span")).put("start_original_byte",0);assertThrows(Exception.class,()->NativeValidation.validate(corrupt,schema));
        Files.createDirectories(root.resolve("output/oracle"));Files.write(root.resolve("output/oracle/bundle.json"),Json.bytes(b));Files.write(root.resolve("output/oracle/input-bindings.json"),Json.bytes(output.inputBindings()));Files.write(root.resolve("output/oracle/measurements.json"),Json.bytes(output.measurements()));
        Files.write(root.resolve("target/test-output/oracle-assertions.json"),Json.bytes(Json.obj("source_bytes",570,"identity_calls",identityCalls,"same_lib_imports",imports,"seed_capture",seed,"vue_original_import_span",Json.arr(53,89),"unknown_callback_declaration",true,"unknown_runtime_dispatch",true,"fake_constructors",0,"wrong_owner_rejected",true,"offset_corruption_rejected",true)));
    }
    static JsonNode find(JsonNode array,String field,String value){for(JsonNode n:array)if(n.path(field).asText().equals(value))return n;throw new AssertionError("Missing "+field+"="+value);}
    static JsonNode executable(JsonNode bundle,String name){for(JsonNode n:bundle.path("entities"))if(n.path("name").asText().equals(name)&&n.path("kind").asText().equals("EXECUTABLE"))return n;throw new AssertionError("Missing executable "+name);}
}
