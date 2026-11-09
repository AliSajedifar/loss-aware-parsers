package org.jsparser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import org.jsparser.common.Hashing;

/** Conservative complete-stage binding: fresh input membership and all implementation closures. */
final class PackageInput {
    static ObjectNode capture(Path project,String request)throws Exception {
        ObjectNode policy;ArrayNode inventory=Json.arr();
        if(request.equals("oracle")){policy=Json.obj("route","oracle");for(String file:List.of("lib.js","main.js","legacy.cjs","Widget.vue"))inventory.add(Json.obj("path",file,"sha256",Hashing.sha256HexOfFile(project.resolve("src/test/resources/oracle").resolve(file))));}
        else {Path manifest=Path.of(request).toAbsolutePath();policy=(ObjectNode)Json.read(manifest,ResourceLimits.manifest());
            if(SourceView.projectRoute(policy)){ProjectInventory fresh=new ProjectInventory(manifest);inventory.addAll(fresh.inventory);inventory.add(Json.obj("negative_lookup_ledger",fresh.ledger));}
            else {Path root=Path.of(policy.path("input_root").asText()).toRealPath();for(JsonNode f:policy.path("files")){Path p=WorkerSession.regular(root,Json.str(f,"source_path"));if(Files.size(p)>ResourceLimits.inputFile())throw new IllegalArgumentException("SOURCE_FILE_CAP");String hash=Hashing.sha256HexOfFile(p);if(!hash.equals(f.path("sha256").asText()))throw new IllegalArgumentException("INPUT_MANIFEST_HASH");inventory.add(Json.obj("path",f.path("path"),"sha256",hash));}}
            policy=policy.deepCopy();if(SourceView.route(policy)){ObjectNode views=Json.obj();for(JsonNode v:policy.path("prepared_views"))views.set(v.path("selection").path("path").asText(),v.path("view_sha256"));policy.remove("prepared_views");policy.set("view_bindings",views);}policy.remove("input_root");
            if(policy.has("frozen_custody"))((ObjectNode)policy.path("frozen_custody")).remove(List.of("manifest_path","raw_root"));
        }
        return Json.obj("policy",policy,"fresh_source_membership",inventory,"host_binding",DevelopmentAnalysis.hostBinding(project),"worker_binding",new WorkerSession(project,Path.of(System.getProperty("jsparser.node",project.resolve(".runtime/node-v24.21.0-win-x64/node.exe").toString()))).binding(),"checkpoint_rule","COMPLETE_STAGE_ONLY_R13; source/profile/maps/schema/locks and finite negative lookup inventory bound conservatively");
    }
}
