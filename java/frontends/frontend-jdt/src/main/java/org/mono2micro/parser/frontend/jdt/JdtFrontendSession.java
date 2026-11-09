package org.mono2micro.parser.frontend.jdt;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTParser;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.mono2micro.parser.contract.AnalysisIds;
import org.mono2micro.parser.contract.RequirementId;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.frontend.FrontendDescriptor;
import org.mono2micro.parser.frontend.FrontendRunContext;
import org.mono2micro.parser.frontend.AnnotationValueCandidate;
import org.mono2micro.parser.frontend.JavaAnnotationDefaultSemanticsCandidate;
import org.mono2micro.parser.frontend.JavaAnnotationSemanticsCandidate;
import org.mono2micro.parser.frontend.JavaStaticSemanticsCandidates;
import org.mono2micro.parser.frontend.JavaStructuralRelationCandidate;
import org.mono2micro.parser.frontend.NativeEvidence;
import org.mono2micro.parser.frontend.NativeEvidenceKind;
import org.mono2micro.parser.frontend.NativeEvidenceSink;
import org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate;
import org.mono2micro.parser.frontend.ParseRequest;
import org.mono2micro.parser.frontend.ParseStatus;
import org.mono2micro.parser.frontend.ParsedUnit;
import org.mono2micro.parser.frontend.ParsedUnitAction;
import org.mono2micro.parser.frontend.ParserFrontendSession;
import org.mono2micro.parser.frontend.SemanticResolver;

/** One mutable JDT ownership boundary for exactly one Stage 7 run cell. */
final class JdtFrontendSession implements ParserFrontendSession {
    private final FrontendDescriptor descriptor;
    private final JdtProjectEnvironment projectEnvironment;
    private final boolean resolutionRequested;
    private final boolean layeredAnnotationCoverage;
    private final List<RequirementId> activeRequirements;
    private final NativeEvidenceSink nativeEvidenceSink;
    private final String localBindingScopeId;
    private final Map<String, JdtMappedUnit> neutralCache = new HashMap<>();
    private final AtomicBoolean closed = new AtomicBoolean();
    private boolean descriptorsNormalized;

    JdtFrontendSession(FrontendRunContext context, FrontendDescriptor descriptor) {
        this.descriptor = Objects.requireNonNull(descriptor, "descriptor");
        this.projectEnvironment = new JdtProjectEnvironment(context);
        this.nativeEvidenceSink = projectEnvironment.scopedEvidenceSink(context.nativeEvidenceSink());
        this.localBindingScopeId = AnalysisIds.analysisId(context.analysisRequest());
        this.layeredAnnotationCoverage = context.analysisRequest().scientificConfiguration().activeProfiles()
                .contains("JAVA_TEN_SUBJECT_VALIDATED_PROFILE_V1");
        this.resolutionRequested = !"NOT_ATTEMPTED".equals(
                context.analysisRequest().scientificConfiguration().resolutionProfile());
        List<RequirementId> active = new ArrayList<>(
                context.analysisRequest().scientificConfiguration().baselineRequirements());
        active.addAll(context.analysisRequest().scientificConfiguration().profileRequirements());
        this.activeRequirements = active.stream().distinct().sorted().toList();
        nativeEvidenceSink.record(NativeEvidenceKind.ENVIRONMENT_CONTEXT,
                "Eclipse JDT standalone run context", Map.of(
                        "frontendVersion", descriptor.frontendVersion(),
                        "javaLevels", context.projectModel().buildUnits().stream()
                                .map(value -> Integer.toString(value.languageLevel())).distinct().sorted()
                                .collect(java.util.stream.Collectors.joining(",")),
                        "loaderId", descriptor.loaderId(),
                        "providerId", descriptor.providerId(),
                        "sourceCount", Integer.toString(context.sourceInputs().size())));
    }

    @Override
    public FrontendDescriptor descriptor() {
        return descriptor;
    }

    @Override
    public synchronized <T> T withParsedUnit(ParseRequest request, ParsedUnitAction<T> action) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(action, "action");
        ensureOpen();
        JdtProjectEnvironment.UnitInput input = projectEnvironment.requireInput(request);
        ensureRunDescriptorsNormalized();
        JdtMappedUnit mapped = neutralCache.get(request.source().fileId());
        AtomicBoolean callbackActive = new AtomicBoolean(true);
        SemanticResolver resolver = query -> {
            if (!callbackActive.get() || closed.get())
                throw new IllegalStateException("Eclipse JDT SemanticResolver escaped its callback/session");
            return mapped.resolutions().getOrDefault(query.candidateToken(),
                    resolutionRequested ? ResolutionResult.unresolved(query.semanticOperation(),
                            "UNKNOWN_CALLBACK_TOKEN") : ResolutionResult.notAttempted("PROFILE_NOT_REQUESTED"));
        };
        try {
            return action.apply(mapped.unit(), resolver);
        } finally {
            callbackActive.set(false);
        }
    }

    /**
     * JDT bindings spell parameter types semantically, while the neutral executable contract keeps
     * source-spelled declaration signatures.  Build the alias table from public declaration/binding
     * APIs for the whole visible run before any callback is exposed.  Status and membership remain
     * untouched here; the shared run-level localizer owns those decisions.
     */
    private void ensureRunDescriptorsNormalized() {
        if (descriptorsNormalized) return;
        for (JdtProjectEnvironment.UnitInput input : projectEnvironment.orderedInputs())
            neutralCache.computeIfAbsent(input.request().source().fileId(), ignored -> parseAndMap(input));
        // The alias table depends only on which semantic modules are visible from a module and on
        // the declaration descriptors of the inputs in them. Normalization replaces resolution
        // descriptors and carries declaration descriptors through unchanged, so the table is the
        // same for every shared module environment and does not change while the loop runs.
        Map<String, Map<String, String>> aliasesBySemanticEnvironment = new HashMap<>();
        for (JdtProjectEnvironment.UnitInput input : projectEnvironment.orderedInputs()) {
            String environmentId = semanticEnvironmentId(input);
            Map<String, String> exactAliases = aliasesBySemanticEnvironment.computeIfAbsent(
                    environmentId, ignored -> exactAliases(input));
            String sourceId = input.request().source().fileId();
            neutralCache.put(sourceId, normalizeDescriptors(
                    neutralCache.get(sourceId), exactAliases));
        }
        descriptorsNormalized = true;
    }

    /** Bindings that spell exactly one neutral declaration descriptor across the visible units. */
    private Map<String, String> exactAliases(JdtProjectEnvironment.UnitInput input) {
        var ambiguousQualifiedNames = projectEnvironment.ambiguousQualifiedNames(input);
        Map<String, Set<String>> candidates = new HashMap<>();
        for (JdtProjectEnvironment.UnitInput declarationInput : projectEnvironment.visibleInputs(input)) {
            JdtMappedUnit declarationUnit = neutralCache.get(declarationInput.request().source().fileId());
            declarationUnit.declarationDescriptors().forEach((binding, neutral) -> {
                if (!ambiguousDescriptor(neutral, ambiguousQualifiedNames)) {
                    candidates.computeIfAbsent(binding, ignored -> new java.util.TreeSet<>()).add(neutral);
                }
            });
        }
        Map<String, String> exactAliases = new HashMap<>();
        candidates.forEach((binding, values) -> {
            if (values.size() == 1) exactAliases.put(binding, values.iterator().next());
        });
        return exactAliases;
    }

    private boolean ambiguousDescriptor(String descriptor, Set<String> ambiguousQualifiedNames) {
        return ambiguousQualifiedNames.stream().anyMatch(qualifiedName ->
                descriptor.equals(qualifiedName) || descriptor.startsWith(qualifiedName + ".")
                        || descriptor.startsWith(qualifiedName + "#"));
    }

    private JdtMappedUnit normalizeDescriptors(
            JdtMappedUnit mapped, Map<String, String> aliases) {
        Map<Long, ResolutionResult<org.mono2micro.parser.contract.resolution.SymbolReference>> normalized =
                new HashMap<>();
        mapped.resolutions().forEach((token, resolution) -> normalized.put(token,
                normalizeDescriptor(resolution, aliases)));
        ParsedUnit normalizedUnit = normalizeEmbeddedSemantics(mapped.unit(), aliases);
        return new JdtMappedUnit(normalizedUnit, normalized, mapped.declarationDescriptors());
    }

    private ParsedUnit normalizeEmbeddedSemantics(
            ParsedUnit unit, Map<String, String> aliases) {
        JavaStaticSemanticsCandidates original = unit.javaStaticSemantics();
        List<JavaStructuralRelationCandidate> relations = original.structuralRelations().stream()
                .map(value -> new JavaStructuralRelationCandidate(
                        value.token(), value.kind(), value.sourceDeclarationToken(),
                        value.requestedTarget(), normalizeDescriptor(
                        value.targetResolution(), aliases),
                        value.span()))
                .toList();
        List<JavaAnnotationSemanticsCandidate> annotations = original.annotations().stream()
                .map(value -> new JavaAnnotationSemanticsCandidate(
                        value.token(), value.targetSemanticsToken(), value.targetKind(),
                        value.annotationType(), normalizeDescriptor(
                        value.typeResolution(), aliases), value.span(),
                        normalizeAnnotationValues(value.memberValues(), aliases)))
                .toList();
        List<JavaAnnotationDefaultSemanticsCandidate> defaults =
                original.annotationDefaults().stream().map(value ->
                        new JavaAnnotationDefaultSemanticsCandidate(
                                value.declarationSemanticsToken(), value.memberName(),
                                value.memberNameSpan(), value.valueSpan(), value.declarationSpan(),
                                normalizeAnnotationValue(value.value(), aliases)))
                        .toList();
        JavaStaticSemanticsCandidates semantics = new JavaStaticSemanticsCandidates(
                original.declarations(), relations, annotations, original.invocations(), defaults,
                original.annotationOccurrences(), original.nativeCandidateUniverse());
        return new ParsedUnit(unit.sourceId(), unit.packageName(), unit.status(),
                unit.declarations(), unit.invocations(), unit.annotations(), unit.comments(),
                unit.diagnostics(), unit.nativeCandidateCounts(), unit.normalizationDrops(),
                unit.lexicalFacts(), semantics, unit.independentOccurrenceCensus(),
                unit.localReferenceDeclarationTokens());
    }

    private List<AnnotationValueCandidate> normalizeAnnotationValues(
            List<AnnotationValueCandidate> values, Map<String, String> aliases) {
        return values.stream().map(value -> normalizeAnnotationValue(
                value, aliases)).toList();
    }

    private AnnotationValueCandidate normalizeAnnotationValue(
            AnnotationValueCandidate value, Map<String, String> aliases) {
        return new AnnotationValueCandidate(value.memberName(), value.valueKind(),
                value.rawExpression(), normalizeAnnotationValue(value.normalizedValue(), aliases),
                value.origin(), value.resolutionToken(),
                value.sourceKind(), value.memberSpan(), value.valueSpan(),
                value.syntheticMemberAnchor());
    }

    private NormalizedAnnotationValueCandidate normalizeAnnotationValue(
            NormalizedAnnotationValueCandidate value, Map<String, String> aliases) {
        return switch (value) {
            case NormalizedAnnotationValueCandidate.Literal literal -> literal;
            case NormalizedAnnotationValueCandidate.EnumConstant enumValue ->
                    new NormalizedAnnotationValueCandidate.EnumConstant(
                            aliasReference(enumValue.enumType(), aliases), enumValue.constantName());
            case NormalizedAnnotationValueCandidate.ClassLiteral classValue ->
                    new NormalizedAnnotationValueCandidate.ClassLiteral(
                            aliasReference(classValue.typeReference(), aliases));
            case NormalizedAnnotationValueCandidate.Array array ->
                    new NormalizedAnnotationValueCandidate.Array(array.elements().stream()
                            .map(element -> normalizeAnnotationValue(
                                    element, aliases)).toList());
            case NormalizedAnnotationValueCandidate.NestedAnnotation nested ->
                    new NormalizedAnnotationValueCandidate.NestedAnnotation(
                            aliasReference(nested.annotationType(), aliases),
                            normalizeAnnotationValues(nested.memberValues(), aliases));
            case NormalizedAnnotationValueCandidate.Constant constant ->
                    new NormalizedAnnotationValueCandidate.Constant(
                            aliasReference(constant.constantReference(), aliases),
                            normalizeAnnotationValue(constant.value(), aliases));
        };
    }

    private ResolutionResult<org.mono2micro.parser.contract.resolution.SymbolReference> normalizeDescriptor(
            ResolutionResult<org.mono2micro.parser.contract.resolution.SymbolReference> input,
            Map<String, String> aliases) {
        String descriptor = input.descriptor() == null ? null : aliases.getOrDefault(input.descriptor(),
                input.descriptor());
        SymbolReference declaring = aliasReference(input.declaringTypeReference(), aliases);
        SymbolReference receiver = aliasReference(input.receiverTypeReference(), aliases);
        SymbolReference target = aliasReference(input.target(), aliases);
        return new ResolutionResult<>(input.requested(), input.attempted(), input.status(),
                target, input.candidates().stream()
                        .map(value -> aliasReference(value, aliases)).toList(),
                descriptor, input.causeCode(), input.diagnosticIds(),
                declaring, receiver,
                input.nativeEvidenceReference());
    }

    private SymbolReference aliasReference(
            SymbolReference input, Map<String, String> aliases) {
        if (input == null) return null;
        return switch (input) {
            case SymbolReference.Local local -> new SymbolReference.Local(local.stableId(),
                    aliases.getOrDefault(local.descriptor(), local.descriptor()));
            case SymbolReference.External external -> {
                String descriptor = aliases.getOrDefault(
                        external.descriptor(), external.descriptor());
                yield new SymbolReference.External(
                        external.externalId(), descriptor, external.origin());
            }
            case SymbolReference.ProjectExcluded excluded -> new SymbolReference.ProjectExcluded(
                    excluded.stableId(), excluded.scopeRootId(),
                    aliases.getOrDefault(excluded.descriptor(), excluded.descriptor()));
            case SymbolReference.Unresolved unresolved -> new SymbolReference.Unresolved(
                    aliases.getOrDefault(unresolved.descriptor(), unresolved.descriptor()),
                    unresolved.expectedKind());
            case SymbolReference.Candidates multiple -> new SymbolReference.Candidates(
                    multiple.values().stream().map(value ->
                            aliasReference(value, aliases)).toList(),
                    aliases.getOrDefault(multiple.descriptor(), multiple.descriptor()));
        };
    }

    private String semanticEnvironmentId(JdtProjectEnvironment.UnitInput input) {
        return input.semanticModuleId() + "|"
                + (input.isolatedFallback() ? input.request().source().fileId() : "<shared>");
    }

    private JdtMappedUnit parseAndMap(JdtProjectEnvironment.UnitInput input) {
        try {
            JdtProjectEnvironment.BuildUnitEnvironment environment =
                    projectEnvironment.environment(input, resolutionRequested);
            Map<String, String> environmentEvidence = new HashMap<>(Map.ofEntries(
                            Map.entry("binaryEntryCount", Integer.toString(environment.binaryEntries().size())),
                            Map.entry("buildUnitId", input.request().buildUnit().id()),
                            Map.entry("semanticModuleId", input.semanticModuleId()),
                            Map.entry("compilerOptionCount", Integer.toString(environment.compilerOptions().size())),
                            Map.entry("languageLevel", Integer.toString(environment.languageLevel())),
                            Map.entry("platformSymbolView", environment.platformSymbols().usesRunningPlatform()
                                    ? "RUNNING_JDK" : "UNMODIFIED_CT_SYM_RELEASE_SIGNATURES"),
                            Map.entry("compilerOptions", new java.util.TreeMap<>(environment.compilerOptions()).toString()),
                            Map.entry("resolveBindings", Boolean.toString(environment.resolveBindings())),
                            Map.entry(NativeEvidence.executionEvidenceAttribute("contract-version"),
                                    NativeEvidence.EXECUTION_EVIDENCE_CONTRACT_VERSION),
                            Map.entry(NativeEvidence.executionEvidenceAttribute("source-layout"),
                                    "module-visibility-closure-v1"),
                            Map.entry(NativeEvidence.executionEvidenceAttribute("source-path-count"),
                                    Integer.toString(environment.sourcePaths().size())),
                            Map.entry(NativeEvidence.executionEvidenceAttribute("source-paths"),
                                    String.join(";", environment.sourcePaths()))));
            // An empty dependency classpath has no operational binary path to record. The
            // explicit binaryEntryCount remains zero; evidence attributes forbid blank values.
            if (!environment.binaryEntries().isEmpty()) environmentEvidence.put(
                    NativeEvidence.executionEvidenceAttribute("binary-paths"),
                    String.join(";", environment.binaryEntries()));
            nativeEvidenceSink.record(NativeEvidenceKind.ENVIRONMENT_CONTEXT,
                    "Eclipse JDT build-unit environment", environmentEvidence);
            ASTParser parser = ASTParser.newParser(AST.getJLSLatest());
            parser.setKind(ASTParser.K_COMPILATION_UNIT);
            parser.setSource(input.request().source().text().toCharArray());
            parser.setUnitName(input.unitName());
            parser.setCompilerOptions(environment.compilerOptions());
            parser.setEnvironment(environment.binaryEntries().toArray(String[]::new),
                    environment.sourcePaths().toArray(String[]::new),
                    environment.sourceEncodings().toArray(String[]::new),
                    environment.platformSymbols().usesRunningPlatform());
            parser.setResolveBindings(resolutionRequested);
            parser.setBindingsRecovery(resolutionRequested);
            parser.setStatementsRecovery(true);
            parser.setIgnoreMethodBodies(false);
            parser.setForceProblemDetection(true);
            CompilationUnit compilationUnit = (CompilationUnit) parser.createAST(null);
            return new JdtUnitMapper(input.request(), compilationUnit, resolutionRequested,
                    activeRequirements, nativeEvidenceSink, localBindingScopeId,
                    projectEnvironment.ambiguousQualifiedNames(input), environment.binaryOrigins(),
                    environment.platformSymbols()).map(layeredAnnotationCoverage);
        } catch (RuntimeException failure) {
            var diagnostic = JdtFailureEvidence.record(nativeEvidenceSink, failure,
                    input.request().source().fileId(), input.request().buildUnit().id());
            ParsedUnit failed = new ParsedUnit(input.request().source().fileId(), "", ParseStatus.PARSED_FAILED,
                    List.of(), List.of(), List.of(), List.of(), List.of(diagnostic),
                    Map.of("declaration", 0L, "invocation", 0L, "annotation", 0L, "comment", 0L),
                    List.of(), List.of());
            return new JdtMappedUnit(failed, Map.of(), Map.of());
        }
    }

    @Override
    public synchronized void close() {
        if (!closed.compareAndSet(false, true))
            throw new IllegalStateException("Eclipse JDT frontend session was already closed");
        neutralCache.clear();
        projectEnvironment.close();
    }

    private void ensureOpen() {
        if (closed.get()) throw new IllegalStateException("Eclipse JDT frontend session is closed");
    }
}
