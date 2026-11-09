package org.mono2micro.parser.validation;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.resolution.FlatResolutionTargetCodec;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.representation.ScopeDecisionRecord;
import org.mono2micro.parser.representation.SourceRootRecord;

class JavaStaticFlatResolutionValidationTest {
    private static final String ROOT = "root:" + "1".repeat(64);
    private static final String TARGET = "type:" + "2".repeat(64);
    private static final String ENCODED =
            FlatResolutionTargetCodec.encodeProjectExcluded(
                    new SymbolReference.ProjectExcluded(
                            TARGET, ROOT, "excluded.api.Target"));
    private static final String WRONG_KIND_ENCODED =
            FlatResolutionTargetCodec.encodeProjectExcluded(
                    new SymbolReference.ProjectExcluded(
                            "field:" + "4".repeat(64), ROOT, "excluded.api.Target"));
    private static final String ENCODED_EXTERNAL =
            FlatResolutionTargetCodec.encodeExternal(new SymbolReference.External(
                    "external:" + "5".repeat(64), "external.api.Target",
                    "maven:sample:library:1@sha256:" + "6".repeat(64)));

    @Test void typedValidatorClosesFlatProjectExcludedEvidenceToExcludedScope()
            throws Exception {
        assertThat(typedErrors(ENCODED, "EXCLUDED", "EXCLUDED")).isEmpty();

        assertThat(typedErrors(TARGET, "EXCLUDED", "EXCLUDED"))
                .anyMatch(value -> value.contains("lacks verifiable scope_root evidence"));
        assertThat(typedErrors(ENCODED, "INCLUDED", "EXCLUDED"))
                .anyMatch(value -> value.contains("scope_root is not EXCLUDED"));
        assertThat(typedErrors(ENCODED, "EXCLUDED", null))
                .anyMatch(value -> value.contains("lacks exactly one EXCLUDED scope decision"));
        assertThat(typedErrors(WRONG_KIND_ENCODED, "EXCLUDED", "EXCLUDED"))
                .anyMatch(value -> value.contains("wrong entity kind"));
    }

    @Test void jsonValidatorClosesFlatProjectExcludedEvidenceToExcludedScope()
            throws Exception {
        assertThat(jsonErrors(ENCODED, "EXCLUDED", "EXCLUDED")).isEmpty();

        assertThat(jsonErrors(TARGET, "EXCLUDED", "EXCLUDED"))
                .anyMatch(value -> value.contains("lacks verifiable scope_root evidence"));
        assertThat(jsonErrors(ENCODED, "INCLUDED", "EXCLUDED"))
                .anyMatch(value -> value.contains("scope_root is not EXCLUDED"));
        assertThat(jsonErrors(ENCODED, "EXCLUDED", null))
                .anyMatch(value -> value.contains("lacks exactly one EXCLUDED scope decision"));
        assertThat(jsonErrors(WRONG_KIND_ENCODED, "EXCLUDED", "EXCLUDED"))
                .anyMatch(value -> value.contains("wrong entity kind"));
    }

    @Test void typedValidatorRejectsAmbiguousSingularTargetAndValidatesPartialTarget()
            throws Exception {
        assertThat(typedStatusErrors("RECOVERED_PARTIAL", null,
                "UNRESOLVED_TERMINAL", "EXCLUDED", "EXCLUDED")).isEmpty();
        assertThat(typedStatusErrors("RECOVERED_PARTIAL", ENCODED,
                "UNRESOLVED_TERMINAL", "EXCLUDED", "EXCLUDED")).isEmpty();
        assertThat(typedStatusErrors("RECOVERED_PARTIAL", ENCODED_EXTERNAL,
                "UNRESOLVED_TERMINAL", "EXCLUDED", "EXCLUDED")).isEmpty();
        assertThat(typedStatusErrors("RECOVERED_PARTIAL", ENCODED,
                "UNRESOLVED_TERMINAL", "INCLUDED", "EXCLUDED"))
                .anyMatch(value -> value.contains("scope_root is not EXCLUDED"));
        assertThat(typedStatusErrors("RECOVERED_PARTIAL", WRONG_KIND_ENCODED,
                "UNRESOLVED_TERMINAL", "EXCLUDED", "EXCLUDED"))
                .anyMatch(value -> value.contains("wrong entity kind"));
        assertThat(typedStatusErrors("RECOVERED_PARTIAL", "not-a-canonical-target",
                "UNRESOLVED_TERMINAL", "EXCLUDED", "EXCLUDED"))
                .anyMatch(value -> value.contains("recovered-partial target is malformed"));
        assertThat(typedStatusErrors("AMBIGUOUS", ENCODED,
                "AMBIGUOUS_TERMINAL", "EXCLUDED", "EXCLUDED"))
                .anyMatch(value -> value.contains("ambiguous status carries a singular target"));
        assertThat(typedStatusErrors("AMBIGUOUS", null,
                "AMBIGUOUS_TERMINAL", "EXCLUDED", "EXCLUDED")).isEmpty();
    }

    @Test void jsonValidatorRejectsAmbiguousSingularTargetAndValidatesPartialTarget()
            throws Exception {
        assertThat(jsonStatusErrors("RECOVERED_PARTIAL", null,
                "UNRESOLVED_TERMINAL", "EXCLUDED", "EXCLUDED")).isEmpty();
        assertThat(jsonStatusErrors("RECOVERED_PARTIAL", ENCODED,
                "UNRESOLVED_TERMINAL", "EXCLUDED", "EXCLUDED")).isEmpty();
        assertThat(jsonStatusErrors("RECOVERED_PARTIAL", ENCODED_EXTERNAL,
                "UNRESOLVED_TERMINAL", "EXCLUDED", "EXCLUDED")).isEmpty();
        assertThat(jsonStatusErrors("RECOVERED_PARTIAL", ENCODED,
                "UNRESOLVED_TERMINAL", "INCLUDED", "EXCLUDED"))
                .anyMatch(value -> value.contains("scope_root is not EXCLUDED"));
        assertThat(jsonStatusErrors("RECOVERED_PARTIAL", WRONG_KIND_ENCODED,
                "UNRESOLVED_TERMINAL", "EXCLUDED", "EXCLUDED"))
                .anyMatch(value -> value.contains("wrong entity kind"));
        assertThat(jsonStatusErrors("RECOVERED_PARTIAL", "not-a-canonical-target",
                "UNRESOLVED_TERMINAL", "EXCLUDED", "EXCLUDED"))
                .anyMatch(value -> value.contains("recovered-partial target is malformed"));
        assertThat(jsonStatusErrors("AMBIGUOUS", ENCODED,
                "AMBIGUOUS_TERMINAL", "EXCLUDED", "EXCLUDED"))
                .anyMatch(value -> value.contains("ambiguous status carries a singular target"));
        assertThat(jsonStatusErrors("AMBIGUOUS", null,
                "AMBIGUOUS_TERMINAL", "EXCLUDED", "EXCLUDED")).isEmpty();
    }

    private List<String> typedErrors(
            String target, String rootState, String decisionState) throws Exception {
        return typedStatusErrors("RESOLVED_PROJECT_EXCLUDED", target,
                "EXTERNAL_TERMINAL", rootState, decisionState, List.of());
    }

    private List<String> typedStatusErrors(
            String status, String target, String terminal,
            String rootState, String decisionState) throws Exception {
        return typedStatusErrors(status, target, terminal, rootState, decisionState,
                List.of("diagnostic:partial"));
    }

    private List<String> typedStatusErrors(
            String status, String target, String terminal,
            String rootState, String decisionState, List<String> diagnostics) throws Exception {
        List<String> errors = new ArrayList<>();
        Map<String, SourceRootRecord> roots = Map.of(ROOT, new SourceRootRecord(
                ROOT, "root-key", "unit:key", "excluded", "MAIN", "SOURCE",
                rootState, List.of()));
        Map<String, List<ScopeDecisionRecord>> decisions = decisionState == null
                ? Map.of() : Map.of(ROOT, List.of(new ScopeDecisionRecord(
                "scope:" + "3".repeat(64), "scope-key", ROOT, "SOURCE_ROOT",
                "excluded", decisionState, "MAIN", "SOURCE", "APPLICATION",
                "test", List.of(), List.of())));
        Method method = flatMethod(JavaStaticSemanticsTypedValidator.class);
        method.invoke(new JavaStaticSemanticsTypedValidator(),
                "fact", status, target, "TYPE",
                terminal, diagnostics, Map.of(), Map.of(), Map.of(), roots,
                Map.of(), decisions, true, null, "source:file", errors);
        return errors;
    }

    private List<String> jsonErrors(
            String target, String rootState, String decisionState) throws Exception {
        return jsonStatusErrors("RESOLVED_PROJECT_EXCLUDED", target,
                "EXTERNAL_TERMINAL", rootState, decisionState, 0);
    }

    private List<String> jsonStatusErrors(
            String status, String target, String terminal,
            String rootState, String decisionState) throws Exception {
        return jsonStatusErrors(status, target, terminal, rootState, decisionState, 1);
    }

    private List<String> jsonStatusErrors(
            String status, String target, String terminal,
            String rootState, String decisionState, int diagnosticCount) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode root = mapper.createObjectNode();
        root.put("id", ROOT);
        root.put("inclusion_state", rootState);
        Map<String, JsonNode> roots = Map.of(ROOT, root);
        Map<String, List<JsonNode>> decisions;
        if (decisionState == null) {
            decisions = Map.of();
        } else {
            ObjectNode decision = mapper.createObjectNode();
            decision.put("subject_id", ROOT);
            decision.put("subject_kind", "SOURCE_ROOT");
            decision.put("inclusion_state", decisionState);
            decisions = Map.of(ROOT, List.of(decision));
        }
        List<String> errors = new ArrayList<>();
        Method method = flatMethod(JavaStaticSemanticsJsonValidator.class);
        method.invoke(new JavaStaticSemanticsJsonValidator(),
                "fact", status, target, "TYPE",
                terminal, diagnosticCount, Map.of(), Map.of(), Map.of(), roots,
                Map.of(), decisions, null, "source:file", errors);
        return errors;
    }

    private Method flatMethod(Class<?> type) {
        Method method = Arrays.stream(type.getDeclaredMethods())
                .filter(value -> value.getName().equals("validateFlatResolution"))
                .findFirst().orElseThrow();
        method.setAccessible(true);
        return method;
    }
}
