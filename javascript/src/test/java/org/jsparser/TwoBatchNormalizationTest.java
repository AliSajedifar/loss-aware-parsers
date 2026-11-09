package org.jsparser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TwoBatchNormalizationTest {
 static final Path ROOT=TestSupport.root();
 static ObjectNode measure(GraphSpill store,Runnable work)throws Exception {
  store.flushAndEvict();long reads=store.read,writes=store.written,loads=store.loads,mutations=store.mutationVersion,start=System.nanoTime();
  var bean=(com.sun.management.ThreadMXBean)java.lang.management.ManagementFactory.getThreadMXBean();
  long allocated=bean.getThreadAllocatedBytes(Thread.currentThread().threadId());
  work.run();store.flushAndEvict();
  return Json.obj("elapsed_ns",System.nanoTime()-start,"logical_bytes_read",store.read-reads,"logical_bytes_written",store.written-writes,"page_misses",store.loads-loads,"mutations_excluding_flush",store.mutationVersion-mutations-1,"thread_allocated_bytes",bean.getThreadAllocatedBytes(Thread.currentThread().threadId())-allocated,"cache_pages",store.cachePages,"cache_byte_cap",store.cacheByteCap,"peak_resident_estimate",store.peakResidentBytes,"heap_max",Runtime.getRuntime().maxMemory(),"physical_disk_bytes","NOT_MEASURED");
 }
 @Test void forcedEvictionNormalizesUnsortedSharedHandlesWithoutLosingOccurrences()throws Exception {
  // Diverse public IDs, shared physical handles, long immutable scalars and ordered roles.
  ArrayNode rows=Json.arr();for(int i=0;i<256;i++)rows.add(Json.obj("id",R14IndexMemoryWorkload.id("reference",i),"exact_source_slice",("unique-"+i+"-é😀").repeat(128),"requirement_refs",Json.arr("z","a","z"),"diagnostic_ids",Json.arr("b","a"),"arguments",Json.arr(3,1,2),"properties",Json.arr("z","a")));
  ObjectNode raw=Json.obj("rows",rows,"aliases",Json.arr());for(int i=255;i>=0;i--)((ArrayNode)raw.path("aliases")).add(rows.get(i));
  ObjectNode expected=raw.deepCopy();TwoBatchFrozenNativeValidation.normalizeSets(expected);byte[] bytes=Json.bytes(expected);
  ObjectNode ordinary=raw.deepCopy();NativeValidation.normalizeSets(ordinary);assertArrayEquals(bytes,Json.bytes(ordinary));
  ObjectNode report=Json.obj();
  try(var oldStore=new GraphSpill(ROOT,2,256L<<20);var newStore=new GraphSpill(ROOT,2,256L<<20)){
   ObjectNode old=(ObjectNode)oldStore.new Copier().copy(raw),current=(ObjectNode)newStore.new Copier().copy(raw);
   report.set("preserved_reference",measure(oldStore,()->{try(var scope=oldStore.activate()){TwoBatchFrozenNativeValidation.normalizeSets(old);}}));
   report.set("current",measure(newStore,()->{try(var scope=newStore.activate()){NativeValidation.normalizeSets(current);}}));
   report.set("normalization",NativeValidation.lastNormalizationMetrics.deepCopy());
   assertArrayEquals(bytes,Json.bytes(old));assertArrayEquals(bytes,Json.bytes(current));
   assertTrue(report.path("current").path("page_misses").asLong()<report.path("preserved_reference").path("page_misses").asLong());
   assertTrue(report.path("current").path("thread_allocated_bytes").asLong()<report.path("preserved_reference").path("thread_allocated_bytes").asLong());
   ObjectNode noop=measure(newStore,()->{try(var scope=newStore.activate()){NativeValidation.normalizeSets(current);}});report.set("second_noop",noop);assertEquals(0,noop.path("logical_bytes_written").asLong());assertEquals(0,noop.path("mutations_excluding_flush").asLong());
   assertTrue(GraphSpill.sameValue(current.path("rows").get(0),current.path("aliases").get(255)));
   assertEquals(Json.arr(3,1,2),current.path("rows").get(0).path("arguments"));
  }
  // Actual native graph: duplicate definition occurrences and schema roles remain checked.
  ObjectNode nativeGraph=R4CoreTest.analyze(R4CoreTest.input("locality.js","function f(n){return n;} f(1); unknown();")).bundle();
  ObjectNode unordered=nativeGraph.deepCopy();GraphWalk.unique(unordered,"unsort_control",n->{if(n.isObject()&&n.path("requirement_refs").size()>0){ArrayNode a=(ArrayNode)n.path("requirement_refs");a.add(a.get(0));}});
  ObjectNode reference=unordered.deepCopy();TwoBatchFrozenNativeValidation.canonicalOrder(reference);
  try(var store=new GraphSpill(ROOT,2,256L<<20)){
   ObjectNode staged=(ObjectNode)store.new Copier().copy(unordered);store.flushAndEvict();try(var scope=store.activate()){NativeValidation.canonicalOrder(staged);}
   assertArrayEquals(Json.bytes(reference),Json.bytes(staged));NativeValidation.validate(staged,R4CoreTest.schema());
   ((ArrayNode)staged.path("entities")).add(staged.path("entities").get(0));store.flushAndEvict();assertThrows(Exception.class,()->NativeValidation.validate(staged,R4CoreTest.schema()));
  }
  ObjectNode wrong=reference.deepCopy();((ObjectNode)wrong.path("entities").get(0)).put("owner_id","entity:"+"0".repeat(64));assertThrows(Exception.class,()->NativeValidation.validate(wrong,R4CoreTest.schema()));
  report.put("canonical_bytes",bytes.length).put("sha256",org.jsparser.common.Hashing.sha256Hex(bytes)).put("rows",256).put("output_occurrences",512).put("schema_and_duplicate_controls",true);
  Files.write(ROOT.resolve("target/test-output/two-batch/NORMALIZATION_MEASUREMENTS_EN.json"),Json.bytes(report));
 }
}
