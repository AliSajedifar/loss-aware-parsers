package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import org.jsparser.identity.Keys;
import org.jsparser.common.Hashing;
import org.jsparser.source.SourceDocument;

class OrdinalIndexTest {
    static final SourceDocument SOURCE=SourceDocument.decode("file:"+Hashing.sha256Hex("ordinal-source"),"x".getBytes(),"UTF-8");
    static final String CONTEXT="context:"+Hashing.sha256Hex("ordinal-context"),REGION="region:"+Hashing.sha256Hex("ordinal-region"),UNIT="parse-unit:"+Hashing.sha256Hex("ordinal-unit");
    static ObjectNode span(int a,int b){return Json.obj("local_span",Json.obj("start_utf16",a,"end_utf16",b));}
    static ObjectNode local(String h){return Json.obj("local_ref",h);}
    static JsonNode row(String h,String kind,ObjectNode value){return Json.obj("channel","RECORD_BATCH","record",Json.obj("handle",h,"record_kind",kind,"value",value));}
    static ObjectNode ev(JsonNode s,String rule,String input){ObjectNode v=Json.obj("kind","SOURCE","description","tiny ordinal observation","input_ids",Json.arr(input.equals("forward")?local("e1"):Json.obj("host_ref",input)));if(s!=null)v.set("span",s);if(rule!=null)v.put("rule_id",rule);return v;}
    static ObjectNode declaration(JsonNode s,String owner){return Json.obj("kind","PROGRAM_DETAIL","span",s,"base_entity_id",local(owner));}
    static List<JsonNode> rows(){return new ArrayList<>(List.of(row("program","ENTITY",Json.obj("kind","PROGRAM","span",span(0,1)))));}
    static ProjectionDecoder current(List<JsonNode> lines,int length)throws Exception{return new ProjectionDecoder(SOURCE,CONTEXT,REGION,UNIT,0,length,new Keys(),R4CoreTest.schema().path("$defs"),Set.of(SOURCE.fileId(),CONTEXT,REGION,UNIT),lines);}
    static LegacyOrdinalDecoder previous(List<JsonNode> lines,int length)throws Exception{return new LegacyOrdinalDecoder(SOURCE,CONTEXT,REGION,UNIT,0,length,new Keys(),R4CoreTest.schema().path("$defs"),Set.of(SOURCE.fileId(),CONTEXT,REGION,UNIT),lines);}
    static void write(String name,JsonNode value)throws Exception{Files.createDirectories(PolicyReuseTest.evidence());Files.write(PolicyReuseTest.evidence().resolve(name),Json.bytes(value));}
    static ObjectNode map(){return Json.obj("id","source-map:"+Hashing.sha256Hex("tiny-map"),"virtual_text","_x_","virtual_utf16_length",3,"virtual_text_sha256",Hashing.sha256Hex("_x_"),"segments",Json.arr(Json.obj("kind","SYNTHETIC","virtual_start_utf16",0,"virtual_end_utf16",1,"reason_code","WRAPPER"),Json.obj("kind","SOURCE","virtual_start_utf16",1,"virtual_end_utf16",2,"source_span",ProjectionDecoder.spanNode(SOURCE.coordinates().spanFromUtf16(SOURCE.fileId(),0,1))),Json.obj("kind","SYNTHETIC","virtual_start_utf16",2,"virtual_end_utf16",3,"reason_code","WRAPPER")));}

    @Test void insertionOrderGroupsAndLinearWorkMatchLegacy()throws Exception {
        ArrayNode results=Json.arr();
        for(int count:List.of(8,16,32)){
            List<JsonNode> lines=rows();
            for(int i=0;i<count;i++){
                ObjectNode evidence=ev(i%5==0?null:span(0,1),i%3==0?null:i%3==1?"":"RULE",i%2==0?SOURCE.fileId():CONTEXT);evidence.put("description","observation "+i);
                lines.add(row("e"+i,"EVIDENCE",evidence));lines.add(row("d"+i,"DECLARATION",declaration(span(0,1),i%2==0?"program":"scope")));
            }
            lines.add(row("scope","ENTITY",Json.obj("kind","SCOPE","span",span(0,1),"owner_id",local("program"))));
            var now=current(lines,1);var old=previous(lines,1);List<String> handles=new ArrayList<>(now.kinds.keySet());Collections.reverse(handles);
            for(String h:handles)assertEquals(old.id(h),now.id(h),h);
            now.decode();old.decode();assertArrayEquals(Json.bytes(Json.node(old.values)),Json.bytes(Json.node(now.values)));
            assertEquals(count*2,now.ordinalIndexEntries);assertEquals(count*2,now.ordinalGroupSteps);assertTrue(old.prefixVisits>now.ordinalGroupSteps);
            var released=current(lines,1);var oldReleased=previous(lines,1);released.decode(true);oldReleased.decode(true);assertEquals(now.values,released.values);assertEquals(oldReleased.values,released.values);for(String h:handles)assertEquals(oldReleased.raw(h),released.raw(h));
            results.add(Json.obj("evidence_records",count,"declaration_records",count,"raw_records",lines.size(),"old_measured_prefix_visits",old.prefixVisits,"new_index_entries",now.ordinalIndexEntries,"new_group_steps",now.ordinalGroupSteps,"exact_values_sha256",Keys.hash(Json.node(now.values)),"reverse_forward_identity_equal",true,"retained_released_equal",true));
        }
        write("ordinal-work.json",results);
        // Forward evidence dependency changes identity recursion order, never raw ordinals.
        var forward=rows();forward.add(row("e0","EVIDENCE",ev(span(0,1),"RULE","forward")));forward.add(row("e1","EVIDENCE",ev(span(0,1),"RULE",SOURCE.fileId())));
        var n=current(forward,1);var o=previous(forward,1);assertEquals(o.id("e0"),n.id("e0"));assertEquals(o.id("e1"),n.id("e1"));
    }

    @Test void mappedGroupingMissingRulesAndFailureBoundariesMatchLegacy()throws Exception {
        var lines=rows();
        lines.add(row("e0","EVIDENCE",ev(span(0,2),"RULE",SOURCE.fileId())));lines.add(row("e1","EVIDENCE",ev(span(1,3),"RULE",CONTEXT)));
        lines.add(row("e2","EVIDENCE",ev(null,null,SOURCE.fileId())));lines.add(row("e3","EVIDENCE",ev(null,"",SOURCE.fileId())));
        lines.add(row("d0","DECLARATION",declaration(span(0,2),"program")));lines.add(row("d1","DECLARATION",declaration(span(1,3),"program")));lines.add(row("d2","DECLARATION",declaration(span(0,2),"program")));
        var n=current(lines,3).mapped(map());var o=previous(lines,3).mapped(map());
        for(String h:List.of("d2","e1","d1","e0","e3","e2","d0"))assertEquals(o.id(h),n.id(h),h);
        assertEquals(n.id("d0"),n.id("d1"),"Mapped declarations still group by raw span, matching the established recipe");assertNotEquals(n.id("d0"),n.id("d2"));assertNotEquals(n.id("e2"),n.id("e3"));
        ObjectNode invalid=map();invalid.put("virtual_text_sha256","0".repeat(64));assertEquals(assertThrows(IllegalArgumentException.class,()->previous(lines,3).mapped(invalid)).getMessage(),assertThrows(IllegalArgumentException.class,()->current(lines,3).mapped(invalid)).getMessage());
        var cycle=rows();cycle.add(row("cycle","DECLARATION",Json.obj("span",span(0,1),"owner_id",local("cycle"))));assertEquals(assertThrows(IllegalArgumentException.class,()->previous(cycle,1).id("cycle")).getMessage(),assertThrows(IllegalArgumentException.class,()->current(cycle,1).id("cycle")).getMessage());
        var empty=rows();empty.add(row("empty","EVIDENCE",ev(Json.obj(),null,SOURCE.fileId())));assertEquals(assertThrows(IllegalArgumentException.class,()->previous(empty,1).id("empty")).getMessage(),assertThrows(IllegalArgumentException.class,()->current(empty,1).id("empty")).getMessage());
        empty.add(row("absent","EVIDENCE",ev(null,null,SOURCE.fileId())));assertEquals(previous(empty,3).mapped(map()).id("absent"),current(empty,3).mapped(map()).id("absent"),"Absent mapped spans must not eagerly convert an unrelated invalid present span");
        write("ordinal-boundaries.json",Json.obj("mapped_public_evidence_group_equal",true,"mapped_raw_declaration_group_equal",true,"missing_empty_rules_distinct",true,"invalid_empty_span_rejected",true,"invalid_map_rejected",true,"owner_cycle_rejected",true));
    }

    @Test void tinyProductionProjectionsMatchPinnedReferenceExactly()throws Exception {
        var output=ComposedFixture.copy("OrdinalIndexTest.tinyProductionProjectionsMatchPinnedReferenceExactly");ArrayNode results=Json.arr();JsonNode defs=R4CoreTest.schema().path("$defs");
        for(var p:output.projections()){
            List<JsonNode> lines=new ArrayList<>();for(var entry:p.kinds.entrySet())lines.add(row(entry.getKey(),entry.getValue(),p.raw(entry.getKey()).deepCopy()));
            var allowed=Set.of(p.source.fileId(),p.context,p.region,p.parseUnit);
            var n=new ProjectionDecoder(p.source,p.context,p.region,p.parseUnit,p.offset,p.length,new Keys(),defs,allowed,lines);
            var o=new LegacyOrdinalDecoder(p.source,p.context,p.region,p.parseUnit,p.offset,p.length,new Keys(),defs,allowed,lines);
            for(JsonNode payload:NativeFinalization.payloads(output.bundle()))for(JsonNode unit:payload.path("parse_units"))if(unit.path("id").asText().equals(p.parseUnit)&&unit.has("source_map_id")){JsonNode mapping=ComposedTest.find(payload.path("source_maps"),"id",unit.path("source_map_id").asText());n.mapped(mapping);o.mapped(mapping);}
            List<String> handles=new ArrayList<>(p.kinds.keySet());Collections.reverse(handles);
            for(String h:handles)if(p.values.get(h).has("id")){assertEquals(o.id(h),n.id(h));assertEquals(p.values.get(h).path("id").asText(),n.id(h));}
            n.decode();o.decode();assertArrayEquals(Json.bytes(Json.node(o.values)),Json.bytes(Json.node(n.values)));
            for(String h:handles)if(n.values.get(h).has("semantic_key"))assertEquals(p.values.get(h).path("semantic_key"),n.values.get(h).path("semantic_key"));
            results.add(Json.obj("parse_unit",p.parseUnit,"raw_records",lines.size(),"old_prefix_visits",o.prefixVisits,"new_index_entries",n.ordinalIndexEntries,"new_group_steps",n.ordinalGroupSteps,"exact_values_sha256",Keys.hash(Json.node(n.values)),"production_ids_and_semantic_keys_equal",true));
        }
        write("production-ordinal-equivalence.json",results);
    }
}
