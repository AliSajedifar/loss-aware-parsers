package org.mono2micro.parser.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Literal vectors independently calculated from ADR-0005's UTF-8 length-prefix grammar. */
class M2mCanonicalTest {
    @Test void unicodeAndNestedVectorsMatchThePublishedGrammar() {
        assertThat(M2mCanonical.segment("name", "é")).isEqualTo("name=2:é");
        assertThat(M2mCanonical.list(List.of("a|b", "é", "")))
                .isEqualTo("n=3|0=3:a|b|1=2:é|2=0:");

        String body = M2mCanonical.segment("name", "é") + '|'
                + M2mCanonical.segment("items", M2mCanonical.list(List.of("a|b", "é")));
        assertThat(body).isEqualTo("name=2:é|items=18:n=2|0=3:a|b|1=2:é");
        assertThat(M2mCanonical.hash("m2m-test-v1", body))
                .isEqualTo("80b5dbf7c7e8561766aac6f744df507fe0953394517bc68a394e67f667afd2f0");
    }

    @Test void framingSeparatesAdversarialDelimiterInputsAndMapOrderIsUtf8Canonical() {
        assertThat(M2mCanonical.list(List.of("a|b", "c")))
                .isNotEqualTo(M2mCanonical.list(List.of("a", "b|c")));
        assertThat(M2mCanonical.segment("x", "1:y|z"))
                .isNotEqualTo(M2mCanonical.segment("x", "1:y") + "|z");

        var reversed = new LinkedHashMap<String, String>();
        reversed.put("é", "2");
        reversed.put("z", "1");
        assertThat(M2mCanonical.map(reversed)).isEqualTo("n=2|z=1:1|é=1:2");
    }
}
