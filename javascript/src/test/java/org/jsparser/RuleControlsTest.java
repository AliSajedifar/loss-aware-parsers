package org.jsparser;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.jsparser.common.Hashing;

class RuleControlsTest {
    @Test void unrelatedShadowedDuplicateAndSeparateRegistriesStayDistinct()throws Exception {
        Path root=TestSupport.root();Map<String,String> source=new LinkedHashMap<>();
        source.put("models.js","const mongoose=require('mongoose'); const schema=new mongoose.Schema({related:{ref:'Item'}}); mongoose.model('Item',schema); mongoose.model('Item'); const other=mongoose.createConnection(); other.model('Item');\n");
        source.put("duplicate.js","const mongoose=require('mongoose'); const schema=new mongoose.Schema({}); mongoose.model('Item',schema);\n");
        source.put("negative.js","const fake={model(name){return name;}, ref:'Item'}; fake.model('Item'); function shadow(mongoose, require){ mongoose.model('Item'); require('./x'); }\n");
        source.put("scope.js","const scope=require('decent-injection'); function Shell(){} Shell.prototype.load=function(){const self=this;scope('shell',self);}; Shell.prototype.install=function(){const self=this; const ServiceClass=require('./provider'); self.register('widget',ServiceClass);}; Shell.prototype.use=function(){const self=this;self.require('widget');}; const fake={require(){}};fake.require('widget'); function bad(scope){const self={}; scope('shell',self); self.require('widget');}\n");
        source.put("discovery.js","function discover(manifest,service){if(typeof service.scope!=='string')service.scope='shell'; const serviceName=service.service||'file';const serviceManifest={path:'./provider',feature:'x'};manifest.services[serviceName].push(serviceManifest);}\n");
        source.put("provider.js","function Provider(){} Provider.service='widget';Provider.scope='shell';module.exports=Provider;\n");
        source.put("provider2.js","function Alternative(){} Alternative.service='widget';Alternative.scope='shell';module.exports=Alternative;\n");
        source.put("request-provider.js","function RequestOnly(){} RequestOnly.service='widget';RequestOnly.scope='request';module.exports=RequestOnly;\n");
        source.put("ordered.js","var repeated; var repeated; const data={key:1,key:2,...other}; function known(){} known=other; known();\n");
        List<DevelopmentAnalysis.Input> inputs=new ArrayList<>();source.forEach((path,text)->inputs.add(new DevelopmentAnalysis.Input(path,text.getBytes(StandardCharsets.UTF_8),"COMMONJS",false,".")));
        var out=new DevelopmentAnalysis(root,TestSupport.node()).analyze("document-example:r3-candidate-controls","1",inputs);NativeValidation.canonicalOrder(out.bundle());NativeValidation.validate(out.bundle(),Json.read(root.resolve("src/main/resources/contracts/rc1/javascript-bundle-0.1.0-rc1.schema.json"),1048576));
        var evidence=CouplingEvidence.create(out.bundle(),Hashing.sha256Hex(Json.bytes(out.bundle())));int modelRecords=0,diRecords=0;
        for(JsonNode r:evidence.path("records")) {
            String file=ComposedTest.find(out.bundle().path("source_files"),"id",r.path("source_file_id").asText()).path("path").asText();assertNotEquals("negative.js",file);
            if(r.path("kind").asText().equals("MODEL_LOOKUP")){modelRecords++;if(r.path("target_candidates").size()>0)assertEquals(2,r.path("target_candidates").size());else assertEquals("UNENUMERATED",r.path("candidate_completeness").asText());}
            if(r.path("kind").asText().equals("DI_LOOKUP")){diRecords++;assertEquals(2,r.path("target_candidates").size());for(JsonNode t:r.path("target_candidates"))assertNotEquals("request-provider.js",ComposedTest.find(out.bundle().path("source_files"),"id",t.path("target_file_id").asText()).path("path").asText());}
        }
        assertEquals(2,modelRecords);assertEquals(1,diRecords);
        for(JsonNode call:out.bundle().path("invocation_sites"))if(call.path("exact_callee_slice").asText().equals("known")){assertEquals("RESOLVED_LOCAL",call.path("declared_target").path("status").asText());assertEquals("UNKNOWN",call.path("runtime_dispatch").path("status").asText());}
        Files.write(root.resolve("target/test-output/coupling-controls.json"),Json.bytes(Json.obj("model_lookup_obligations",modelRecords,"di_lookup_obligations",diRecords,"unrelated_object_candidate_count",0,"shadowed_receiver_candidate_count",0,"duplicate_model_providers",2,"duplicate_di_providers",2,"different_connection","UNRESOLVED","different_di_scope","EXCLUDED_FROM_CANDIDATES","known_declaration_after_assignment","PRESERVED_WITH_UNKNOWN_DISPATCH")));
    }
}
