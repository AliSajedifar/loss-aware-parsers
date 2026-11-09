package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DurableDeliveryTest {
    static final Path ROOT=TestSupport.root(), E=ROOT.resolve("target/test-output/durable-delivery/controls");
    static Path run,snapshot,published;static JsonNode binding,schema,metadata;static ObjectNode pending,rawPending;
    @BeforeAll static void freezeAtActualProducerBoundary()throws Exception {
        Files.createDirectories(E);run=Files.createTempDirectory(E,"run-");Path stopped=run.resolve("interrupted");snapshot=RecoverySnapshot.location(stopped);published=run.resolve("recovered");
        runChild("save",stopped,snapshot);
        JsonNode stoppedCalls=Json.read(Path.of(stopped+".calls.json"),1048576);
        assertEquals(0,stoppedCalls.path("core_validation_calls").asLong());assertFalse(Files.exists(stopped));
        assertTrue(stoppedCalls.path("worker_calls").asLong()>0);
        assertTrue(Files.exists(snapshot.resolve("snapshot.json")));assertFalse(Files.exists(snapshot.resolve("checkpoint.json")));
        binding=PackageInput.capture(ROOT,"oracle");schema=PackageDelivery.schema(ROOT);
        var saved=RecoverySnapshot.load(ROOT,snapshot,binding,schema);rawPending=saved.bundle();pending=rawPending.deepCopy();RecoverySnapshot.finalizePending(pending,Json.arr());metadata=Json.read(snapshot.resolve("continuation.json"),RecoverySnapshot.META_CAP);
        for(JsonNode e:ProcessAccounting.catalog(pending).path("evidence"))assertFalse(e.path("description").asText().startsWith("SATISFIED at PRE_PROCESS_ACCOUNTING"));
        Json.writeNew(run.resolve("interruption.json"),Json.obj("boundary",RecoverySnapshot.STATUS,"core_calls_before_interruption",0,"accepted_checkpoint",false,"package",false,"m6","NOT_QUALIFIED"));
        Files.writeString(E.resolve("latest-run.txt"),run.toString());
    }
    static void runChild(String mode,Path destination,Path saved)throws Exception {
        String cp=ROOT.resolve("target/test-classes")+";"+ROOT.resolve("target/classes")+";"+Files.readString(ROOT.resolve("target/runtime-classpath.txt")).trim();
        List<String> args=List.of(Path.of(System.getProperty("java.home"),"bin/java.exe").toString(),"-Xmx512m","-Djsparser.node="+TestSupport.node(),"-Djava.io.tmpdir="+System.getProperty("java.io.tmpdir"),"-XX:ActiveProcessorCount=2","-Djsparser.resources.graph_cache_pages=256","-Djsparser.progress.file="+run.resolve(mode+".work.tsv"),"-cp",cp,"org.jsparser.DurableRecoveryDriver",ROOT.toString(),destination.toString(),saved.toString(),mode);
        Json.writeNew(run.resolve(mode+"-command.json"),Json.node(args));
        Process child=new ProcessBuilder(args).directory(ROOT.toFile()).redirectErrorStream(true).redirectOutput(run.resolve(mode+".log").toFile()).start();
        assertEquals(0,child.waitFor(),()->{try{return Files.readString(run.resolve(mode+".log"));}catch(Exception e){return e.toString();}});
    }
    static void recoveredPackage()throws Exception {
        if(Files.exists(published.resolve("publication-receipt.json")))return;
        runChild("recover",published,snapshot);
        JsonNode calls=Json.read(published.resolve("control-calls.json"),1048576);
        assertEquals(0,calls.path("worker_calls").asLong());assertEquals(0,calls.path("analysis_calls").asLong());assertEquals(0,calls.path("resolver_calls").asLong());assertEquals(1,calls.path("core_validation_calls").asLong());
        assertEquals("PUBLISHED_VERIFIED",PackageReader.validate(ROOT,published,true).path("status").asText());
        ObjectNode expected=rawPending.deepCopy();NativeFinalization.refreshAfterUnchangedResolution(expected);TwoBatchFrozenNativeValidation.canonicalOrder(expected);DurableFrozenNativeValidation.validateCore(expected,schema);
        DurableFrozenProcessAccounting.declare(metadata.path("accounting").path("anchors"),binding.path("host_binding").asText()).complete(expected,(ObjectNode)DurableFrozenProcessAccounting.catalog(expected));
        DurableFrozenNativeValidation.validate(expected,schema);
        Json.compareStream(published.resolve("package/semantic/bundle.json"),expected,PackageDelivery.MEMBER_CAP);
        Json.writeNew(run.resolve("fixed-binding-equivalence.json"),Json.obj("frozen_old_accepts",true,"current_accepts",true,"canonical_scientific_bytes_equal",true,"fixed_binding",binding.path("host_binding"),"production_binding_falsified",false,"core_calls_in_fresh_recovery",1,"independent_reader_core_is_separate_boundary",true));
    }
    @Test @Order(1) void freshProcessResumeRunsNoSourceJobsAndPublishesWithOneCore()throws Exception {recoveredPackage();}
    @Test @Order(2) void tornCorruptAndIncompatibleSnapshotsAreRejected()throws Exception {
        ArrayNode results=Json.arr();
        for(String change:List.of("missing-marker","wrong-stage","missing-member","partial-extra","corrupt-graph","corrupt-metadata","wrong-version","wrong-input","wrong-schema","wrong-producer")){
            Path dir=Files.createDirectory(run.resolve(change));for(String name:RecoverySnapshot.MEMBERS)Files.copy(snapshot.resolve(name),dir.resolve(name));
            JsonNode current=binding,sc=schema;
            switch(change){
                case "missing-marker"->Files.delete(dir.resolve("snapshot.json"));
                case "wrong-stage"->{ObjectNode m=(ObjectNode)Json.read(dir.resolve("snapshot.json"),RecoverySnapshot.META_CAP);m.put("status",RecoverySnapshot.LEGACY_STATUS);Files.write(dir.resolve("snapshot.json"),Json.bytes(m));}
                case "missing-member"->Files.delete(dir.resolve("continuation.json"));
                case "partial-extra"->Files.writeString(dir.resolve("graph.json.part"),"{");
                case "corrupt-graph"->Files.writeString(dir.resolve("graph.json"),"{}");
                case "corrupt-metadata"->Files.writeString(dir.resolve("continuation.json"),"{}");
                case "wrong-version"->{ObjectNode m=(ObjectNode)Json.read(dir.resolve("snapshot.json"),RecoverySnapshot.META_CAP);m.put("operational_version","future-v9");Files.write(dir.resolve("snapshot.json"),Json.bytes(m));}
                case "wrong-input"->{ObjectNode m=binding.deepCopy();m.put("fresh_source_membership","changed");current=m;}
                case "wrong-schema"->{ObjectNode m=schema.deepCopy();m.put("title","changed validation dependency");sc=m;}
                case "wrong-producer"->{ObjectNode m=binding.deepCopy();m.put("host_binding","changed");current=m;}
            }
            JsonNode request=current,definition=sc;Exception failure=assertThrows(Exception.class,()->RecoverySnapshot.load(ROOT,dir,request,definition));
            assertFalse(Files.exists(dir.resolve("publication-receipt.json")));results.add(Json.obj("mutation",change,"rejected",failure.toString()));
        }
        Json.writeNew(run.resolve("snapshot-rejections.json"),results);
        // A current-candidate late v1 control tests format dispatch without relabeling old producers.
        Path legacy=Files.createDirectory(run.resolve("legacy-v1"));for(String name:RecoverySnapshot.MEMBERS)Files.copy(snapshot.resolve(name),legacy.resolve(name));
        Files.write(legacy.resolve("graph.json"),Json.bytes(pending));
        ObjectNode legacyMarker=(ObjectNode)Json.read(legacy.resolve("snapshot.json"),RecoverySnapshot.META_CAP);
        legacyMarker.put("operational_version",RecoverySnapshot.LEGACY_VERSION).put("status",RecoverySnapshot.LEGACY_STATUS);
        ((ObjectNode)legacyMarker.path("members").get(0)).put("sha256",org.jsparser.common.Hashing.sha256HexOfFile(legacy.resolve("graph.json"))).put("byte_length",Files.size(legacy.resolve("graph.json")));
        Files.write(legacy.resolve("snapshot.json"),Json.bytes(legacyMarker));
        var legacySaved=RecoverySnapshot.load(ROOT,legacy,binding,schema);
        var legacyChecked=CheckedContinuation.validateAndComplete(legacySaved.bundle(),schema,legacySaved.accounting(),legacySaved.bytes(),null,Json.arr());
        ObjectNode legacyExpected=pending.deepCopy();DurableFrozenProcessAccounting.declare(metadata.path("accounting").path("anchors"),binding.path("host_binding").asText()).complete(legacyExpected,(ObjectNode)ProcessAccounting.catalog(legacyExpected));
        assertArrayEquals(Json.bytes(legacyExpected),Json.bytes(legacySaved.bundle()));
        // A byte-closed raw snapshot may still be semantically wrong; preserve it on rejection.
        Path invalid=Files.createDirectory(run.resolve("validation-failure"));for(String name:RecoverySnapshot.MEMBERS)Files.copy(snapshot.resolve(name),invalid.resolve(name));
        ObjectNode graph=pending.deepCopy();((ObjectNode)graph.path("source_files").get(0)).put("original_hash","0".repeat(64));Files.write(invalid.resolve("graph.json"),Json.bytes(graph));
        ObjectNode marker=(ObjectNode)Json.read(invalid.resolve("snapshot.json"),RecoverySnapshot.META_CAP);
        ((ObjectNode)marker.path("members").get(0)).put("sha256",org.jsparser.common.Hashing.sha256HexOfFile(invalid.resolve("graph.json"))).put("byte_length",Files.size(invalid.resolve("graph.json")));Files.write(invalid.resolve("snapshot.json"),Json.bytes(marker));
        Exception failure=assertThrows(Exception.class,()->RecoverySnapshot.recover(ROOT,"oracle",invalid,run.resolve("must-not-publish"),"Invalid raw snapshot control"));
        assertTrue(Files.exists(invalid.resolve("snapshot.json")));assertFalse(Files.exists(run.resolve("must-not-publish")));
        Json.writeNew(run.resolve("validation-failure-preserved.json"),Json.obj("failure",failure.toString(),"snapshot_preserved",true,"package_created",false));
    }
    static ObjectNode need(JsonNode b,java.util.function.Predicate<JsonNode> p){return R14ValidationScalingTest.need(b,p);}
    @Test @Order(3) void checkedAccountingRejectsChangedBaseAndFalseDelta()throws Exception {
        LinkedHashMap<String,Consumer<ObjectNode>> mutations=new LinkedHashMap<>();
        mutations.put("source-after-core",b->((ObjectNode)b.path("source_files").get(0)).put("original_hash","0".repeat(64)));
        mutations.put("context-after-core",b->{ObjectNode c=(ObjectNode)ProcessAccounting.catalog(b).path("contexts").get(0);c.put("realm",c.path("realm").asText().equals("SERVER")?"BROWSER":"SERVER");});
        mutations.put("missing-evidence",b->{ArrayNode a=(ArrayNode)ProcessAccounting.catalog(b).path("evidence");Json.removeIf(a,n->n.path("rule_id").asText().equals(ProcessAccounting.RULES.getFirst()));});
        mutations.put("duplicate-candidate",b->{ArrayNode a=(ArrayNode)ProcessAccounting.catalog(b).path("inventory_candidates");a.add(need(a,n->n.path("observation_basis").asText().equals("CONTRACT_OBLIGATION")));});
        mutations.put("missing-event",b->{ArrayNode a=(ArrayNode)b.path("coverage").path("events");a.remove(0);});
        mutations.put("false-process-completion",b->need(ProcessAccounting.catalog(b),n->n.path("rule_id").asText().equals(ProcessAccounting.RULES.getLast())).put("description","SATISFIED without validation"));
        mutations.put("wrong-mode",b->((ObjectNode)b.path("analysis")).put("achieved_mode","FULL"));
        mutations.put("wrong-count",b->((ObjectNode)b.path("coverage")).put("observed_candidates",1));
        mutations.put("wrong-family",b->need(b,n->n.path("family").asText().equals("JS.VALIDATION")&&n.has("observed_candidate_ids")).put("reason_code","PENDING"));
        mutations.put("analysis-schema",b->((ObjectNode)b.path("analysis")).put("schema_version","UNAUTHORIZED"));
        mutations.put("analysis-added-key",b->((ObjectNode)b.path("analysis")).put("undeclared",true));
        mutations.put("analysis-removed-key",b->((ObjectNode)b.path("analysis")).remove("identity_version"));
        mutations.put("coverage-scalar",b->((ObjectNode)b.path("coverage")).put("conserved",false));
        mutations.put("coverage-added-key",b->((ObjectNode)b.path("coverage")).put("undeclared",true));
        mutations.put("coverage-removed-key",b->((ObjectNode)b.path("coverage")).remove("contract_version"));
        mutations.put("coverage-nested-value",b->((ObjectNode)b.path("coverage").path("conservation_checks")).put("undeclared",true));
        mutations.put("counter-wrong-type",b->((ObjectNode)b.path("coverage")).put("observed_candidates",b.path("coverage").path("observed_candidates").asText()));
        mutations.put("base-event-replaced-same-count",b->{ArrayNode rows=(ArrayNode)b.path("coverage").path("events");for(int i=0;i<rows.size();i++)if(!Set.of("NORMALIZATION","VALIDATION").contains(rows.get(i).path("candidate").path("dimension").asText())){ObjectNode changed=rows.get(i).deepCopy();changed.put("terminal_state","NOT_ATTEMPTED");rows.set(i,changed);break;}});
        mutations.put("event-added-key",b->((ObjectNode)b.path("coverage").path("events").get(0)).put("undeclared",true));
        mutations.put("duplicate-evidence",b->{ArrayNode a=(ArrayNode)ProcessAccounting.catalog(b).path("evidence");a.add(need(a,n->n.path("rule_id").asText().equals(ProcessAccounting.RULES.getFirst())));});
        mutations.put("altered-candidate",b->need(ProcessAccounting.catalog(b).path("inventory_candidates"),n->n.path("observation_basis").asText().equals("CONTRACT_OBLIGATION")).put("source_key","forged"));
        ArrayNode evidence=Json.arr();
        for(boolean stored:List.of(false,true))for(var mutation:mutations.entrySet()){
            try(var store=stored?new GraphSpill(ROOT,2,256L<<20):null){
            ObjectNode b=stored?(ObjectNode)store.new Copier().copy(pending):pending.deepCopy();ProcessAccounting accounting=ProcessAccounting.restore(metadata.path("accounting"));var plan=new CheckedContinuation.Plan(b,accounting,schema);var base=CheckedContinuation.digest(b,java.util.function.UnaryOperator.identity(),"test_base");
            NativeValidation.validateCore(b,schema,plan::checkBaseIds);accounting.complete(b,(ObjectNode)ProcessAccounting.catalog(b));mutation.getValue().accept(b);if(stored)store.flushAndEvict();
            Exception failure=assertThrows(Exception.class,()->plan.finish(base),mutation.getKey());evidence.add(Json.obj("mutation",mutation.getKey(),"stored_reload",stored,"rejected",failure.toString()));
            }
        }
        ObjectNode b=pending.deepCopy(),sc=schema.deepCopy();var a=ProcessAccounting.restore(metadata.path("accounting"));var plan=new CheckedContinuation.Plan(b,a,sc);var base=CheckedContinuation.digest(b,java.util.function.UnaryOperator.identity(),"test_base");NativeValidation.validateCore(b,sc,plan::checkBaseIds);a.complete(b,(ObjectNode)ProcessAccounting.catalog(b));sc.put("title","changed");assertThrows(Exception.class,()->plan.finish(base));
        ObjectNode finalGraph=pending.deepCopy();var finalAccounting=ProcessAccounting.restore(metadata.path("accounting"));
        var checked=CheckedContinuation.validateAndComplete(finalGraph,schema,finalAccounting,null,null,Json.arr());
        ((ObjectNode)finalGraph.path("source_files").get(0)).put("original_hash","0".repeat(64));Path stale=run.resolve("stale-live-publication");
        assertThrows(Exception.class,()->new PackageDelivery(ROOT,stale).produce(new DevelopmentAnalysis.Output(finalGraph,Json.arr(),List.of(),List.of(),(ObjectNode)metadata.path("input_bindings"),checked),binding));
        assertFalse(Files.exists(stale.resolve("checkpoint.json")));assertFalse(Files.exists(stale.resolve("publication-receipt.json")));assertFalse(Files.exists(stale.resolve("package")));
        evidence.add(Json.obj("mutation","source-after-checked-result-before-publication","rejected",true,"checkpoint_created",false,"receipt_created",false));
        Json.writeNew(run.resolve("accounting-mutations.json"),evidence);
        // Alias mutation after finish is checked again at the byte-bound publication boundary.
        for(boolean stored:List.of(false,true))try(var store=stored?new GraphSpill(ROOT,2,256L<<20):null){
            ObjectNode graph=stored?(ObjectNode)store.new Copier().copy(pending):pending.deepCopy();
            ObjectNode alias=(ObjectNode)graph.path("analysis");
            var result=CheckedContinuation.validateAndComplete(graph,schema,ProcessAccounting.restore(metadata.path("accounting")),null,null,Json.arr());
            alias.put("schema_version","changed-after-finish");if(stored)store.flushAndEvict();
            var actual=CheckedContinuation.digest(graph,java.util.function.UnaryOperator.identity(),"test_mutated_final");
            assertThrows(Exception.class,()->result.check(graph,actual,schema,binding.path("host_binding").asText()));
        }
    }
    @Test @Order(4) void lateProgressAndFrozenOracleRejectScientificMutations()throws Exception {
        recoveredPackage();
        ObjectNode b=(ObjectNode)Json.readStream(published.resolve("package/semantic/bundle.json"),PackageDelivery.MEMBER_CAP);Path progress=run.resolve("late.work.tsv");
        System.setProperty("jsparser.progress.file",progress.toString());try{NativeValidation.validate(b,schema);}finally{System.clearProperty("jsparser.progress.file");}
        long expected=b.path("coverage").path("events").size()+b.path("diagnostics").size()+b.path("relations").size()+b.path("invocation_sites").size();
        for(JsonNode p:NativeFinalization.payloads(b))for(String field:List.of("native_candidate_universe","inventory_candidates","coverage_families","references","module_occurrences"))expected+=p.path(field).size();
        List<String> rows=Files.readAllLines(Path.of(progress+".history.tsv"));String[] finalRow=rows.stream().map(s->s.split("\t")).filter(f->f[3].equals("finalization_validate")).reduce((x,y)->y).orElseThrow();assertEquals("COMPLETE",finalRow[9]);assertEquals(expected,Long.parseLong(finalRow[5]));assertTrue(rows.stream().anyMatch(s->s.contains("validation_post_references")&&s.contains("COMPLETE")));
        // Direct finalizer branch control: one relation without a mirror source is consumed.
        // This synthetic row is not submitted as a schema-valid bundle.
        ObjectNode skipGraph=b.deepCopy();((ArrayNode)skipGraph.path("relations")).add(Json.obj("kind","NON_MIRROR_PROGRESS_CONTROL"));
        Path skipProgress=run.resolve("skip.work.tsv");System.setProperty("jsparser.progress.file",skipProgress.toString());try{NativeFinalization.validate(skipGraph);}finally{System.clearProperty("jsparser.progress.file");}
        String[] skipRow=Files.readAllLines(Path.of(skipProgress+".history.tsv")).stream().map(s->s.split("\t")).filter(f->f[3].equals("finalization_validate")).reduce((x,y)->y).orElseThrow();assertEquals(expected+1,Long.parseLong(skipRow[5]));long skip=1;
        LinkedHashMap<String,Consumer<ObjectNode>> changes=new LinkedHashMap<>();
        changes.put("span",g->need(g,n->n.has("start_original_byte")).put("start_original_byte",99999));
        changes.put("owner",g->need(g.path("entities"),n->n.has("owner_id")).put("owner_id","entity:"+"0".repeat(64)));
        changes.put("candidate",g->((ArrayNode)need(g,n->n.path("native_candidate_universe").size()>0).path("native_candidate_universe")).remove(0));
        changes.put("target",g->need(g,n->n.path("resolution").path("status").asText().equals("RESOLVED_LOCAL")).withObject("resolution").withObject("target").put("stable_id","entity:"+"0".repeat(64)));
        changes.put("mirror",g->need(g.path("relations"),n->n.has("source_occurrence_id")&&n.has("target_reference")).withObject("target_reference").put("stable_id","entity:"+"0".repeat(64)));
        changes.put("duplicate-id",g->((ArrayNode)g.path("entities")).add(g.path("entities").get(0).deepCopy()));
        ArrayNode evidence=Json.arr();
        for(var change:changes.entrySet())for(boolean old:List.of(true,false)){ObjectNode copy=b.deepCopy();change.getValue().accept(copy);assertThrows(Exception.class,()->{if(old)DurableFrozenNativeValidation.validate(copy,schema);else NativeValidation.validate(copy,schema);});evidence.add(Json.obj("mutation",change.getKey(),"oracle",old?"frozen":"current","accepted",false));}
        Json.writeNew(run.resolve("oracle-and-progress.json"),Json.obj("finalization_consumed_rows",expected,"skip_rows_counted",skip,"post_reference_completed",true,"mutations",evidence));
    }
}
