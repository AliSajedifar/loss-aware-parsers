package org.jsparser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import org.jsparser.identity.Keys;

/** Explicit trusted original-to-admitted preparation, separate from production/recovery intake. */
public final class SourceViewPrepare {
    public static void main(String[] args)throws Exception {
        if(args.length!=2)throw new IllegalArgumentException("Usage: SourceViewPrepare <selector-request> <new-prepared-request>");
        Path input=Path.of(args[0]).toAbsolutePath(),output=Path.of(args[1]).toAbsolutePath();
        if(Files.exists(output))throw new FileAlreadyExistsException(output.toString());
        ObjectNode request=(ObjectNode)Json.read(input,ResourceLimits.manifest());if(!SourceView.route(request)||request.has("prepared_views"))throw new IllegalArgumentException("VIEW_SELECTOR_REQUEST");
        Path root=Path.of(Json.str(request,"input_root")).toRealPath();ArrayNode prepared=Json.arr(),inventory=Json.arr();SortedMap<String,SourceView> selected=new TreeMap<>();
        for(JsonNode selector:request.path("source_views")){SourceView v=SourceView.select(root,selector);if(selected.put(Json.str(selector,"path"),v)!=null)throw new IllegalArgumentException("VIEW_DUPLICATE_PATH");}
        for(var e:selected.entrySet()){prepared.add(e.getValue().descriptor);inventory.add(Json.obj("path",e.getKey(),"kind","FILE","raw_sha256",e.getValue().descriptor.path("original_sha256")));}
        if(!Keys.hash(inventory).equals(Json.str(request,"content_manifest_sha256")))throw new IllegalArgumentException("VIEW_PHYSICAL_MANIFEST_BINDING");
        request.set("prepared_views",prepared);request.put("input_root",output.getParent().toString());Json.writeNew(output,request);
        System.out.println("PREPARED_SOURCE_VIEWS "+selected.size()+"; originals not retained or used by production intake");
    }
}
