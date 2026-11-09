package org.mono2micro.parser.validation;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.resolution.SymbolReference;

class JavaExternalOriginValidationTest {
    private static final String EXTERNAL_ID = "external:" + "1".repeat(64);
    private static final String CONTENT_ADDRESSED_ORIGIN =
            "maven:sample:library:1.0@sha256:" + "2".repeat(64);

    @Test void allJavaExtensionValidatorsUseTheSameAttributedOriginBoundary()
            throws Exception {
        for (String accepted : new String[]{"java.base", CONTENT_ADDRESSED_ORIGIN}) {
            assertThat(isFlatAttributed(new JavaStaticSemanticsTypedValidator(), accepted)).isTrue();
            assertThat(isFlatAttributed(new JavaStaticSemanticsJsonValidator(), accepted)).isTrue();
            assertThat(isRichUnattributed(new JavaAnnotationOccurrenceTypedValidator(), accepted))
                    .isFalse();
            assertThat(isRichUnattributed(new JavaAnnotationOccurrenceJsonValidator(), accepted))
                    .isFalse();
        }
        for (String rejected : new String[]{"<unknown-origin>", "classpath", ""}) {
            assertThat(isFlatAttributed(new JavaStaticSemanticsTypedValidator(), rejected)).isFalse();
            assertThat(isFlatAttributed(new JavaStaticSemanticsJsonValidator(), rejected)).isFalse();
            assertThat(isRichUnattributed(new JavaAnnotationOccurrenceTypedValidator(), rejected))
                    .isTrue();
            assertThat(isRichUnattributed(new JavaAnnotationOccurrenceJsonValidator(), rejected))
                    .isTrue();
        }
    }

    private boolean isFlatAttributed(Object validator, String origin) throws Exception {
        Method method = validator.getClass().getDeclaredMethod(
                "isAttributedExternalTarget", String.class);
        method.setAccessible(true);
        return (boolean) method.invoke(validator,
                EXTERNAL_ID + "|sample.Library|origin=" + origin);
    }

    private boolean isRichUnattributed(
            JavaAnnotationOccurrenceTypedValidator validator, String origin) throws Exception {
        Method method = validator.getClass().getDeclaredMethod(
                "hasUnattributedExternal", SymbolReference.class);
        method.setAccessible(true);
        return (boolean) method.invoke(validator,
                new SymbolReference.External(EXTERNAL_ID, "sample.Library", origin));
    }

    private boolean isRichUnattributed(
            JavaAnnotationOccurrenceJsonValidator validator, String origin) throws Exception {
        Method method = validator.getClass().getDeclaredMethod(
                "hasUnattributedExternalReference", com.fasterxml.jackson.databind.JsonNode.class);
        method.setAccessible(true);
        ObjectNode reference = new ObjectMapper().createObjectNode();
        reference.put("reference_kind", "EXTERNAL");
        reference.put("external_id", EXTERNAL_ID);
        reference.put("descriptor", "sample.Library");
        reference.put("origin", origin);
        return (boolean) method.invoke(validator, reference);
    }
}
