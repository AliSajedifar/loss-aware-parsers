package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ArrayList;
import org.mono2micro.parser.contract.Hashing;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mono2micro.parser.intake.SemanticModuleVisibilityV1;

class NeutralPackageVisibilityTest {
    @Test void exactNeutralInventoryIsRequiredAndMissingWrongOrStaleMembersAreRejected(@TempDir Path output)
            throws Exception {
        Path canonical = output.resolve("canonical-bundle.json");
        Files.copy(Path.of("../fixtures/D04-profile-complete-neutral/generated/canonical-bundle-local-descriptors-v2.json"), canonical);
        ObjectNode bundle = (ObjectNode) new ObjectMapper().readTree(canonical.toFile());
        Path member = output.resolve(SemanticModuleVisibilityV1.FILE_NAME);
        assertThatThrownBy(() -> SemanticModuleVisibilityV1.read(member)).hasMessageContaining("absent or linked");
        writeNeutralModuleVisibility(output, bundle);
        var visibility = SemanticModuleVisibilityV1.read(member);
        assertThat(visibility.baseAnalysisId()).isEqualTo(bundle.at("/analysis/analysis_id").asText());
        byte[] pristine = Files.readAllBytes(member);
        assertThatThrownBy(() -> writeNeutralModuleVisibility(output, bundle))
                .isInstanceOf(java.nio.file.FileAlreadyExistsException.class);
        assertThat(Files.readAllBytes(member)).containsExactly(pristine);
        ObjectNode changed = bundle.deepCopy();
        ((com.fasterxml.jackson.databind.node.ArrayNode) changed.at("/build_units/0/ordered_classpath"))
                .add("unexpected-classpath");
        assertThatThrownBy(() -> writeNeutralModuleVisibility(output, changed))
                .hasMessageContaining("empty dependency/classpath model");
        Files.writeString(member, "{}");
        assertThatThrownBy(() -> SemanticModuleVisibilityV1.read(member)).isInstanceOf(Exception.class);
    }
    static void writeNeutralModuleVisibility(Path packageRoot, ObjectNode canonical) throws Exception {
        var units = canonical.path("build_units");
        if (units.size() != 1) throw new IllegalArgumentException("Neutral package requires exactly one declared module");
        var unit = units.get(0);
        if (!"MANUAL".equals(unit.path("build_system").asText())
                || !unit.path("dependencies").isEmpty()
                || !unit.path("ordered_classpath").isEmpty()
                || !unit.path("ordered_module_path").isEmpty())
            throw new IllegalArgumentException("Neutral package must declare an empty dependency/classpath model");
        String unitId = unit.path("id").asText();
        List<org.mono2micro.parser.intake.SemanticModuleVisibilityV1.Root> roots = new ArrayList<>();
        canonical.path("source_roots").forEach(root -> {
            if (!unitId.equals(root.path("build_unit_id").asText()))
                throw new IllegalArgumentException("Neutral root is owned by another module");
            roots.add(new org.mono2micro.parser.intake.SemanticModuleVisibilityV1.Root(
                    root.path("id").asText(), root.path("path").asText(),
                    root.path("source_set_role").asText(), root.path("origin").asText()));
        });
        var rootIds = roots.stream().map(org.mono2micro.parser.intake.SemanticModuleVisibilityV1.Root::rootId)
                .collect(java.util.stream.Collectors.toSet());
        List<String> sources = new ArrayList<>();
        canonical.path("source_files").forEach(file -> {
            if (!rootIds.contains(file.path("source_root_id").asText()))
                throw new IllegalArgumentException("Neutral source has no declared module root");
            if (!"NOT_ATTEMPTED".equals(file.path("parse_status").asText())) sources.add(file.path("id").asText());
        });
        org.mono2micro.parser.intake.SemanticModuleVisibilityV1.writeNew(
                packageRoot.resolve(org.mono2micro.parser.intake.SemanticModuleVisibilityV1.FILE_NAME),
                org.mono2micro.parser.intake.SemanticModuleVisibilityV1.neutralFixture(
                        FinalCampaignAuthorityPlan.PROFILE_ID, canonical.at("/analysis/analysis_id").asText(),
                        canonical.path("repository_snapshots").get(0).path("id").asText(), unitId,
                        unit.path("module_path").asText(), unit.path("compiler_level").asInt(), roots, sources,
                        Hashing.sha256HexOfFile(packageRoot.resolve("canonical-bundle.json"))));
    }
}
