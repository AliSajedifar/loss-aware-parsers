package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import org.jsparser.identity.Keys;

/** Exact authored callee-expression joins. No identifier, receiver, or value-flow inference. */
final class DirectCallee {
    static final String RULE="DIRECT_FUNCTION_EXPRESSION_CALLEE_V1";
    private final Map<String,JsonNode> entities=new HashMap<>(),files=new HashMap<>(),regions=new HashMap<>(),contexts=new HashMap<>();
    private final Map<String,List<JsonNode>> details=new HashMap<>(),anchors=new HashMap<>(),units=new HashMap<>();
    private final Set<String> duplicateEntities=new HashSet<>();
    private final Map<String,List<JsonNode>> syntax=new HashMap<>();
    DirectCallee(Iterable<JsonNode> entityRows,Iterable<JsonNode> executableRows,Iterable<JsonNode> fileRows,List<? extends JsonNode> payloads) {
        for(JsonNode e:entityRows){String id=e.path("id").asText();if(entities.putIfAbsent(id,e)!=null)duplicateEntities.add(id);if(e.path("kind").asText().equals("EXECUTABLE"))anchors.computeIfAbsent(anchor(e,e.path("span")),k->new ArrayList<>()).add(e);}
        for(JsonNode d:executableRows)details.computeIfAbsent(d.path("entity_id").asText(),k->new ArrayList<>()).add(d);
        for(JsonNode f:fileRows)files.put(f.path("id").asText(),f);
        for(JsonNode p:payloads){for(JsonNode r:p.path("regions"))regions.put(r.path("id").asText(),r);for(JsonNode c:p.path("contexts"))contexts.put(c.path("id").asText(),c);for(JsonNode u:p.path("parse_units"))units.computeIfAbsent(u.path("file_id").asText()+"|"+u.path("context_id").asText(),k->new ArrayList<>()).add(u);for(JsonNode ev:p.path("evidence"))if(ev.path("rule_id").asText().equals("DIRECT_FUNCTION_CALLEE_SYNTAX_V1"))for(JsonNode id:ev.path("input_ids"))if(id.asText().startsWith("invocation:"))syntax.computeIfAbsent(id.asText(),k->new ArrayList<>()).add(ev);}
    }
    record Decision(String status,List<String> candidates,List<String> inputs,List<String> missing) { boolean proved(){return status.equals("PROVEN");} }
    private static String anchor(JsonNode e,JsonNode s){return e.path("file_id").asText()+"|"+e.path("context_id").asText()+"|"+e.path("region_id").asText()+"|"+s.path("start_original_byte").asText()+"|"+s.path("end_original_byte").asText();}
    private static boolean nonempty(JsonNode n,String key){return n.path(key).isTextual()&&!n.path(key).asText().isEmpty();}
    private static boolean span(JsonNode s,String file){return s.path("file_id").asText().equals(file)&&s.path("start_original_byte").isIntegralNumber()&&s.path("end_original_byte").isIntegralNumber()&&s.path("start_original_byte").asLong()>=0&&s.path("end_original_byte").asLong()>s.path("start_original_byte").asLong();}
    private static boolean sameEnvironment(JsonNode a,JsonNode b){if(a==null||b==null)return false;for(String key:List.of("file_id","context_id","region_id"))if(!nonempty(a,key)||!a.path(key).equals(b.path(key)))return false;return true;}
    private static boolean sameSpan(JsonNode a,JsonNode b){return a.isObject()&&b.isObject()&&Json.canonical(a).equals(Json.canonical(b));}
    Decision evaluate(JsonNode site) {
        if(!site.path("kind").asText().equals("CALL")||site.has("callee_binding_reference_id"))return new Decision("NOT_APPLICABLE",List.of(),List.of(),List.of());
        List<JsonNode> matches=anchors.getOrDefault(anchor(site,site.path("callee_span")),List.of());
        List<JsonNode> witnesses=syntax.getOrDefault(site.path("id").asText(),List.of());JsonNode witness=null;
        if(witnesses.size()==1){witness=witnesses.getFirst();List<String> ids=NativeFinalization.strings(witness.path("input_ids")).stream().filter(id->id.startsWith("exec:")).toList();if(matches.isEmpty()&&ids.size()==1&&entities.containsKey(ids.getFirst()))matches=List.of(entities.get(ids.getFirst()));}
        if(matches.isEmpty())return new Decision("NOT_APPLICABLE",List.of(),List.of(),List.of("NO_EXACT_CALLEE_DECLARATION"));
        TreeSet<String> candidates=new TreeSet<>(),inputs=new TreeSet<>(),missing=new TreeSet<>();
        for(JsonNode e:matches)candidates.add(e.path("id").asText());
        if(matches.size()!=1||candidates.size()!=1)return new Decision("PARTIAL",List.copyOf(candidates),List.of(),List.of("NON_UNIQUE_EXACT_ANCHOR"));
        JsonNode e=matches.getFirst();String id=e.path("id").asText(),file=site.path("file_id").asText();
        if(anchors.getOrDefault(anchor(e,e.path("span")),List.of()).size()!=1)missing.add("NON_UNIQUE_DECLARATION_ANCHOR");
        List<JsonNode> ds=details.getOrDefault(id,List.of());
        if(ds.size()!=1)missing.add("EXECUTABLE_DETAIL_NOT_UNIQUE");
        JsonNode d=ds.size()==1?ds.getFirst():Json.obj();
        if(!Set.of("FUNCTION_EXPRESSION","ARROW_FUNCTION").contains(d.path("executable_kind").asText()))return new Decision("NOT_APPLICABLE",List.of(),List.of(),List.of("NOT_A_DIRECT_FUNCTION_EXPRESSION"));
        if(duplicateEntities.contains(id))missing.add("DUPLICATE_ENTITY_ID");
        boolean exact=sameSpan(site.path("callee_span"),e.path("span"));
        boolean witnessed=witness!=null&&sameSpan(witness.path("span"),e.path("span"))&&NativeFinalization.strings(witness.path("input_ids")).contains(id)&&NativeFinalization.strings(site.path("declared_target").path("evidence_refs")).contains(witness.path("id").asText());
        if(witnesses.size()>1)missing.add("NON_UNIQUE_SYNTAX_WITNESS");
        if(!span(site.path("callee_span"),file)||!sameSpan(e.path("span"),d.path("declaration_span"))||(!exact&&!witnessed)||e.path("span").path("start_original_byte").asLong()<site.path("callee_span").path("start_original_byte").asLong()||e.path("span").path("end_original_byte").asLong()>site.path("callee_span").path("end_original_byte").asLong())missing.add("EXACT_DECLARATION_SPAN_JOIN");
        if(witnessed)inputs.add(witness.path("id").asText());
        if(!span(site.path("span"),file)||site.path("span").path("start_original_byte").asLong()>site.path("callee_span").path("start_original_byte").asLong()||site.path("span").path("end_original_byte").asLong()<site.path("callee_span").path("end_original_byte").asLong())missing.add("CALLEE_NOT_INSIDE_SITE");
        JsonNode owner=entities.get(e.path("owner_id").asText()),scope=entities.get(site.path("enclosing_scope_id").asText()),caller=entities.get(site.path("caller_id").asText());
        if(!sameEnvironment(site,e)||!sameEnvironment(site,owner)||!sameEnvironment(site,scope)||!sameEnvironment(site,caller))missing.add("EXACT_OWNER_CALLER_SCOPE_CONTEXT_JOIN");
        if(!nonempty(e,"owner_id")||!e.path("owner_id").equals(d.path("owner_id"))||!e.path("enclosing_scope_id").equals(site.path("enclosing_scope_id")))missing.add("LEXICAL_OWNER_JOIN");
        if(!e.path("origin").asText().equals("HANDWRITTEN")||!e.path("inclusion_state").asText().equals("INCLUDED")||!d.path("origin").asText().equals("HANDWRITTEN")||!d.has("implicit")||d.path("implicit").asBoolean())missing.add("AUTHORED_DECLARATION_REQUIRED");
        JsonNode f=files.get(file),region=regions.get(site.path("region_id").asText());
        if(f==null)missing.add("SOURCE_FILE_REQUIRED");else if(f.has("source_view"))missing.add("RESTRICTED_SOURCE_VIEW_NOT_REPLAYED");
        if(e.has("source_extent"))missing.add("PARTIAL_SOURCE_EXTENT_NOT_REPLAYED");
        if(!contexts.containsKey(site.path("context_id").asText()))missing.add("CONTEXT_REQUIRED");
        if(region==null||!region.path("file_id").asText().equals(file)||!region.path("admission").asText().equals("INCLUDED")||!NativeFinalization.strings(region.path("context_ids")).contains(site.path("context_id").asText()))missing.add("REGION_CONTEXT_REQUIRED");
        List<JsonNode> parsed=units.getOrDefault(file+"|"+site.path("context_id").asText(),List.of()).stream().filter(u->NativeFinalization.strings(u.path("region_ids")).contains(site.path("region_id").asText())).toList();
        if(parsed.size()!=1||!parsed.getFirst().path("coverage_complete").asBoolean(false)||!parsed.getFirst().path("parse_status").asText().equals("PARSED_FULL"))missing.add("COMPLETE_PARSE_UNIT_REQUIRED");
        else inputs.add(parsed.getFirst().path("id").asText());
        String cause=site.path("declared_target").path("reason_code").asText(site.path("declared_target").path("cause_code").asText());
        if(cause.equals("DYNAMIC_ENVIRONMENT_TARGET_UNKNOWN"))missing.add("DYNAMIC_ENVIRONMENT_RETAINED");
        for(String value:List.of(site.path("id").asText(),id,file,site.path("context_id").asText(),site.path("region_id").asText(),site.path("caller_id").asText(),site.path("enclosing_scope_id").asText(),e.path("owner_id").asText()))if(!value.isEmpty())inputs.add(value);
        return new Decision(missing.isEmpty()?"PROVEN":"PARTIAL",List.copyOf(candidates),List.copyOf(inputs),List.copyOf(missing));
    }
    static ObjectNode evidence(JsonNode site,Decision decision,Keys keys) {
        if(!decision.proved())throw new IllegalArgumentException("DIRECT_CALLEE_PROOF_REQUIRED");
        ObjectNode ev=keys.record("evidence","evidence_kind","DECLARATION_LINK","input_anchor",site.path("id").asText(),"rule_or_none",RULE,"occurrence_ordinal","0");
        ev.setAll(Json.obj("kind","DECLARATION_LINK","rule_id",RULE,"description","Exact complete authored function expression is the callee, by identical span or native parentheses-only AST witness, in the same source, region, context and lexical scope; potential static call; runtime dispatch remains UNKNOWN","input_ids",Json.node(decision.inputs()),"diagnostic_ids",Json.arr(),"requirement_refs",DevelopmentAnalysis.REQ));return ev;
    }
    static ObjectNode question(JsonNode old,Decision decision,String evidenceId) {
        if(!decision.proved())throw new IllegalArgumentException("DIRECT_CALLEE_PROOF_REQUIRED");
        ArrayNode evidence=old.path("evidence_refs").isArray()?old.path("evidence_refs").deepCopy():Json.arr();if(!NativeFinalization.strings(evidence).contains(evidenceId))evidence.add(evidenceId);
        return Json.obj("requested",true,"attempted",true,"status","RESOLVED_LOCAL","candidate_completeness","COMPLETE","target",Json.obj("reference_kind","LOCAL","stable_id",decision.candidates().getFirst(),"descriptor","exact authored callee expression"),"candidates",Json.arr(),"diagnostic_ids",Json.arr(),"evidence_refs",evidence);
    }
}
