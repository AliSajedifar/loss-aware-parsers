package org.jsparser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.io.OutputStream;

/** Preflight from an existing closed native bundle; no parser/worker execution or artifact duplication. */
final class PackageEstimate {
    static void run(Path source,Path destination)throws Exception {
        ObjectNode bundle=(ObjectNode)Json.readStream(source,PackageDelivery.MEMBER_CAP);JsonNode inputs=Json.read(source.getParent().resolve("input-bindings.json"),16L<<20);
        ArrayNode rows=Json.arr();long total=0;
        for(int i=0;i<5;i++){long[] bytes={0};Json.WRITER.writeTo(PackageRoles.projection(i,bundle,inputs),new OutputStream(){public void write(int b){bytes[0]++;}public void write(byte[] b,int o,int n){bytes[0]+=n;}});total+=bytes[0];rows.add(Json.obj("role",PackageRoles.ROLES.get(i).name(),"estimated_bytes",bytes[0]));}
        Files.createDirectory(destination);Json.writeNew(destination.resolve("estimate.json"),Json.obj("basis","R12 existing records; R13 process identities/accounting change final sizes","source_bundle_bytes",Files.size(source),"first_five_projection_bytes",total,"roles",rows,"operational_members","Not estimated from fictional results; measured on actual final production","aggregate_package_cap_bytes",PackageDelivery.PACKAGE_CAP,"individual_artifact_cap_bytes",PackageDelivery.MEMBER_CAP,"parse_calls",0));
    }
}
