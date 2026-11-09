package org.jsparser;
import java.nio.file.*;
import com.fasterxml.jackson.databind.node.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class TwoBatchCodecTest {
 static final Path ROOT=TestSupport.root();
 @Test void exactStreamingWriterCapAndNoClobber()throws Exception {
        Path streamed=Files.createTempDirectory(ROOT.resolve("output"),"r12-stream-");
        ObjectNode value=Json.obj("unicode","\ud83d\ude00\r\n","ordered",Json.arr(1,true,"source"));byte[] expected=Json.bytes(value);
        var written=Json.writeNewBounded(streamed.resolve("exact.json"),value,expected.length);
        assertArrayEquals(expected,Files.readAllBytes(streamed.resolve("exact.json")));assertEquals(expected.length,written.bytes());assertEquals(org.jsparser.common.Hashing.sha256Hex(expected),written.sha256());
        assertThrows(Exception.class,()->Json.writeNewBounded(streamed.resolve("over-cap.part"),value,expected.length-1));assertTrue(Files.size(streamed.resolve("over-cap.part"))<=expected.length-1);
        assertThrows(FileAlreadyExistsException.class,()->Json.writeNewBounded(streamed.resolve("exact.json"),value,expected.length));
 }
 @Test void invalidScalarAndIdentityNeedNoPackage(){
  long workers=WorkerSession.runCalls,analyses=DevelopmentAnalysis.analysisCalls;
  assertThrows(Exception.class,()->Json.bytes(Json.obj("bad",String.valueOf((char)0xd800))));
  assertThrows(Exception.class,()->new org.jsparser.identity.SemanticKey("javascript-id-v1-rc1",org.jsparser.identity.IdentityKind.SOURCE_FILE,java.util.Map.of("path",String.valueOf((char)0xd800))));
  var key=new org.jsparser.identity.SemanticKey("javascript-id-v1-rc1",org.jsparser.identity.IdentityKind.SOURCE_FILE,java.util.Map.of("path","fixture.js"));
  var identities=new org.jsparser.identity.IdentityService();identities.register(key,"original");
  assertThrows(Exception.class,()->identities.register(key,"conflicting"));
  assertEquals(workers,WorkerSession.runCalls);assertEquals(analyses,DevelopmentAnalysis.analysisCalls);
 }
 @Test void diagnosticVolumeRotatesAndPreservesTail()throws Exception {
  Path dir=Files.createTempDirectory(ROOT.resolve("output"),"diagnostic-control-");Path log=dir.resolve("diagnostic.log");
  byte[] input=new byte[3077];for(int i=0;i<input.length;i++)input[i]=(byte)(i%251);
  try(var pump=new BoundedDiagnostics(new java.io.ByteArrayInputStream(input),log,1024)){pump.finish();}
  assertEquals(5,Files.size(log));assertEquals(1024,Files.size(Path.of(log+".previous")));
  assertArrayEquals(java.util.Arrays.copyOfRange(input,3072,3077),Files.readAllBytes(log));
  assertArrayEquals(java.util.Arrays.copyOfRange(input,2048,3072),Files.readAllBytes(Path.of(log+".previous")));
 }
}
