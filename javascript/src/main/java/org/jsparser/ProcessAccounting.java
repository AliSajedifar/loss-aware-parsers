package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import org.jsparser.identity.Keys;
import org.jsparser.common.Hashing;

/** Finite input/profile obligations. Completion follows validateCore, before serialization. */
final class ProcessAccounting {
    static final List<String> RULES=List.of("R13_SOURCE_IDENTITY_NORMALIZATION", "R13_REQUIRED_NATIVE_INTEGRITY");
    private final List<JsonNode> anchors;
    private final String binding;
    private ProcessAccounting(List<JsonNode> anchors,String binding){this.anchors=anchors;this.binding=binding;}
    static ProcessAccounting declare(JsonNode selectedInputs,String binding) {
        List<JsonNode> anchors=new ArrayList<>();selectedInputs.forEach(a->anchors.add(a.deepCopy()));
        return new ProcessAccounting(anchors,binding);
    }
    ObjectNode pending(){return Json.obj("status","PENDING_CORE_VALIDATION","anchors",anchors,"producer_binding",binding,"rules",RULES);}
    static ProcessAccounting restore(JsonNode n){
        Json.keys(n,"status","anchors","producer_binding","rules");
        if(!n.path("status").asText().equals("PENDING_CORE_VALIDATION")||!n.path("rules").equals(Json.node(RULES))||!n.path("anchors").isArray())throw new IllegalArgumentException("RECOVERY_ACCOUNTING_STATE");
        return declare(n.path("anchors"),Json.str(n,"producer_binding"));
    }
    void complete(ObjectNode b,ObjectNode catalog) {
        Keys keys=new Keys();
        // Only these process families change after validateCore. Source facts, resolutions,
        // mirrors and diagnostics are immutable at this boundary; CheckedContinuation proves the delta.
        Map<List<String>,List<JsonNode>> families=new HashMap<>();
        for(JsonNode p:NativeFinalization.payloads(b))for(JsonNode f:p.path("coverage_families"))
            if(Set.of("JS.NORMALIZATION","JS.VALIDATION").contains(f.path("family").asText()))
                families.computeIfAbsent(List.of(p.path("source_file_id").asText(),f.path("context_id").asText(),f.path("family").asText()),ignored->new NodeHandles()).add(f);
        int added=0;
        for(JsonNode m:anchors) {
            for(String rule:RULES) {
                String family=rule.equals(RULES.get(0))?"JS.NORMALIZATION":"JS.VALIDATION", dimension=family.substring(3);
                ObjectNode ev=evidence(keys,m,rule,binding);
                ((ArrayNode)catalog.path("evidence")).add(ev);
                ObjectNode c=candidate(keys,m,rule,ev.path("id").asText());((ArrayNode)catalog.path("inventory_candidates")).add(c);
                NativeValidation.normalizeSets(ev);NativeValidation.normalizeSets(c);
                ((ArrayNode)b.path("coverage").path("events")).add(Json.obj("candidate",Json.obj("dimension",dimension,"kind",family,"source_key",c.path("source_key")),"candidate_id",c.path("id"),"output_fact_ids",c.path("output_fact_ids"),"terminal_state","EMITTED","diagnostic_ids",Json.arr()));
                for(JsonNode f:families.getOrDefault(List.of(m.path("file_id").asText(),m.path("context_id").asText(),family),List.of())) {
                    ((ArrayNode)f.path("observed_candidate_ids")).add(c.path("id"));
                    ((ArrayNode)f.path("expected_output_fact_ids")).add(ev.path("id"));
                    ((ObjectNode)f).put("reason_code","R13_DECLARED_PROCESS_CHECK_COMPLETED");
                }
                added++;WorkProgress.unit();
            }
        }
        ObjectNode coverage=(ObjectNode)b.path("coverage");
        coverage.put("observed_candidates",coverage.path("observed_candidates").asInt()+added);
        coverage.put("terminal_candidates",coverage.path("terminal_candidates").asInt()+added);
        ObjectNode buckets=(ObjectNode)coverage.path("terminal_buckets");
        buckets.put("EMITTED",buckets.path("EMITTED").asInt()+added);
        // Normalize precisely the new records and changed sets, then the three appended arrays.
        for(List<JsonNode> rows:families.values())for(JsonNode f:rows)NativeValidation.normalizeSets(f);
        NativeValidation.sort((ArrayNode)catalog.path("evidence"),"id");
        NativeValidation.sort((ArrayNode)catalog.path("inventory_candidates"),"id");
        NativeValidation.sort((ArrayNode)coverage.path("events"),"candidate_id");
        refreshMode(b);
    }
    static ObjectNode evidence(Keys keys,JsonNode m,String rule,String binding) {
        ObjectNode e=keys.record("evidence","evidence_kind","PROFILE_RULE","input_anchor",Json.canonical(Json.arr(m.path("file_id"),m.path("context_id"))),"rule_or_none",rule,"occurrence_ordinal","0");
        e.setAll(Json.obj("kind","PROFILE_RULE","description","SATISFIED at PRE_PROCESS_ACCOUNTING by NativeValidation.validateCore; source custody, normalized identities, required schema/joins/owners/spans/maps/resolution/family checks completed. Explicit source losses remain losses. Validator binding: "+binding,"input_ids",Json.arr(m.path("file_id"),m.path("context_id")),"diagnostic_ids",Json.arr(),"requirement_refs",Json.arr("JSR-VAL-001"),"rule_id",rule));return e;
    }
    static ObjectNode candidate(Keys keys,JsonNode m,String rule,String evidence) {
        String family=rule.equals(RULES.get(0))?"JS.NORMALIZATION":"JS.VALIDATION";
        String source=keys.record("candidate","family",family,"input_anchor",m.path("file_id").asText()+":"+rule,"context",m.path("context_id").asText()).path("semantic_key").asText();
        ObjectNode c=keys.record("candidate","dimension",family.substring(3),"family",family,"source_key",source);
        c.setAll(Json.obj("family",family,"source_key",source,"candidate_sha256",Hashing.sha256Hex(c.path("semantic_key").asText()),"observation_basis","CONTRACT_OBLIGATION","output_fact_ids",Json.arr(evidence),"requirement_refs",Json.arr("JSR-VAL-001"),"file_id",m.path("file_id"),"context_id",m.path("context_id"),"implicit_rule_id",rule));return c;
    }
    static JsonNode catalog(JsonNode b){return NativeFinalization.payloads(b).stream().filter(p->p.path("payload_kind").asText().equals("CONTEXT_CATALOG")).findFirst().orElseThrow();}
    static JsonNode find(JsonNode rows,String id){for(JsonNode r:rows)if(r.path("id").asText().equals(id))return r;throw new IllegalArgumentException("PROCESS_REQUIRED_ANCHOR");}
    static String mode(JsonNode b) {
        boolean loss=!b.path("diagnostics").isEmpty();
        for(JsonNode p:NativeFinalization.payloads(b))if(p.path("container_coverage").asText().equals("PARTIAL"))loss=true;
        for(JsonNode f:b.path("source_files"))if(!f.path("parse_status").asText().equals("PARSED_FULL"))loss=true;
        for(JsonNode p:NativeFinalization.payloads(b))for(JsonNode f:p.path("coverage_families"))if(!f.path("closure_status").asText().equals("EXACT"))loss=true;
        return loss?"DEGRADED":"FULL";
    }
    static void refreshMode(ObjectNode b){((ObjectNode)b.path("analysis")).put("achieved_mode",mode(b));}
    static void validate(JsonNode b) {
        JsonNode catalog=catalog(b);String binding=catalog.path("implementation_configuration").path("host_binding").asText();Keys keys=new Keys();
        Map<String,JsonNode> actual=new HashMap<>();for(JsonNode c:catalog.path("inventory_candidates"))if(c.path("observation_basis").asText().equals("CONTRACT_OBLIGATION"))actual.put(c.path("id").asText(),c);
        Map<String,JsonNode> evidenceById=new HashMap<>();for(JsonNode e:catalog.path("evidence"))evidenceById.putIfAbsent(e.path("id").asText(),e);
        for(JsonNode m:catalog.path("memberships"))for(String rule:RULES){ObjectNode e=evidence(keys,m,rule,binding),c=candidate(keys,m,rule,e.path("id").asText());
            JsonNode found=evidenceById.get(e.path("id").asText());if(found==null)throw new IllegalArgumentException("PROCESS_REQUIRED_ANCHOR");
            if(!c.equals(actual.remove(c.path("id").asText()))||!e.equals(found))throw new IllegalArgumentException("FALSE_PROCESS_COMPLETION");
        }
        for(JsonNode p:NativeFinalization.payloads(b))for(JsonNode f:p.path("coverage_families"))if(Set.of("JS.NORMALIZATION","JS.VALIDATION").contains(f.path("family").asText())&&(!f.path("applicability").asText().equals("APPLICABLE")||!f.path("closure_status").asText().equals("EXACT")||!f.path("denominator_status").asText().equals("OBSERVED_COMPLETE")||!f.path("reason_code").asText().equals("R13_DECLARED_PROCESS_CHECK_COMPLETED")))throw new IllegalArgumentException("FALSE_PROCESS_FAMILY_DISPOSITION");
        if(!actual.isEmpty()||!b.path("analysis").path("achieved_mode").asText().equals(mode(b)))throw new IllegalArgumentException("PROCESS_UNIVERSE_OR_MODE");
    }
}
