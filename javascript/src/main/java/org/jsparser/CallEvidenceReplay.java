package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import org.jsparser.identity.Keys;

/** Bounded saved-record driver for the SAME DirectCallee implementation used by NativeResolver. */
public final class CallEvidenceReplay {
    private static void stream(Path file,String expected,java.util.function.Consumer<JsonNode> consume)throws Exception {
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        try(var input=new DigestInputStream(Files.newInputStream(file),digest);var reader=new BufferedReader(new InputStreamReader(input,StandardCharsets.UTF_8))){String line;while((line=reader.readLine())!=null)consume.accept(Json.MAPPER.readTree(line));}
        if(!HexFormat.of().formatHex(digest.digest()).equals(expected))throw new IllegalArgumentException("FROZEN_SPOOL_HASH_MISMATCH:"+file);
    }
    public static void main(String[] args)throws Exception {
        Path frozen=Path.of(args[0]),output=Path.of(args[1]);JsonNode extraction=Json.read(frozen.resolve("extraction.json"),4*1024*1024);
        ArrayNode entities=Json.arr(),executables=Json.arr(),files=Json.arr();ObjectNode payload=Json.obj("regions",Json.arr(),"contexts",Json.arr(),"parse_units",Json.arr(),"evidence",Json.arr());
        Map<String,JsonNode> proofRows=new HashMap<>();
        stream(frozen.resolve("closure.jsonl"),extraction.path("closure").path("sha256").asText(),row->{JsonNode r=row.path("record");String family=row.path("family").asText();switch(family){case "entities"->entities.add(r);case "executables"->executables.add(r);case "regions","contexts","parse_units","evidence"->((ArrayNode)payload.path(family)).add(r);default->{return;}}String id=r.path("id").asText(r.path("entity_id").asText());proofRows.put(family+"|"+id,row);});
        byte[] fileBytes=Files.readAllBytes(frozen.resolve("native-files.json"));
        if(!org.jsparser.common.Hashing.sha256Hex(fileBytes).equals(args[2]))throw new IllegalArgumentException("NATIVE_FILE_SPOOL_HASH_MISMATCH");
        JsonNode nativeFiles=Json.parse(fileBytes);for(JsonNode row:nativeFiles.path("records")){files.add(row.path("record"));proofRows.put("source_files|"+row.path("record").path("id").asText(),row);}
        DirectCallee resolver=new DirectCallee(entities,executables,files,List.of(payload));Keys keys=new Keys();ArrayNode outcomes=Json.arr();long[] count={0};Map<String,Long> decisions=new TreeMap<>();
        stream(frozen.resolve("invocations.jsonl"),extraction.path("calls").path("sha256").asText(),row->{
            JsonNode site=row.path("record");var decision=resolver.evaluate(site);count[0]++;decisions.merge(decision.status(),1L,Long::sum);
            if(decision.candidates().isEmpty())return;
            ObjectNode evidence=decision.proved()?DirectCallee.evidence(site,decision,keys):null;
            JsonNode after=decision.proved()?DirectCallee.question(site.path("declared_target"),decision,evidence.path("id").asText()):site.path("declared_target");
            ArrayNode proof=Json.arr();for(String id:decision.inputs())for(String family:List.of("entities","executables","source_files","contexts","regions","parse_units")){JsonNode r=proofRows.get(family+"|"+id);if(r!=null)proof.add(Json.obj("family",family,"pointer",r.path("pointer"),"row_sha256",r.path("row_sha256"),"record",r.path("record")));}
            outcomes.add(Json.obj("site_id",site.path("id"),"pointer",row.path("pointer"),"raw_row_sha256",row.path("row_sha256"),"rule_id",DirectCallee.RULE,"support",decision.status(),"missing_preconditions",Json.node(decision.missing()),"candidate_ids",Json.node(decision.candidates()),"before",site.path("declared_target"),"after",after,"runtime_dispatch",site.path("runtime_dispatch"),"evidence",evidence,"proof",proof));
        });
        if(count[0]!=extraction.path("calls").path("rows").asLong())throw new IllegalArgumentException("RAW_COUNT_MISMATCH");
        Json.writeNew(output,Json.obj("schema","js-native-call-evidence-rule-replay-v1","rule",DirectCallee.RULE,"subject",extraction.path("subject"),"input_invocations_sha256",extraction.path("calls").path("sha256"),"input_closure_sha256",extraction.path("closure").path("sha256"),"input_native_files_sha256",args[2],"observed_records",count[0],"decision_counts",Json.node(decisions),"outcomes",outcomes));
        System.out.println(extraction.path("subject").asText()+": "+count[0]+" raw; "+decisions);
    }
}
