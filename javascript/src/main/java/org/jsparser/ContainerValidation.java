package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.jsparser.source.SourceDocument;

/** Final native checks independent of worker handles and emitted candidate counts. */
final class ContainerValidation {
    private ContainerValidation() {}
    // Establish original-coordinate map authorities before any mapped occurrence check.
    // Caller owns the compact lookup; no decoded graph is retained by this preparation.
    static ExactNodeIndex prepare(JsonNode bundle,Map<String,SourceDocument> sources) {
        ExactNodeIndex maps=new ExactNodeIndex();
        try(ExactNodeIndex contexts=new ExactNodeIndex()){
        for(JsonNode p:NativeFinalization.payloads(bundle))for(JsonNode c:p.path("contexts"))contexts.put(c.path("id").asText(),c);
        for(JsonNode p:NativeFinalization.payloads(bundle))if(p.path("payload_kind").asText().equals("SOURCE_SEMANTICS")) {
            SourceDocument source=sources.get(p.path("source_file_id").asText());
            for(JsonNode map:p.path("source_maps")){DevelopmentAnalysis.verifyMap(map,source);
                if(SourceView.active(bundle))for(JsonNode file:bundle.path("source_files"))if(file.path("id").equals(p.path("source_file_id"))&&file.has("source_view")){
                    SourceView v=SourceView.restore(file.path("source_view"));JsonNode expected=v.map(file.path("id").asText(),map.path("context_id").asText(),map.path("region_ids").get(0).asText(),new org.jsparser.identity.Keys(),source);
                    com.fasterxml.jackson.databind.node.ObjectNode expectedRecipe=expected.deepCopy(),actualRecipe=map.deepCopy();expectedRecipe.remove("requirement_refs");actualRecipe.remove("requirement_refs");if(!Json.canonical(expectedRecipe).equals(Json.canonical(actualRecipe)))throw new IllegalArgumentException("VIEW_MAP_RECIPE_BINDING:"+expectedRecipe.properties().stream().filter(e->!Json.canonical(e.getValue()).equals(Json.canonical(actualRecipe.path(e.getKey())))).map(java.util.Map.Entry::getKey).toList());
                }
                maps.put(map.path("id").asText(),map);}
            Set<String> regions=new HashSet<>();
            for(JsonNode region:p.path("regions")) {
                if(!regions.add(region.path("id").asText()))throw new IllegalArgumentException("DUPLICATE_REGION");
                String kind=region.path("container_kind").asText(),role=region.path("region_role").asText();
                if(role.equals("TEMPLATE") || role.equals("MARKUP")) {
                    String expected=switch(kind){case "VUE"->"VUE_TEMPLATE";case "EJS","HTML"->"HTML";case "PUG"->"PUG";case "DUST"->"DUST";default->region.path("language").asText();};
                    if(!region.path("language").asText().equals(expected))throw new IllegalArgumentException("REGION_LANGUAGE_KIND");
                }
                if(!kind.equals("PLAIN")&&p.path("container_coverage").asText().equals("FULL"))throw new IllegalArgumentException("WHOLE_CONTAINER_FULL_UNQUALIFIED");
                if(region.path("region_form").asText().equals("COMPOSITE")) {
                    JsonNode parts=region.path("content_segments");if(parts.isEmpty()||!Json.canonical(SourceMaps.enclosing(source,parts)).equals(Json.canonical(region.path("content_span"))))throw new IllegalArgumentException("COMPOSITE_ENCLOSURE");
                    long end=-1;for(JsonNode part:parts){if(part.path("start_original_byte").asLong()<end)throw new IllegalArgumentException("COMPOSITE_SOURCE_ORDER");end=part.path("end_original_byte").asLong();}
                }
                for(JsonNode ctx:region.path("context_ids")) {
                    String realm=contexts.get(ctx.asText()).path("realm").asText();
                    if(Set.of("EJS","PUG","DUST").contains(kind)&&!realm.equals(role.equals("BROWSER_SCRIPT")?"BROWSER":"SERVER"))throw new IllegalArgumentException("TEMPLATE_REALM_MERGE");
                    if(region.path("admission").asText().equals("INCLUDED")) {
                        long units=0;for(JsonNode unit:p.path("parse_units"))if(unit.path("context_id").equals(ctx)&&NativeFinalization.strings(unit.path("region_ids")).contains(region.path("id").asText()))units++;
                        if(units!=1)throw new IllegalArgumentException("ADMITTED_REGION_PARSE_CLOSURE");
                    }
                }
            }
            for(JsonNode unit:p.path("parse_units")) {
                for(JsonNode region:unit.path("region_ids"))if(!regions.contains(region.asText()))throw new IllegalArgumentException("PARSE_REGION_MISSING");
                if(unit.has("source_map_id")) {
                    JsonNode map=maps.get(unit.path("source_map_id").asText());
                    if(map==null||!map.path("context_id").equals(unit.path("context_id"))||!map.path("region_ids").equals(unit.path("region_ids")))throw new IllegalArgumentException("PARSE_MAP_CONTEXT");
                }
            }
        }
        return maps;
        }catch(RuntimeException e){maps.close();throw e;}
    }
    static void mappedFactAt(JsonNode node,Map<String,JsonNode> maps) {
        if(node.isObject()) {
            if(node.has("source_segments")) {
                JsonNode map=maps.get(node.path("source_map_id").asText());if(map==null)throw new IllegalArgumentException("FACT_MAP_MISSING");
                if(node.has("context_id")&&!node.path("context_id").equals(map.path("context_id")))throw new IllegalArgumentException("FACT_MAP_CONTEXT");
                long previous=-1;for(JsonNode part:node.path("source_segments")) {
                    long start=part.path("start_original_byte").asLong(),end=part.path("end_original_byte").asLong();boolean found=false;
                    for(JsonNode segment:map.path("segments"))if(segment.path("kind").asText().equals("SOURCE")) {JsonNode original=segment.path("source_span");if(original.path("file_id").equals(part.path("file_id"))&&start>=original.path("start_original_byte").asLong()&&end<=original.path("end_original_byte").asLong())found=true;}
                    if(!found||start<previous)throw new IllegalArgumentException("FACT_SYNTHETIC_OR_WRONG_MAP");previous=end;
                }
                JsonNode parts=node.path("source_segments"),span=node.path("span");if(span.isObject()&&(span.path("start_original_byte").asLong()!=parts.get(0).path("start_original_byte").asLong()||span.path("end_original_byte").asLong()!=parts.get(parts.size()-1).path("end_original_byte").asLong()))throw new IllegalArgumentException("FACT_COMPOSITE_ENCLOSURE");
            }
        }
    }
}
