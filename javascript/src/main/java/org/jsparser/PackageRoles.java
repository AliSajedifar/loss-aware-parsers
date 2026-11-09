package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import org.jsparser.identity.Keys;

/** Closed retained M0 projections, with the R2 operational wrappers. Nodes are shared, not cloned. */
final class PackageRoles {
    record Role(String name,String path,String key,String version){}
    static final List<Role> ROLES=List.of(
        new Role("CANONICAL_SCIENTIFIC_PAYLOAD","semantic/bundle.json","canonical_bundle_path",DevelopmentAnalysis.SCHEMA),
        new Role("JAVASCRIPT_STATIC_SEMANTICS_EXTENSION","semantic/static-semantics.json","javascript_extension_path",DevelopmentAnalysis.EXT),
        new Role("EVIDENCE_SIDECAR","evidence/source-evidence.json","evidence_sidecar_path","javascript-source-evidence-r1"),
        new Role("JAVASCRIPT_PATH_SCOPE_LEDGER","evidence/path-scope.json","path_scope_ledger_path","javascript-path-scope-r1"),
        new Role("NATIVE_COVERAGE_LOSS_RECORD","evidence/coverage-loss.json","coverage_loss_record_path","javascript-coverage-loss-r1"),
        new Role("SEMANTIC_REFERENTIAL_INTEGRITY_REPORT","validation/semantic-integrity.json","referential_integrity_path","javascript-semantic-integrity-r1"),
        new Role("IMMUTABLE_EXECUTION_RECORD","run/execution.json","execution_record_path","javascript-execution-r1"),
        new Role("EXECUTION_TELEMETRY","run/telemetry.json","execution_telemetry_path","javascript-telemetry-r2"));
    static Role role(String name){return ROLES.stream().filter(r->r.name.equals(name)).findFirst().orElseThrow(()->new IllegalArgumentException("UNKNOWN_REQUIRED_ROLE"));}
    static ObjectNode wrapper(int i,String analysis){return Json.obj("format_version",ROLES.get(i).version,"analysis_id",analysis);}
    static JsonNode projection(int i,ObjectNode b,JsonNode inputs) {
        if(i==0)return b;if(i==1)return b.path("extensions");
        JsonNode catalog=ProcessAccounting.catalog(b);ObjectNode w=wrapper(i,b.path("analysis").path("analysis_id").asText());if(SourceView.active(b))w.put("format_version",PackageDelivery.roleVersion(ROLES.get(i),true));
        if(i==2) {
            w.set("evidence",catalog.path("evidence"));ArrayNode snapshots=Json.arr();
            for(JsonNode s:b.path("repository_snapshots"))snapshots.add(Json.obj("repository_snapshot_id",s.path("id"),"inventory_format","EXPLICIT_PATH_KIND_RAW_SHA256_R3","inventory_records",inputs.path("inventory"),"content_manifest_hash",s.path("content_manifest_hash"),"submodule_records",inputs.has("submodule_records")?inputs.path("submodule_records"):Json.arr(),"submodule_state_hash",s.path("submodule_state_hash")));
            w.set("snapshot_inputs",snapshots);ArrayNode descriptors=Json.arr();
            for(String name:List.of("scientific_configuration","implementation_configuration","environment_inputs"))descriptors.add(Json.obj("binding_id",name,"descriptor",inputs.path(name),"descriptor_sha256",Keys.hash(inputs.path(name))));
            descriptors.add(Json.obj("binding_id","input_bindings","descriptor",inputs,"descriptor_sha256",Keys.hash(inputs)));w.set("binding_descriptors",descriptors);w.set("limitations",Json.arr(Json.obj("code","BOUNDED_COLLECTION_CUSTODY","scope_refs",Json.arr(b.path("analysis").path("analysis_id")),"description",inputs.path("snapshot_scope").asText(),"evidence_basis","DECLARED_ACQUIRED_BYTES_ONLY")));return w;
        }
        Map<String,JsonNode> payloads=new HashMap<>();for(JsonNode p:NativeFinalization.payloads(b))if(p.has("source_file_id"))payloads.put(p.path("source_file_id").asText(),p);
        ArrayNode files=Json.arr();
        for(JsonNode f:b.path("source_files")) {
            JsonNode p=payloads.get(f.path("id").asText());ObjectNode row=Json.obj("file_id",f.path("id"));
            if(i==3){copy(row,f,"path","source_root_id","source_set_role","origin","ownership","component_role","inclusion_state","acquisition_status","decode_status","parse_status","region_ids");copy(row,p,"regions","parse_units","container_coverage");}
            else copy(row,p,"native_candidate_universe","coverage_families","parse_units","container_coverage");files.add(row);
        }
        if(i==3){copy(w,b,"repository_snapshots","build_units","source_roots","scope_decisions");copy(w,catalog,"contexts","memberships");}
        else {copy(w,b,"coverage","diagnostics");copy(w,catalog,"family_policies","inventory_candidates");}
        w.set("files",files);return w;
    }
    static void copy(ObjectNode out,JsonNode from,String... fields){for(String field:fields)out.set(field,from.path(field));}
    static ArrayNode bindings(JsonNode artifacts){ArrayNode out=Json.arr();for(int i=0;i<5;i++){Role r=ROLES.get(i);for(JsonNode a:artifacts)if(a.path("role").asText().equals(r.name))out.add(Json.obj("role",r.name,"path",r.path,"byte_length",a.path("byte_length"),"sha256",a.path("sha256")));}return out;}
    static final List<String> GATES=List.of("RC1-10-VERSIONS_PROFILE_APPLICABILITY","RC1-10-IDENTITY_UNIQUENESS","RC1-10-INVENTORY_CONTEXT","RC1-10-OWNERSHIP_BINDING","RC1-10-SOURCE_MAPS","RC1-10-SOURCE_ORDER","RC1-10-RESOLUTION","RC1-10-DIAGNOSTIC_TRANSITIONS","RC1-10-CLOSURE_USEFULNESS","R13-EXACT_ROLE_PROJECTIONS");
}
