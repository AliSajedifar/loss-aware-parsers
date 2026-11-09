package org.jsparser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import org.jsparser.identity.Keys;

/** Parser-side role/version dispatch and fresh package verification. This is not Adapter intake. */
public final class PackageReader {
    private static void require(boolean valid,String code){if(!valid)throw new IllegalArgumentException(code);}
    static JsonNode inputs(JsonNode evidence){for(JsonNode d:evidence.path("binding_descriptors"))if(d.path("binding_id").asText().equals("input_bindings"))return d.path("descriptor");throw new IllegalArgumentException("MISSING_INPUT_DESCRIPTOR");}
    public static JsonNode validate(Path project,Path attempt,boolean receiptRequired)throws Exception {
        if(receiptRequired&&!Files.exists(attempt.resolve("package"),LinkOption.NOFOLLOW_LINKS))
            return Json.obj("status","PUBLICATION_UNCONFIRMED","native_intake","NOT_EXECUTED","cause","MISSING_PUBLISHED_DIRECTORY");
        Path dir=attempt.resolve(receiptRequired||Files.exists(attempt.resolve("package"))?"package":"stage");
        JsonNode index=Json.read(dir.resolve("package-index.json"),1048576),verified=PackageDelivery.verifyFiles(project,dir,index);
        ObjectNode bundle=(ObjectNode)Json.readStream(dir.resolve("semantic/bundle.json"),PackageDelivery.MEMBER_CAP);NativeValidation.validate(bundle,PackageDelivery.schema(project,bundle));
        JsonNode evidence=Json.readStream(dir.resolve("evidence/source-evidence.json"),PackageDelivery.MEMBER_CAP),inputs=inputs(evidence);
        require(Keys.hash(inputs).equals(index.path("input_binding_sha256").asText()),"INPUT_DESCRIPTOR_BINDING");
        require(index.path("analysis_id").equals(bundle.path("analysis").path("analysis_id")),"INDEX_ANALYSIS_JOIN");
        for(int i=0;i<5;i++)Json.compareStream(dir.resolve(PackageRoles.ROLES.get(i).path()),PackageRoles.projection(i,bundle,inputs),PackageDelivery.MEMBER_CAP);
        String analysis=index.path("analysis_id").asText();JsonNode execution=Json.readStream(dir.resolve("run/execution.json"),PackageDelivery.MEMBER_CAP),telemetry=Json.readStream(dir.resolve("run/telemetry.json"),PackageDelivery.MEMBER_CAP),integrity=Json.readStream(dir.resolve("validation/semantic-integrity.json"),PackageDelivery.MEMBER_CAP);
        Json.keys(execution,"format_version","analysis_id","attempt_id","input_binding_sha256","implementation_binding_ids","production_outcome","qualification_scope","unit_outcomes","semantic_artifact_bindings","actual_intake_status");
        Json.keys(telemetry,"format_version","analysis_id","attempt_id","measurement_status","measurement_cutoff","phase_records","process_records","resource_limits","measurement_limitations");
        Json.keys(integrity,"format_version","analysis_id","validator_binding","validation_subjects","gate_results","result","actual_intake_status");
        for(int i=5;i<8;i++){JsonNode n=i==5?integrity:i==6?execution:telemetry;require(n.path("format_version").asText().equals(PackageRoles.ROLES.get(i).version())&&n.path("analysis_id").asText().equals(analysis),"WRAPPER_VERSION_ANALYSIS");}
        require(execution.path("attempt_id").equals(telemetry.path("attempt_id"))&&execution.path("input_binding_sha256").equals(index.path("input_binding_sha256")),"EXECUTION_BINDINGS");
        require(execution.path("actual_intake_status").asText().equals("NOT_EXECUTED")&&integrity.path("actual_intake_status").asText().equals("NOT_EXECUTED"),"NATIVE_INTAKE_NOT_EXECUTED");
        require(execution.path("unit_outcomes").equals(PackageDelivery.unitOutcomes(bundle)),"FALSE_UNIT_COMPLETION");
        require(execution.path("production_outcome").asText().equals(ProcessAccounting.mode(bundle).equals("FULL")?"COMPLETED":"COMPLETED_WITH_EXPLICIT_LOSS"),"FALSE_PRODUCTION_COMPLETION");
        require(execution.path("implementation_binding_ids").equals(Json.arr(ProcessAccounting.catalog(bundle).path("implementation_configuration").path("host_binding"),ProcessAccounting.catalog(bundle).path("implementation_configuration").path("worker_binding"))),"EXECUTION_IMPLEMENTATION_BINDING");
        ArrayNode bindings=PackageRoles.bindings(index.path("artifacts"));require(bindings.equals(execution.path("semantic_artifact_bindings"))&&bindings.equals(integrity.path("validation_subjects")),"STALE_INTEGRITY_SUBJECTS");
        require(integrity.path("result").asText().equals("SATISFIED")&&integrity.path("validator_binding").equals(ProcessAccounting.catalog(bundle).path("implementation_configuration").path("host_binding")),"INTEGRITY_BINDING");
        require(integrity.path("gate_results").size()==PackageRoles.GATES.size(),"INTEGRITY_GATE_SET");int i=0;for(JsonNode g:integrity.path("gate_results")){Json.keys(g,"gate_id","status","evidence_refs");require(g.path("gate_id").asText().equals(PackageRoles.GATES.get(i++))&&g.path("status").asText().equals("SATISFIED")&&g.path("evidence_refs").equals(Json.arr("gate-records.json:"+g.path("gate_id").asText())),"FALSE_GATE_COMPLETION");}
        require(telemetry.path("measurement_cutoff").asText().equals("PRE_INDEX"),"TELEMETRY_CUTOFF_LIMITS");
        JsonNode recordedLimits=telemetry.path("resource_limits");
        Json.keys(recordedLimits,PackageDelivery.limits().properties().stream().map(java.util.Map.Entry::getKey).toArray(String[]::new));
        for(var field:recordedLimits.properties())require(Json.integer(recordedLimits,field.getKey(),9_007_199_254_740_991L)>0,"RECORDED_RESOURCE_LIMIT");
        for(JsonNode artifact:index.path("artifacts"))require(artifact.path("byte_length").asLong()<=recordedLimits.path("package_artifact_bytes").asLong(),"RECORDED_ARTIFACT_CAP");
        require(verified.path("package_bytes").asLong()<=recordedLimits.path("aggregate_package_disk_bytes").asLong(),"RECORDED_PACKAGE_CAP");
        operational(telemetry);
        if(receiptRequired) {
            Path receipt=attempt.resolve("publication-receipt.json");if(!Files.exists(receipt))return Json.obj("status","PUBLICATION_UNCONFIRMED","native_intake","NOT_EXECUTED","cause","MISSING_EXTERNAL_RECEIPT");
            PackageDelivery.storage(project,"check",receipt,null);JsonNode r=Json.read(receipt,1048576);
            Json.keys(r,"format_version","attempt_id","analysis_id","package_index_sha256","published_members_digest","publication_status","verification_policy_id","publisher_binding","verified_obligations","post_index_measurements");
            require(r.path("format_version").asText().equals("javascript-publication-receipt-r2")&&r.path("publication_status").asText().equals("PUBLISHED")&&r.path("verification_policy_id").asText().equals(PackageDelivery.POLICY)&&r.path("attempt_id").equals(execution.path("attempt_id"))&&r.path("analysis_id").asText().equals(analysis)&&r.path("publisher_binding").equals(integrity.path("validator_binding")),"RECEIPT_VERSION_STATE");
            require(r.path("package_index_sha256").equals(verified.path("package_index_sha256"))&&r.path("published_members_digest").equals(verified.path("published_members_digest")),"STALE_RECEIPT");
            require(verified.path("package_bytes").asLong()+Files.size(receipt)<=PackageDelivery.PACKAGE_CAP,"AGGREGATE_PACKAGE_CAP");
            List<String> expected=List.of("EXACT_INDEX_DIGEST","EXACT_MEMBER_LIST_DIGESTS","REGULAR_PATH_LINK_POLICY","NO_CLOBBER_PUBLICATION","FRESH_PUBLISHED_BYTES_STATE");require(r.path("verified_obligations").size()==expected.size(),"RECEIPT_OBLIGATIONS");i=0;for(JsonNode o:r.path("verified_obligations")){Json.keys(o,"obligation_id","status","evidence_locator");require(o.path("obligation_id").asText().equals(expected.get(i++))&&o.path("status").asText().equals("SATISFIED"),"FALSE_PUBLICATION_OBLIGATION");}
            JsonNode measurements=r.path("post_index_measurements");Json.keys(measurements,"measurement_status","phase_records","process_records","measurement_limitations");operational(measurements);
        }
        return Json.obj("status",receiptRequired?"PUBLISHED_VERIFIED":"VALIDATED","native_intake","NOT_EXECUTED","package_binding",verified,"recorded_producer_binding",integrity.path("validator_binding"),"current_checker_binding",DevelopmentAnalysis.hostBinding(project));
    }
    static void operational(JsonNode n){
        require(Set.of("PARTIAL","NOT_MEASURED","COMPLETE_FOR_CUTOFF","COMPLETE_FOR_SCOPE").contains(n.path("measurement_status").asText()),"MEASUREMENT_STATUS");
        for(JsonNode phase:n.path("phase_records")){ProjectInventory.only(phase,"phase","status","elapsed_ms","parent_phase","logical_bytes_read","logical_bytes_written","parse_calls","records","largest_record_bytes","cause_code");require(Set.of("MEASURED","NOT_MEASURED").contains(phase.path("status").asText()),"PHASE_STATUS");if(phase.path("status").asText().equals("MEASURED"))Json.integer(phase,"elapsed_ms",Long.MAX_VALUE);}
        for(JsonNode process:n.path("process_records"))ProjectInventory.only(process,"role","status","peak_rss_bytes","effective_heap_limit_bytes");
    }
}
