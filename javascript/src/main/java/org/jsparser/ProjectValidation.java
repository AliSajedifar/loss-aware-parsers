package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.jsparser.common.Hashing;
import org.jsparser.identity.Keys;

/** Source-first checks against discovery, independent of emitted declarations or counts. */
public final class ProjectValidation {
    private ProjectValidation() {}
    public static void validate(JsonNode bundle,ProjectInventory source) {
        Map<String,JsonNode> files=new TreeMap<>(),units=new TreeMap<>();
        for(JsonNode f:bundle.path("source_files"))if(files.put(f.path("path").asText(),f)!=null)throw new IllegalArgumentException("DUPLICATE_PHYSICAL_CUSTODY");
        if(!files.keySet().equals(source.bytes.keySet()))throw new IllegalArgumentException("DISCOVERY_FILE_CLOSURE");
        for(var e:files.entrySet())if(!e.getValue().path("original_hash").asText().equals(source.viewMode()?source.sourceViews.get(e.getKey()).descriptor.path("original_sha256").asText():Hashing.sha256Hex(source.bytes.get(e.getKey()))))throw new IllegalArgumentException("DISCOVERY_HASH_CLOSURE");
        if(source.viewMode())for(var e:source.sourceViews.entrySet())if(!e.getValue().descriptor.path("mode").asText().equals("WHOLE")&&!e.getValue().descriptor.equals(files.get(e.getKey()).path("source_view")))throw new IllegalArgumentException("DISCOVERY_VIEW_CLOSURE");
        String snapshot=bundle.path("repository_snapshots").get(0).path("id").asText();Keys keys=new Keys();
        for(JsonNode u:bundle.path("build_units"))units.put(u.path("module_path").asText(),u);
        if(!units.keySet().equals(source.manifests.keySet()))throw new IllegalArgumentException("DISCOVERY_UNIT_CLOSURE");
        for(var e:units.entrySet())if(!e.getValue().path("id").asText().equals(keys.id("unit","snapshot",snapshot,"path",e.getKey(),"unit_kind",e.getValue().path("unit_kind").asText())))throw new IllegalArgumentException("UNIT_LOCATION_IDENTITY");
        JsonNode catalog=NativeFinalization.payloads(bundle).stream().filter(p->p.path("payload_kind").asText().equals("CONTEXT_CATALOG")).findFirst().orElseThrow();
        Map<String,JsonNode> contexts=new HashMap<>();for(JsonNode c:catalog.path("contexts"))contexts.put(c.path("id").asText(),c);
        Set<String> memberships=new HashSet<>();
        var computations=source.computations();var profileEvidence=Json.arr();Set<String> profileEvidenceIds=new HashSet<>();
        for(JsonNode membership:catalog.path("memberships")) {
            JsonNode file=files.values().stream().filter(f->f.path("id").equals(membership.path("file_id"))).findFirst().orElseThrow();
            JsonNode unit=units.get(source.unitPath(file.path("path").asText())),context=contexts.get(membership.path("context_id").asText());
            if(!unit.path("id").equals(context.path("build_unit_id"))||!context.path("configuration_base").asText().equals(source.unitPath(file.path("path").asText())))throw new IllegalArgumentException("MEMBERSHIP_CONTEXT_UNIT");
            String path=file.path("path").asText(),purpose=membership.path("source_set_role").asText();boolean qualified=false;
            for(JsonNode selection:source.profilesFor(path)) {
                String expectedPurpose=source.configuration(path)?"CONFIGURATION":selection.path("purpose").asText("PRODUCTION");if(!purpose.equals(expectedPurpose))continue;
                String goal=source.goal(path,selection),realm=selection.path("realm").asText(goal.equals("COMMONJS")?"SERVER":"BROWSER");
                JsonNode syntax=Json.obj("parse_goal",goal,"jsx",selection.path("jsx").asBoolean(path.endsWith(".jsx")),"strictness",goal.equals("MODULE")?"STRICT":"SOURCE_DIRECTED","commonjs_top_level_return",goal.equals("COMMONJS"),"language_features",Json.arr("ECMASCRIPT_BABEL_8"),"unsupported_features",Json.arr("TYPESCRIPT","FLOW","DECORATORS"),"configuration_execution",false,"frontend_binding",catalog.path("implementation_configuration").path("worker_binding"),"recovery_policy","PRESERVE_AND_ACCOUNT");
                String syntaxId=keys.id("syntax-profile","configuration_sha256",Keys.hash(syntax));String resolverId;
                try {resolverId=computations.resolver(path,selection,keys,profileEvidence,profileEvidenceIds).path("id").asText();}catch(Exception e){throw new IllegalArgumentException("PROFILE_RECONSTRUCTION",e);}
                String expected=keys.id("context","unit",unit.path("id").asText(),"realm",realm,"purpose",purpose,"configuration_base",source.unitPath(path),"resolution_base",source.unitPath(path),"syntax_profile",syntaxId,"resolver_profile",resolverId);
                if(expected.equals(context.path("id").asText())&&context.path("resolver_profile_id").asText().equals(resolverId)&&context.path("syntax_profile_id").asText().equals(syntaxId)){qualified=true;break;}
            }
            if(!qualified)throw new IllegalArgumentException("SOURCE_PROFILE_CONTEXT_IDENTITY");
            if(!memberships.add(path+"|"+context.path("id").asText()))throw new IllegalArgumentException("DUPLICATE_QUALIFIED_MEMBERSHIP");
        }
        int expected=0;for(String path:source.bytes.keySet())expected+=source.profilesFor(path).size();if(memberships.size()!=expected)throw new IllegalArgumentException("DISCOVERY_MEMBERSHIP_CLOSURE");
    }
}
