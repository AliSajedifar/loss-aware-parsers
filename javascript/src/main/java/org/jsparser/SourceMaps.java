package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import org.jsparser.source.SourceDocument;

/** Host-owned exact SOURCE/SYNTHETIC partitions and virtual-to-original projection. */
final class SourceMaps {
    private SourceMaps() {}
    static ArrayNode slices(SourceDocument source,JsonNode map,int start,int end) {
        if(start<0||end<start||end>map.path("virtual_utf16_length").asInt())throw new IllegalArgumentException("MAP_RANGE");
        ArrayNode parts=Json.arr();
        for(JsonNode segment:map.path("segments"))if(segment.path("kind").asText().equals("SOURCE")) {
            int a=Math.max(start,segment.path("virtual_start_utf16").asInt()),b=Math.min(end,segment.path("virtual_end_utf16").asInt());
            if(a<b || start==end&&a==b&&a>=segment.path("virtual_start_utf16").asInt()&&a<=segment.path("virtual_end_utf16").asInt()) {
                int base=source.coordinates().utf16OffsetFromUtf8(segment.path("source_span").path("start_utf8_byte").asInt());
                int delta=segment.path("virtual_start_utf16").asInt();
                parts.add(ProjectionDecoder.spanNode(source.coordinates().spanFromUtf16(source.fileId(),base+a-delta,base+b-delta)));
                if(start==end)break;
            }
        }
        if(parts.isEmpty())throw new IllegalArgumentException("SYNTHETIC_ONLY_AUTHORED_SPAN");
        return parts;
    }
    static ObjectNode enclosing(SourceDocument source,JsonNode parts) {
        int start=source.coordinates().utf16OffsetFromUtf8(parts.get(0).path("start_utf8_byte").asInt());
        int end=source.coordinates().utf16OffsetFromUtf8(parts.get(parts.size()-1).path("end_utf8_byte").asInt());
        return ProjectionDecoder.spanNode(source.coordinates().spanFromUtf16(source.fileId(),start,end));
    }
    static ObjectNode anchor(SourceDocument source,JsonNode map,String region) {
        DevelopmentAnalysis.verifyMap(map,source);ArrayNode segments=Json.arr();
        for(JsonNode s:map.path("segments")) {
            ObjectNode copy=Json.obj("kind",s.path("kind"),"virtual_start_utf16",s.path("virtual_start_utf16"),"virtual_end_utf16",s.path("virtual_end_utf16"));
            if(s.path("kind").asText().equals("SOURCE"))copy.setAll(Json.obj("decoded_start_utf16",source.coordinates().utf16OffsetFromUtf8(s.path("source_span").path("start_utf8_byte").asInt()),"decoded_end_utf16",source.coordinates().utf16OffsetFromUtf8(s.path("source_span").path("end_utf8_byte").asInt())));
            else copy.set("reason_code",s.path("reason_code"));
            segments.add(copy);
        }
        return Json.obj("kind","COMPOSITE","region_id",region,"source_map_id",map.path("id"),"segments",segments);
    }
}
