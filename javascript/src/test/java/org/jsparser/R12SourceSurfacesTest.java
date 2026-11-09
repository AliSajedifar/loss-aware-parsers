package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import org.jsparser.identity.Keys;
import org.jsparser.source.SourceDocument;

/** Source expectations fixed before observing output; all programs are parser input only. */
class R12SourceSurfacesTest {
    static final Path ROOT=TestSupport.root();static ObjectNode bundle;static JsonNode schema;static int fixtureBuilds;
    @BeforeEach void compose(TestInfo info)throws Exception {
        if(info.getTestMethod().orElseThrow().getName().equals("invalidPugAndMalformedEjsKeepExplicitLossAndNeighbors")||bundle!=null)return;
        Path run=Files.createTempDirectory(ROOT.resolve("output"),"r12-test-");
        fixtureBuilds++;Main.main(new String[]{ROOT.toString(),TestSupport.request("r12/controls-request.json", "r12/project").toString(),run.resolve("base").toString()});
        bundle=(ObjectNode)Json.read(run.resolve("base/bundle.json"),64*1024*1024);schema=Json.read(ROOT.resolve("src/main/resources/contracts/rc1/javascript-bundle-0.1.0-rc1.schema.json"),1048576);
        Files.write(ROOT.resolve("target/test-output/r12/latest-test-run.json"),Json.bytes(Json.obj("path",run.toString())));
    }
    static JsonNode payload(JsonNode b,String path){return R9ProjectTest.payload(b,path);}
    static JsonNode ref(JsonNode b,String path,String slice,int ordinal){return R11ModuleSurfacesTest.reference(b,path,slice,ordinal);}
    static JsonNode context(JsonNode b,JsonNode row){return ComposedTest.find(R10CorrectionsTest.catalog(b).path("contexts"),"id",row.path("context_id").asText());}
    static List<JsonNode> calls(JsonNode b,String path){String file=R9ProjectTest.file(b,path).path("id").asText();List<JsonNode> out=new ArrayList<>();for(JsonNode c:b.path("invocation_sites"))if(c.path("file_id").asText().equals(file))out.add(c);return out;}
    static void jsxMeanings(JsonNode b) {
        String path="jsx/Widget.js";JsonNode card=ref(b,path,"Card",0),shadow=ref(b,path,"Card",1),panel=ref(b,path,"UI.Panel",0);
        assertEquals("JSX_COMPONENT",card.path("reference_kind").asText());assertEquals("JSX_COMPONENT",panel.path("reference_kind").asText());
        JsonNode imported=java.util.stream.StreamSupport.stream(payload(b,path).path("bindings").spliterator(),false).filter(r->r.path("identifier").asText().equals("Card")&&r.path("binding_kind").asText().equals("IMPORT")).findFirst().orElseThrow();
        assertEquals(imported.path("entity_id"),card.path("resolution").path("target").path("stable_id"));
        JsonNode parameter=java.util.stream.StreamSupport.stream(payload(b,path).path("bindings").spliterator(),false).filter(r->r.path("identifier").asText().equals("Card")&&r.path("binding_kind").asText().equals("PARAMETER")).findFirst().orElseThrow();assertEquals(parameter.path("entity_id"),shadow.path("resolution").path("target").path("stable_id"));
        assertNotEquals(card.path("resolution").path("target"),shadow.path("resolution").path("target"));
        R10CorrectionsTest.local(panel.path("resolution"),R10CorrectionsTest.entity(b,"jsx/Card.js","BINDING","Panel"));
        assertEquals("JSX_INTRINSIC",ref(b,path,"section",0).path("reference_kind").asText());assertEquals("NOT_APPLICABLE",ref(b,path,"section",0).path("resolution").path("status").asText());
        assertEquals(1,calls(b,path).size());assertEquals("props.open",calls(b,path).get(0).path("lexical_descriptor").asText());
        assertEquals(4,payload(b,path).path("property_occurrences").size());
        assertTrue(payload(b,path).path("references").findValuesAsText("requested_name").containsAll(List.of("title","props","value")));
        assertFalse(payload(b,path).path("references").findValuesAsText("requested_name").contains("onOpen"));
        R10CorrectionsTest.unestablished(ref(b,"jsx/Unknown.jsx","props.Missing",0).path("resolution"));
    }
    @Test void jsxComponentsAttributesAndShadowingHaveNativeFacts(){jsxMeanings(bundle);}
    @Test void vueReaderRetainsAllBlocksAndTwoContextsWithoutDuplicateBytes() {
        assertEquals("PARSED_FULL",R9ProjectTest.file(bundle,"empty.vue").path("parse_status").asText());
        JsonNode p=payload(bundle,"regions.vue");assertEquals(9,p.path("regions").size());assertEquals(4,p.path("parse_units").size());assertEquals(4,p.path("source_maps").size());
        assertEquals(1,java.util.stream.StreamSupport.stream(bundle.path("source_files").spliterator(),false).filter(f->f.path("path").asText().equals("regions.vue")).count());
        Set<String> purposes=new TreeSet<>();for(JsonNode u:p.path("parse_units")){purposes.add(context(bundle,u).path("purpose").asText());assertEquals("PARSED_FULL",u.path("parse_status").asText());}
        assertEquals(Set.of("PRODUCTION","TEST"),purposes);assertEquals("PARTIAL",p.path("container_coverage").asText());
        assertFalse(p.path("bindings").findValuesAsText("identifier").contains("typed"));assertFalse(p.path("bindings").findValuesAsText("identifier").contains("setupOnly"));
        for(JsonNode r:p.path("references"))if(r.path("requested_name").asText().equals("Card"))assertEquals("RESOLVED_LOCAL",r.path("resolution").path("status").asText());
        JsonNode file=R9ProjectTest.file(bundle,"regions.vue");assertTrue(Base64.getDecoder().decode(file.path("original_content_base64").asText())[0]==(byte)0xef);
        for(JsonNode r:p.path("references"))assertTrue(r.path("span").path("start_original_byte").asLong()>r.path("span").path("start_utf8_byte").asLong());
    }
    @Test void ejsCompositeOutputBodiesRetainAuthoredCallsAndIsolateBrowser() {
        List<JsonNode> sites=calls(bundle,"bridge.ejs");assertEquals(6,sites.size());
        for(JsonNode site:sites){assertFalse(site.path("lexical_descriptor").asText().contains("void"));assertTrue(site.has("source_map_id"));assertFalse(site.path("source_segments").isEmpty());}
        for(JsonNode site:sites)if(Set.of("format","fallback").contains(site.path("lexical_descriptor").asText())){assertEquals("SERVER",context(bundle,site).path("realm").asText());assertEquals("RESOLVED_LOCAL",site.path("declared_target").path("status").asText());}
        JsonNode browser=ref(bundle,"bridge.ejs","serverOnly",0);assertEquals("BROWSER",context(bundle,browser).path("realm").asText());assertFalse(browser.path("resolution").has("target"));
        JsonNode p=payload(bundle,"bridge.ejs");assertEquals(3,p.path("parse_units").size());
        JsonNode composite=java.util.stream.StreamSupport.stream(p.path("regions").spliterator(),false).filter(r->r.path("region_form").asText().equals("COMPOSITE")).findFirst().orElseThrow();assertTrue(composite.path("content_segments").size()>5);
        JsonNode callback=sites.stream().filter(c->c.path("lexical_descriptor").asText().equals("each")).findFirst().orElseThrow();assertTrue(callback.path("arguments").get(1).path("exact_source_slice").asText().contains("<p>"));
        boolean bridge=false;for(JsonNode d:p.path("declarations"))if(d.path("exact_source_slice").asText().contains("<p>")){bridge=true;assertTrue(d.path("source_segments").size()>1);}assertTrue(bridge);
    }
    @Test void pugOriginalCrLfAndDustLiteralOnlySurfaces() {
        JsonNode p=payload(bundle,"expressions.pug");assertEquals(5,p.path("parse_units").size());assertTrue(p.path("literals").findValuesAsText("exact_source_slice").contains("true"));assertFalse(p.path("references").findValuesAsText("requested_name").contains("checked"));assertEquals(2,calls(bundle,"expressions.pug").size());
        JsonNode title=ref(bundle,"expressions.pug","title",0);assertEquals(5,title.path("span").path("start_position").path("line").asInt());assertEquals(8,title.path("span").path("start_position").path("column").asInt());assertEquals("UNRESOLVED",title.path("resolution").path("status").asText());
        for(JsonNode call:calls(bundle,"expressions.pug")){assertEquals("format(total)",call.path("exact_source_slice").asText());assertEquals("SERVER",context(bundle,call).path("realm").asText());assertFalse(call.path("declared_target").has("target"));}
        assertEquals(3,ref(bundle,"expressions.pug","format",1).path("span").path("start_position").path("line").asInt());
        assertEquals(2,calls(bundle,"literal.dust").size());assertEquals(1,payload(bundle,"literal.dust").path("parse_units").size());
        assertTrue(R10CorrectionsTest.catalog(bundle).path("evidence").findValuesAsText("description").stream().anyMatch(s->s.contains("DUST_LITERAL_INCLUDE:header")));
    }
    @Test void mappedOmissionsSyntheticClaimsRealmMergesAndFalseFullAreRejected() {
        NativeValidation.validate(bundle,schema); // Every negative must start from an accepted deserialized bundle.
        ObjectNode missing=bundle.deepCopy();ArrayNode refs=(ArrayNode)payload(missing,"jsx/Widget.js").path("references");for(int i=0;i<refs.size();i++)if(refs.get(i).path("requested_name").asText().equals("UI.Panel")){refs.remove(i);break;}
        assertThrows(Exception.class,()->NativeValidation.validate(missing,schema));
        ObjectNode absent=bundle.deepCopy();((ArrayNode)payload(absent,"regions.vue").path("regions")).remove(0);assertThrows(Exception.class,()->NativeValidation.validate(absent,schema));
        ObjectNode wrong=bundle.deepCopy();JsonNode map=payload(wrong,"bridge.ejs").path("source_maps").get(0);for(JsonNode s:map.path("segments"))if(s.has("source_span")){((ObjectNode)s.path("source_span")).put("start_original_byte",s.path("virtual_start_utf16").asInt());break;}assertThrows(Exception.class,()->NativeValidation.validate(wrong,schema));
        ObjectNode synthetic=bundle.deepCopy();JsonNode call=calls(synthetic,"bridge.ejs").get(0);((ObjectNode)call).put("exact_source_slice","__output(value)");assertThrows(Exception.class,()->NativeValidation.validate(synthetic,schema));
        ObjectNode realm=bundle.deepCopy();for(JsonNode r:payload(realm,"bridge.ejs").path("regions"))if(r.path("region_role").asText().equals("BROWSER_SCRIPT")){for(JsonNode u:payload(realm,"bridge.ejs").path("parse_units"))if(context(realm,u).path("realm").asText().equals("SERVER")){((ObjectNode)r).set("context_ids",Json.arr(u.path("context_id")));break;}}assertThrows(Exception.class,()->NativeValidation.validate(realm,schema));
        ObjectNode full=bundle.deepCopy();((ObjectNode)payload(full,"regions.vue")).put("container_coverage","FULL");assertThrows(Exception.class,()->NativeValidation.validate(full,schema));
    }
    @Test void invalidPugAndMalformedEjsKeepExplicitLossAndNeighbors()throws Exception {
        String file="file:"+"a".repeat(64),ctx="context:"+"b".repeat(64);WorkerSession worker=new WorkerSession(ROOT,TestSupport.node());
        List<WorkerSession.Input> inputs=new ArrayList<>();for(String[] row:new String[][]{{"invalid.pug","p #{a +}"},{"broken.ejs","<%= before() %><% unfinished"},{"markup.ejs","<p>markup only</p>"},{"browser.ejs","<script>const x = <%= value %>;</script>"}})inputs.add(new WorkerSession.Input(row[0],file,ctx,file,file,row[1],"SCRIPT",false));
        var result=worker.run("EXTRACT","SEMANTIC",inputs);
        for(String path:List.of("invalid.pug","broken.ejs"))assertTrue(result.lines().stream().anyMatch(l->l.path("unit_key").asText().equals(path)&&l.path("channel").asText().equals("DIAGNOSTIC_BATCH")));
        assertTrue(result.lines().stream().anyMatch(l->l.path("unit_key").asText().equals("broken.ejs")&&l.path("record").path("value").path("virtual_text").asText().contains("before()")));
        assertFalse(result.lines().stream().anyMatch(l->l.path("unit_key").asText().equals("markup.ejs")&&l.path("channel").asText().equals("MAP_BATCH")));
        assertTrue(result.completion().path("measurements").path("lexer_validations").asInt()>0);
        assertFalse(result.lines().stream().anyMatch(l->l.path("unit_key").asText().equals("browser.ejs")&&l.path("record").path("value").path("region_role").asText().equals("BROWSER_SCRIPT")&&l.path("record").path("value").path("admission").asText().equals("INCLUDED")));
    }
}
