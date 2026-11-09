package org.mono2micro.parser.serialization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class CanonicalJsonWriterTest {
    private final ObjectMapper mapper = new ObjectMapper();
    @Test void sortsKeysAndWritesNoTrailingNewline() throws Exception {
        byte[] bytes = new CanonicalJsonWriter().write(mapper.readTree("{\"z\":1,\"a\":\"x\\n\"}"));
        assertThat(new String(bytes, StandardCharsets.UTF_8)).isEqualTo("{\"a\":\"x\\n\",\"z\":1}");
    }
    @Test void rejectsNullsAndFloats() throws Exception {
        assertThatThrownBy(() -> new CanonicalJsonWriter().write(mapper.readTree("null"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CanonicalJsonWriter().write(mapper.readTree("1.2"))).isInstanceOf(IllegalArgumentException.class);
    }
}
