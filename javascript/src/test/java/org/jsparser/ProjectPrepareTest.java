package org.jsparser;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ProjectPrepareTest {
    @TempDir Path temporary;
    ObjectNode configuration() {
        return Json.obj("route","PROJECT_ROOTS_R9","repository_key","bounded-collection:preparation-control",
            "revision","local-control","roots",Json.arr("."),"profiles",Json.arr(),"exclude",Json.arr("excluded.js"));
    }
    @Test void preparationUsesProductionMembershipAndRejectsChangedSource()throws Exception {
        Path source=Files.createDirectory(temporary.resolve("source @ space"));
        Files.writeString(source.resolve("package.json"),"{\"type\":\"module\"}");
        Files.writeString(source.resolve("distinct.js"),"export function distinct() {}\n");
        Files.writeString(source.resolve("excluded.js"),"throw Error('never execute');\n");
        Files.writeString(source.resolve(".env"),"not acquired");
        Files.createDirectory(source.resolve("node_modules"));
        Files.writeString(source.resolve("node_modules/ignored.js"),"throw Error('never execute');");
        Files.createDirectory(source.resolve("vendor"));
        Files.writeString(source.resolve("vendor/retained.js"),"export const retained = 1;");
        var prepared=ProjectInventory.prepare(configuration(),source);
        assertEquals(4,prepared.inventory.size());
        assertTrue(prepared.admitted("vendor/retained.js"));
        assertFalse(prepared.admitted("excluded.js"));
        assertEquals("MODULE",prepared.goal("distinct.js"));
        assertEquals("UNKNOWN",prepared.provenance("distinct.js","ownership"));
        Path request=temporary.resolve("request.json");Json.writeNew(request,prepared.policy);
        var checked=new ProjectInventory(request);
        assertEquals(prepared.inventory,checked.inventory);
        assertEquals(prepared.ledger,checked.ledger);
        Files.writeString(source.resolve("distinct.js"),"export function changed() {}\n");
        assertTrue(assertThrows(IllegalArgumentException.class,()->new ProjectInventory(request)).getMessage().startsWith("PROJECT_SOURCE_BINDING_MISMATCH"));
    }
    @Test void cliRefusesOverwriteSelfInventoryAndRestrictedCustody()throws Exception {
        Path source=Files.createDirectory(temporary.resolve("source"));
        Files.writeString(source.resolve("one.cjs"),"module.exports = 1;");
        Path config=temporary.resolve("config.json");Json.writeNew(config,configuration());
        Path output=temporary.resolve("request.json");
        ProjectPrepare.main(new String[]{config.toString(),source.toString(),output.toString()});
        assertThrows(FileAlreadyExistsException.class,()->ProjectPrepare.main(new String[]{config.toString(),source.toString(),output.toString()}));
        assertThrows(IllegalArgumentException.class,()->ProjectPrepare.main(new String[]{config.toString(),source.toString(),source.resolve("request.json").toString()}));
        assertFalse(Files.exists(source.resolve("request.json")));
        ObjectNode frozen=configuration();frozen.set("frozen_custody",Json.obj());
        assertThrows(IllegalArgumentException.class,()->ProjectInventory.prepare(frozen,source));
        assertThrows(NoSuchFileException.class,()->ProjectInventory.prepare(configuration(),temporary.resolve("missing")));
    }
}
