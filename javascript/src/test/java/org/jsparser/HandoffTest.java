package org.jsparser;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import org.jsparser.common.Hashing;

class HandoffTest {
    private static final Path ROOT=TestSupport.root();
    private static WorkerSession.Input input(){String id="file:"+Hashing.sha256Hex("control");return new WorkerSession.Input("control",id,"context:"+Hashing.sha256Hex("context"),"region:"+Hashing.sha256Hex("region"),"parse-unit:"+Hashing.sha256Hex("unit"),"let value=1; value;\n","MODULE",false);}
    @Test void truncatedMismatchedAndDuplicateCompletionsAreRejected()throws Exception {
        var session=new WorkerSession(ROOT,TestSupport.node());var result=session.run("ANALYZE_UNIT","SEMANTIC",List.of(input()));String digest=Hashing.sha256Hex(Json.bytes(result.request()));
        Path job=result.job();byte[] bytes=Files.readAllBytes(job.resolve("result.jsonl")),completion=Files.readAllBytes(job.resolve("completion.json"));
        Files.write(job.resolve("result.jsonl"),Arrays.copyOf(bytes,bytes.length-1));assertThrows(Exception.class,()->WorkerSession.accept(job,result.request(),digest,0));
        Files.write(job.resolve("result.jsonl"),bytes);ObjectNode c=result.completion().deepCopy();((ArrayNode)c.path("units")).add(c.path("units").get(0).deepCopy());Files.write(job.resolve("completion.json"),Json.bytes(c));assertThrows(Exception.class,()->WorkerSession.accept(job,result.request(),digest,0));
        Files.write(job.resolve("completion.json"),completion);assertThrows(Exception.class,()->WorkerSession.accept(job,result.request(),digest,1));
        ObjectNode wrong=result.request().deepCopy();wrong.put("profile_id","unapproved-profile");assertThrows(Exception.class,()->WorkerSession.accept(job,wrong,Hashing.sha256Hex(Json.bytes(wrong)),0));
        byte[] oversized=new byte[(int)WorkerSession.RECORD_CAP+1];Arrays.fill(oversized,(byte)'x');oversized[oversized.length-1]='\n';Files.write(job.resolve("result.jsonl"),oversized);
        ObjectNode large=result.completion().deepCopy();large.put("result_byte_length",oversized.length);large.put("result_sha256",Hashing.sha256Hex(oversized));Files.write(job.resolve("completion.json"),Json.bytes(large));
        Exception cap=assertThrows(Exception.class,()->WorkerSession.accept(job,result.request(),digest,0));assertTrue(cap.getMessage().contains("RECORD_CAP"));Files.write(job.resolve("result.jsonl"),bytes);Files.write(job.resolve("completion.json"),completion);
        Files.delete(job.resolve("completion.json"));assertThrows(Exception.class,()->WorkerSession.accept(job,result.request(),digest,0));Files.write(job.resolve("completion.json"),completion);
        assertThrows(Exception.class,()->WorkerSession.regular(job,"../request.json"));
        ObjectNode duplicate=result.request().deepCopy();((ArrayNode)duplicate.path("units")).add(duplicate.path("units").get(0).deepCopy());assertThrows(Exception.class,()->WorkerSession.validateRequest(duplicate));
        Files.write(ROOT.resolve("target/test-output/handoff-negative-controls.json"),Json.bytes(Json.obj("truncated_result","REJECTED","duplicate_unit_completion","REJECTED","nonzero_exit","REJECTED","wrong_profile","REJECTED","missing_completion","REJECTED","path_traversal","REJECTED","duplicate_request_unit","REJECTED","oversized_record","REJECTED_AT_RECORD_CAP")));
    }
    @Test void silenceIsDiagnosticAndExplicitCancellationStillStopsOwnedWork()throws Exception {
        var session=new WorkerSession(ROOT,TestSupport.node(),1);
        assertTrue(WorkerSession.silenceUnknown(600002,0,600000));
        assertNotNull(session.run("ANALYZE_UNIT","SEMANTIC",List.of(input())).completion());
        session.cancel();
        assertThrows(InterruptedException.class,()->session.run("ANALYZE_UNIT","SEMANTIC",List.of(input())));
    }
    @Test void typedProjectionRejectsIllegalAndStaleReferences()throws Exception {
        var source=org.jsparser.source.SourceDocument.decode(input().fileId(),"x".getBytes(java.nio.charset.StandardCharsets.UTF_8),"UTF-8");
        var defs=Json.read(ROOT.resolve("src/main/resources/contracts/rc1/javascript-bundle-0.1.0-rc1.schema.json"),1048576).path("$defs");
        var decoder=new ProjectionDecoder(source,input().contextId(),input().regionId(),input().parseUnitId(),0,1,new org.jsparser.identity.Keys(),defs,Set.of(input().fileId()),List.of());
        assertThrows(Exception.class,()->decoder.ref(Json.obj("local_ref","old-extraction-handle")));
        assertThrows(Exception.class,()->decoder.ref(Json.obj("host_ref","file:"+Hashing.sha256Hex("not-allowed"))));
    }
    @Test void ordinaryParseFailureIsDiagnosedWithoutEmptySuccess()throws Exception {
        var original=input();var malformed=new WorkerSession.Input("malformed",original.fileId(),original.contextId(),original.regionId(),original.parseUnitId(),"function {", "MODULE",false);
        var result=new WorkerSession(ROOT,TestSupport.node()).run("ANALYZE_UNIT","SEMANTIC",List.of(malformed));
        assertEquals("PARSE_FAILED",result.completion().path("units").get(0).path("semantic_outcome").asText());
        assertTrue(result.lines().stream().anyMatch(n->n.path("channel").asText().equals("DIAGNOSTIC_BATCH")));
    }
}
