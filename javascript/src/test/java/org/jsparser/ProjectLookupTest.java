package org.jsparser;

import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import org.jsparser.identity.Keys;

/** Pure lookup assertions: no class-level source analysis. */
class ProjectLookupTest {
    static final Path ROOT=TestSupport.root();
    static Set<String> workerJobs()throws Exception {try(var paths=Files.list(ROOT.resolve("jobs"))){return new HashSet<>(paths.filter(Files::isDirectory).map(p->p.getFileName().toString()).filter(n->n.startsWith("r3-")).toList());}}
    @Test void trailingSlashAliasKeepsDirectoryIntentAndSelectedIndexPolicy()throws Exception {
        int mainBefore=R12SourceSurfacesTest.fixtureBuilds;Set<String> jobsBefore=workerJobs();
        Path run=Files.createTempDirectory(ROOT.resolve("output"),"r12-directory-"),input=Files.createDirectory(run.resolve("input"));
        SortedMap<String,String> files=new TreeMap<>(Map.of("package.json","{}","src/entry.js","import {right} from '@/choice/';","src/choice.js","export const wrong = 1;","src/choice/index.js","export const right = 2;"));
        ArrayNode rows=Json.arr();for(var entry:files.entrySet()){Path path=input.resolve(entry.getKey());Files.createDirectories(path.getParent());Files.writeString(path,entry.getValue());rows.add(Json.obj("path",entry.getKey(),"kind","FILE","raw_sha256",org.jsparser.common.Hashing.sha256HexOfFile(path)));}
        ObjectNode request=(ObjectNode)Json.read(TestSupport.request("r12/controls-request.json", "r12/project"),1048576);request.put("input_root",input.toString());request.put("content_manifest_sha256",Keys.hash(rows));request.set("memberships",Json.arr());
        ((ObjectNode)request.path("profiles").get(0)).set("aliases",Json.arr(Json.obj("match_kind","PREFIX","pattern","@/","replacements",Json.arr("src/"))));Json.writeNew(run.resolve("request.json"),request);
        ProjectInventory inventory=new ProjectInventory(run.resolve("request.json"));ProjectLookup lookup=new ProjectLookup(inventory);ObjectNode profile=inventory.resolver("src/entry.js",new Keys(),Json.arr());
        assertEquals("src/choice/index.js",lookup.lookup("src/entry.js","@/choice/",profile).path());
        assertEquals("src/choice/index.js",lookup.lookup("src/entry.js","./choice/",profile).path());
        assertEquals("src/choice.js",lookup.lookup("src/entry.js","@/choice",profile).path());
        assertEquals("UNSAFE_OR_UNSUPPORTED_TARGET",lookup.lookup("src/entry.js","@/../choice/",profile).cause());
        profile.set("package_fields",Json.arr("exports","main"));assertNull(lookup.lookup("src/entry.js","@/choice/",profile).path());
        Set<String> created=workerJobs();created.removeAll(jobsBefore);assertTrue(created.isEmpty(),"Lookup-only selection must not start a worker");assertEquals(mainBefore,R12SourceSurfacesTest.fixtureBuilds);
        Files.createDirectories(ComposedFixture.evidence());Files.write(ComposedFixture.evidence().resolve("lookup-counts.json"),Json.bytes(Json.obj("worker_jobs_created",created.size(),"unrelated_main_fixture_builds",R12SourceSurfacesTest.fixtureBuilds-mainBefore,"lookup_assertions_retained",5)));
    }
}
