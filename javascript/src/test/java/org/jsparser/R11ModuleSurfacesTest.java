package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import org.jsparser.common.Hashing;
import org.jsparser.identity.Keys;

/** Independent source-defined meanings. Fixture JavaScript is read as data, never executed. */
class R11ModuleSurfacesTest {
    static final Path ROOT=TestSupport.root();
    static ObjectNode bundle;static ProjectInventory inventory;static Path run;
    @BeforeAll static void compose()throws Exception {
        inventory=new ProjectInventory(TestSupport.request("r11/controls-request.json", "r11/project"));run=Files.createTempDirectory(ROOT.resolve("output"),"r11-test-");
        Main.main(new String[]{ROOT.toString(),TestSupport.request("r11/controls-request.json", "r11/project").toString(),run.resolve("base").toString()});
        bundle=(ObjectNode)Json.read(run.resolve("base/bundle.json"),64*1024*1024);
        Files.write(ROOT.resolve("target/test-output/r11/latest-test-run.json"),Json.bytes(Json.obj("path",run.toString())));
    }
    static JsonNode payload(JsonNode b,String path){return R9ProjectTest.payload(b,path);}
    static JsonNode entity(JsonNode b,String path,String kind,String name){return R10CorrectionsTest.entity(b,path,kind,name);}
    static JsonNode call(JsonNode b,String path,String name){return R10CorrectionsTest.call(b,path,name);}
    static JsonNode module(JsonNode b,String path,String spec,String kind){for(JsonNode m:payload(b,path).path("module_occurrences"))if(m.path("specifier_value").path("text").asText().equals(spec)&&m.path("kind").asText().equals(kind))return m;throw new AssertionError(path+":"+spec+":"+kind);}
    static JsonNode question(JsonNode b,String path,String spec,String name){for(JsonNode m:payload(b,path).path("module_occurrences"))if(m.path("specifier_value").path("text").asText().equals(spec))for(JsonNode clause:m.path("bindings"))if(clause.path("imported_name").asText().equals(name))return clause.path("target");throw new AssertionError(path+":"+spec+":"+name);}
    static JsonNode reference(JsonNode b,String path,String slice,int ordinal){List<JsonNode> refs=new ArrayList<>();for(JsonNode r:payload(b,path).path("references"))if(r.path("exact_source_slice").asText().equals(slice))refs.add(r);refs.sort(Comparator.comparingInt(r->r.path("span").path("start_original_byte").asInt()));assertTrue(refs.size()>ordinal,path+":"+slice);return refs.get(ordinal);}
    static void local(JsonNode q,JsonNode target){R10CorrectionsTest.local(q,target);}
    static void unknown(JsonNode q){R10CorrectionsTest.unestablished(q);}
    static Set<String> targets(JsonNode q){return new TreeSet<>(q.path("candidates").findValuesAsText("stable_id"));}
    static void namedMeanings(JsonNode b) {
        String use="packages/cjs/consume.cjs",provider="packages/cjs/data.cjs";
        for(String name:List.of("routesList","marker","run","alias"))local(question(b,use,"./data.cjs",name),entity(b,provider,"BINDING",name.equals("alias")?"run":name));
        for(String name:List.of("run","alias","api.run"))local(call(b,use,name).path("declared_target"),entity(b,provider,"EXECUTABLE","run"));
        String negative="packages/cjs/negative-use.cjs";
        local(call(b,negative,"selected").path("declared_target"),entity(b,"packages/cjs/order.cjs","EXECUTABLE","last"));
        for(String name:List.of("overwritten","removed","detached"))unknown(call(b,negative,name).path("declared_target"));
        unknown(question(b,negative,"./deleted.cjs","run"));unknown(question(b,negative,"./deleted.cjs","detached"));
        local(call(b,negative,"safe").path("declared_target"),entity(b,"packages/cjs/deleted.cjs","EXECUTABLE","safe"));
        local(question(b,negative,"./deleted.cjs","safe"),entity(b,"packages/cjs/deleted.cjs","EXECUTABLE","safe"));
    }
    @Test void namedObjectsPreserveOrderedSourceOrigins() {
        namedMeanings(bundle);ProjectValidation.validate(bundle,inventory);
        List<JsonNode> duplicates=new ArrayList<>();for(JsonNode p:payload(bundle,"packages/cjs/order.cjs").path("property_occurrences"))if(p.path("key").path("static_value").path("text").asText().equals("run"))duplicates.add(p);
        duplicates.sort(Comparator.comparingInt(p->p.path("ordinal").asInt()));assertEquals(2,duplicates.size());assertEquals("run: first",duplicates.get(0).path("exact_source_slice").asText());assertEquals("run: last",duplicates.get(1).path("exact_source_slice").asText());
        JsonNode q=question(bundle,"packages/cjs/negative-use.cjs","./unknown.cjs","run");assertFalse(q.has("target"));assertEquals("PARTIAL",q.path("candidate_completeness").asText());assertTrue(targets(q).contains(entity(bundle,"packages/cjs/unknown.cjs","BINDING","original").path("id").asText()));
        assertEquals("UNKNOWN",call(bundle,"packages/cjs/consume.cjs","api.run").path("runtime_dispatch").path("status").asText());
    }
    static void dynamicMeanings(JsonNode b) {
        JsonNode m=module(b,"packages/esm/entry.mjs","./lib.mjs","IMPORT_DYNAMIC");local(m.path("module_resolution"),R9ProjectTest.file(b,"packages/esm/lib.mjs"));
        JsonNode site=ComposedTest.find(b.path("invocation_sites"),"id",m.path("base_invocation_site_id").asText());assertEquals("DYNAMIC_IMPORT",site.path("kind").asText());assertEquals(m.path("span"),site.path("span"));assertEquals("NOT_APPLICABLE",site.path("declared_target").path("status").asText());assertFalse(site.has("callee_binding_reference_id"));
        assertEquals("'./lib.mjs'",m.path("specifier_raw").asText());assertEquals("NOT_EXECUTED",m.path("evaluation").asText());
        JsonNode computed=ComposedTest.find(payload(b,"packages/esm/entry.mjs").path("module_occurrences"),"exact_source_slice","import(name)");assertEquals("EXPRESSION",computed.path("specifier_kind").asText());assertEquals("name",computed.path("specifier_raw").asText());assertFalse(computed.has("specifier_value"));unknown(computed.path("module_resolution"));
        for(String kind:List.of("REQUIRE_CALL","IMPORT_DYNAMIC")) {
            JsonNode request=module(b,"packages/cjs/consume.cjs","@r11/dual",kind);local(request.path("module_resolution"),R9ProjectTest.file(b,"packages/dual/"+(kind.equals("REQUIRE_CALL")?"common.cjs":"esm.mjs")));
            String evidence="";for(JsonNode ev:request.path("module_resolution").path("evidence_refs"))evidence+=ComposedTest.find(R10CorrectionsTest.catalog(b).path("evidence"),"id",ev.asText()).path("description").asText();
            assertTrue(evidence.contains("Request="+(kind.equals("REQUIRE_CALL")?"require":"import")));assertTrue(evidence.contains("EXACT_PACKAGE_TARGET"));assertTrue(evidence.contains("effective_policy_sha256="));
        }
    }
    @Test void dynamicRequestsHaveIndependentModuleObligations() {
        dynamicMeanings(bundle);int observed=0;
        for(JsonNode p:NativeFinalization.payloads(bundle))for(JsonNode m:p.path("module_occurrences"))if(m.path("kind").asText().equals("IMPORT_DYNAMIC")) {
            observed++;JsonNode moduleCandidate=null,callCandidate=null;
            for(JsonNode c:p.path("native_candidate_universe"))if(c.path("span").equals(m.path("span"))){if(c.path("family").asText().equals("JS.MODULE"))moduleCandidate=c;if(c.path("family").asText().equals("JS.INVOCATION"))callCandidate=c;}
            assertNotNull(moduleCandidate);assertNotNull(callCandidate);assertNotEquals(moduleCandidate.path("id"),callCandidate.path("id"));assertTrue(NativeFinalization.strings(moduleCandidate.path("output_fact_ids")).contains(m.path("id").asText()));assertFalse(NativeFinalization.strings(callCandidate.path("output_fact_ids")).contains(m.path("id").asText()));
        }
        assertEquals(3,observed);assertFalse(bundle.path("entities").findValuesAsText("name").contains("import"));
    }
    static void memberMeanings(JsonNode b) {
        String path="packages/esm/entry.mjs",lib="packages/esm/lib.mjs";
        for(String key:List.of("ns.run","ns['run']","api.run","table.run")) {
            local(reference(b,path,key,0).path("resolution"),entity(b,lib,"BINDING","run"));
            List<JsonNode> calls=new ArrayList<>();for(JsonNode s:b.path("invocation_sites"))if(s.path("file_id").equals(R9ProjectTest.file(b,path).path("id"))&&s.path("lexical_descriptor").asText().equals(key))calls.add(s);calls.sort(Comparator.comparingInt(s->s.path("span").path("start_original_byte").asInt()));
            local(calls.getFirst().path("declared_target"),entity(b,lib,"EXECUTABLE","run"));
        }
        for(String key:List.of("ns.marker","table.marker"))local(reference(b,path,key,0).path("resolution"),entity(b,lib,"BINDING","marker"));
        unknown(reference(b,path,"ns.run",1).path("resolution"));unknown(reference(b,path,"ns[key]",0).path("resolution"));
        JsonNode receiver=reference(b,path,"ns",0);assertEquals("RESOLVED_LOCAL",receiver.path("resolution").path("status").asText());assertEquals("ns",R9ProjectTest.entity(b,receiver.path("resolution").path("target").path("stable_id")).path("name").asText());
        JsonNode captured=question(b,"packages/esm/snapshot-use.mjs","./snapshot.mjs","default"),live=question(b,"packages/esm/snapshot-use.mjs","./snapshot.mjs","live");
        local(live,entity(b,"packages/esm/snapshot.mjs","BINDING","choice"));assertFalse(captured.has("target"));assertEquals(Set.of(entity(b,"packages/esm/snapshot.mjs","EXECUTABLE","first").path("id").asText()),targets(captured));assertNotEquals(targets(captured),Set.of(live.path("target").path("stable_id").asText()));
        for(String name:List.of("captured","live")){JsonNode q=call(b,"packages/esm/snapshot-use.mjs",name).path("declared_target");assertFalse(q.has("target"));assertFalse(targets(q).contains(entity(b,"packages/esm/snapshot.mjs","EXECUTABLE","later").path("id").asText()));}
    }
    @Test void namespaceAndDefaultMembersKeepReceiverAndValueQuestionsDistinct() {
        memberMeanings(bundle);JsonNode q=question(bundle,"packages/esm/entry.mjs","./lib.mjs","default");assertEquals("OBJECT",R9ProjectTest.entity(bundle,q.path("target").path("stable_id")).path("kind").asText());
        assertTrue(bundle.path("entities").findValuesAsText("kind").stream().noneMatch("NAMESPACE"::equals));
        JsonNode known=entity(bundle,"packages/esm/graph/leaf.js","BINDING","known");
        for(String member:List.of("ns.known","direct.known"))R10CorrectionsTest.partial(reference(bundle,"packages/esm/graph/entry.mjs",member,0).path("resolution"),known);
        local(reference(bundle,"packages/esm/graph/entry.mjs","safe.known",0).path("resolution"),known);
    }
    @Test void sourceMutationsRejectStaleMembersAfterRefresh()throws Exception {
        for(String change:List.of("earlier","spread","deleted","detached","shadow","uncertain-namespace")) {
            ObjectNode b=bundle.deepCopy();JsonNode target;ObjectNode q;
            if(change.equals("shadow")){q=(ObjectNode)reference(b,"packages/esm/entry.mjs","ns.run",1).path("resolution");target=entity(b,"packages/esm/lib.mjs","BINDING","run");}
            else if(change.equals("uncertain-namespace")){q=(ObjectNode)reference(b,"packages/esm/graph/entry.mjs","ns.known",0).path("resolution");target=entity(b,"packages/esm/graph/leaf.js","BINDING","known");}
            else {String name=switch(change){case "earlier"->"selected";case "spread"->"overwritten";case "deleted"->"removed";default->"detached";};q=(ObjectNode)call(b,"packages/cjs/negative-use.cjs",name).path("declared_target");target=entity(b,"packages/cjs/"+(change.equals("earlier")?"order":change.equals("spread")?"unknown":"deleted")+".cjs","EXECUTABLE",change.equals("earlier")?"first":change.equals("detached")?"detached":"original");}
            R10CorrectionsTest.stale(q,target);NativeFinalization.refresh(b);NativeValidation.canonicalOrder(b);NativeValidation.validate(b,R4CoreTest.schema());
            if(change.equals("shadow"))assertThrows(AssertionError.class,()->memberMeanings(b));
            else if(change.equals("uncertain-namespace"))assertThrows(AssertionError.class,()->R10CorrectionsTest.partial(reference(b,"packages/esm/graph/entry.mjs","ns.known",0).path("resolution"),target));
            else assertThrows(AssertionError.class,()->namedMeanings(b));
        }
        ObjectNode b=bundle.deepCopy();JsonNode m=module(b,"packages/esm/entry.mjs","./lib.mjs","IMPORT_DYNAMIC");String invocation=m.path("base_invocation_site_id").asText();Json.removeIf((ArrayNode)payload(b,"packages/esm/entry.mjs").path("module_occurrences"),r->r.path("id").equals(m.path("id")));assertNotNull(ComposedTest.find(b.path("invocation_sites"),"id",invocation));assertThrows(IllegalArgumentException.class,()->{NativeFinalization.refresh(b);NativeValidation.canonicalOrder(b);NativeValidation.validate(b,R4CoreTest.schema());});assertThrows(AssertionError.class,()->dynamicMeanings(b));
    }
    static Path copyInput(String name)throws Exception {Path root=run.resolve(name);for(var e:inventory.bytes.entrySet()){Path p=root.resolve(e.getKey());Files.createDirectories(p.getParent());Files.write(p,e.getValue());}return root;}
    static ObjectNode request(Path root)throws Exception {
        ArrayNode rows=Json.arr();try(var walk=Files.walk(root)){for(Path p:walk.filter(Files::isRegularFile).sorted(Comparator.comparing(p->root.relativize(p).toString().replace('\\','/'))).toList())rows.add(Json.obj("path",root.relativize(p).toString().replace('\\','/'),"kind","FILE","raw_sha256",Hashing.sha256HexOfFile(p)));}
        ObjectNode policy=inventory.policy.deepCopy();policy.put("input_root",root.toString());policy.put("content_manifest_sha256",Keys.hash(rows));return policy;
    }
    static ObjectNode analyze(String name,ObjectNode policy)throws Exception {Path request=run.resolve(name+"-request.json");Json.writeNew(request,policy);Main.main(new String[]{ROOT.toString(),request.toString(),run.resolve(name).toString()});return (ObjectNode)Json.read(run.resolve(name+"/bundle.json"),64*1024*1024);}
    @Test void providerAndPolicyChangesRecomputeUnchangedSources()throws Exception {
        Path root=copyInput("variant-input"),importer=root.resolve("packages/esm/graph/entry.mjs"),consumer=root.resolve("packages/cjs/consume.cjs");var time=Files.getLastModifiedTime(importer);var ctime=Files.getLastModifiedTime(consumer);String hash=Hashing.sha256HexOfFile(importer),chash=Hashing.sha256HexOfFile(consumer);
        Files.writeString(root.resolve("packages/esm/graph/missing.js"),"export function known(value) { return value + 9; }\n");
        ObjectNode policy=request(root),changed=analyze("provider",policy);
        for(String name:List.of("ns.known","direct.known")) {
            JsonNode q=reference(changed,"packages/esm/graph/entry.mjs",name,0).path("resolution");assertEquals("AMBIGUOUS",q.path("status").asText());assertFalse(q.has("target"));assertEquals(Set.of(entity(changed,"packages/esm/graph/leaf.js","BINDING","known").path("id").asText(),entity(changed,"packages/esm/graph/missing.js","BINDING","known").path("id").asText()),targets(q));
            assertEquals("AMBIGUOUS",call(changed,"packages/esm/graph/entry.mjs",name).path("declared_target").path("status").asText());
        }
        local(reference(changed,"packages/esm/graph/entry.mjs","safe.known",0).path("resolution"),entity(changed,"packages/esm/graph/leaf.js","BINDING","known"));
        ObjectNode mutation=changed.deepCopy();R10CorrectionsTest.stale((ObjectNode)reference(mutation,"packages/esm/graph/entry.mjs","ns.known",0).path("resolution"),entity(mutation,"packages/esm/graph/leaf.js","BINDING","known"));NativeFinalization.refresh(mutation);NativeValidation.canonicalOrder(mutation);NativeValidation.validate(mutation,R4CoreTest.schema());assertNotEquals("AMBIGUOUS",reference(mutation,"packages/esm/graph/entry.mjs","ns.known",0).path("resolution").path("status").asText());assertThrows(AssertionError.class,()->assertEquals(2,targets(reference(mutation,"packages/esm/graph/entry.mjs","ns.known",0).path("resolution")).size()));
        for(JsonNode p:policy.path("profiles"))if(p.path("root").asText().equals("packages/cjs"))((ObjectNode)p).set("aliases",Json.arr(Json.obj("match_kind","EXACT","pattern","@r11/dual","replacements",Json.arr("packages/dual/esm.mjs"))));
        ObjectNode alias=analyze("policy",policy);local(module(alias,"packages/cjs/consume.cjs","@r11/dual","REQUIRE_CALL").path("module_resolution"),R9ProjectTest.file(alias,"packages/dual/esm.mjs"));
        assertNotEquals(module(changed,"packages/cjs/consume.cjs","@r11/dual","IMPORT_DYNAMIC").path("context_id"),module(alias,"packages/cjs/consume.cjs","@r11/dual","IMPORT_DYNAMIC").path("context_id"));
        assertEquals(hash,Hashing.sha256HexOfFile(importer));assertEquals(time,Files.getLastModifiedTime(importer));assertEquals(chash,Hashing.sha256HexOfFile(consumer));assertEquals(ctime,Files.getLastModifiedTime(consumer));assertNotEquals(R9ProjectTest.file(bundle,"packages/esm/graph/entry.mjs").path("id"),R9ProjectTest.file(changed,"packages/esm/graph/entry.mjs").path("id"));
    }
    @Test void unsafeNeighborsAndOptionsRetainCandidatesWithoutStaleCompletion()throws Exception {
        Path root=copyInput("boundary-input");
        Map<String,String> additions=new LinkedHashMap<>();
        additions.put("packages/cjs/edges.cjs","function first() {}\nfunction final() {}\nmodule.exports = { run: first, ...unknown, safe: first, get access() { return first; }, [key]: first, final, 'fixed': final, literal: 7, object: { inside: 1 }, klass: class Authored {}, default: final, __proto__: { inherited: first } };\n");
        additions.put("packages/cjs/edges-use.cjs","const api = require('./edges.cjs');\nconst { final, fixed, literal, object, klass, default: ownDefault, run, safe, access, __proto__: proto } = require('./edges.cjs');\nfinal(); fixed(); ownDefault(); api['fixed'](); api.default(); run(); safe(); access(); proto();\nnew api.klass();\n");
        additions.put("packages/cjs/escaped.cjs","module.exports = { run: function escaped() {} };\nunknown(module.exports);\n");
        additions.put("packages/cjs/conditional.cjs","if (condition) module.exports = { run: function conditional() {} };\n");
        additions.put("packages/cjs/intercepted.cjs","Object.defineProperty(module, 'exports', { set(value) {} });\nmodule.exports = { run: function intercepted() {} };\n");
        additions.put("packages/cjs/written.cjs","module.exports = { run: function firstWrite() {}, safe: function untouched() {} };\nif (condition) module.exports.run = function laterWrite() {};\n");
        additions.put("packages/cjs/snapshot.cjs","let choice = function firstCjs() {};\nmodule.exports = { choice };\nchoice = function laterCjs() {};\n");
        additions.put("packages/cjs/boundary-use.cjs","const { run: escaped } = require('./escaped.cjs');\nconst { run: conditional } = require('./conditional.cjs');\nconst { run: intercepted } = require('./intercepted.cjs');\nconst { run: written, safe } = require('./written.cjs');\nconst { choice } = require('./snapshot.cjs');\nescaped(); conditional(); intercepted(); written(); safe(); choice();\n");
        additions.put("packages/esm/classes.mjs","export class Base {}\nconst table = { run: function objectRun() {} };\nexport default table;\n");
        additions.put("packages/esm/cycle-a.mjs","export { run as rename, default } from './lib.mjs';\nexport * from './cycle-b.mjs';\n");
        additions.put("packages/esm/cycle-b.mjs","export * from './cycle-a.mjs';\nexport { run as rename } from './lib.mjs';\n");
        additions.put("packages/esm/edges.mjs","import * as ns from './classes.mjs';\nimport table from './classes.mjs';\nimport * as cyclic from './cycle-a.mjs';\ncyclic.rename();\ncyclic.default;\nclass Child extends ns.Base {}\nnew ns['Base']();\nunknown(table);\ntable.run();\nimport('./classes.mjs', { with: { type: 'json' } });\nfunction shadow(module, exports) { module.exports = { run: function ordinary() {} }; exports.run = ordinary; }\n");
        for(var entry:additions.entrySet())Files.writeString(root.resolve(entry.getKey()),entry.getValue());
        ObjectNode b=analyze("boundaries",request(root));String use="packages/cjs/edges-use.cjs";
        for(String name:List.of("final","fixed","ownDefault","api['fixed']","api.default"))local(call(b,use,name).path("declared_target"),entity(b,"packages/cjs/edges.cjs","EXECUTABLE","final"));
        for(String name:List.of("run","safe","access","proto"))unknown(call(b,use,name).path("declared_target"));
        JsonNode literal=question(b,use,"./edges.cjs","literal"),object=question(b,use,"./edges.cjs","object");assertTrue(literal.path("target").path("stable_id").asText().startsWith("literal:"));assertTrue(object.path("target").path("stable_id").asText().startsWith("object:"));
        local(call(b,use,"api.klass").path("declared_target"),entity(b,"packages/cjs/edges.cjs","CLASS","Authored"));
        for(String name:List.of("escaped","conditional","intercepted","written","choice")){JsonNode q=call(b,"packages/cjs/boundary-use.cjs",name).path("declared_target");assertFalse(q.has("target"));assertNotEquals("COMPLETE",q.path("candidate_completeness").asText());assertFalse(q.path("candidates").isEmpty());}
        local(call(b,"packages/cjs/boundary-use.cjs","safe").path("declared_target"),entity(b,"packages/cjs/written.cjs","EXECUTABLE","untouched"));
        assertFalse(targets(call(b,"packages/cjs/boundary-use.cjs","choice").path("declared_target")).contains(entity(b,"packages/cjs/snapshot.cjs","EXECUTABLE","laterCjs").path("id").asText()));
        local(call(b,"packages/esm/edges.mjs","ns['Base']").path("declared_target"),entity(b,"packages/esm/classes.mjs","CLASS","Base"));
        for(JsonNode r:payload(b,"packages/esm/edges.mjs").path("structural_relations"))local(r.path("resolution"),entity(b,"packages/esm/classes.mjs","CLASS","Base"));
        unknown(call(b,"packages/esm/edges.mjs","table.run").path("declared_target"));
        local(call(b,"packages/esm/edges.mjs","cyclic.rename").path("declared_target"),entity(b,"packages/esm/lib.mjs","EXECUTABLE","run"));
        assertTrue(reference(b,"packages/esm/edges.mjs","cyclic.default",0).path("resolution").path("target").path("stable_id").asText().startsWith("object:"));
        JsonNode dynamic=module(b,"packages/esm/edges.mjs","./classes.mjs","IMPORT_DYNAMIC");R10CorrectionsTest.partial(dynamic.path("module_resolution"),R9ProjectTest.file(b,"packages/esm/classes.mjs"));assertEquals("UNSUPPORTED_DYNAMIC_IMPORT_OPTIONS",dynamic.path("module_resolution").path("cause_code").asText());
        JsonNode site=ComposedTest.find(b.path("invocation_sites"),"id",dynamic.path("base_invocation_site_id").asText());assertEquals(2,site.path("argument_count").asInt());assertEquals("{ with: { type: 'json' } }",site.path("arguments").get(1).path("exact_source_slice").asText());
        assertEquals(4,payload(b,"packages/esm/edges.mjs").path("module_occurrences").size());
    }
}
