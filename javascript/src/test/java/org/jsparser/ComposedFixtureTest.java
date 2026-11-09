package org.jsparser;

import com.fasterxml.jackson.databind.node.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;

class ComposedFixtureTest {
    @Test void mutationsCannotLeakIntoPristineOrLaterConsumers()throws Exception {
        var first=ComposedFixture.copy("isolation-first");byte[] original=Json.bytes(first.bundle());
        var projection=first.projections().getFirst();String handle=projection.values.keySet().iterator().next();byte[] raw=Json.bytes(projection.raw(handle)),value=Json.bytes(projection.values.get(handle));
        first.bundle().remove("entities");first.inputBindings().removeAll();first.measurements().removeAll();
        ((ObjectNode)projection.raw(handle)).removeAll();projection.values.get(handle).removeAll();projection.observations.clear();projection.blocks.clear();first.phases().getFirst().request().removeAll();
        assertThrows(Exception.class,()->NativeValidation.validate(first.bundle(),R4CoreTest.schema()));
        var next=ComposedFixture.copy("isolation-next");assertArrayEquals(original,Json.bytes(next.bundle()));assertArrayEquals(raw,Json.bytes(next.projections().getFirst().raw(handle)));assertArrayEquals(value,Json.bytes(next.projections().getFirst().values.get(handle)));assertFalse(next.inputBindings().isEmpty());assertFalse(next.measurements().isEmpty());assertFalse(next.phases().getFirst().request().isEmpty());
        R4CoreTest.validate(next.bundle());assertEquals(1,ComposedFixture.constructions());
        Files.write(ComposedFixture.evidence().resolve("isolation.json"),Json.bytes(Json.obj("bundle_and_raw_projection_isolated",true,"metadata_and_trace_isolated",true,"mutated_copy_rejected_by_fresh_validation",true,"subsequent_copy_validated",true,"fixture_constructions",ComposedFixture.constructions())));
    }
}
