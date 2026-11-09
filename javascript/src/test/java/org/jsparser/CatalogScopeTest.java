package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import org.jsparser.identity.Keys;
import org.jsparser.common.Hashing;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** FINAL_AUDIT_F01_CATALOG_SUBJECTS: two tiny producer executions, copied mutation inputs. */
class CatalogScopeTest {
    static final Path ROOT=TestSupport.root();
    static final Path E=ROOT.resolve(System.getProperty("catalog.evidence","target/test-output/catalog-closeout/dev"));
    static ObjectNode base;static JsonNode schema;static ProjectInventory inventory;
    static DevelopmentAnalysis.Output output;static final ArrayNode checks=Json.arr();
    static ObjectNode wrapper(JsonNode b){for(JsonNode e:b.path("extensions"))if(e.path("payload").path("payload_kind").asText().equals("CONTEXT_CATALOG"))return (ObjectNode)e;throw new AssertionError("catalog missing");}
    static String identity(JsonNode b,JsonNode subjects){return new Keys().id("extension","analysis",b.path("analysis").path("analysis_id").asText(),"payload_kind","CONTEXT_CATALOG","subject_ids",Json.canonical(subjects));}
    static void reidentify(ObjectNode b){ObjectNode w=wrapper(b);w.put("id",identity(b,w.path("subjects")));NativeValidation.sort((ArrayNode)b.path("extensions"),"id");}
    @BeforeAll static void compose()throws Exception {
        Files.createDirectories(E);Path source=Files.createDirectory(E.resolve("fixture"));
        SortedMap<String,String> files=new TreeMap<>(Map.of("package.json","{\"name\":\"catalog-root\",\"type\":\"module\"}","main.js","export function root() {} root();",
            "active/package.json","{\"name\":\"active\",\"type\":\"module\"}","active/lib.js","export const value = 1;",
            "manifest-only/package.json","{\"name\":\"resolution-only\",\"type\":\"module\"}"));
        ArrayNode manifest=Json.arr();for(var f:files.entrySet()){Path p=source.resolve(f.getKey());Files.createDirectories(p.getParent());Files.writeString(p,f.getValue());manifest.add(Json.obj("path",f.getKey(),"kind","FILE","raw_sha256",Hashing.sha256Hex(Files.readAllBytes(p))));}
        Path request=E.resolve("request.json");Json.writeNew(request,Json.obj("route","PROJECT_ROOTS_R9","repository_key","bounded-collection:catalog-closeout","revision","tiny-catalog-control","input_root",source.toString(),"roots",Json.arr("."),"content_manifest_sha256",Keys.hash(manifest),"profiles",Json.arr(Json.obj("root",".","goal","MODULE","jsx",false,"realm","BROWSER","purpose","PRODUCTION","extensions",Json.arr(),"directory_index",false,"aliases",Json.arr(),"adopt_jsconfig",false,"configuration_evidence",Json.arr())),"exclude",Json.arr()));
        inventory=new ProjectInventory(request);schema=PackageDelivery.schema(ROOT);
        output=new DevelopmentAnalysis(ROOT,TestSupport.node()).analyze(inventory);base=output.bundle();
        Json.writeNew(E.resolve("tiny-corrected-bundle.json"),base);Json.writeNew(E.resolve("tiny-input-bindings.json"),output.inputBindings());
    }
    @AfterAll static void evidence()throws Exception {Json.writeNew(E.resolve("catalog-controls.json"),checks);}
    @Test void multiUnitIncludesManifestOnlyAndPreservesProjection()throws Exception {
        assertEquals(3,base.path("build_units").size());TreeSet<String> ids=new TreeSet<>();Set<String> active=new HashSet<>();String empty=null;
        for(JsonNode unit:base.path("build_units")){ids.add(unit.path("id").asText());if(unit.path("module_path").asText().equals("manifest-only"))empty=unit.path("id").asText();}
        Map<String,String> contextUnits=new HashMap<>();for(JsonNode c:ProcessAccounting.catalog(base).path("contexts"))contextUnits.put(c.path("id").asText(),c.path("build_unit_id").asText());
        for(JsonNode entity:base.path("entities"))if(entity.path("kind").asText().equals("PROGRAM"))active.add(contextUnits.get(entity.path("context_id").asText()));
        assertEquals(2,active.size());assertNotNull(empty);assertFalse(active.contains(empty));assertEquals(Json.node(ids),wrapper(base).path("subjects"));assertEquals(identity(base,Json.node(ids)),wrapper(base).path("id").asText());
        ProjectValidation.validate(base,inventory);NativeValidation.validate(base,schema);assertNotNull(output.checked());
        JsonNode projection=PackageRoles.projection(1,base,output.inputBindings());assertArrayEquals(Json.bytes(base.path("extensions")),Json.bytes(projection));
        Json.writeNew(E.resolve("tiny-static-semantics.json"),projection);
        Set<String> sourceIds=new HashSet<>(),wrappers=new HashSet<>();for(JsonNode f:base.path("source_files"))sourceIds.add(f.path("id").asText());
        for(JsonNode w:base.path("extensions")){wrappers.add(w.path("id").asText());if(w.path("payload").path("payload_kind").asText().equals("SOURCE_SEMANTICS")){assertEquals(Json.arr(w.path("payload").path("source_file_id")),w.path("subjects"));assertTrue(sourceIds.remove(w.path("payload").path("source_file_id").asText()));}}
        assertTrue(sourceIds.isEmpty());for(JsonNode entity:base.path("entities"))for(JsonNode ref:entity.path("extension_refs"))assertTrue(wrappers.contains(ref.asText()));
        checks.add(Json.obj("case","multi-unit-project-projection","units",3,"active_units",2,"manifest_only_unit",empty,"status","PASS","deep_core_during_production",1));
    }
    @Test void singleUnitAndEnumerationOrderKeepIdentity()throws Exception {
        var single=new DevelopmentAnalysis(ROOT,TestSupport.node()).analyze("catalog:single","controlled",List.of(R4CoreTest.input("single.js","const n = 1;")));
        JsonNode b=single.bundle(),subjects=Json.arr(b.path("build_units").get(0).path("id"));assertEquals(subjects,wrapper(b).path("subjects"));assertEquals(identity(b,subjects),wrapper(b).path("id").asText());
        ArrayNode units=(ArrayNode)base.path("build_units");ArrayNode reversed=Json.arr();for(int i=units.size()-1;i>=0;i--)reversed.add(units.get(i));
        ArrayNode expected=DevelopmentAnalysis.catalogSubjects(units);assertEquals(expected,DevelopmentAnalysis.catalogSubjects(reversed));assertEquals(identity(base,expected),identity(base,DevelopmentAnalysis.catalogSubjects(reversed)));
        ObjectNode permutation=base.deepCopy();permutation.set("build_units",reversed);NativeValidation.validateCatalogScope(permutation);
        checks.add(Json.obj("case","single-unit-old-recipe-and-unit-enumeration","status","PASS","fixed_inputs","same analysis and unit IDs; no cross-build host equivalence claimed"));
    }
    @Test void independentMutationsRejectExactInvariant() {
        Map<String,Consumer<ObjectNode>> changes=new LinkedHashMap<>();
        changes.put("omitted-valid-unit-self-consistent",b->{((ArrayNode)wrapper(b).path("subjects")).remove(0);reidentify(b);});
        changes.put("extra-unit",b->{((ArrayNode)wrapper(b).path("subjects")).add("unit:"+"0".repeat(64));reidentify(b);});
        changes.put("wrong-domain-existing-file",b->{((ArrayNode)wrapper(b).path("subjects")).set(0,b.path("source_files").get(0).path("id"));reidentify(b);});
        changes.put("duplicate-subject",b->{ArrayNode a=(ArrayNode)wrapper(b).path("subjects");a.set(1,a.get(0));reidentify(b);});
        changes.put("reversed-subjects",b->{ArrayNode a=(ArrayNode)wrapper(b).path("subjects");JsonNode first=a.get(0);a.set(0,a.get(2));a.set(2,first);reidentify(b);});
        changes.put("wrong-identity",b->wrapper(b).put("id","extension:"+"0".repeat(64)));
        changes.put("missing-catalog",b->Json.removeIf((ArrayNode)b.path("extensions"),e->e.path("payload").path("payload_kind").asText().equals("CONTEXT_CATALOG")));
        changes.put("duplicate-catalog",b->((ArrayNode)b.path("extensions")).add(wrapper(b).deepCopy()));
        changes.put("file-masquerades-as-catalog",b->{for(JsonNode e:b.path("extensions"))if(e.path("payload").path("payload_kind").asText().equals("SOURCE_SEMANTICS")){((ObjectNode)e.path("payload")).put("payload_kind","CONTEXT_CATALOG");break;}});
        changes.put("duplicate-build-unit",b->((ArrayNode)b.path("build_units")).add(b.path("build_units").get(0).deepCopy()));
        changes.put("build-unit-wrong-domain",b->((ObjectNode)b.path("build_units").get(0)).put("id",b.path("source_files").get(0).path("id").asText()));
        for(var change:changes.entrySet()){
            ObjectNode copy=base.deepCopy();change.getValue().accept(copy);String code=change.getKey().contains("build-unit")?"CATALOG_BUILD_UNIT_DOMAIN_OR_DUPLICATE":change.getKey().equals("wrong-identity")?"CATALOG_WRAPPER_IDENTITY":Set.of("missing-catalog","duplicate-catalog","file-masquerades-as-catalog").contains(change.getKey())?"CATALOG_MULTIPLICITY":"CATALOG_SUBJECTS_EXACT_BUILD_UNITS";
            if(change.getKey().equals("omitted-valid-unit-self-consistent")){assertEquals(identity(copy,wrapper(copy).path("subjects")),wrapper(copy).path("id").asText());for(JsonNode ref:wrapper(copy).path("subjects"))assertTrue(NativeFinalization.strings(wrapper(base).path("subjects")).contains(ref.asText()));}
            boolean[] reached={false};Exception failure=assertThrows(IllegalArgumentException.class,()->NativeValidation.validateCore(copy,schema,ids->reached[0]=true));assertEquals(code,failure.getMessage(),change.getKey());assertFalse(reached[0]);
            checks.add(Json.obj("case",change.getKey(),"rejection",failure.getMessage(),"checked_callback_reached",false));
        }
    }
    @Test void forcedReloadPreservesPositiveAndRejectsOmittedUnit()throws Exception {
        try(var store=new GraphSpill(ROOT,2,256L<<20)){
            ObjectNode stored=(ObjectNode)store.new Copier().copy(base);store.flushAndEvict();NativeValidation.validate(stored,schema);
            ((ArrayNode)wrapper(stored).path("subjects")).remove(0);reidentify(stored);store.flushAndEvict();
            assertEquals("CATALOG_SUBJECTS_EXACT_BUILD_UNITS",assertThrows(IllegalArgumentException.class,()->NativeValidation.validate(stored,schema)).getMessage());
            checks.add(Json.obj("case","forced-reload-valid-and-omitted-unit","status","PASS"));
        }
    }
    static ObjectNode pending() {
        ObjectNode b=base.deepCopy(),catalog=(ObjectNode)ProcessAccounting.catalog(b);Set<String> candidateIds=new HashSet<>(),evidenceIds=new HashSet<>();
        for(JsonNode c:catalog.path("inventory_candidates"))if(c.path("observation_basis").asText().equals("CONTRACT_OBLIGATION")){candidateIds.add(c.path("id").asText());for(JsonNode id:c.path("output_fact_ids"))evidenceIds.add(id.asText());}
        Json.removeIf((ArrayNode)catalog.path("inventory_candidates"),c->candidateIds.contains(c.path("id").asText()));Json.removeIf((ArrayNode)catalog.path("evidence"),c->evidenceIds.contains(c.path("id").asText()));
        ObjectNode coverage=(ObjectNode)b.path("coverage");Json.removeIf((ArrayNode)coverage.path("events"),c->candidateIds.contains(c.path("candidate_id").asText()));
        for(String field:List.of("observed_candidates","terminal_candidates"))coverage.put(field,coverage.path(field).asInt()-candidateIds.size());ObjectNode buckets=(ObjectNode)coverage.path("terminal_buckets");buckets.put("EMITTED",buckets.path("EMITTED").asInt()-candidateIds.size());
        for(JsonNode p:NativeFinalization.payloads(b))for(JsonNode f:p.path("coverage_families")){Json.removeIf((ArrayNode)f.path("observed_candidate_ids"),id->candidateIds.contains(id.asText()));Json.removeIf((ArrayNode)f.path("expected_output_fact_ids"),id->evidenceIds.contains(id.asText()));}
        return b;
    }
    @Test void checkedContinuationRejectsCatalogAndBuildUnitDeltas()throws Exception {
        ObjectNode pending=pending();ArrayNode anchors=Json.arr();for(JsonNode m:ProcessAccounting.catalog(pending).path("memberships"))anchors.add(Json.obj("file_id",m.path("file_id"),"context_id",m.path("context_id")));
        String host=ProcessAccounting.catalog(pending).path("implementation_configuration").path("host_binding").asText();
        for(boolean stored:List.of(false,true))for(String change:List.of("valid","subjects","id","build-units"))try(var store=stored?new GraphSpill(ROOT,2,256L<<20):null){
            ObjectNode b=stored?(ObjectNode)store.new Copier().copy(pending):pending.deepCopy();var accounting=ProcessAccounting.declare(anchors,host);var plan=new CheckedContinuation.Plan(b,accounting,schema);var digest=CheckedContinuation.digest(b,java.util.function.UnaryOperator.identity(),"catalog_test_base");
            long calls=NativeValidation.coreInvocations;NativeValidation.validateCore(b,schema,plan::checkBaseIds);accounting.complete(b,(ObjectNode)ProcessAccounting.catalog(b));
            switch(change){case "subjects"->{((ArrayNode)wrapper(b).path("subjects")).remove(0);reidentify(b);}case "id"->wrapper(b).put("id","extension:"+"0".repeat(64));case "build-units"->((ArrayNode)b.path("build_units")).remove(0);}
            if(stored)store.flushAndEvict();
            if(change.equals("valid"))assertNotNull(plan.finish(digest));else assertEquals("CHECKED_BASE_MUTATED",assertThrows(IllegalArgumentException.class,()->plan.finish(digest)).getMessage());
            assertEquals(1,NativeValidation.coreInvocations-calls);checks.add(Json.obj("case","continuation-"+change,"stored_reload",stored,"core_calls",1,"status",change.equals("valid")?"ACCEPTED":"CHECKED_BASE_MUTATED"));
        }
    }
}
