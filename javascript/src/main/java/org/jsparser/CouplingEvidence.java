package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.jsparser.common.Hashing;

/** Opt-in, separately versioned candidates. It cannot modify the canonical bundle. */
public final class CouplingEvidence {
    public static final String VERSION="javascript-coupling-evidence-0.1.0";
    private static final Set<String> RULES=Set.of("mongoose-model-r3-v1","named-di-r3-v1","finite-route-chain-r3-v1");
    private static final Set<String> SOURCE_ROLES=Set.of("DI_LOOKUP","MODEL_LOOKUP","MODEL_SCHEMA_REF","CONVENTION_ROUTE","COMPUTED_MODULE_LOAD");
    private record Summary(JsonNode evidence,JsonNode data,String file,String context) {}
    private CouplingEvidence() {}
    public static ObjectNode create(ObjectNode bundle,String baseHash) throws Exception {
        List<Summary> summaries=summaries(bundle);
        ArrayNode records=Json.arr();Map<String,Integer> coverage=new TreeMap<>();for(String k:List.of("recognized","linked","ambiguous","unresolved","unsupported"))coverage.put(k,0);
        for(Summary source:summaries) {
            String kind=source.data.path("role").asText();if(!SOURCE_ROLES.contains(kind))continue;
            coverage.compute("recognized",(k,v)->v+1);ArrayNode candidates=Json.arr();List<String> supporting=new ArrayList<>();supporting.add(source.evidence.path("id").asText());
            boolean di=kind.equals("DI_LOOKUP"),model=kind.equals("MODEL_LOOKUP");
            List<Summary> registry=registry(summaries,source);
            List<Summary> discovery=registry.stream().filter(s->s.data.path("role").asText().equals("DI_DISCOVERY")).toList(),registration=registry.stream().filter(s->s.data.path("role").asText().equals("DI_REGISTRATION")).toList();
            boolean registryProven=!di||!discovery.isEmpty()&&!registration.isEmpty();
            if(registryProven&&(di||model)&&!source.data.path("name").asText().equals("<dynamic>")) {
                for(Summary provider:registry)if(provider(provider,source)) {
                    candidates.add(Json.obj("target_file_id",provider.file,"evidence_refs",Json.arr(provider.evidence.path("id"))));
                }
                discovery.forEach(s->supporting.add(s.evidence.path("id").asText()));registration.forEach(s->supporting.add(s.evidence.path("id").asText()));
            }
            List<JsonNode> targets=new ArrayList<>();candidates.forEach(targets::add);targets.sort(Comparator.comparing(n->n.path("target_file_id").asText()));candidates.removeAll();Set<String> seen=new HashSet<>();for(JsonNode t:targets)if(seen.add(Json.canonical(t)))candidates.add(t);
            String status=candidates.size()>1?"ambiguous":candidates.size()==1?"linked":di||model?"unresolved":"unsupported";coverage.compute(status,(k,v)->v+1);
            String occurrence=occurrence(source);
            String rule=source.evidence.path("rule_id").asText(),id="coupling:"+Hashing.sha256Hex(Json.bytes(Json.arr(VERSION,DevelopmentAnalysis.PROFILE,rule,source.context,occurrence,kind)));
            String reason=!registryProven?"Missing source-backed discovery/registration for this registry":candidates.isEmpty()?kind.equals("MODEL_SCHEMA_REF")?"Schema ref evidence is retained separately; no database I/O or runtime target inferred":kind.equals("CONVENTION_ROUTE")||kind.equals("COMPUTED_MODULE_LOAD")?"Partial model/controller inventory and unqualified dynamic receiver/factory chain; no finite route target asserted":"No compatible provider in the evidenced bounded registry":candidates.size()>1?"Multiple compatible static providers; selection/override and activation remain unknown":"Compatible source registration in the same evidenced registry; conditional static candidate";
            records.add(Json.obj("id",id,"kind",kind,"source_file_id",source.file,"context_id",source.context,"occurrence_id",occurrence,"rule_id",rule,"evidence_refs",supporting.stream().sorted().distinct().toList(),"candidate_completeness",candidates.isEmpty()?"UNENUMERATED":"PARTIAL","target_candidates",candidates,"activation",candidates.isEmpty()?"UNKNOWN":"CONDITIONAL","runtime_dispatch","UNKNOWN","conditions",Json.arr("Only the declared acquired source inventory is considered",di?"Tenant/feature activation, discovery, module priority, scope initialization and external injection semantics must agree":model||kind.equals("MODEL_SCHEMA_REF")?"The imported Mongoose package instance/connection must be shared and registration must execute before use":"Cwd/alias roots, inventory transformations, controller override/fallback and router receiver remain unqualified"),"reason",reason));
        }
        List<JsonNode> orderedRecords=new ArrayList<>();records.forEach(orderedRecords::add);orderedRecords.sort(Comparator.comparing(n->n.path("id").asText()));records.removeAll();orderedRecords.forEach(records::add);
        ArrayNode rules=Json.arr();for(String rule:List.of("finite-route-chain-r3-v1","mongoose-model-r3-v1","named-di-r3-v1"))rules.add(Json.obj("rule_id",rule,"version","1","inventory_binding",bundle.path("repository_snapshots").get(0).path("content_manifest_hash"),"assumptions",Json.arr("Partial static inventory; no activation or dispatch proof","Source is data only")));
        ObjectNode sidecar=Json.obj("schema_version",VERSION,"base_bundle_sha256",baseHash,"profile_id",DevelopmentAnalysis.PROFILE,"rule_bindings",rules,"records",records,"coverage",Json.obj("scope","Recognized obligations in selected parsed sources; not repository-wide recall","counts",coverage));
        validate(sidecar,bundle,baseHash);return sidecar;
    }
    public static void validate(JsonNode sidecar,JsonNode bundle,String hash) {
        Json.keys(sidecar,"schema_version","base_bundle_sha256","profile_id","rule_bindings","records","coverage");if(!sidecar.path("base_bundle_sha256").asText().equals(hash)||!sidecar.path("schema_version").asText().equals(VERSION))throw new IllegalArgumentException("SIDECAR_BINDING");
        Set<String> ids=new HashSet<>();collect(bundle,ids);Set<String> unique=new HashSet<>(),seenSources=new HashSet<>();
        List<Summary> summaries=summaries(bundle);Map<String,Summary> evidence=new HashMap<>();for(Summary s:summaries)evidence.put(s.evidence.path("id").asText(),s);
        for(JsonNode r:sidecar.path("records")) {
            Json.keys(r,"id","kind","source_file_id","context_id","occurrence_id","rule_id","evidence_refs","candidate_completeness","target_candidates","activation","runtime_dispatch","conditions","reason");
            String expected="coupling:"+Hashing.sha256Hex(Json.bytes(Json.arr(VERSION,sidecar.path("profile_id"),r.path("rule_id"),r.path("context_id"),r.path("occurrence_id"),r.path("kind"))));if(!unique.add(r.path("id").asText())||!expected.equals(r.path("id").asText()))throw new IllegalArgumentException("SIDECAR_ID");
            for(String k:List.of("source_file_id","context_id","occurrence_id"))if(!ids.contains(r.path(k).asText()))throw new IllegalArgumentException("SIDECAR_DANGLING");for(JsonNode e:r.path("evidence_refs"))if(!ids.contains(e.asText()))throw new IllegalArgumentException("SIDECAR_EVIDENCE");
            for(JsonNode t:r.path("target_candidates")){if(!ids.contains(t.path("target_file_id").asText()))throw new IllegalArgumentException("SIDECAR_TARGET");for(JsonNode e:t.path("evidence_refs"))if(!ids.contains(e.asText()))throw new IllegalArgumentException("SIDECAR_TARGET_EVIDENCE");}
            List<Summary> sources=new ArrayList<>();for(JsonNode ref:r.path("evidence_refs")){Summary s=evidence.get(ref.asText());if(s!=null&&SOURCE_ROLES.contains(s.data.path("role").asText()))sources.add(s);}
            require(sources.size()==1,"SIDECAR_SOURCE_PROVENANCE");Summary source=sources.getFirst();
            require(seenSources.add(source.evidence.path("id").asText())&&source.file.equals(r.path("source_file_id").asText())&&source.context.equals(r.path("context_id").asText())&&occurrence(source).equals(r.path("occurrence_id").asText())&&source.data.path("role").equals(r.path("kind"))&&source.evidence.path("rule_id").equals(r.path("rule_id")),"SIDECAR_CONTEXT_OCCURRENCE_JOIN");
            List<Summary> registry=registry(summaries,source);boolean di=source.data.path("role").asText().equals("DI_LOOKUP"),model=source.data.path("role").asText().equals("MODEL_LOOKUP");
            boolean proven=!di||registry.stream().anyMatch(s->s.data.path("role").asText().equals("DI_DISCOVERY"))&&registry.stream().anyMatch(s->s.data.path("role").asText().equals("DI_REGISTRATION"));
            Set<String> expectedSupport=new TreeSet<>(Set.of(source.evidence.path("id").asText())),expectedTargets=new TreeSet<>();
            if(proven&&(di||model)&&!source.data.path("name").asText().equals("<dynamic>"))for(Summary s:registry){
                if(Set.of("DI_DISCOVERY","DI_REGISTRATION").contains(s.data.path("role").asText()))expectedSupport.add(s.evidence.path("id").asText());
                if(provider(s,source))expectedTargets.add(Json.canonical(Json.obj("target_file_id",s.file,"evidence_refs",Json.arr(s.evidence.path("id")))));
            }
            Set<String> support=new TreeSet<>();for(JsonNode ref:r.path("evidence_refs"))support.add(ref.asText());require(support.size()==r.path("evidence_refs").size()&&support.equals(expectedSupport),"SIDECAR_REGISTRY_PROOF_JOIN");
            Set<String> targets=new TreeSet<>();for(JsonNode target:r.path("target_candidates"))targets.add(Json.canonical(target));require(targets.size()==r.path("target_candidates").size()&&targets.equals(expectedTargets),"SIDECAR_PROVIDER_CONTEXT_JOIN");
            if(!r.path("runtime_dispatch").asText().equals("UNKNOWN")||r.path("target_candidates").isEmpty()&&!r.path("candidate_completeness").asText().equals("UNENUMERATED"))throw new IllegalArgumentException("SIDECAR_UNCERTAINTY");
        }
        require(seenSources.size()==summaries.stream().filter(s->SOURCE_ROLES.contains(s.data.path("role").asText())).count(),"SIDECAR_SOURCE_COVERAGE");
    }
    private static void require(boolean condition,String cause){if(!condition)throw new IllegalArgumentException(cause);}
    private static List<Summary> registry(List<Summary> summaries,Summary source){return summaries.stream().filter(s->s.context.equals(source.context)&&s.data.path("registry").equals(source.data.path("registry"))).toList();}
    private static boolean provider(Summary s,Summary source){boolean di=source.data.path("role").asText().equals("DI_LOOKUP");return s.data.path("role").asText().equals(di?"DI_PROVIDER":"MODEL_PROVIDER")&&s.data.path("name").equals(source.data.path("name"))&&(di||s.data.path("schema_verified").asBoolean());}
    private static String occurrence(Summary source){for(JsonNode input:source.evidence.path("input_ids"))if(input.asText().startsWith("invocation:"))return input.asText();return source.evidence.path("id").asText();}
    private static List<Summary> summaries(JsonNode bundle) {
        Map<String,JsonNode> units=new HashMap<>(),calls=new HashMap<>();Set<String> memberships=new HashSet<>(),files=new HashSet<>();List<JsonNode> evidence=new ArrayList<>();
        for(JsonNode f:bundle.path("source_files"))files.add(f.path("id").asText());for(JsonNode call:bundle.path("invocation_sites"))calls.put(call.path("id").asText(),call);
        for(JsonNode ex:bundle.path("extensions")){
            JsonNode p=ex.path("payload");for(JsonNode unit:p.path("parse_units"))units.put(unit.path("id").asText(),unit);
            if(p.path("payload_kind").asText().equals("CONTEXT_CATALOG")){p.path("evidence").forEach(evidence::add);for(JsonNode m:p.path("memberships"))memberships.add(m.path("file_id").asText()+"|"+m.path("context_id").asText());}
        }
        List<Summary> result=new ArrayList<>();
        for(JsonNode e:evidence)if(RULES.contains(e.path("rule_id").asText())){
            String file=e.path("span").path("file_id").asText();List<JsonNode> origins=new ArrayList<>();boolean fileInput=false;
            for(JsonNode input:e.path("input_ids")){if(units.containsKey(input.asText()))origins.add(units.get(input.asText()));if(input.asText().equals(file))fileInput=true;}
            require(origins.size()==1&&fileInput&&files.contains(file),"COUPLING_PARSE_PROVENANCE_UNESTABLISHED");JsonNode unit=origins.getFirst();String context=unit.path("context_id").asText();
            require(unit.path("file_id").asText().equals(file)&&memberships.contains(file+"|"+context),"COUPLING_PARSE_MEMBERSHIP_JOIN");
            int invocationInputs=0;for(JsonNode input:e.path("input_ids"))if(input.asText().startsWith("invocation:")){
                JsonNode call=calls.get(input.asText());require(call!=null&&call.path("file_id").asText().equals(file)&&call.path("context_id").asText().equals(context)&&call.path("span").equals(e.path("span")),"COUPLING_INVOCATION_PROVENANCE_JOIN");invocationInputs++;
            }
            require(invocationInputs<=1,"COUPLING_INVOCATION_PROVENANCE_JOIN");
            try{result.add(new Summary(e,Json.parse(e.path("description").asText().getBytes(StandardCharsets.UTF_8)),file,context));}catch(Exception invalid){throw new IllegalArgumentException("COUPLING_SUMMARY_DATA",invalid);}
        }
        return result;
    }
    private static void collect(JsonNode n,Set<String> ids){if(n.isObject()&&n.has("id"))ids.add(n.path("id").asText());if(n.isContainerNode())for(JsonNode c:n)collect(c,ids);}
}
