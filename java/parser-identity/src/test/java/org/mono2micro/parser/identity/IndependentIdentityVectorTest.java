package org.mono2micro.parser.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/** Fixed vectors were calculated by an independent length-prefix/SHA-256 implementation. */
class IndependentIdentityVectorTest {
    private final IdentityService identities = new IdentityService();

    @Test void repositoryBuildRootAndFileVectorsAreLiteralAndStable() {
        var snapshot = IdentityKeyBuilders.snapshot("fixture://identity-vectors", "abc123",
                "sub-hash", "manifest-hash");
        String snapshotId = id(snapshot);
        var libUnit = IdentityKeyBuilders.buildUnit(snapshotId, "MAVEN", "lib");
        var altUnit = IdentityKeyBuilders.buildUnit(snapshotId, "MAVEN", "altlib");
        String libUnitId = id(libUnit);
        String altUnitId = id(altUnit);
        var libRoot = IdentityKeyBuilders.sourceRoot(libUnitId, "lib/src/main/java", "PRODUCTION", "MANIFEST");
        var altRoot = IdentityKeyBuilders.sourceRoot(altUnitId, "altlib/src/main/java", "PRODUCTION", "MANIFEST");
        var libFile = IdentityKeyBuilders.sourceFile(id(libRoot), "lib/src/main/java/dup/Shared.java");
        var altFile = IdentityKeyBuilders.sourceFile(id(altRoot), "altlib/src/main/java/dup/Shared.java");

        assertThat(snapshotId).isEqualTo("snapshot:d32d4d6b84424db6ef479710928f6dd5d6616922b3e502429b8e40fdf317619f");
        assertThat(libUnitId).isEqualTo("unit:66599cd20a082bafa2b8dca0d60abbe23a249aaff0bcf4074705fd95f7497ddb");
        assertThat(altUnitId).isEqualTo("unit:158dd6b6e58aecb727e824495a9f329fdeef004e7bd384a0427ae599acc6d511");
        assertThat(id(libRoot)).isEqualTo("root:eee9de9f51e225f9d40b1b1786ee500387ee0c04ee854346f583d172c340362c");
        assertThat(id(altRoot)).isEqualTo("root:03ce6b6b8af4bf3b7470de8d7ee857951dd4b8bd92af0994e046877d57ca72ab");
        assertThat(id(libFile)).isEqualTo("file:e3c5c9b7ca564b32118745c20ad4a9091e8e0ccee84e78a6831764a88fda5022");
        assertThat(id(altFile)).isEqualTo("file:09108f229d5b7755b2e73a4f66669c2cea581aad44c1c030e968048f0030cb17");
    }

    @Test void duplicateFqnOverloadsImplicitMemberLocalAndAnonymousVectorsAreLiteralAndStable() {
        var snapshot = IdentityKeyBuilders.snapshot("fixture://identity-vectors", "abc123",
                "sub-hash", "manifest-hash");
        String snapshotId = id(snapshot);
        String libUnitId = id(IdentityKeyBuilders.buildUnit(snapshotId, "MAVEN", "lib"));
        String altUnitId = id(IdentityKeyBuilders.buildUnit(snapshotId, "MAVEN", "altlib"));
        var libRoot = IdentityKeyBuilders.sourceRoot(libUnitId, "lib/src/main/java", "PRODUCTION", "MANIFEST");
        var altRoot = IdentityKeyBuilders.sourceRoot(altUnitId, "altlib/src/main/java", "PRODUCTION", "MANIFEST");
        var libFile = IdentityKeyBuilders.sourceFile(id(libRoot), "lib/src/main/java/dup/Shared.java");
        var altFile = IdentityKeyBuilders.sourceFile(id(altRoot), "altlib/src/main/java/dup/Shared.java");
        var libType = IdentityKeyBuilders.type(libFile.canonicalString(), "dup", "", "CLASS", "Shared");
        var altType = IdentityKeyBuilders.type(altFile.canonicalString(), "dup", "", "CLASS", "Shared");
        var member = IdentityKeyBuilders.type(libFile.canonicalString(), "dup", libType.canonicalString(),
                "CLASS", "Member");
        var intOverload = IdentityKeyBuilders.executable(libType.canonicalString(), "m", List.of("int"), 0, false);
        var stringOverload = IdentityKeyBuilders.executable(libType.canonicalString(), "m",
                List.of("java.lang.String"), 0, false);
        var implicitConstructor = IdentityKeyBuilders.executable(libType.canonicalString(), "<init>", List.of(), 0, false);
        var local = IdentityKeyBuilders.localType(intOverload.canonicalString(), "LOCAL", 100, 0, "Local");
        var anonymous = IdentityKeyBuilders.localType(intOverload.canonicalString(), "ANONYMOUS", 120, 1, null);

        assertThat(id(libType)).isEqualTo("type:2fe6dccdde2e0abe4ee235d48108efecd2267f13d33fab8239bb8ce9a9d31809");
        assertThat(id(altType)).isEqualTo("type:41a4981b45e16e4b51e9807ce6a84da09a6732023a3c7aa6a487451c90a5b72a");
        assertThat(id(member)).isEqualTo("type:637dda7d1e5e1a6226bc0a62671cf82fae3ab294f3f190e161c0541664827513");
        assertThat(id(intOverload)).isEqualTo("exec:429ebfca070c893fca5c3232efaf6442ab1deb9ffdaf036294509ba0d820f536");
        assertThat(id(stringOverload)).isEqualTo("exec:1289c2276f340c1a7ef6e655b1add43a29f0eac18e0318cecf76a084bb6b25de");
        assertThat(id(implicitConstructor)).isEqualTo("exec:0c834968b6a8d6818cb5edad2faa2e0e35be7b152030aad0e99a300e50a8991f");
        assertThat(id(local)).isEqualTo("type:db71f68b174416e33e7a22dbc2febce96814fdc41d626e35e3c163b4b7b50792");
        assertThat(id(anonymous)).isEqualTo("type:a8b08a1e3baaf4d630c4fdfa6363fe2d9b7292ea28c43d11798b2ff1ba9cf0c4");
        assertThat(id(libType)).isNotEqualTo(id(altType));
    }

    /**
     * Enumeration independence means the order in which a frontend hands keys to the identity service
     * cannot change any allocated identity. Sorting two permutations of one list and comparing them is
     * vacuously true, so this registers the same keys into two services in opposite orders instead.
     */
    @Test void allocatedIdentitiesDoNotDependOnKeyRegistrationOrder() {
        var snapshot = IdentityKeyBuilders.snapshot("fixture://identity-vectors", "abc123",
                "sub-hash", "manifest-hash");
        String snapshotId = new IdentityService().register(snapshot, "snapshot").value();
        String unitId = new IdentityService().register(
                IdentityKeyBuilders.buildUnit(snapshotId, "MAVEN", "lib"), "unit").value();
        var root = IdentityKeyBuilders.sourceRoot(unitId, "lib/src/main/java", "PRODUCTION", "MANIFEST");
        var file = IdentityKeyBuilders.sourceFile(root.canonicalString(), "lib/src/main/java/dup/Shared.java");
        var type = IdentityKeyBuilders.type(file.canonicalString(), "dup", "", "CLASS", "Shared");
        var member = IdentityKeyBuilders.type(file.canonicalString(), "dup", type.canonicalString(),
                "CLASS", "Member");
        var intOverload = IdentityKeyBuilders.executable(type.canonicalString(), "m", List.of("int"), 0, false);
        var stringOverload = IdentityKeyBuilders.executable(type.canonicalString(), "m",
                List.of("java.lang.String"), 0, false);
        var local = IdentityKeyBuilders.localType(intOverload.canonicalString(), "LOCAL", 100, 0, "Local");
        var anonymous = IdentityKeyBuilders.localType(intOverload.canonicalString(), "ANONYMOUS", 120, 1, null);
        List<SemanticKey> forward = List.of(type, member, intOverload, stringOverload, local, anonymous);
        List<SemanticKey> reverse = forward.reversed();

        IdentityService first = new IdentityService();
        IdentityService second = new IdentityService();
        Map<String, String> forwardIds = new TreeMap<>();
        Map<String, String> reverseIds = new TreeMap<>();
        for (SemanticKey key : forward) forwardIds.put(key.canonicalString(),
                first.register(key, key.canonicalString()).value());
        for (SemanticKey key : reverse) reverseIds.put(key.canonicalString(),
                second.register(key, key.canonicalString()).value());

        assertThat(reverseIds).isEqualTo(forwardIds);
        assertThat(forwardIds.values()).doesNotHaveDuplicates().hasSize(6);
        assertThat(forwardIds.get(local.canonicalString()))
                .isNotEqualTo(forwardIds.get(anonymous.canonicalString()));
        assertThat(forwardIds.get(intOverload.canonicalString()))
                .isNotEqualTo(forwardIds.get(stringOverload.canonicalString()));
    }

    @Test void lexicalAndEnvironmentIndependentExternalVectorsAreLiteral() {
        SemanticKey lexical = IdentityKeyBuilders.lexicalFact("file-key", "target-key", "LOCAL", 10, 14);
        assertThat(lexical.canonicalString()).isEqualTo(
                "m2m-id-v1|kind=7:lexical|endUtf8=2:14|file=8:file-key|ordinal=1:0|role=5:LOCAL|startUtf8=2:10|target=10:target-key");
        assertThat(id(lexical)).isEqualTo(
                "lexical:ad8d29f4622d24c88e771a470985c21373bc02e77e36a9c93f4f3b760f214f45");

        SemanticKey first = IdentityKeyBuilders.externalSymbol("environment-A", "JDK",
                "java.lang.Object", "<init>()");
        SemanticKey second = IdentityKeyBuilders.externalSymbol("environment-B", "JDK",
                "java.lang.Object", "<init>()");
        assertThat(second).isEqualTo(first);
        assertThat(first.canonicalString()).doesNotContain("environment-A", "environment-B", "environment=");
        assertThat(id(first)).isEqualTo(id(second));
    }

    private String id(SemanticKey key) {
        return identities.idFor(key).value();
    }
}
