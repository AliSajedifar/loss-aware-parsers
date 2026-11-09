package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import org.jsparser.identity.Keys;
import org.jsparser.common.Hashing;

/** Source-defined corrections. These Java tests parse fixture bytes; no fixture program is run. */
class R10CorrectionsTest {
    static final Path ROOT=TestSupport.root();
    static ObjectNode bundle;static ProjectInventory inventory;static Path run;
    @BeforeAll static void compose()throws Exception {
        inventory=new ProjectInventory(TestSupport.request("r10/composed-request.json", "r10/composed"));
        run=Files.createTempDirectory(ROOT.resolve("output"),"r10-test-");
        Main.main(new String[]{ROOT.toString(),TestSupport.request("r10/composed-request.json", "r10/composed").toString(),run.resolve("base").toString()});
        bundle=(ObjectNode)Json.read(run.resolve("base/bundle.json"),64*1024*1024);
        Files.write(ROOT.resolve("target/test-output/r10/latest-test-run.json"),Json.bytes(Json.obj("path",run.toString())));
    }
    static JsonNode file(JsonNode b,String path){return R9ProjectTest.file(b,path);}
    static JsonNode payload(JsonNode b,String path){return R9ProjectTest.payload(b,path);}
    static JsonNode module(JsonNode b,String path,String spec){return R9ProjectTest.module(b,path,spec);}
    static JsonNode question(JsonNode b,String path,String spec,String name){return R9ProjectTest.binding(module(b,path,spec),name).path("target");}
    static JsonNode catalog(JsonNode b){return NativeFinalization.payloads(b).stream().filter(p->p.path("payload_kind").asText().equals("CONTEXT_CATALOG")).findFirst().orElseThrow();}
    static JsonNode entity(JsonNode b,String path,String kind,String name){return R8ContextTest.named(b,path,kind,name);}
    static JsonNode call(JsonNode b,String path,String name){for(JsonNode s:b.path("invocation_sites"))if(s.path("file_id").equals(file(b,path).path("id"))&&s.path("lexical_descriptor").asText().equals(name))return s;throw new AssertionError(path+":"+name);}
    static void local(JsonNode q,JsonNode target){assertEquals("RESOLVED_LOCAL",q.path("status").asText());assertEquals("COMPLETE",q.path("candidate_completeness").asText());assertEquals(target.path("id"),q.path("target").path("stable_id"));}
    static void partial(JsonNode q,JsonNode candidate){assertFalse(q.has("target"));assertEquals("RECOVERED_PARTIAL",q.path("status").asText());assertEquals("PARTIAL",q.path("candidate_completeness").asText());assertEquals(1,q.path("candidates").size());assertEquals(candidate.path("id"),q.path("candidates").get(0).path("stable_id"));}
    static void unestablished(JsonNode q){assertFalse(q.has("target"));assertNotEquals("COMPLETE",q.path("candidate_completeness").asText());}
    static JsonNode external(JsonNode b,JsonNode q){return ComposedTest.find(catalog(b).path("external_symbols"),"id",q.path("target").path("external_id").asText());}
    @Test void externalKindsAreFieldAwareAfterRefresh()throws Exception {
        JsonNode m=module(bundle,"external/entry.cjs","declared-remote"),moduleQ=m.path("module_resolution"),loaderQ=m.path("loader_resolution");
        assertEquals("MODULE",external(bundle,moduleQ).path("symbol_kind").asText());assertEquals("BINDING",external(bundle,loaderQ).path("symbol_kind").asText());
        assertEquals(external(bundle,moduleQ).path("context_id"),external(bundle,loaderQ).path("context_id"));
        assertTrue(external(bundle,moduleQ).path("semantic_key").asText().contains("MODULE"));
        assertEquals("UNRESOLVED",module(bundle,"external/entry.cjs","unknown-bare").path("module_resolution").path("status").asText());
        for(JsonNode r:payload(bundle,"external/entry.cjs").path("references"))if(Set.of("module","exports","require").contains(r.path("requested_name").asText()))assertEquals("BINDING",external(bundle,r.path("resolution")).path("symbol_kind").asText());
        for(String field:List.of("module_resolution","loader_resolution","lexical","dependency")) {
            ObjectNode broken=bundle.deepCopy();ObjectNode q;
            if(field.equals("lexical"))q=(ObjectNode)payload(broken,"external/entry.cjs").path("references").findValues("resolution").stream().filter(r->r.path("status").asText().equals("RESOLVED_EXTERNAL")).findFirst().orElseThrow();
            else if(field.equals("dependency"))q=(ObjectNode)catalog(broken).path("dependency_edges").findValues("resolution").stream().filter(r->r.path("status").asText().equals("RESOLVED_EXTERNAL")).findFirst().orElseThrow();
            else q=(ObjectNode)module(broken,"external/entry.cjs","declared-remote").path(field);
            q.set("target",(field.equals("module_resolution")||field.equals("dependency")?loaderQ:moduleQ).path("target").deepCopy());
            NativeFinalization.refresh(broken);NativeValidation.canonicalOrder(broken);
            var error=assertThrows(IllegalArgumentException.class,()->NativeValidation.validate(broken,R4CoreTest.schema()));assertTrue(error.getMessage().startsWith("EXTERNAL_QUESTION_KIND:"),error.getMessage());
        }
    }
    @Test void realmOnlyMembershipsUseFullNativeIdentityInEitherInterningOrder()throws Exception {
        ProjectValidation.validate(bundle,inventory);JsonNode f=file(bundle,"context/shared.js"),p=payload(bundle,"context/shared.js");
        assertEquals(1,bundle.path("source_files").findValuesAsText("path").stream().filter("context/shared.js"::equals).count());assertEquals(2,p.path("parse_units").size());assertEquals(1,f.path("region_ids").size());
        JsonNode unit=ComposedTest.find(bundle.path("build_units"),"module_path","context");assertEquals("realm-control",unit.path("declared_package_name").asText());
        Map<String,JsonNode> byRealm=new TreeMap<>();int memberships=0;
        for(JsonNode member:catalog(bundle).path("memberships"))if(member.path("file_id").equals(f.path("id"))) {
            memberships++;JsonNode c=ComposedTest.find(catalog(bundle).path("contexts"),"id",member.path("context_id").asText());
            assertEquals(unit.path("id"),c.path("build_unit_id"));assertEquals("context",c.path("configuration_base").asText());assertEquals("context",c.path("resolution_base").asText());assertEquals("PRODUCTION",c.path("purpose").asText());
            JsonNode syntax=ComposedTest.find(catalog(bundle).path("syntax_profiles"),"id",c.path("syntax_profile_id").asText());assertEquals("MODULE",syntax.path("parse_goal").asText());
            assertTrue(p.path("parse_units").findValues("context_id").contains(c.path("id")));byRealm.put(c.path("realm").asText(),c);
        }
        assertEquals(2,memberships);assertEquals(Set.of("BROWSER","SERVER"),byRealm.keySet());assertNotEquals(byRealm.get("BROWSER").path("id"),byRealm.get("SERVER").path("id"));assertEquals(byRealm.get("BROWSER").path("resolver_profile_id"),byRealm.get("SERVER").path("resolver_profile_id"));
        // Exercise the production interner in both orders with the same unmodified scientific policy.
        Map<String,ObjectNode> forward=new TreeMap<>(),reverse=new TreeMap<>();
        for(var pair:List.of(Map.entry(forward,List.of("BROWSER","SERVER")),Map.entry(reverse,List.of("SERVER","BROWSER"))))for(String realm:pair.getValue()) {
            JsonNode c=byRealm.get(realm),sp=ComposedTest.find(catalog(bundle).path("syntax_profiles"),"id",c.path("syntax_profile_id").asText()),rp=ComposedTest.find(catalog(bundle).path("resolver_profiles"),"id",c.path("resolver_profile_id").asText());
            ObjectNode actual=DevelopmentAnalysis.internContext(pair.getKey(),new Keys(),unit.path("id").asText(),realm,"PRODUCTION","context",sp,rp);
            assertEquals(c.path("id"),actual.path("id"));assertEquals(realm,actual.path("realm").asText());
        }
        assertEquals(forward,reverse);assertEquals(2,forward.size());
        R9ProjectTest.moduleTarget(bundle,"context/importer.js","./shared.js","context/shared.js");unestablished(question(bundle,"context/importer.js","./shared.js","value"));
    }
    static void graphMeanings(JsonNode b) {
        JsonNode known=entity(b,"graph/leaf.js","BINDING","known"),callable=entity(b,"graph/leaf.js","EXECUTABLE","known");
        for(String name:List.of("forward","direct")) {
            R9ProjectTest.moduleTarget(b,"graph/entry.js","./"+name+".js","graph/"+name+".js");partial(question(b,"graph/entry.js","./"+name+".js","known"),known);
            partial(call(b,"graph/entry.js",name.equals("forward")?"viaForward":"viaDirect").path("declared_target"),callable);
        }
        local(question(b,"graph/mutable-entry.js","./mutable.js","chosen"),entity(b,"graph/mutable.js","BINDING","chosen"));
        partial(call(b,"graph/mutable-entry.js","chosen").path("declared_target"),entity(b,"graph/mutable.js","EXECUTABLE","initial"));
        local(call(b,"graph/mutable-entry.js","stable").path("declared_target"),entity(b,"graph/mutable.js","EXECUTABLE","stableOrigin"));
        unestablished(question(b,"graph/cjs-entry.cjs","./removed.cjs","run"));unestablished(call(b,"graph/cjs-entry.cjs","run").path("declared_target"));
        local(question(b,"graph/cjs-entry.cjs","./removed.cjs","safe"),entity(b,"graph/removed.cjs","EXECUTABLE","safe"));local(call(b,"graph/cjs-entry.cjs","safe").path("declared_target"),entity(b,"graph/removed.cjs","EXECUTABLE","safe"));
    }
    @Test void uncertaintyWritesAndRemovalRetainSourceFacts() {
        graphMeanings(bundle);
        JsonNode chosen=entity(bundle,"graph/mutable.js","BINDING","chosen"),initial=entity(bundle,"graph/mutable.js","EXECUTABLE","initial");
        assertEquals(initial.path("id"),ComposedTest.find(payload(bundle,"graph/mutable.js").path("bindings"),"entity_id",chosen.path("id").asText()).path("initial_value_entity_id"));
        assertNotNull(entity(bundle,"graph/mutable.js","EXECUTABLE","replacement"));
        assertTrue(payload(bundle,"graph/mutable.js").path("references").findValuesAsText("access").contains("WRITE"));
        JsonNode removal=ComposedTest.find(payload(bundle,"graph/removed.cjs").path("module_occurrences"),"exact_source_slice","delete exports.run");assertEquals("EMITTED_UNRESOLVED",R4CoreTest.event(bundle,removal.path("id").asText()).path("terminal_state").asText());
        for(String path:List.of("graph/classes.js","graph/classes-entry.js")) {
            partial(call(bundle,path,"Base").path("declared_target"),entity(bundle,"graph/classes.js","CLASS","Initial"));local(call(bundle,path,"Stable").path("declared_target"),entity(bundle,"graph/classes.js","CLASS","Stable"));
        }
        for(JsonNode s:payload(bundle,"graph/classes-entry.js").path("structural_relations")) {
            String slice=s.path("exact_source_slice").asText();if(slice.equals("Base"))partial(s.path("resolution"),entity(bundle,"graph/classes.js","CLASS","Initial"));else if(slice.equals("Stable"))local(s.path("resolution"),entity(bundle,"graph/classes.js","CLASS","Stable"));else fail(slice);
        }
        JsonNode uncertain=module(bundle,"graph/uncertain.js","./missing.js");
        for(String name:List.of("forward","direct")) {
            JsonNode q=question(bundle,"graph/entry.js","./"+name+".js","known");boolean retained=false;
            for(JsonNode ev:q.path("evidence_refs")) {
                JsonNode evidence=ComposedTest.find(catalog(bundle).path("evidence"),"id",ev.asText());if(NativeFinalization.strings(evidence.path("input_ids")).contains(uncertain.path("id").asText()))retained=true;
            }
            assertTrue(retained,"Missing competing provider must remain evidence on "+name);
        }
    }
    static void stale(ObjectNode q,JsonNode target) {q.remove("cause_code");q.put("status","RESOLVED_LOCAL");q.put("candidate_completeness","COMPLETE");q.set("target",Json.obj("reference_kind","LOCAL","stable_id",target.path("id"),"descriptor","injected stale source target"));q.set("candidates",Json.arr());q.set("diagnostic_ids",Json.arr());}
    @Test void sourceAssertionsRejectStaleCompleteAfterMirrorEventRefresh()throws Exception {
        for(String kind:List.of("forward-binding","forward-call","mutable-call","deleted-binding","deleted-call")) {
            ObjectNode bad=bundle.deepCopy();ObjectNode q;JsonNode target;
            switch(kind) {
                case "forward-binding"->{q=(ObjectNode)question(bad,"graph/entry.js","./forward.js","known");target=entity(bad,"graph/leaf.js","BINDING","known");}
                case "forward-call"->{q=(ObjectNode)call(bad,"graph/entry.js","viaForward").path("declared_target");target=entity(bad,"graph/leaf.js","EXECUTABLE","known");}
                case "mutable-call"->{q=(ObjectNode)call(bad,"graph/mutable-entry.js","chosen").path("declared_target");target=entity(bad,"graph/mutable.js","EXECUTABLE","initial");}
                case "deleted-binding"->{q=(ObjectNode)question(bad,"graph/cjs-entry.cjs","./removed.cjs","run");target=entity(bad,"graph/removed.cjs","EXECUTABLE","retired");}
                default->{q=(ObjectNode)call(bad,"graph/cjs-entry.cjs","run").path("declared_target");target=entity(bad,"graph/removed.cjs","EXECUTABLE","retired");}
            }
            stale(q,target);NativeFinalization.refresh(bad);NativeValidation.canonicalOrder(bad);NativeValidation.validate(bad,R4CoreTest.schema());
            assertThrows(AssertionError.class,()->graphMeanings(bad),kind+" must fail the independent source assertion even after structural refresh");
        }
    }
    @Test void newCompetingProviderStaysAmbiguousThroughBothForwardForms()throws Exception {
        Path root=run.resolve("variant-input");for(var e:inventory.bytes.entrySet()){Path p=root.resolve(e.getKey());Files.createDirectories(p.getParent());Files.write(p,e.getValue());}
        Path importer=root.resolve("graph/entry.js");var time=Files.getLastModifiedTime(importer);String hash=Hashing.sha256HexOfFile(importer);
        Files.writeString(root.resolve("graph/missing.js"),"export function known(value) { return value + 9; }\n");
        Files.writeString(root.resolve("graph/safe.js"),"export { known } from './leaf.js';\nexport * from './missing.js';\n");
        Files.writeString(root.resolve("graph/safe-entry.js"),"import { known } from './safe.js';\nknown(1);\n");
        ArrayNode rows=Json.arr();try(var walk=Files.walk(root)){for(Path p:walk.filter(Files::isRegularFile).sorted(Comparator.comparing(p->root.relativize(p).toString().replace('\\','/'))).toList())rows.add(Json.obj("path",root.relativize(p).toString().replace('\\','/'),"kind","FILE","raw_sha256",Hashing.sha256HexOfFile(p)));}
        ObjectNode policy=inventory.policy.deepCopy();policy.put("input_root",root.toString());policy.put("content_manifest_sha256",Keys.hash(rows));Path request=run.resolve("variant-request.json");Json.writeNew(request,policy);
        Main.main(new String[]{ROOT.toString(),request.toString(),run.resolve("provider").toString()});JsonNode b=Json.read(run.resolve("provider/bundle.json"),64*1024*1024);
        assertEquals(hash,Hashing.sha256HexOfFile(importer));assertEquals(time,Files.getLastModifiedTime(importer));assertNotEquals(file(bundle,"graph/entry.js").path("id"),file(b,"graph/entry.js").path("id"));
        for(String name:List.of("forward","direct")) {
            JsonNode q=question(b,"graph/entry.js","./"+name+".js","known");assertEquals("AMBIGUOUS",q.path("status").asText());assertFalse(q.has("target"));assertEquals(Set.of(entity(b,"graph/leaf.js","BINDING","known").path("id").asText(),entity(b,"graph/missing.js","BINDING","known").path("id").asText()),new HashSet<>(q.path("candidates").findValuesAsText("stable_id")));
            q=call(b,"graph/entry.js",name.equals("forward")?"viaForward":"viaDirect").path("declared_target");assertEquals("AMBIGUOUS",q.path("status").asText());assertEquals(2,q.path("candidates").size());
        }
        local(question(b,"graph/safe-entry.js","./safe.js","known"),entity(b,"graph/leaf.js","BINDING","known"));local(call(b,"graph/safe-entry.js","known").path("declared_target"),entity(b,"graph/leaf.js","EXECUTABLE","known"));
    }
    @Test void packageMapsStayExactWhileOrdinaryFallbackRemainsUseful() {
        String path="package-map/packages/app/entry.cjs";
        for(String spec:List.of("@control/map/bad","#bad","@control/map/escape")) {
            JsonNode q=module(bundle,path,spec).path("module_resolution");assertEquals("UNRESOLVED",q.path("status").asText());assertFalse(q.has("target"));
            String evidence="";for(JsonNode ev:q.path("evidence_refs"))evidence+=ComposedTest.find(catalog(bundle).path("evidence"),"id",ev.asText()).path("description").asText();
            if(spec.endsWith("bad")){assertTrue(evidence.contains("EXACT_PACKAGE_TARGET"));assertTrue(evidence.contains("missing\""));assertFalse(evidence.contains("missing.js"));assertTrue(evidence.contains(inventory.policy.path("content_manifest_sha256").asText()));}
            else assertTrue(evidence.contains("INVALID_OR_UNSUPPORTED_PACKAGE_TARGET"));
        }
        R9ProjectTest.moduleTarget(bundle,path,"@control/map/good","package-map/packages/map/good.js");R9ProjectTest.moduleTarget(bundle,path,"#good","package-map/packages/app/good.js");R9ProjectTest.moduleTarget(bundle,path,"./relative","package-map/packages/app/relative.js");
    }
}
