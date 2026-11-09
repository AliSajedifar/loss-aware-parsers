package org.jsparser;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.jsparser.common.Hashing;

class R4TransportTest {
    @Test void strictUtf8BomScalarDomainAndExactDocumentCap()throws Exception {
        for(byte[] invalid:List.of(new byte[]{(byte)0xff},new byte[]{(byte)0xc0,(byte)0xaf},new byte[]{(byte)0xe2,(byte)0x82},new byte[]{(byte)0xed,(byte)0xa0,(byte)0x80},"\ufeff{}".getBytes(StandardCharsets.UTF_8),new byte[]{(byte)0xff,(byte)0xfe,123,0,125,0}))assertThrows(Exception.class,()->Json.parse(invalid));
        for(String invalid:List.of("{\"x\":1,\"x\":2}","{} {}","null","[null]","1.0","1e2","9007199254740992","\"\\ud800\"","{\"\\udc00\":1}",""))assertThrows(Exception.class,()->Json.parse(invalid.getBytes(StandardCharsets.UTF_8)),invalid);
        assertEquals("€🙂",Json.parse("\"€🙂\"".getBytes(StandardCharsets.UTF_8)).asText());assertEquals("\ufeff",Json.parse("\"\\ufeff\"".getBytes(StandardCharsets.UTF_8)).asText());
        Path p=Files.createTempFile(R4CoreTest.ROOT.resolve("jobs"),"json-cap-",".json");Files.writeString(p,"{}");assertEquals(Json.obj(),Json.read(p,2));assertThrows(Exception.class,()->Json.read(p,1));
    }
    static byte[] line(String text){return Json.bytes(Json.obj("unit_key","control","channel","EVIDENCE_BATCH","record",Json.obj("record_kind","EVIDENCE","handle","e","value",Json.obj("text",text))));}
    static byte[] framed(byte[] value){byte[] out=Arrays.copyOf(value,value.length+1);out[out.length-1]='\n';return out;}
    static void write(Path job,ObjectNode completion,byte[] bytes)throws Exception {Files.write(job.resolve("result.jsonl"),bytes);completion.put("result_byte_length",bytes.length);completion.put("result_sha256",Hashing.sha256Hex(bytes));Files.write(job.resolve("completion.json"),Json.bytes(completion));}
    @Test void blockBoundariesUseConsumedBytesAndRetainEveryRejection()throws Exception {
        Path root=R4CoreTest.ROOT;String file="file:"+Hashing.sha256Hex("control");var input=new WorkerSession.Input("control",file,"context:"+Hashing.sha256Hex("c"),"region:"+Hashing.sha256Hex("r"),"parse-unit:"+Hashing.sha256Hex("u"),"let n=1;","MODULE",false);
        var result=new WorkerSession(root,TestSupport.node()).run("ANALYZE_UNIT","SYNTAX_SMOKE",List.of(input));
        ObjectNode request=result.request().deepCopy(),c=result.completion().deepCopy();Path job=result.job();
        int textOffset=new String(line(""),StandardCharsets.UTF_8).indexOf("\"text\":\"" )+8;
        String value="x".repeat(8191-textOffset)+"€🙂"+"y".repeat(9000);byte[] bytes=framed(line(value));
        ((ObjectNode)request.path("limits")).put("record_bytes",bytes.length);String digest=Hashing.sha256Hex(Json.bytes(request));c.put("request_sha256",digest);c.put("record_count",1);((ObjectNode)c.path("units").get(0)).put("record_count",1);
        assertEquals((byte)0xe2,bytes[8191],"Multibyte scalar starts in the last byte of a block");
        write(job,c,bytes);assertEquals(value,WorkerSession.accept(job,request,digest,0).lines().get(0).path("record").path("value").path("text").asText());
        byte[] boundary=framed(line("a".repeat(8191-line("").length))),next=framed(line("next"));assertEquals(8192,boundary.length);
        byte[] multiple=Arrays.copyOf(boundary,boundary.length+next.length);System.arraycopy(next,0,multiple,boundary.length,next.length);
        c.put("record_count",2);((ObjectNode)c.path("units").get(0)).put("record_count",2);write(job,c,multiple);assertEquals(2,WorkerSession.accept(job,request,digest,0).lines().size());
        c.put("record_count",1);((ObjectNode)c.path("units").get(0)).put("record_count",1);
        byte[] truncated=Arrays.copyOf(bytes,bytes.length-1);write(job,c,truncated);assertTrue(assertThrows(Exception.class,()->WorkerSession.accept(job,request,digest,0)).getMessage().contains("TRUNCATED_LINE"));
        write(job,c,bytes);c.put("result_sha256","0".repeat(64));Files.write(job.resolve("completion.json"),Json.bytes(c));assertThrows(Exception.class,()->WorkerSession.accept(job,request,digest,0));
        byte[] malformed=bytes.clone();malformed[8191]=(byte)0xff;write(job,c,malformed);assertThrows(Exception.class,()->WorkerSession.accept(job,request,digest,0));
        write(job,c,framed("{\"unit_key\":\"control\",\"unit_key\":\"control\"}".getBytes(StandardCharsets.UTF_8)));assertThrows(Exception.class,()->WorkerSession.accept(job,request,digest,0));
        write(job,c,framed(line(value+"z")));assertTrue(assertThrows(Exception.class,()->WorkerSession.accept(job,request,digest,0)).getMessage().contains("RECORD_CAP"));
        write(job,c,bytes);((ArrayNode)c.path("units")).removeAll();Files.write(job.resolve("completion.json"),Json.bytes(c));assertThrows(Exception.class,()->WorkerSession.accept(job,request,digest,0));
    }
}
