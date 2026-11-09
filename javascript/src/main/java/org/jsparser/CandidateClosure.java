package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import org.jsparser.identity.Keys;
import org.jsparser.common.Hashing;

/** Keyed source/owner closure, not an aggregate count comparison. */
public final class CandidateClosure {
    public record Closed(ArrayNode candidates,ArrayNode events,int explicitlyDropped) {}
    private CandidateClosure() {}
    public static Closed close(ProjectionDecoder p,Keys keys,Map<String,String> dimensions) {
        Map<String,List<String>> emitted=new LinkedHashMap<>();
        Map<String,JsonNode> byId=new HashMap<>();Map<String,List<String>> entityDetails=new HashMap<>();Map<String,List<JsonNode>> lexicalDetails=new HashMap<>();
        for(var entry:p.values.entrySet()) {JsonNode value=entry.getValue();String kind=p.kinds.get(entry.getKey());byId.put(value.path("id").asText(),value);
            if(kind.equals("DECLARATION")&&Set.of("PROGRAM_DETAIL","SCOPE_DETAIL").contains(value.path("kind").asText()))entityDetails.computeIfAbsent(value.path("base_entity_id").asText(),ignored->new ArrayList<>()).add(value.path("id").asText());
            if(kind.equals("LEXICAL_FACT"))lexicalDetails.computeIfAbsent(value.path("target_id").asText(),ignored->new ArrayList<>()).add(value);
        }
        for(var entry:p.values.entrySet()) {
            String h=entry.getKey(),kind=p.kinds.get(h);JsonNode v=entry.getValue();String family=ProjectionDecoder.FAMILY.get(kind);
            if(kind.equals("ENTITY"))family=v.path("kind").asText().equals("BINDING")?"JS.BINDING":"JS.ENTITY";
            if(kind.equals("DECLARATION")&&Set.of("PROGRAM_DETAIL","SCOPE_DETAIL").contains(v.path("kind").asText()))continue;
            boolean arraySequence=kind.equals("ORDERED_SEQUENCE")&&v.path("kind").asText().equals("ARRAY_ELEMENTS");
            if(arraySequence)family="JS.ARRAY_ELEMENT";
            if(family==null)continue;
            JsonNode span=v.path("span");String owner;
            if(kind.equals("ENTITY")&&v.path("kind").asText().equals("PROGRAM"))owner="<none>";
            else if(kind.equals("CAPTURE")){String first=p.raw(h).path("reference_ids").get(0).path("local_ref").asText();span=p.values.get(first).path("span");owner=v.path("capturing_executable_id").asText();}
            else {
                owner=null;
                for(String field:List.of("owner_id","caller_id","source_entity_id","containment_owner_id"))if(v.has(field)){owner=v.path(field).asText();break;}
                if(owner==null)owner=p.sourceOwner(h);
            }
            int role=arraySequence?1:0;
            if(kind.equals("ENTITY")&&v.path("origin").asText().equals("LANGUAGE_IMPLICIT")) {
                String anchor=p.raw(h).path("implicit_anchor_id").path("local_ref").asText();span=p.values.get(anchor).path("span");
                role=switch(v.path("implicit_reason_code").asText()){case "THIS_ENVIRONMENT_R7"->10;case "ARGUMENTS_ENVIRONMENT_R7"->11;case "SUPER_HOME_ENVIRONMENT_R7"->12;default->throw new IllegalArgumentException("UNKNOWN_IMPLICIT_RULE");};
            }
            String key=sourceKey(p,keys,family,owner,span,role);
            emitted.computeIfAbsent(key,k->new ArrayList<>()).add(v.path("id").asText());
        }
        Set<String> observed=new HashSet<>(),handles=new HashSet<>();ArrayNode candidates=Json.arr(),events=Json.arr();int dropped=0;
        Map<JsonNode,String> ownerIds=new HashMap<>();
        for(JsonNode o:p.observations) {
            String family=Json.str(o,"family");if(!dimensions.containsKey(family))throw new IllegalArgumentException("UNKNOWN_CANDIDATE_FAMILY");
            if(!handles.add(Json.str(o,"observation_handle")))throw new IllegalArgumentException("DUPLICATE_OBSERVATION_HANDLE");
            String owner=ownerIds.computeIfAbsent(o.path("owner_address"),address->ownerId(p,keys,address));JsonNode span=p.publicSpan(o.path("anchor"));
            int ordinal=Math.toIntExact(Json.integer(o,"role_ordinal",Integer.MAX_VALUE));String sourceKey=sourceKey(p,keys,family,owner,span,ordinal);
            if(!observed.add(sourceKey))throw new IllegalArgumentException("DUPLICATE_SOURCE_OBSERVATION:"+sourceKey);
            List<String> facts=emitted.remove(sourceKey);boolean missing=facts==null;
            if(!missing&&facts.size()!=1)throw new IllegalArgumentException("REPLACED_OR_DUPLICATE_FACT:"+sourceKey);
            List<String> diagnostics=new ArrayList<>();
            if(missing) {
                for(var value:p.values.entrySet())if(p.kinds.get(value.getKey()).equals("DIAGNOSTIC")) {
                    JsonNode d=value.getValue(),location=d.path("location");
                    if(d.path("code").asText().equals("JS-UNSUPPORTED-SURFACE")&&location.path("start_original_byte").asLong()<=span.path("start_original_byte").asLong()&&location.path("end_original_byte").asLong()>=span.path("end_original_byte").asLong())diagnostics.add(d.path("diagnostic_id").asText());
                }
                if(diagnostics.isEmpty())throw new IllegalArgumentException("INDEPENDENT_OCCURRENCE_MISSING_OR_WRONG_OWNER:"+family+":"+span+":"+owner);
                facts=List.of();dropped++;
            }
            if(!missing) {
                List<String> associated=new ArrayList<>(facts);String primary=facts.getFirst();
                if(family.equals("JS.ENTITY"))associated.addAll(entityDetails.getOrDefault(primary,List.of()));
                if(family.equals("JS.DECLARATION")){JsonNode declaration=byId.get(primary);for(JsonNode detail:lexicalDetails.getOrDefault(declaration.path("base_entity_id").asText(),List.of()))if(detail.path("span").equals(declaration.path("name_span")))associated.add(detail.path("id").asText());}
                facts=associated.stream().sorted().distinct().toList();
            }
            ObjectNode c=keys.record("candidate","dimension",dimensions.get(family),"family",family,"source_key",sourceKey);
            c.setAll(Json.obj("family",family,"source_key",sourceKey,"candidate_sha256",Hashing.sha256Hex(c.path("semantic_key").asText()),"observation_basis",o.path("observation_basis"),"output_fact_ids",facts,"requirement_refs",o.path("requirement_refs"),"file_id",p.source.fileId(),"context_id",p.context,"region_id",p.region,"span",span));
            p.attachView(c,o.path("anchor"));
            if(!owner.equals("<none>"))c.put("owner_id",owner);if(o.has("implicit_rule_id"))c.set("implicit_rule_id",o.path("implicit_rule_id"));candidates.add(c);
            ObjectNode event=Json.obj("candidate",Json.obj("dimension",dimensions.get(family),"kind",family,"source_key",sourceKey),"candidate_id",c.path("id"),"output_fact_ids",facts,"terminal_state",missing?"DROPPED_EXPLICIT":"EMITTED","diagnostic_ids",diagnostics);
            if(missing)event.put("cause_code","UNSUPPORTED_NATIVE_SURFACE");events.add(event);
        }
        if(!emitted.isEmpty())throw new IllegalArgumentException("FACT_WITHOUT_INDEPENDENT_OBSERVATION:"+emitted.keySet().iterator().next());
        return new Closed(candidates,events,dropped);
    }
    private static String sourceKey(ProjectionDecoder p,Keys keys,String family,String owner,JsonNode span,int ordinal) {
        return keys.record("candidate","file",p.source.fileId(),"context",p.context,"region",p.region,"family",family,"source_owner",owner,"start_original_byte",span.path("start_original_byte").asText(),"end_original_byte",span.path("end_original_byte").asText(),"role_ordinal",Integer.toString(ordinal)).path("semantic_key").asText();
    }
    public static String ownerId(ProjectionDecoder p,Keys keys,JsonNode address) {
        if(!address.isArray())throw new IllegalArgumentException("OWNER_ADDRESS_ARRAY");String owner="<none>";
        for(JsonNode a:address) {
            Json.keys(a,"native_kind","start_utf16","end_utf16","role_ordinal");String kind=Json.str(a,"native_kind");
            JsonNode span=p.publicSpan(Json.obj("local_span",Json.obj("start_utf16",a.path("start_utf16"),"end_utf16",a.path("end_utf16"))));
            if(kind.equals("PROGRAM")) {if(!owner.equals("<none>")||a.path("start_utf16").asInt()!=0||a.path("end_utf16").asInt()!=p.length)throw new IllegalArgumentException("PROGRAM_ADDRESS");owner=keys.id("program","parse_unit",p.parseUnit);}
            else {
                if(owner.equals("<none>"))throw new IllegalArgumentException("OWNER_ADDRESS_WITHOUT_PROGRAM");
                String prefix=kind.equals("CLASS")?"type":kind.equals("EXECUTABLE")?"exec":kind.toLowerCase(Locale.ROOT);
                owner=keys.id(prefix,"file",p.source.fileId(),"context",p.context,"region",p.region,"native_kind",kind,"owner",owner,"start_original_byte",span.path("start_original_byte").asText(),"end_original_byte",span.path("end_original_byte").asText(),"role_ordinal",a.path("role_ordinal").asText());
            }
        }
        return owner;
    }
}
