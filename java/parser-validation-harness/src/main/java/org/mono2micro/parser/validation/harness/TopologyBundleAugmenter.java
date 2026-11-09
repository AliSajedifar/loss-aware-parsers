package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.mono2micro.parser.coverage.CandidateKey;
import org.mono2micro.parser.coverage.CoverageDimension;
import org.mono2micro.parser.coverage.CoverageEvent;
import org.mono2micro.parser.coverage.CoverageSummary;
import org.mono2micro.parser.coverage.TerminalState;
import org.mono2micro.parser.diagnostics.DiagnosticCode;
import org.mono2micro.parser.diagnostics.DiagnosticDisposition;
import org.mono2micro.parser.diagnostics.DiagnosticFactory;
import org.mono2micro.parser.diagnostics.DiagnosticRecord;
import org.mono2micro.parser.diagnostics.DiagnosticSeverity;
import org.mono2micro.parser.diagnostics.DiagnosticStage;
import org.mono2micro.parser.identity.IdentityKeyBuilders;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.project.ResolutionEnvironment;
import org.mono2micro.parser.representation.BuildUnitRecord;
import org.mono2micro.parser.representation.RepresentationBundle;
import org.mono2micro.parser.representation.ScopeDecisionRecord;
import org.mono2micro.parser.representation.SourceFileRecord;
import org.mono2micro.parser.representation.SourceParseStatus;
import org.mono2micro.parser.representation.SourceRootRecord;
import org.mono2micro.parser.scope.ScopeManifest;
import org.mono2micro.parser.scope.SourceOrigin;
import org.mono2micro.parser.scope.SourceRole;

/** Adds represented-but-not-parsed excluded and unresolved topology regions to a run bundle. */
final class TopologyBundleAugmenter {
    RepresentationBundle augment(RepresentationBundle input, LoadedFixtureTopology topology,
                                 ScopeManifest scopeManifest, SourceRole role, SourceOrigin origin,
                                 List<String> removedRoots) {
        List<BuildUnitRecord> buildUnits = new ArrayList<>(input.buildUnits());
        List<SourceRootRecord> roots = new ArrayList<>(input.sourceRoots());
        List<ScopeDecisionRecord> decisions = new ArrayList<>(input.scopeDecisions());
        List<SourceFileRecord> files = new ArrayList<>(input.sourceFiles());
        List<DiagnosticRecord> diagnostics = new ArrayList<>(input.diagnostics());
        List<CoverageEvent> addedEvents = new ArrayList<>();
        IdentityService identities = new IdentityService();
        String snapshotId = input.repositorySnapshots().getFirst().id();
        JsonNode technical = topology.manifest().path("technical_environment");
        String jdk = required(technical, "jdk_descriptor");
        Map<String, String> existingUnits = new HashMap<>();
        buildUnits.forEach(value -> existingUnits.put(value.modulePath(), value.id()));
        List<String> incompleteUnitIds = new ArrayList<>();

        for (LoadedFixtureBuildUnit unit : topology.buildUnits()) {
            var unitKey = IdentityKeyBuilders.buildUnit(snapshotId, unit.buildSystem().name(), unit.path());
            String unitId = identities.idFor(unitKey).value();
            ResolutionEnvironment environment = new ResolutionEnvironment(jdk, List.of(), List.of(), Map.of(),
                    unit.completeness());
            boolean missingUnit = unit.participation() == BuildUnitParticipation.MISSING;
            boolean excludedUnit = unit.participation() == BuildUnitParticipation.EXCLUDED;
            if (unit.completeness() != org.mono2micro.parser.project.Completeness.COMPLETE
                    || unit.sourceRoots().stream().anyMatch(removedRoots::contains))
                incompleteUnitIds.add(unitId);
            String unitDiagnosticId = null;
            if (missingUnit) {
                DiagnosticRecord diagnostic = DiagnosticFactory.create(DiagnosticCode.BUILD_MODEL_INCOMPLETE,
                        DiagnosticSeverity.ERROR, DiagnosticStage.BUILD_MODEL, null,
                        Map.of("completeness_status", unit.completeness().name(), "build_unit_id", unitId),
                        List.of(), DiagnosticDisposition.MODE_DOWNGRADED);
                diagnostics.add(diagnostic);
                unitDiagnosticId = diagnostic.diagnosticId();
            } else if (excludedUnit) {
                String firstRoot = unit.sourceRoots().getFirst();
                var firstRootKey = IdentityKeyBuilders.sourceRoot(unitId, firstRoot, role.name(), origin.name());
                String firstRootId = identities.idFor(firstRootKey).value();
                DiagnosticRecord diagnostic = DiagnosticFactory.create(DiagnosticCode.SCOPE_EXCLUSION_APPLIED,
                        DiagnosticSeverity.INFO, DiagnosticStage.SCOPE, null,
                        Map.of("build_unit_id", unitId, "inclusion_state", "EXCLUDED"), List.of(firstRootId),
                        DiagnosticDisposition.CONTINUED);
                diagnostics.add(diagnostic);
                unitDiagnosticId = diagnostic.diagnosticId();
            }
            if (!existingUnits.containsKey(unit.path())) {
                buildUnits.add(new BuildUnitRecord(unitId, unitKey.canonicalString(), snapshotId,
                        unit.buildSystem().name(), unit.path(), topology.manifest().path("language_level").asInt(),
                        Map.of(), List.of(), List.of(), unit.dependencyEdges(), environment.hash(),
                        unit.completeness().name(), unitDiagnosticId == null ? List.of() : List.of(unitDiagnosticId),
                        List.of("JPR-BUILD-001", "JPR-BUILD-002", "JPR-BUILD-003")));
            }
            for (String rootPath : unit.sourceRoots()) {
                boolean removed = removedRoots.contains(rootPath);
                if (!removed && !excludedUnit && !missingUnit) continue;
                String state = removed || missingUnit ? "UNRESOLVED" : "EXCLUDED";
                var rootKey = IdentityKeyBuilders.sourceRoot(unitId, rootPath, role.name(), origin.name());
                String rootId = identities.idFor(rootKey).value();
                roots.add(new SourceRootRecord(rootId, rootKey.canonicalString(), unitId, rootPath,
                        role.name(), origin.name(), state,
                        List.of("JPR-SCOPE-001", "JPR-SCOPE-002", "JPR-BUILD-002")));
                var rootDecisionKey = IdentityKeyBuilders.scopeDecision(rootId, scopeManifest.checksum(), state);
                String rootDecisionId = identities.idFor(rootDecisionKey).value();
                decisions.add(new ScopeDecisionRecord(rootDecisionId, rootDecisionKey.canonicalString(), rootId,
                        "SOURCE_ROOT", rootPath, state, role.name(), origin.name(), "APPLICATION",
                        removed ? "ROOT_UNRESOLVED" : "SCOPE_EXCLUDED_BUILD_UNIT",
                        List.of("scope-manifest:" + scopeManifest.checksum()),
                        List.of("JPR-SCOPE-001", "JPR-SCOPE-002")));

                String buildDiagnosticId = unitDiagnosticId;
                if (buildDiagnosticId == null) buildDiagnosticId = input.diagnostics().stream()
                            .filter(value -> value.code() == DiagnosticCode.BUILD_MODEL_INCOMPLETE
                                    && unitId.equals(value.parameters().get("build_unit_id")))
                            .map(DiagnosticRecord::diagnosticId).findFirst()
                            .orElseThrow(() -> new IllegalStateException("Unresolved root lacks build-model diagnostic"));
                for (LoadedFixtureFile file : unit.files()) {
                    if (!rootPath.equals(file.sourceRootPath())) continue;
                    var fileKey = IdentityKeyBuilders.sourceFile(rootId, file.relativePath());
                    String fileId = identities.idFor(fileKey).value();
                    if (!fileId.equals(file.source().fileId()))
                        throw new IllegalArgumentException("Unresolved source identity mismatch");
                    files.add(new SourceFileRecord(fileId, fileKey.canonicalString(), rootId, file.relativePath(),
                            file.source().contentHash(), file.source().originalBytes().length,
                            file.source().originalCharset().name(),
                            Base64.getEncoder().encodeToString(file.source().originalBytes()),
                            file.source().canonicalUtf8Bytes().length, file.source().text(), role.name(), origin.name(),
                            componentRole(rootPath), state, SourceParseStatus.NOT_ATTEMPTED,
                            List.of(buildDiagnosticId),
                            List.of("JPR-ID-001", "JPR-LEX-001", "JPR-SCOPE-002")));
                    var decisionKey = IdentityKeyBuilders.scopeDecision(fileId, scopeManifest.checksum(), state);
                    String scopeReason = excludedUnit ? "SCOPE_EXCLUDED_BUILD_UNIT"
                            : missingUnit ? "BUILD_UNIT_UNAVAILABLE" : "ROOT_UNRESOLVED";
                    decisions.add(new ScopeDecisionRecord(identities.idFor(decisionKey).value(),
                            decisionKey.canonicalString(), fileId, "SOURCE_FILE", file.relativePath(),
                            state, role.name(), origin.name(), "APPLICATION", scopeReason,
                            List.of("scope-manifest:" + scopeManifest.checksum()),
                            List.of("JPR-SCOPE-001", "JPR-SCOPE-002")));
                    TerminalState terminal = excludedUnit ? TerminalState.EXCLUDED : TerminalState.CLASSIFIED_FAILURE;
                    String cause = excludedUnit ? "POLICY_EXCLUSION"
                            : missingUnit ? "BUILD_UNIT_UNAVAILABLE" : "ROOT_UNRESOLVED";
                    addedEvents.add(new CoverageEvent(new CandidateKey(CoverageDimension.SCOPE, "scope.file", fileId),
                            terminal, cause, List.of(buildDiagnosticId)));
                }
            }
        }
        Map<String, String> rootPaths = roots.stream().collect(java.util.stream.Collectors.toMap(
                SourceRootRecord::id, SourceRootRecord::path));
        files = files.stream().map(file -> new SourceFileRecord(file.id(), file.semanticKey(), file.sourceRootId(),
                file.path(), file.originalHash(), file.originalByteLength(), file.encoding(),
                file.originalContentBase64(), file.canonicalUtf8Length(), file.canonicalUtf8Text(),
                file.sourceSetRole(), file.origin(), componentRole(rootPaths.get(file.sourceRootId())),
                file.inclusionState(), file.parseStatus(), file.diagnosticIds(), file.requirementRefs())).toList();
        // Topology augmentation is the boundary that assigns the authoritative component role.
        // Re-project every file decision from the finalized SourceFile metadata so the governed
        // decision and its declared collection remain an exact join.
        Map<String, SourceFileRecord> filesById = files.stream().collect(
                java.util.stream.Collectors.toMap(SourceFileRecord::id, value -> value));
        decisions = decisions.stream().map(decision -> {
            if (!"SOURCE_FILE".equals(decision.subjectKind())) return decision;
            SourceFileRecord file = filesById.get(decision.subjectId());
            if (file == null) return decision;
            return new ScopeDecisionRecord(decision.id(), decision.semanticKey(), decision.subjectId(),
                    decision.subjectKind(), file.path(), file.inclusionState(), file.sourceSetRole(),
                    file.origin(), file.componentRole(), decision.reason(), decision.evidenceRefs(),
                    decision.requirementRefs());
        }).toList();
        List<ScopeDecisionRecord> rootDecisionRecords = roots.stream().map(rootRecord -> {
            var rootDecisionKey = IdentityKeyBuilders.scopeDecision(rootRecord.id(), scopeManifest.checksum(),
                    rootRecord.inclusionState());
            String rootDecisionId = identities.idFor(rootDecisionKey).value();
            String evidenceVariant = "NOT_ATTEMPTED".equals(
                    topology.variant().path("resolution_profile").asText())
                    ? topology.manifest().path("default_variant").asText(topology.variantId())
                    : topology.variantId();
            return new ScopeDecisionRecord(rootDecisionId, rootDecisionKey.canonicalString(), rootRecord.id(),
                    "SOURCE_ROOT", rootRecord.path(), rootRecord.inclusionState(), rootRecord.sourceSetRole(),
                    rootRecord.origin(), componentRole(rootRecord.path()), FixtureProvenance.SCOPE_REASON,
                    List.of("fixture:" + topology.fixtureId() + ":variant:" + evidenceVariant),
                    List.of("JPR-SCOPE-001", "JPR-SCOPE-002"));
        }).toList();
        Map<String, ScopeDecisionRecord> decisionById = new TreeMap<>();
        decisions.forEach(value -> decisionById.put(value.id(), value));
        rootDecisionRecords.forEach(value -> decisionById.put(value.id(), value));
        decisions = new ArrayList<>(decisionById.values());
        if (!incompleteUnitIds.isEmpty()) {
            List<String> relatedUnits = incompleteUnitIds.stream().distinct().sorted().toList();
            diagnostics = diagnostics.stream().map(diagnostic -> diagnostic.code() == DiagnosticCode.MODE_DOWNGRADED
                    ? DiagnosticFactory.create(diagnostic.code(), diagnostic.severity(), diagnostic.stage(),
                    diagnostic.location(), diagnostic.parameters(), relatedUnits, diagnostic.disposition())
                    : diagnostic).toList();
        }
        boolean finalProfile = input.analysis().activeProfiles().contains(
                org.mono2micro.parser.representation.JavaStaticSemanticsExtension.PROFILE_ID);
        CoverageSummary coverage = new ReferenceCoverageNormalizer().normalize(
                addCoverage(input.coverage(), addedEvents), finalProfile);
        return new RepresentationBundle(input.analysis(), input.repositorySnapshots(), buildUnits, roots, decisions,
                files, input.entities(), input.javaTypes(), input.executables(), input.fields(),
                input.annotationFacts(), input.lexicalFacts(), input.commentFacts(), input.invocationSites(),
                input.relations(), diagnostics, coverage, input.extensions());
    }

    private String componentRole(String rootPath) {
        String normalized = rootPath.replace('\\', '/');
        return normalized.startsWith("project/") || normalized.contains("/app/")
                ? "APPLICATION" : "SHARED_LIBRARY";
    }

    private CoverageSummary addCoverage(CoverageSummary input, List<CoverageEvent> added) {
        if (added.isEmpty()) return input;
        List<CoverageEvent> events = new ArrayList<>(input.events());
        events.addAll(added);
        Map<String, String> definitions = new TreeMap<>(input.denominatorDefinitions());
        long oldFiles = Long.parseLong(definitions.get("scope.file").substring("count=".length()));
        definitions.put("scope.file", "count=" + (oldFiles + added.size()));
        long count = events.size();
        return new CoverageSummary(input.contractVersion(), count, count, CoverageSummary.terminalBucketsFor(events),
                input.unobservableDenominators(), true, events, definitions, input.conservationChecks(), 0,
                input.invariantStatus(), input.requirementRefs());
    }

    private String required(JsonNode node, String field) {
        String value = node.path(field).asText();
        if (value.isBlank()) throw new IllegalArgumentException(field + " is required");
        return value;
    }
}
