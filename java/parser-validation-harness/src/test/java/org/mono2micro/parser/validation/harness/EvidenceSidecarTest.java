package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.mono2micro.parser.frontend.CapabilityClaim;
import org.mono2micro.parser.frontend.FrontendCapability;
import org.mono2micro.parser.frontend.FrontendDescriptor;
import org.mono2micro.parser.frontend.NativeEvidence;
import org.mono2micro.parser.frontend.NativeEvidenceKind;
import org.mono2micro.parser.frontend.NativeEvidenceSink;
import org.mono2micro.parser.frontend.ParseStatus;
import org.mono2micro.parser.frontend.ParsedUnit;
import org.mono2micro.parser.frontend.fixture.FixtureDefinition;
import org.mono2micro.parser.frontend.fixture.FixtureFrontendProvider;

class EvidenceSidecarTest {
    @TempDir Path temporary;

    @Test void nativeEvidenceIsContentAddressedIntegrityBoundAndScientificallySeparate() {
        var descriptor = descriptor();
        var message = EvidenceRecord.create(EvidenceKind.NATIVE_MESSAGE, "vendor message",
                List.of("type:" + "1".repeat(64)), Map.of("severity", "warning"));
        var first = EvidenceSidecar.create("analysis:" + "a".repeat(64), "execution:one", "A", descriptor,
                List.of(message), Map.of("parse", 4L), Map.of("peak", 1024L), Map.of("exit", "0"));
        var second = EvidenceSidecar.create(first.analysisId(), "execution:two", "A", descriptor,
                List.of(EvidenceRecord.create(EvidenceKind.LOG, "another log", List.of(), Map.of())),
                Map.of("parse", 5L), Map.of("peak", 2048L), Map.of("exit", "0"));

        first.validateAgainst(descriptor);
        assertThat(first.requireRecord(message.reference())).isEqualTo(message);
        assertThat(second.analysisId()).isEqualTo(first.analysisId());
        assertThat(second.integrityHash()).isNotEqualTo(first.integrityHash());

        assertThatThrownBy(() -> new EvidenceSidecar(first.sidecarVersion(), first.analysisId(),
                first.executionId(), first.candidateLabel(), first.providerId(), first.descriptorHash(),
                first.artifacts(), first.records(), first.links(), first.timingsMillis(), first.memoryBytes(),
                first.executionInformation(), first.failures(), "0".repeat(64)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("integrity");
    }

    @Test void schemaWriterReaderIsCreateOnceAndDetectsTampering() throws Exception {
        var sidecar = EvidenceSidecar.create("analysis:" + "a".repeat(64), "execution:one", "A", descriptor(),
                List.of(), Map.of("total", 7L), Map.of("peak", 4096L),
                Map.of("java", "21", "locale", "en_US"));
        Path path = temporary.resolve("sidecar.json");
        new EvidenceSidecarWriter().writeNew(path, sidecar);
        assertThat(new EvidenceSidecarReader().readValidated(path)).isEqualTo(sidecar);
        assertThatThrownBy(() -> new EvidenceSidecarWriter().writeNew(path, sidecar))
                .isInstanceOf(java.nio.file.FileAlreadyExistsException.class);

        String tampered = Files.readString(path).replace(sidecar.integrityHash(), "0".repeat(64));
        Path changed = temporary.resolve("tampered.json");
        Files.writeString(changed, tampered);
        assertThatThrownBy(() -> new EvidenceSidecarReader().readValidated(changed))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("integrity");
    }

    @Test void bidirectionalReferencesRejectMissingFactsOrEvidence() {
        String fact = "type:" + "1".repeat(64);
        var record = EvidenceRecord.create(EvidenceKind.NATIVE_HANDLE_REFERENCE, "vendor-handle-17",
                List.of(fact), Map.of("binding_key", "vendor-handle-17"));
        var valid = EvidenceSidecar.create("analysis:" + "a".repeat(64), "execution:one", "A", descriptor(),
                List.of(record), List.of(new EvidenceLink(fact, record.reference())), Map.of(), Map.of(),
                Map.of("java", "21"), List.of());
        assertThatThrownBy(() -> valid.validateReferences(Set.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("missing canonical fact");
        assertThatThrownBy(() -> EvidenceSidecar.create(valid.analysisId(), "execution:two", "A", descriptor(),
                List.of(record), List.of(), Map.of(), Map.of(), Map.of("java", "21"), List.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("forward canonical link");
    }

    @Test void descriptorMismatchAndRawNativeIdentityLeakageAreRejected() throws Exception {
        FrontendDescriptor descriptor = descriptor();
        var record = EvidenceRecord.create(EvidenceKind.NATIVE_HANDLE_REFERENCE, "binding-42", List.of(),
                Map.of("native_token", "binding-42"));
        var sidecar = EvidenceSidecar.create("analysis:" + "a".repeat(64), "execution:one", "A", descriptor,
                List.of(record), Map.of(), Map.of(), Map.of("java", "21"));
        assertThatThrownBy(() -> sidecar.validateAgainst(reboundDescriptor(descriptor, "another-loader")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("provenance");

        var canonical = new ObjectMapper().readTree("{\"analysis\":{\"analysis_id\":\"binding-42\"}}");
        assertThatThrownBy(() -> new NativeEvidenceLeakageGuard().validate(canonical, sidecar))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("scientific identity");
    }

    @Test void oneCharacterNativeHandlesDoNotCreateSubstringFalsePositives() throws Exception {
        var record = EvidenceRecord.create(EvidenceKind.NATIVE_HANDLE_REFERENCE, "D", List.of(),
                Map.of("native_token", "D"));
        var sidecar = EvidenceSidecar.create("analysis:" + "a".repeat(64), "execution:one", "A", descriptor(),
                List.of(record), Map.of(), Map.of(), Map.of("java", "21"));
        var guard = new NativeEvidenceLeakageGuard();

        var unrelatedCanonical = new ObjectMapper().readTree("{\"analysis\":{\"achieved_mode\":\"DEGRADED\"}}");
        guard.validate(unrelatedCanonical, sidecar);

        var lexicalSourceType = new ObjectMapper().readTree(
                "{\"entity\":{\"source_parameter_types\":[\"D\"]}}");
        guard.validate(lexicalSourceType, sidecar);

        var lexicalDeclaredType = new ObjectMapper().readTree(
                "{\"field\":{\"declared_type_syntax\":\"D\"}}");
        guard.validate(lexicalDeclaredType, sidecar);

        var exactLeak = new ObjectMapper().readTree("{\"analysis\":{\"analysis_id\":\"D\"}}");
        assertThatThrownBy(() -> guard.validate(exactLeak, sidecar))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("scientific identity");
    }

    @Test void exactSourceBackedReturnTypeCollisionPassesForTreeAndStreamingScans() throws Exception {
        var sidecar = nativeTokenSidecar("V");
        var canonical = returnTypeCanonical("V", "V");
        var guard = new NativeEvidenceLeakageGuard();

        guard.validate(canonical, sidecar);
        Path file = temporary.resolve("source-backed-v.json");
        new ObjectMapper().writeValue(file.toFile(), canonical);
        guard.validate(file, sidecar);
    }

    @Test void exactSourceBackedLexicalCollisionPassesOnlyWithExactSpanReplay() throws Exception {
        var sidecar = nativeTokenSidecar("V");
        var canonical = returnTypeCanonical("V", "V");
        var lexical = canonical.putArray("lexical_uses").addObject();
        lexical.put("file_id", "file:" + "1".repeat(64))
                .put("exact_source_slice", "V").put("raw_text", "V").put("requested_target", "V");
        String source = canonical.at("/source_files/0/canonical_utf8_text").asText();
        int start = source.indexOf("<K,V>") + 3;
        span(lexical.putObject("span"), "file:" + "1".repeat(64), start, start + 1);
        var guard = new NativeEvidenceLeakageGuard();

        guard.validate(canonical, sidecar);
        Path file = temporary.resolve("source-backed-lexical-v.json");
        new ObjectMapper().writeValue(file.toFile(), canonical);
        guard.validate(file, sidecar);

        lexical.withObject("span").put("start_original_byte", 0).put("start_utf8_byte", 0);
        assertThatThrownBy(() -> guard.validate(canonical, sidecar))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("source-backed return-type provenance");
    }

    @Test void descriptorsAndBindingKeysCannotClaimReturnTypeSourceProvenance() throws Exception {
        var guard = new NativeEvidenceLeakageGuard();
        for (var scenario : List.of(
                new ReturnLeak("void", "V"),
                new ReturnLeak("int", "I"),
                new ReturnLeak("String[]", "[Ljava/lang/String;"),
                new ReturnLeak("java.util.List", "Ljava/util/List;"),
                new ReturnLeak("String", "Lp/C;.f()Ljava/lang/String;"))) {
            var canonical = returnTypeCanonical(scenario.sourceSyntax(), scenario.injected());
            var sidecar = nativeTokenSidecar(scenario.injected());
            assertThatThrownBy(() -> guard.validate(canonical, sidecar))
                    .as(scenario.toString()).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("return-type provenance");
        }
    }

    @Test void legitimateVWithMissingOrIncorrectReturnSpanStillFailsClosed() throws Exception {
        var guard = new NativeEvidenceLeakageGuard();
        var sidecar = nativeTokenSidecar("V");
        var missing = returnTypeCanonical("V", "V");
        ((com.fasterxml.jackson.databind.node.ObjectNode) missing.at(
                "/extensions/0/payload/declarations/0")).remove("return_type_span");
        assertThatThrownBy(() -> guard.validate(missing, sidecar))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("return-type provenance");

        var incorrect = returnTypeCanonical("V", "V");
        ((com.fasterxml.jackson.databind.node.ObjectNode) incorrect.at(
                "/extensions/0/payload/declarations/0/return_type_span"))
                .put("start_original_byte", 0).put("start_utf8_byte", 0);
        assertThatThrownBy(() -> guard.validate(incorrect, sidecar))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("return-type provenance");
    }

    @Test void nativeHandlePrefixesInsideCanonicalIdentifiersDoNotCreateFalsePositives() throws Exception {
        var record = EvidenceRecord.create(EvidenceKind.NATIVE_HANDLE_REFERENCE, "[I", List.of(),
                Map.of("native_token", "[I"));
        var sidecar = EvidenceSidecar.create("analysis:" + "a".repeat(64), "execution:one", "A", descriptor(),
                List.of(record), Map.of(), Map.of(), Map.of("java", "21"));
        var guard = new NativeEvidenceLeakageGuard();

        var canonicalIdentifier = new ObjectMapper().readTree(
                "{\"entity\":{\"semantic_key\":\"parameters=9:[Integer]\"}}");
        guard.validate(canonicalIdentifier, sidecar);

        var delimitedLeak = new ObjectMapper().readTree(
                "{\"entity\":{\"semantic_key\":\"parameters=2:[I|next\"}}");
        assertThatThrownBy(() -> guard.validate(delimitedLeak, sidecar))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("scientific identity");
    }

    @Test void multiPatternLeakageScanPreservesTheReferenceAcceptanceBoundary() throws Exception {
        List<String> tokens = List.of("binding", "binding-42", "C:\\work\\Same.java", "λBind", "D");
        List<EvidenceRecord> records = tokens.stream().map(token -> EvidenceRecord.create(
                EvidenceKind.NATIVE_HANDLE_REFERENCE, token, List.of(), Map.of("native_token", token))).toList();
        var sidecar = EvidenceSidecar.create("analysis:" + "a".repeat(64), "execution:matcher", "A",
                descriptor(), records, Map.of(), Map.of(), Map.of("java", "21"));
        var guard = new NativeEvidenceLeakageGuard();
        List<LeakageScenario> scenarios = List.of(
                new LeakageScenario("semantic_key", "prefixbindingSuffix"),
                new LeakageScenario("semantic_key", "edge|binding-42|next"),
                new LeakageScenario("source_parameter_types", "D"),
                new LeakageScenario("analysis_id", "D"),
                new LeakageScenario("message", "read C:\\work\\Same.java now"),
                new LeakageScenario("qualified_name", "x.λBind"),
                new LeakageScenario("qualified_name", "xλBindSuffix"),
                new LeakageScenario("native_evidence_reference", "binding-42"));

        for (LeakageScenario scenario : scenarios) {
            boolean expectedLeak = tokens.stream().anyMatch(token -> oldLeak(
                    scenario.field(), scenario.value(), token));
            String json = "{\"entity\":{" + new ObjectMapper().writeValueAsString(scenario.field())
                    + ":" + new ObjectMapper().writeValueAsString(scenario.value()) + "}}";
            boolean actualLeak;
            try {
                guard.validate(new ObjectMapper().readTree(json), sidecar);
                actualLeak = false;
            } catch (IllegalArgumentException expected) {
                actualLeak = true;
            }
            assertThat(actualLeak).as(scenario.toString()).isEqualTo(expectedLeak);
        }
    }

    @Test void operationalLocationNormalizationStabilizesReferencesAndRetainsRawEvidence() throws Exception {
        String firstRoot = temporary.resolve("process-one-session").toAbsolutePath().toString();
        String secondRoot = temporary.resolve("process-two-session").toAbsolutePath().toString();
        var firstCollector = new NativeEvidenceCollector();
        var secondCollector = new NativeEvidenceCollector();
        NativeEvidenceSink firstSink = firstCollector.withOperationalLocation(
                "source-materialization-root", firstRoot);
        NativeEvidenceSink secondSink = secondCollector.withOperationalLocation(
                "source-materialization-root", secondRoot);

        String firstContent = nativeHandle(firstRoot, "Orders");
        String secondContent = nativeHandle(secondRoot, "Orders");
        String firstReference = firstSink.record(NativeEvidenceKind.NATIVE_HANDLE_REFERENCE, firstContent,
                nativeAttributes(firstRoot, "Orders"));
        String secondReference = secondSink.record(NativeEvidenceKind.NATIVE_HANDLE_REFERENCE, secondContent,
                nativeAttributes(secondRoot, "Orders"));
        String firstMessage = "compiler message from " + firstRoot + "\\units\\Orders.java";
        String secondMessage = "compiler message from " + secondRoot + "\\units\\Orders.java";
        String firstMessageReference = firstSink.record(NativeEvidenceKind.NATIVE_MESSAGE, firstMessage,
                nativeAttributes(firstRoot, "Orders"));
        String secondMessageReference = secondSink.record(NativeEvidenceKind.NATIVE_MESSAGE, secondMessage,
                nativeAttributes(secondRoot, "Orders"));

        assertThat(firstReference).isEqualTo(secondReference);
        assertThat(firstMessageReference).isEqualTo(secondMessageReference);
        var retained = firstCollector.evidenceRecords().stream()
                .filter(record -> record.reference().equals(firstReference)).findFirst().orElseThrow();
        assertThat(retained.content()).isEqualTo(firstContent).contains(firstRoot);
        assertThat(retained.attributes())
                .containsEntry(NativeEvidence.operationalLocationAttribute("source-materialization-root"),
                        firstRoot)
                .containsEntry("sourcePath", firstRoot + "\\units\\Orders.java");

        var sidecar = EvidenceSidecar.create("analysis:" + "a".repeat(64), "execution:raw-recovery", "A",
                descriptor(), firstCollector.evidenceRecords(), Map.of(), Map.of(), Map.of("java", "21"));
        Path path = temporary.resolve("raw-recovery-sidecar.json");
        new EvidenceSidecarWriter().writeNew(path, sidecar);
        var readback = new EvidenceSidecarReader().readValidated(path);
        assertThat(readback.requireRecord(firstReference).content()).isEqualTo(firstContent);
        assertThat(readback.requireRecord(firstMessageReference).content()).isEqualTo(firstMessage);
        assertThat(readback.requireRecord(firstReference).attributes())
                .containsEntry(NativeEvidence.operationalLocationAttribute("source-materialization-root"),
                        firstRoot);
    }

    @Test void differentRealEvidenceRemainsDistinctAfterOperationalLocationNormalization() {
        String firstRoot = temporary.resolve("first-distinct-session").toAbsolutePath().toString();
        String secondRoot = temporary.resolve("second-distinct-session").toAbsolutePath().toString();
        var firstCollector = new NativeEvidenceCollector();
        var secondCollector = new NativeEvidenceCollector();

        String orders = firstCollector.withOperationalLocation("source-materialization-root", firstRoot)
                .record(NativeEvidenceKind.NATIVE_HANDLE_REFERENCE, nativeHandle(firstRoot, "Orders"),
                        nativeAttributes(firstRoot, "Orders"));
        String products = secondCollector.withOperationalLocation("source-materialization-root", secondRoot)
                .record(NativeEvidenceKind.NATIVE_HANDLE_REFERENCE, nativeHandle(secondRoot, "Product"),
                        nativeAttributes(secondRoot, "Product"));

        assertThat(orders).isNotEqualTo(products);
    }

    @Test void rawOperationalLocationsStillCannotEnterScientificIdentity() throws Exception {
        String rawRoot = temporary.resolve("identity-leak-session").toAbsolutePath().toString();
        var collector = new NativeEvidenceCollector();
        collector.withOperationalLocation("source-materialization-root", rawRoot)
                .record(NativeEvidenceKind.NATIVE_HANDLE_REFERENCE, nativeHandle(rawRoot, "Orders"),
                        nativeAttributes(rawRoot, "Orders"));
        var sidecar = EvidenceSidecar.create("analysis:" + "a".repeat(64), "execution:path-leak", "A",
                descriptor(), collector.evidenceRecords(), Map.of(), Map.of(), Map.of("java", "21"));
        var canonical = new ObjectMapper().readTree(
                "{\"analysis\":{\"analysis_id\":" + new ObjectMapper().writeValueAsString(rawRoot) + "}}");

        assertThatThrownBy(() -> new NativeEvidenceLeakageGuard().validate(canonical, sidecar))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("scientific identity");
    }

    @Test void legacyVersionOneAndVersionTwoRecordsRemainReadable() throws Exception {
        var versionOne = EvidenceRecord.create(EvidenceKind.LOG, "legacy v1", List.of(),
                Map.of("semantic", "one"));
        Map<String, String> versionTwoAttributes = NativeEvidence.withOperationalLocation(
                Map.of("semantic", "two"), "legacy-root", "C:/legacy/raw-root");
        var versionTwo = EvidenceRecord.create(EvidenceKind.ENVIRONMENT_CONTEXT,
                "root=C:/legacy/raw-root", List.of(), versionTwoAttributes);
        EvidenceSidecar legacy = EvidenceSidecar.create("analysis:" + "b".repeat(64),
                "execution:legacy-read", "A", descriptor(), List.of(versionOne, versionTwo),
                Map.of(), Map.of(), Map.of("java", "21"));
        Path path = temporary.resolve("legacy-sidecar.json");

        new EvidenceSidecarWriter().writeNew(path, legacy);
        String serialized = Files.readString(path);
        assertThat(serialized).doesNotContain("raw_evidence_version", "execution_observations");
        EvidenceSidecar readback = new EvidenceSidecarReader().readValidated(path);
        assertThat(readback.requireRecord(versionOne.reference())).isEqualTo(versionOne);
        assertThat(readback.requireRecord(versionTwo.reference())).isEqualTo(versionTwo);
    }

    private String nativeHandle(String root, String symbol) {
        return "native-handle[" + root + "\\units\\" + symbol + ".java]::" + symbol;
    }

    private EvidenceSidecar nativeTokenSidecar(String token) {
        var record = EvidenceRecord.create(EvidenceKind.NATIVE_HANDLE_REFERENCE, token, List.of(),
                Map.of("native_token", token));
        return EvidenceSidecar.create("analysis:" + "c".repeat(64), "execution:return-type", "A",
                descriptor(), List.of(record), Map.of(), Map.of(), Map.of("java", "21"));
    }

    private com.fasterxml.jackson.databind.node.ObjectNode returnTypeCanonical(
            String sourceSyntax, String canonicalSyntax) {
        String fileId = "file:" + "1".repeat(64);
        String executableId = "exec:" + "2".repeat(64);
        String ownerId = "type:" + "3".repeat(64);
        String source = "package p; class ForwardingMap<K,V> { public " + sourceSyntax
                + " remove(Object key) { return null; } }";
        byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
        int returnStart = source.indexOf("public ") + "public ".length();
        int returnEnd = returnStart + sourceSyntax.getBytes(StandardCharsets.UTF_8).length;
        int nameStart = source.indexOf("remove", returnEnd);
        int nameEnd = nameStart + "remove".length();
        int declarationStart = source.indexOf("public ");
        int declarationEnd = source.lastIndexOf('}') ;

        var root = new ObjectMapper().createObjectNode();
        var sourceFile = root.putArray("source_files").addObject();
        sourceFile.put("id", fileId).put("encoding", "UTF-8")
                .put("original_content_base64", Base64.getEncoder().encodeToString(bytes))
                .put("canonical_utf8_text", source);
        var executable = root.putArray("executables").addObject();
        executable.put("entity_id", executableId).put("owner_type_id", ownerId)
                .put("executable_kind", "METHOD").put("implicit", false);
        span(executable.putObject("declaration_span"), fileId, declarationStart, declarationEnd);
        var declaration = root.putArray("extensions").addObject().putObject("payload")
                .putArray("declarations").addObject();
        declaration.put("kind", "EXECUTABLE_DETAIL").put("base_entity_id", executableId)
                .put("owner_id", ownerId).put("implicit", false)
                .put("return_type_syntax", canonicalSyntax);
        span(declaration.putObject("declaration_span"), fileId, declarationStart, declarationEnd);
        span(declaration.putObject("name_span"), fileId, nameStart, nameEnd);
        span(declaration.putObject("return_type_span"), fileId, returnStart, returnEnd);
        return root;
    }

    private void span(com.fasterxml.jackson.databind.node.ObjectNode span, String fileId,
                      int start, int end) {
        span.put("file_id", fileId).put("start_utf8_byte", start).put("end_utf8_byte", end)
                .put("start_original_byte", start).put("end_original_byte", end)
                .putObject("start_position").put("line", 1).put("column", start);
        span.putObject("end_position").put("line", 1).put("column", end);
    }

    private boolean oldLeak(String fieldName, String canonicalValue, String nativeToken) {
        if (fieldName.equals("native_evidence_reference")) return false;
        int index = canonicalValue.indexOf(nativeToken);
        while (index >= 0) {
            if (canonicalValue.equals(nativeToken)) {
                return !(fieldName.equals("source_parameter_types")
                        && nativeToken.codePointCount(0, nativeToken.length()) == 1
                        && Character.isJavaIdentifierStart(nativeToken.codePointAt(0)));
            }
            if (nativeToken.codePointCount(0, nativeToken.length()) > 1) {
                int end = index + nativeToken.length();
                boolean prefix = Character.isJavaIdentifierPart(nativeToken.charAt(0)) && index > 0
                        && Character.isJavaIdentifierPart(canonicalValue.charAt(index - 1));
                boolean suffix = Character.isJavaIdentifierPart(nativeToken.charAt(nativeToken.length() - 1))
                        && end < canonicalValue.length()
                        && Character.isJavaIdentifierPart(canonicalValue.charAt(end));
                if (!prefix && !suffix) return true;
            }
            index = canonicalValue.indexOf(nativeToken, index + 1);
        }
        return false;
    }

    private record LeakageScenario(String field, String value) { }

    private record ReturnLeak(String sourceSyntax, String injected) { }

    private Map<String, String> nativeAttributes(String root, String symbol) {
        return Map.of("artifactIdentity", "artifact:sha256:controlled",
                "providerIdentity", "provider:controlled",
                "sourceFileId", "file:" + "1".repeat(64),
                "sourcePath", root + "\\units\\" + symbol + ".java");
    }

    private org.mono2micro.parser.frontend.FrontendDescriptor descriptor() {
        var unit = new ParsedUnit("file:test", ParseStatus.PARSED_FULL, List.of(), List.of(), List.of(),
                Map.of("declaration", 0L, "invocation", 0L, "annotation", 0L, "comment", 0L));
        return new FixtureFrontendProvider(new FixtureDefinition(unit, Map.of())).descriptor();
    }

    private FrontendDescriptor reboundDescriptor(FrontendDescriptor source, String loaderId) {
        String binding = FrontendDescriptor.configurationBinding(source.providerId(), source.frontendVersion(),
                loaderId, source.supportedJavaVersions(), source.artifacts(), source.semanticOptions(),
                source.operationalOptions());
        var claims = new java.util.EnumMap<FrontendCapability, CapabilityClaim>(FrontendCapability.class);
        source.capabilityClaims().forEach((capability, claim) -> claims.put(capability,
                new CapabilityClaim(capability, claim.status(), claim.reason(), claim.evidenceReference(), binding)));
        return new FrontendDescriptor(source.providerId(), source.frontendVersion(), loaderId,
                source.supportedJavaVersions(), source.artifacts(), source.semanticOptions(),
                source.operationalOptions(), claims);
    }
}
