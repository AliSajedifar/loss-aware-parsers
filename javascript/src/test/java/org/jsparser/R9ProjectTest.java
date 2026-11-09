package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import org.jsparser.identity.Keys;
import org.jsparser.common.Hashing;

class R9ProjectTest {
    static final Path ROOT=TestSupport.root();
    static ObjectNode bundle;static ProjectInventory inventory;static Path run;
    @BeforeAll static void compose()throws Exception {
        inventory=new ProjectInventory(TestSupport.request("r9/fixture-request.json", "r9/project"));
        run=Files.createTempDirectory(ROOT.resolve("output"),"r9-test-");Path out=run.resolve("base");
        Main.main(new String[]{ROOT.toString(),TestSupport.request("r9/fixture-request.json", "r9/project").toString(),out.toString()});
        bundle=(ObjectNode)Json.read(out.resolve("bundle.json"),64*1024*1024);
    }
    static JsonNode file(JsonNode b,String path){return ComposedTest.find(b.path("source_files"),"path",path);}
    static JsonNode payload(JsonNode b,String path){return R4CoreTest.payload(b,path);}
    static JsonNode module(JsonNode b,String path,String spec){for(JsonNode m:payload(b,path).path("module_occurrences"))if(m.path("specifier_value").path("text").asText().equals(spec))return m;throw new AssertionError(spec);}
    static JsonNode binding(JsonNode m,String name){for(JsonNode b:m.path("bindings"))if(b.path("imported_name").asText().equals(name))return b;throw new AssertionError(name);}
    static JsonNode entity(JsonNode b,JsonNode id){return ComposedTest.find(b.path("entities"),"id",id.asText());}
    static void moduleTarget(JsonNode b,String path,String spec,String target){assertEquals(file(b,target).path("id"),module(b,path,spec).path("module_resolution").path("target").path("stable_id"));}
    @Test void discoveredUnitsCustodyAndContextAliases() {
        ProjectValidation.validate(bundle,inventory);assertEquals(6,bundle.path("build_units").size());
        assertEquals(inventory.bytes.size(),bundle.path("source_files").size());
        assertEquals("PARSED_FULL",file(bundle,"packages/app/bin/start").path("parse_status").asText());
        assertEquals("NOT_ATTEMPTED",file(bundle,"packages/app/theme.css").path("parse_status").asText());
        List<JsonNode> labels=new ArrayList<>();for(JsonNode u:bundle.path("build_units"))if(u.path("declared_package_name").asText().equals("same-label"))labels.add(u);assertEquals(2,labels.size());assertNotEquals(labels.get(0).path("id"),labels.get(1).path("id"));
        moduleTarget(bundle,"frontend/src/entry.js","@/target.js","frontend/src/target.js");
        moduleTarget(bundle,"backend/src/entry.cjs","@/target","backend/src/target/index.js");
        assertEquals("UNRESOLVED",module(bundle,"frontend/src/entry.js","./target").path("module_resolution").path("status").asText());
        JsonNode shared=payload(bundle,"frontend/src/shared.js");assertEquals(2,shared.path("parse_units").size());assertEquals(1,file(bundle,"frontend/src/shared.js").path("region_ids").size());
        Set<JsonNode> targets=new HashSet<>();for(JsonNode m:shared.path("module_occurrences"))if(m.path("kind").asText().equals("IMPORT_STATIC"))targets.add(m.path("module_resolution").path("target").path("stable_id"));assertEquals(Set.of(file(bundle,"frontend/src/target.js").path("id"),file(bundle,"frontend/alternate/target.js").path("id")),targets);
        JsonNode require=module(bundle,"backend/src/entry.cjs","@/target");assertEquals("back",entity(bundle,binding(require,"default").path("target").path("target").path("stable_id")).path("name").asText());
    }
    @Test void liveBindingsCyclesDiamondsAndNegativeQuestions() {
        String entry="packages/app/entry.js";JsonNode lib=module(bundle,entry,"@fixture/lib");moduleTarget(bundle,entry,"@fixture/lib","packages/lib/dist.js");
        JsonNode run=binding(lib,"run").path("target");assertEquals("RESOLVED_LOCAL",run.path("status").asText());assertEquals("transform",entity(bundle,run.path("target").path("stable_id")).path("name").asText());
        JsonNode marker=entity(bundle,binding(lib,"marker").path("target").path("target").path("stable_id"));assertEquals("BINDING",marker.path("kind").asText());assertEquals("marker",marker.path("name").asText());
        assertEquals("stable",entity(bundle,binding(module(bundle,entry,"../lib/cycle-b.js"),"stable").path("target").path("target").path("stable_id")).path("name").asText());
        JsonNode ambiguous=binding(module(bundle,entry,"../lib/ambiguous.js"),"shared").path("target");assertEquals("AMBIGUOUS",ambiguous.path("status").asText());assertEquals(2,ambiguous.path("candidates").size());
        JsonNode diamond=module(bundle,entry,"../lib/diamond.js");assertEquals("RESOLVED_LOCAL",binding(diamond,"transform").path("target").path("status").asText());assertEquals("UNRESOLVED",binding(diamond,"default").path("target").path("status").asText());
        for(String spec:List.of("./excluded.js","./theme.css"))assertEquals("RESOLVED_PROJECT_EXCLUDED",module(bundle,entry,spec).path("module_resolution").path("status").asText());
        assertEquals("RESOLVED_EXTERNAL",module(bundle,entry,"declared-remote").path("module_resolution").path("status").asText());
        for(String spec:List.of("unknown-bare","./later.js","@fixture/lib/blocked"))assertEquals("UNRESOLVED",module(bundle,entry,spec).path("module_resolution").path("status").asText());
        for(JsonNode call:bundle.path("invocation_sites"))if(call.path("file_id").equals(file(bundle,entry).path("id")))assertEquals("UNKNOWN",call.path("runtime_dispatch").path("status").asText());
        for(JsonNode call:bundle.path("invocation_sites"))if(call.path("file_id").equals(file(bundle,entry).path("id"))&&call.path("lexical_descriptor").asText().equals("collide")){assertEquals("AMBIGUOUS",call.path("declared_target").path("status").asText());assertEquals(2,call.path("declared_target").path("candidates").size());}
    }
    @Test void sourceFirstAndMirrorMutationsAreRejected() {
        ObjectNode omitted=bundle.deepCopy();Json.removeIf((ArrayNode)omitted.path("build_units"),u->u.path("module_path").asText().equals("packages/empty"));assertThrows(IllegalArgumentException.class,()->ProjectValidation.validate(omitted,inventory));
        ObjectNode duplicate=bundle.deepCopy();((ArrayNode)duplicate.path("source_files")).add(duplicate.path("source_files").get(0).deepCopy());assertThrows(IllegalArgumentException.class,()->ProjectValidation.validate(duplicate,inventory));
        ObjectNode wrong=bundle.deepCopy();ObjectNode target=(ObjectNode)module(wrong,"backend/src/entry.cjs","@/target").path("module_resolution").path("target");target.set("stable_id",file(wrong,"frontend/src/target.js").path("id"));assertThrows(AssertionError.class,()->moduleTarget(wrong,"backend/src/entry.cjs","@/target","backend/src/target/index.js"));assertThrows(IllegalArgumentException.class,()->NativeFinalization.validate(wrong));
        ObjectNode stale=bundle.deepCopy();JsonNode catalog=NativeFinalization.payloads(stale).stream().filter(p->p.path("payload_kind").asText().equals("CONTEXT_CATALOG")).findFirst().orElseThrow();((ObjectNode)catalog.path("contexts").get(0)).put("resolver_profile_id","resolver-profile:"+"0".repeat(64));assertThrows(IllegalArgumentException.class,()->ProjectValidation.validate(stale,inventory));
    }
    @Test void commonjsOrderUnknownWritesAndLiteralConfiguration() {
        JsonNode ordered=binding(module(bundle,"packages/app/cjs-entry.cjs","./ordered.cjs"),"default").path("target");assertEquals("last",entity(bundle,ordered.path("target").path("stable_id")).path("name").asText());
        JsonNode uncertain=binding(module(bundle,"packages/app/cjs-entry.cjs","./uncertain.cjs"),"default").path("target");assertEquals("RECOVERED_PARTIAL",uncertain.path("status").asText());assertFalse(uncertain.has("target"));
        assertEquals(2,payload(bundle,"packages/app/cjs-entry.cjs").path("module_occurrences").size());
        JsonNode unsafe=module(bundle,"packages/app/module-require.js","./safe.cjs");assertEquals("RECOVERED_PARTIAL",unsafe.path("module_resolution").path("status").asText());assertEquals("UNRESOLVED",unsafe.path("loader_resolution").path("status").asText());
        assertEquals("FAILED",file(bundle,"packages/app/data.bin").path("decode_status").asText());assertTrue(file(bundle,"packages/app/data.bin").path("region_ids").isEmpty());
        assertNotNull(LiteralConfiguration.read("/* data */ export default { resolve: { alias: { '@': './src' } } };"));
        assertNull(LiteralConfiguration.read("export default { resolve: { alias: { '@': path.resolve(__dirname, 'src') } } };"));
        assertNull(LiteralConfiguration.read("export default (() => { throw Error('must never execute'); })();"));
        ArrayNode rules=Json.arr(Json.obj("match_kind","PREFIX","pattern","@/","replacements",Json.arr("frontend/src/")),Json.obj("match_kind","EXACT","pattern","@/fixed","replacements",Json.arr("frontend/alternate/target.js")));ProjectInventory.orderAliasTier(rules,0);assertEquals("EXACT",rules.get(0).path("match_kind").asText());ArrayNode reverse=Json.arr(rules.get(1).deepCopy(),rules.get(0).deepCopy());ProjectInventory.orderAliasTier(reverse,0);assertEquals(rules,reverse);
        try {JsonNode profile=inventory.resolver("frontend/src/entry.js",new Keys(),Json.arr());var lookup=new ProjectLookup(inventory);assertEquals("frontend/alternate/target.js",lookup.lookup("frontend/src/entry.js","@only",profile).path());assertEquals("UNKNOWN_BARE_SPECIFIER",lookup.lookup("frontend/src/entry.js","@only/missing",profile).cause());assertEquals("UNSUPPORTED_PACKAGE_CONDITION",lookup.lookup("frontend/src/entry.js","@fixture/lib/unsupported",profile).cause());}catch(Exception e){fail(e);}
    }
    @Test void aliasAndMissingCandidateRecomputeUnchangedImporters()throws Exception {
        ObjectNode policy=inventory.policy.deepCopy();String oldHash=file(bundle,"frontend/src/entry.js").path("original_hash").asText();Path original=Path.of(policy.path("input_root").asText()).resolve("frontend/src/entry.js");var time=Files.getLastModifiedTime(original);
        for(JsonNode p:policy.path("profiles"))if(p.path("root").asText().equals("frontend"))((ObjectNode)p).set("aliases",Json.arr(Json.obj("match_kind","PREFIX","pattern","@/","replacements",Json.arr("frontend/alternate/"))));
        Path request=run.resolve("alias.json");Json.writeNew(request,policy);Path output=run.resolve("alias");Main.main(new String[]{ROOT.toString(),request.toString(),output.toString()});JsonNode changed=Json.read(output.resolve("bundle.json"),64*1024*1024);
        moduleTarget(changed,"frontend/src/entry.js","@/target.js","frontend/alternate/target.js");assertEquals(oldHash,file(changed,"frontend/src/entry.js").path("original_hash").asText());assertEquals(time,Files.getLastModifiedTime(original));assertNotEquals(module(bundle,"frontend/src/entry.js","@/target.js").path("context_id"),module(changed,"frontend/src/entry.js","@/target.js").path("context_id"));
        Path relocated=run.resolve("input");for(var e:inventory.bytes.entrySet()){Path p=relocated.resolve(e.getKey());Files.createDirectories(p.getParent());Files.write(p,e.getValue());}Path importer=relocated.resolve("packages/app/entry.js");var importerTime=Files.getLastModifiedTime(importer);Files.writeString(relocated.resolve("packages/app/later.js"),"export const arrived = 1;\n");
        ArrayNode rows=Json.arr();try(var walk=Files.walk(relocated)){for(Path f:walk.filter(Files::isRegularFile).sorted().toList())rows.add(Json.obj("path",relocated.relativize(f).toString().replace('\\','/'),"kind","FILE","raw_sha256",Hashing.sha256HexOfFile(f)));}
        policy=inventory.policy.deepCopy();policy.put("input_root",relocated.toString());policy.put("content_manifest_sha256",Keys.hash(rows));request=run.resolve("addition.json");Json.writeNew(request,policy);output=run.resolve("addition");Main.main(new String[]{ROOT.toString(),request.toString(),output.toString()});changed=Json.read(output.resolve("bundle.json"),64*1024*1024);
        moduleTarget(changed,"packages/app/entry.js","./later.js","packages/app/later.js");assertEquals(importerTime,Files.getLastModifiedTime(importer));assertEquals(file(bundle,"packages/app/entry.js").path("original_hash"),file(changed,"packages/app/entry.js").path("original_hash"));assertNotEquals(module(bundle,"packages/app/entry.js","./later.js").path("context_id"),module(changed,"packages/app/entry.js","./later.js").path("context_id"));
    }
    @Test void incorrectFrozenBindingRetainsFailureWithoutAnalysis()throws Exception {
        ObjectNode request=inventory.policy.deepCopy();request.put("content_manifest_sha256","0".repeat(64));Path manifest=run.resolve("wrong-binding.json");Json.writeNew(manifest,request);Path output=run.resolve("wrong-binding");
        assertThrows(IllegalArgumentException.class,()->Main.main(new String[]{ROOT.toString(),manifest.toString(),output.toString()}));assertFalse(Files.exists(output.resolve("bundle.json")));assertEquals("PROJECT_DISCOVERY_FAILED",Json.read(output.resolve("development-result.json"),1048576).path("status").asText());
        assertThrows(IllegalArgumentException.class,()->ProjectInventory.safe("../outside"));assertThrows(IllegalArgumentException.class,()->ProjectInventory.join(".","../../outside"));
    }
}
