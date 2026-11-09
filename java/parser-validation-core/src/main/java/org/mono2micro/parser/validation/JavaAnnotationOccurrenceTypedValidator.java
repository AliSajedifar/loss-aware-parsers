package org.mono2micro.parser.validation;

import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.mono2micro.parser.frontend.IndependentJavaOccurrenceCensus;
import org.mono2micro.parser.contract.resolution.ExternalOrigin;
import org.mono2micro.parser.contract.resolution.FlatResolutionTargetCodec;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.identity.IdentityKind;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.identity.SemanticKey;
import org.mono2micro.parser.representation.ExtensionRecord;
import org.mono2micro.parser.representation.AnnotationNormalizedValue;
import org.mono2micro.parser.representation.AnnotationValueRecord;
import org.mono2micro.parser.representation.ArrayAnnotationValue;
import org.mono2micro.parser.representation.ClassLiteralAnnotationValue;
import org.mono2micro.parser.representation.ConstantAnnotationValue;
import org.mono2micro.parser.representation.EntityRecord;
import org.mono2micro.parser.representation.EnumAnnotationValue;
import org.mono2micro.parser.representation.JavaAnnotationOccurrenceExtension;
import org.mono2micro.parser.representation.JavaStaticSemanticsExtension;
import org.mono2micro.parser.representation.LiteralAnnotationValue;
import org.mono2micro.parser.representation.NestedAnnotationValue;
import org.mono2micro.parser.representation.RepresentationBundle;
import org.mono2micro.parser.representation.ScopeDecisionRecord;
import org.mono2micro.parser.representation.SourceFileRecord;
import org.mono2micro.parser.representation.SourceRootRecord;
import org.mono2micro.parser.source.SourceDocument;
import org.mono2micro.parser.source.SourceSpan;

/** Independent typed closure validator for exact Java annotation occurrences. */
public final class JavaAnnotationOccurrenceTypedValidator {
    private static final Set<String> PAYLOAD_FIELDS = Set.of("application_values", "assurance",
            "base_analysis_id", "default_values", "occurrence_terminals", "profile_id",
            "requirement_refs", "schema_version", "source_file_id");

    public ValidationReport validate(RepresentationBundle bundle) {
        return validate(bundle, true);
    }

    ValidationReport validate(RepresentationBundle bundle, boolean validateReferentialClosure) {
        List<String> errors = new ArrayList<>();
        List<ExtensionRecord> values = bundle.extensions().stream()
                .filter(value -> JavaAnnotationOccurrenceExtension.NAMESPACE.equals(value.namespace())).toList();
        boolean active = bundle.analysis().activeProfiles().contains(JavaStaticSemanticsExtension.PROFILE_ID);
        long parsed = bundle.sourceFiles().stream().filter(value -> value.parseStatus()
                != org.mono2micro.parser.representation.SourceParseStatus.NOT_ATTEMPTED).count();
        if (active && values.size() != parsed)
            errors.add("Every parsed Java source requires one annotation-occurrence extension");
        if (!active && !values.isEmpty())
            errors.add("Annotation-occurrence extensions require the validated Java profile");
        Map<String, SourceFileRecord> files = bundle.sourceFiles().stream().collect(
                Collectors.toMap(SourceFileRecord::id, Function.identity(), (first, duplicate) -> first));
        Map<String, SourceRootRecord> roots = bundle.sourceRoots().stream().collect(
                Collectors.toMap(SourceRootRecord::id, Function.identity(), (first, duplicate) -> first));
        Map<String, List<ScopeDecisionRecord>> fileDecisions = bundle.scopeDecisions().stream()
                .filter(value -> "SOURCE_FILE".equals(value.subjectKind()))
                .collect(Collectors.groupingBy(ScopeDecisionRecord::subjectId));
        Map<String, List<ScopeDecisionRecord>> rootDecisions = bundle.scopeDecisions().stream()
                .filter(value -> "SOURCE_ROOT".equals(value.subjectKind()))
                .collect(Collectors.groupingBy(ScopeDecisionRecord::subjectId));
        Map<String, EntityRecord> entities = new HashMap<>();
        Map<String, Long> entityCounts = new HashMap<>();
        Map<String, DeclarationReference> staticDeclarations = new HashMap<>();
        Map<String, Long> declarationCounts = new HashMap<>();
        bundle.entities().forEach(value -> {
            entities.putIfAbsent(value.id(), value);
            entityCounts.merge(value.id(), 1L, Long::sum);
            staticDeclarations.putIfAbsent(value.id(),
                    new DeclarationReference(value.fileId(), value.kind()));
            declarationCounts.merge(value.id(), 1L, Long::sum);
        });
        Map<String, StaticAnnotationReference> staticAnnotations = new HashMap<>();
        Map<String, Long> annotationCounts = new HashMap<>();
        Map<String, Long> baseOccurrenceTerminals = bundle.annotationFacts().stream().collect(
                Collectors.groupingBy(value -> value.fileId(), Collectors.summingLong(value ->
                        applicationOccurrenceCount(value.memberValues()))));
        bundle.extensions().stream().filter(value ->
                "org.mono2micro.java.staticsemantics".equals(value.namespace())).forEach(extension -> {
            String sourceFileId = extension.payload().get("source_file_id") instanceof String source
                    ? source : null;
            typedList(extension.payload().get("declarations"),
                    JavaStaticSemanticsExtension.DeclarationFact.class, "static declarations", errors)
                    .forEach(value -> {
                        staticDeclarations.putIfAbsent(value.id(),
                                new DeclarationReference(sourceFileId, value.kind()));
                        declarationCounts.merge(value.id(), 1L, Long::sum);
                    });
            typedList(extension.payload().get("annotation_targets"),
                    JavaStaticSemanticsExtension.AnnotationTargetFact.class, "static annotations", errors)
                    .forEach(value -> {
                        staticAnnotations.putIfAbsent(value.id(),
                                new StaticAnnotationReference(sourceFileId, value));
                        annotationCounts.merge(value.id(), 1L, Long::sum);
                    });
        });
        Set<String> diagnostics = bundle.diagnostics().stream()
                .map(value -> value.diagnosticId()).collect(Collectors.toSet());
        Map<String, String> rootStates = bundle.sourceRoots().stream().collect(Collectors.toMap(
                value -> value.id(), value -> value.inclusionState(), (first, duplicate) -> first));
        Set<String> excludedRoots = bundle.scopeDecisions().stream().filter(value ->
                "SOURCE_ROOT".equals(value.subjectKind())
                        && "EXCLUDED".equals(value.inclusionState()))
                .map(value -> value.subjectId()).collect(Collectors.toSet());
        AuthoritativeModuleVisibility.Graph visibility = validateReferentialClosure
                ? moduleVisibility(bundle, errors) : null;
        ReferenceContext references = new ReferenceContext(entities, entityCounts, files, roots,
                fileDecisions, rootDecisions, rootStates, excludedRoots, visibility, null);
        Map<String, Long> occurrenceFactCounts = new HashMap<>();
        values.forEach(extension -> {
            typedList(extension.payload().get("application_values"),
                    JavaAnnotationOccurrenceExtension.ApplicationValueFact.class,
                    "application_values", errors).forEach(value ->
                    occurrenceFactCounts.merge(value.id(), 1L, Long::sum));
            typedList(extension.payload().get("default_values"),
                    JavaAnnotationOccurrenceExtension.DefaultValueFact.class,
                    "default_values", errors).forEach(value ->
                    occurrenceFactCounts.merge(value.id(), 1L, Long::sum));
        });
        occurrenceFactCounts.forEach((id, count) -> {
            if (count != 1L) errors.add("Annotation occurrence fact ID is non-unique: " + id);
        });
        values.forEach(value -> validate(value, bundle.analysis().analysisId(), files,
                staticDeclarations, declarationCounts, staticAnnotations, annotationCounts,
                baseOccurrenceTerminals, references, diagnostics,
                validateReferentialClosure, errors));
        values.stream().filter(value -> "1.1.0".equals(value.version())).forEach(extension -> {
            try {
                if (!org.mono2micro.parser.representation.AnnotationRepresentationCoverage.CONTRACT.equals(
                        extension.payload().get("representation_contract")))
                    throw new IllegalArgumentException("Unknown annotation representation contract");
                String fileId = (String) extension.payload().get("source_file_id");
                SourceFileRecord file = files.get(fileId);
                SourceDocument source = SourceDocument.decode(fileId,
                        Base64.getDecoder().decode(file.originalContentBase64()), file.encoding());
                var expected = org.mono2micro.parser.representation.AnnotationRepresentationCoverage.prove(
                        source, bundle.annotationFacts(),
                        typedList(extension.payload().get("application_values"),
                                JavaAnnotationOccurrenceExtension.ApplicationValueFact.class, "application_values", errors),
                        typedList(extension.payload().get("default_values"),
                                JavaAnnotationOccurrenceExtension.DefaultValueFact.class, "default_values", errors),
                        typedList(extension.payload().get("occurrence_terminals"),
                                JavaAnnotationOccurrenceExtension.OccurrenceTerminalFact.class, "occurrence_terminals", errors));
                var actual = typedList(extension.payload().get("representation_coverage"),
                        org.mono2micro.parser.representation.AnnotationRepresentationCoverage.Candidate.class,
                        "representation_coverage", errors);
                if (!expected.equals(actual)) errors.add("Annotation representation coverage does not close");
                validateProjectionTargets(bundle, actual, errors);
            } catch (RuntimeException invalid) {
                errors.add("Annotation representation coverage is invalid: " + invalid.getMessage());
            }
        });
        return new ValidationReport(errors);
    }

    private void validate(ExtensionRecord extension, String analysisId,
                          Map<String, SourceFileRecord> files,
                          Map<String, DeclarationReference> declarations,
                          Map<String, Long> declarationCounts,
                          Map<String, StaticAnnotationReference> annotations,
                          Map<String, Long> annotationCounts,
                          Map<String, Long> baseOccurrenceTerminals,
                          ReferenceContext references, Set<String> diagnostics,
                          boolean validateReferentialClosure,
                          List<String> errors) {
        if (!("1.0.0".equals(extension.version()) || "1.1.0".equals(extension.version())) || !extension.requiredSemantics()
                || !JavaAnnotationOccurrenceExtension.PROFILE_ID.equals(extension.profileId())
                || !"INDEPENDENT_JDT_SOURCE_OCCURRENCE_ASSURANCE".equals(extension.provenance()))
            errors.add("Annotation-occurrence extension wrapper is invalid: " + extension.id());
        Set<String> allowedFields = new HashSet<>(PAYLOAD_FIELDS);
        if ("1.1.0".equals(extension.version())) {
            allowedFields.add("representation_contract"); allowedFields.add("representation_coverage");
        }
        if (!extension.payload().keySet().equals(allowedFields))
            errors.add("Annotation-occurrence payload does not use its exact versioned allowlist");
        String fileId = extension.payload().get("source_file_id") instanceof String value ? value : null;
        var file = files.get(fileId);
        if (file == null || !extension.subjects().equals(List.of(fileId))) {
            errors.add("Annotation-occurrence extension does not close to one SourceFile");
            return;
        }
        references = references.forSourceFile(fileId);
        if (!analysisId.equals(extension.payload().get("base_analysis_id"))
                || !JavaAnnotationOccurrenceExtension.SCHEMA_VERSION.equals(
                extension.payload().get("schema_version"))
                || !JavaAnnotationOccurrenceExtension.PROFILE_ID.equals(
                extension.payload().get("profile_id")))
            errors.add("Annotation-occurrence extension identity binding is invalid");
        SemanticKey extensionKey = SemanticKey.of(IdentityKind.EXTENSION, Map.of(
                "analysis", analysisId, "file", fileId,
                "schema", JavaAnnotationOccurrenceExtension.SCHEMA_VERSION));
        if (!extension.id().equals(new IdentityService().idFor(extensionKey).value()))
            errors.add("Annotation-occurrence extension ID is not recomputable");
        SourceDocument source = SourceDocument.decode(fileId,
                Base64.getDecoder().decode(file.originalContentBase64()), file.encoding());

        List<JavaAnnotationOccurrenceExtension.ApplicationValueFact> applications = typedList(
                extension.payload().get("application_values"),
                JavaAnnotationOccurrenceExtension.ApplicationValueFact.class,
                "application_values", errors);
        List<JavaAnnotationOccurrenceExtension.DefaultValueFact> defaults = typedList(
                extension.payload().get("default_values"),
                JavaAnnotationOccurrenceExtension.DefaultValueFact.class, "default_values", errors);
        List<JavaAnnotationOccurrenceExtension.OccurrenceTerminalFact> terminals = typedList(
                extension.payload().get("occurrence_terminals"),
                JavaAnnotationOccurrenceExtension.OccurrenceTerminalFact.class,
                "occurrence_terminals", errors);
        Object assuranceValue = extension.payload().get("assurance");
        var assurance = assuranceValue instanceof JavaAnnotationOccurrenceExtension.AssuranceSummary value
                ? value : null;
        if (assurance == null) errors.add("Annotation occurrence assurance is not typed");
        else if (!IndependentJavaOccurrenceCensus.CONTRACT_VERSION.equals(assurance.contractVersion())
                || assurance.missingOccurrences() != 0 || assurance.extraOccurrences() != 0
                || assurance.duplicateTerminals() != 0 || assurance.spanMismatches() != 0
                || assurance.ownerMismatches() != 0 || assurance.kindMismatches() != 0
                || assurance.censusOccurrences() != assurance.terminalOccurrences())
            errors.add("Independent occurrence assurance does not close");
        long expectedOccurrenceTerminals = baseOccurrenceTerminals.getOrDefault(fileId, 0L);
        for (var application : applications)
            expectedOccurrenceTerminals = Math.addExact(expectedOccurrenceTerminals,
                    applicationOccurrenceCount(application.memberValues()));
        for (var defaultValue : defaults)
            expectedOccurrenceTerminals = Math.addExact(expectedOccurrenceTerminals,
                    1L + valueOccurrenceCount(defaultValue.value().normalizedValue()));
        if (expectedOccurrenceTerminals != terminals.size())
            errors.add("Annotation occurrence terminal projection does not close");

        Map<String, Long> applicationsPerAnnotation = applications.stream().collect(
                Collectors.groupingBy(
                        JavaAnnotationOccurrenceExtension.ApplicationValueFact::annotationTargetFactId,
                        Collectors.counting()));
        annotations.forEach((annotationId, annotation) -> {
            if (fileId.equals(annotation.fileId())
                    && applicationsPerAnnotation.getOrDefault(annotationId, 0L) != 1L)
                errors.add("Static annotation target must have exactly one occurrence application: "
                        + annotationId);
        });

        for (var fact : applications) {
            StaticAnnotationReference annotation = annotations.get(fact.annotationTargetFactId());
            DeclarationReference declaration = declarations.get(fact.targetId());
            if (annotation == null || annotationCounts.getOrDefault(
                    fact.annotationTargetFactId(), 0L) != 1L
                    || declaration == null
                    || declarationCounts.getOrDefault(fact.targetId(), 0L) != 1L)
                errors.add("Annotation application extension reference is absent: " + fact.id());
            if (declaration != null && !fileId.equals(declaration.fileId()))
                errors.add("Annotation application target is outside its extension file: " + fact.id());
            if (declaration != null && !fact.targetKind().equals(declaration.kind()))
                errors.add("Annotation application target has the wrong declaration kind: " + fact.id());
            if (annotation != null) {
                var flat = annotation.fact();
                if (!fileId.equals(annotation.fileId())
                        || !fact.targetId().equals(flat.targetId())
                        || !fact.targetKind().equals(flat.targetKind())
                        || !fact.annotationType().equals(flat.annotationType())
                        || !fact.span().equals(flat.span())
                        || !fact.exactSourceSlice().equals(flat.exactSourceSlice()))
                    errors.add("Annotation application/static projection linkage disagrees: " + fact.id());
                if (!extensionResolutionStatus(
                        fact.typeResolution()).equals(flat.resolutionStatus())
                        || !java.util.Objects.equals(extensionResolvedTarget(
                        fact.typeResolution()), flat.resolvedTarget()))
                    errors.add("Annotation application/static resolution linkage disagrees: " + fact.id());
            }
            validateResolution(fact.typeResolution(), "TYPE", references, diagnostics,
                    validateReferentialClosure,
                    fact.id() + " type", errors);
            validateAnnotationValues(fact.memberValues(), references, diagnostics,
                    validateReferentialClosure,
                    fact.id() + " value", errors);
            verifySlice(source, fact.span(), fact.exactSourceSlice(), fact.id(), errors);
            SemanticKey key = SemanticKey.of(IdentityKind.EXTENSION, Map.of(
                    "annotation-target-fact", fact.annotationTargetFactId(),
                    "extension", JavaAnnotationOccurrenceExtension.SCHEMA_VERSION));
            if (!fact.semanticKey().equals(key.canonicalString())
                    || !fact.id().equals(new IdentityService().idFor(key).value()))
                errors.add("Annotation application value identity is not recomputable: " + fact.id());
        }
        for (var fact : defaults) {
            DeclarationReference declaration = declarations.get(fact.declarationId());
            if (declaration == null
                    || declarationCounts.getOrDefault(fact.declarationId(), 0L) != 1L)
                errors.add("Annotation default declaration is absent: " + fact.id());
            else if (!fileId.equals(declaration.fileId()))
                errors.add("Annotation default declaration is outside its extension file: " + fact.id());
            validateAnnotationValue(fact.value(), references, diagnostics,
                    validateReferentialClosure,
                    fact.id() + " value", errors);
            verifySlice(source, fact.memberNameSpan(), fact.exactMemberName(), fact.id() + " member", errors);
            verifySlice(source, fact.valueSpan(), fact.exactValueSlice(), fact.id() + " value", errors);
            verifySlice(source, fact.declarationSpan(), fact.exactDeclarationSlice(),
                    fact.id() + " declaration", errors);
            SemanticKey key = SemanticKey.of(IdentityKind.EXTENSION, Map.of(
                    "declaration", fact.declarationId(),
                    "extension", JavaAnnotationOccurrenceExtension.SCHEMA_VERSION,
                    "member", fact.memberName(),
                    "span", fact.valueSpan().startUtf8Byte() + ":" + fact.valueSpan().endUtf8Byte()));
            if (!fact.semanticKey().equals(key.canonicalString())
                    || !fact.id().equals(new IdentityService().idFor(key).value()))
                errors.add("Annotation default identity is not recomputable: " + fact.id());
        }
        Set<String> terminalKeys = new HashSet<>();
        for (var fact : terminals) {
            DeclarationReference declaration = declarations.get(fact.targetId());
            if (declaration == null
                    || declarationCounts.getOrDefault(fact.targetId(), 0L) != 1L)
                errors.add("Annotation occurrence target is absent: " + fact.targetId());
            else if (!fileId.equals(declaration.fileId()))
                errors.add("Annotation occurrence target is outside its extension file: "
                        + fact.targetId());
            if (fact.span() != null)
                verifySlice(source, fact.span(), fact.exactSourceSlice(), "annotation occurrence", errors);
            String key = fact.family() + '|' + fact.exactKind() + '|' + fact.targetId() + '|'
                    + fact.ownerSuffix() + '|' + (fact.span() == null
                    ? fact.syntheticKind() + '|' + fact.syntheticAnchor()
                    : fact.span().startUtf8Byte() + ":" + fact.span().endUtf8Byte());
            if (!terminalKeys.add(key)) errors.add("Duplicate annotation occurrence terminal: " + key);
        }
    }

    private void validateProjectionTargets(RepresentationBundle bundle,
            List<org.mono2micro.parser.representation.AnnotationRepresentationCoverage.Candidate> candidates,
            List<String> errors) {
        Map<String, SourceSpan> spans = new HashMap<>();
        bundle.entities().forEach(value -> spans.put(value.id(), value.span()));
        bundle.extensions().stream().filter(value -> "org.mono2micro.java.staticsemantics".equals(value.namespace()))
                .forEach(extension -> typedList(extension.payload().get("declarations"),
                        JavaStaticSemanticsExtension.DeclarationFact.class, "declarations", errors)
                        .forEach(value -> spans.put(value.id(), "LOCAL".equals(value.kind())
                                ? spans.get(value.ownerId()) : value.declarationSpan())));
        for (var candidate : candidates) for (var path : candidate.representations()) {
            if (!"NESTED_VALUE".equals(path.view())
                    && !org.mono2micro.parser.representation.AnnotationRepresentationCoverage.contains(
                            spans.get(path.targetId()), candidate.span()))
                errors.add("Annotation representation target span does not own its application");
        }
    }

    private static long applicationOccurrenceCount(List<AnnotationValueRecord> values) {
        long count = 0;
        for (AnnotationValueRecord value : values) {
            if (!"EXPLICIT".equals(value.origin())) continue;
            count = Math.addExact(count,
                    1L + valueOccurrenceCount(value.normalizedValue()));
        }
        return count;
    }

    private static long valueOccurrenceCount(AnnotationNormalizedValue value) {
        return switch (value) {
            case ArrayAnnotationValue array -> {
                long count = 1;
                for (AnnotationNormalizedValue element : array.elements())
                    count = Math.addExact(count, valueOccurrenceCount(element));
                yield count;
            }
            case NestedAnnotationValue nested -> Math.addExact(
                    1L, applicationOccurrenceCount(nested.memberValues()));
            case LiteralAnnotationValue ignored -> 1L;
            case EnumAnnotationValue ignored -> 1L;
            case ClassLiteralAnnotationValue ignored -> 1L;
            case ConstantAnnotationValue ignored -> 1L;
        };
    }

    private void validateAnnotationValues(
            List<AnnotationValueRecord> values, ReferenceContext references,
            Set<String> diagnostics,
            boolean validateReferentialClosure, String label, List<String> errors) {
        values.forEach(value -> validateAnnotationValue(value, references, diagnostics,
                validateReferentialClosure,
                label + "/" + value.memberName(), errors));
    }

    private void validateAnnotationValue(
            AnnotationValueRecord value, ReferenceContext references, Set<String> diagnostics,
            boolean validateReferentialClosure, String label, List<String> errors) {
        validateResolution(value.resolution(), annotationValueTargetKind(value.normalizedValue()),
                references, diagnostics,
                validateReferentialClosure, label, errors);
        validateNormalizedValue(value.normalizedValue(), references, diagnostics,
                validateReferentialClosure, label, errors);
        if (value.normalizedValue() instanceof EnumAnnotationValue enumValue
                && value.resolution().target() != null
                && !enumResolutionConsistent(value.resolution().target(), enumValue,
                references.entities()))
            errors.add(label + " enum resolution target disagrees with its normalized value");
    }

    private String annotationValueTargetKind(AnnotationNormalizedValue value) {
        return switch (value) {
            case EnumAnnotationValue ignored -> null;
            case ClassLiteralAnnotationValue ignored -> "TYPE";
            case NestedAnnotationValue ignored -> "TYPE";
            case ConstantAnnotationValue ignored -> "FIELD";
            default -> null;
        };
    }

    private boolean enumResolutionConsistent(
            SymbolReference actual, EnumAnnotationValue normalized,
            Map<String, EntityRecord> entities) {
        SymbolReference enumType = normalized.enumType();
        if (actual instanceof SymbolReference.Local
                || enumType instanceof SymbolReference.Local) {
            if (!(actual instanceof SymbolReference.Local localActual)
                    || !(enumType instanceof SymbolReference.Local localEnumType)) return false;
            EntityRecord canonicalEnumType = entities.get(localEnumType.stableId());
            if (canonicalEnumType == null || !"TYPE".equals(canonicalEnumType.kind())) return false;
            if (localActual.stableId().equals(localEnumType.stableId())) return true;
            EntityRecord canonicalConstant = entities.get(localActual.stableId());
            return canonicalConstant != null && "FIELD".equals(canonicalConstant.kind())
                    && java.util.Objects.equals(
                    canonicalConstant.ownerId(), localEnumType.stableId())
                    && normalized.constantName().equals(canonicalConstant.name());
        }
        if (java.util.Objects.equals(actual, enumType)) return true;
        if (!compatibleNonLocalEnumReferences(actual, enumType)) return false;
        String actualDescriptor = referenceDescriptor(actual);
        String enumDescriptor = referenceDescriptor(enumType);
        return actualDescriptor != null && enumDescriptor != null
                && actualDescriptor.equals(enumDescriptor + "." + normalized.constantName());
    }

    private boolean compatibleNonLocalEnumReferences(
            SymbolReference actual, SymbolReference enumType) {
        if (actual instanceof SymbolReference.External actualExternal
                && enumType instanceof SymbolReference.External enumExternal)
            return java.util.Objects.equals(actualExternal.origin(), enumExternal.origin());
        if (actual instanceof SymbolReference.ProjectExcluded actualExcluded
                && enumType instanceof SymbolReference.ProjectExcluded enumExcluded)
            return java.util.Objects.equals(
                    actualExcluded.scopeRootId(), enumExcluded.scopeRootId());
        return false;
    }

    private String referenceDescriptor(SymbolReference reference) {
        return switch (reference) {
            case SymbolReference.Local local -> local.descriptor();
            case SymbolReference.ProjectExcluded excluded -> excluded.descriptor();
            case SymbolReference.External external -> external.descriptor();
            case SymbolReference.Unresolved unresolved -> unresolved.descriptor();
            case SymbolReference.Candidates candidates -> candidates.descriptor();
        };
    }

    private void validateNormalizedValue(
            AnnotationNormalizedValue value, ReferenceContext references,
            Set<String> diagnostics,
            boolean validateReferentialClosure, String label, List<String> errors) {
        switch (value) {
            case LiteralAnnotationValue ignored -> { }
            case EnumAnnotationValue enumValue -> validateReference(enumValue.enumType(), "TYPE",
                    references,
                    validateReferentialClosure, label + " enum type", errors);
            case ClassLiteralAnnotationValue classValue -> validateReference(
                    classValue.typeReference(), "TYPE", references,
                    validateReferentialClosure, label + " class literal", errors);
            case ArrayAnnotationValue array -> array.elements().forEach(element ->
                    validateNormalizedValue(element, references, diagnostics,
                            validateReferentialClosure,
                            label + " array element", errors));
            case NestedAnnotationValue nested -> {
                validateReference(nested.annotationType(), "TYPE", references,
                        validateReferentialClosure,
                        label + " nested annotation type", errors);
                validateAnnotationValues(nested.memberValues(), references, diagnostics,
                        validateReferentialClosure,
                        label + " nested annotation", errors);
            }
            case ConstantAnnotationValue constant -> {
                validateReference(constant.constantReference(), "FIELD", references,
                        validateReferentialClosure,
                        label + " constant", errors);
                validateNormalizedValue(constant.value(), references, diagnostics,
                        validateReferentialClosure,
                        label + " constant value", errors);
            }
        }
    }

    private void validateResolution(
            ResolutionResult<SymbolReference> resolution, String expectedTargetKind,
            ReferenceContext references, Set<String> diagnostics,
            boolean validateReferentialClosure, String label, List<String> errors) {
        validateReference(resolution.target(), expectedTargetKind, references,
                validateReferentialClosure, label + " target", errors);
        validateReference(resolution.declaringTypeReference(), "TYPE", references,
                validateReferentialClosure,
                label + " declaring type", errors);
        validateReference(resolution.receiverTypeReference(), "TYPE", references,
                validateReferentialClosure,
                label + " receiver type", errors);
        resolution.candidates().forEach(value -> validateReference(value, expectedTargetKind,
                references,
                validateReferentialClosure, label + " candidate", errors));
        resolution.diagnosticIds().forEach(id -> {
            if (!diagnostics.contains(id)) errors.add(label + " diagnostic is absent: " + id);
        });
        if (switch (resolution.status()) {
            case RESOLVED_LOCAL -> !(resolution.target() instanceof SymbolReference.Local);
            case RESOLVED_PROJECT_EXCLUDED ->
                    !(resolution.target() instanceof SymbolReference.ProjectExcluded);
            case RESOLVED_EXTERNAL -> !(resolution.target() instanceof SymbolReference.External);
            default -> false;
        }) errors.add(label + " resolution status/target tag mismatch");
        if (switch (resolution.status()) {
            case RECOVERED_PARTIAL, AMBIGUOUS, UNRESOLVED, NOT_ATTEMPTED, FAILED -> true;
            default -> false;
        } && resolution.diagnosticIds().isEmpty())
            errors.add(label + " incomplete resolution lacks a diagnostic");
    }

    private void validateReference(
            SymbolReference reference, String expectedKind, ReferenceContext references,
            boolean validateReferentialClosure,
            String label, List<String> errors) {
        if (reference instanceof SymbolReference.Local local) {
            if (!local.stableId().matches("[a-z][a-z0-9_-]*:[0-9a-f]{64}")) {
                errors.add(label + " local target identity is malformed: " + local.stableId());
                return;
            }
            if (!validateReferentialClosure) return;
            EntityRecord target = references.entities().get(local.stableId());
            if (target == null || references.entityCounts().getOrDefault(local.stableId(), 0L) != 1L)
                errors.add(label + " local target is absent or non-unique: " + local.stableId());
            else {
                if (expectedKind != null && !expectedKind.equals(target.kind()))
                    errors.add(label + " local target has the wrong entity kind: " + local.stableId());
                validateAdmittedClosure(target, references, label, errors);
                if (references.visibility() == null
                        || !references.visibility().visible(
                        references.sourceFileId(), target.fileId()))
                    errors.add(label + " local target is not visible from its source module: "
                            + local.stableId());
            }
        } else if (reference instanceof SymbolReference.ProjectExcluded excluded) {
            if (!excluded.stableId().matches("[a-z][a-z0-9_-]*:[0-9a-f]{64}"))
                errors.add(label + " project-excluded identity is malformed");
            if (validateReferentialClosure && references.entities().containsKey(excluded.stableId()))
                errors.add(label + " project-excluded target is present locally");
            if (!"EXCLUDED".equals(references.rootStates().get(excluded.scopeRootId()))
                    || !references.excludedRoots().contains(excluded.scopeRootId()))
                errors.add(label + " project-excluded scope evidence is invalid");
        } else if (reference instanceof SymbolReference.External external) {
            if (!external.externalId().matches("external:[0-9a-f]{64}"))
                errors.add(label + " external identity is malformed");
            if (!(validateReferentialClosure
                    ? ExternalOrigin.isPublishable(external.origin())
                    : ExternalOrigin.isAttributed(external.origin())))
                errors.add(label + " external origin is malformed or unattributed");
            if (references.entities().containsKey(external.externalId()))
                errors.add(label + " external target collides with a local entity");
        } else if (reference instanceof SymbolReference.Candidates candidates) {
            candidates.values().forEach(value -> validateReference(value, expectedKind, references,
                    validateReferentialClosure,
                    label, errors));
        }
    }

    private void validateAdmittedClosure(EntityRecord target, ReferenceContext references,
                                          String label, List<String> errors) {
        if (!"INCLUDED".equals(target.inclusionState()))
            errors.add(label + " local target entity is not INCLUDED: " + target.id());
        SourceFileRecord file = references.files().get(target.fileId());
        if (file == null) {
            errors.add(label + " local target SourceFile is absent: " + target.fileId());
            return;
        }
        if (!"INCLUDED".equals(file.inclusionState()))
            errors.add(label + " local target SourceFile is not INCLUDED: " + file.id());
        SourceRootRecord root = references.roots().get(file.sourceRootId());
        if (root == null) {
            errors.add(label + " local target SourceRoot is absent: " + file.sourceRootId());
            return;
        }
        if (!"INCLUDED".equals(root.inclusionState()))
            errors.add(label + " local target SourceRoot is not INCLUDED: " + root.id());
        List<ScopeDecisionRecord> fileScopeDecisions = references.fileDecisions()
                .getOrDefault(file.id(), List.of());
        if (fileScopeDecisions.size() != 1) {
            errors.add(label + " local target SourceFile must have exactly one SOURCE_FILE scope decision: "
                    + file.id());
        } else if (!"INCLUDED".equals(fileScopeDecisions.getFirst().inclusionState())) {
            errors.add(label + " local target SourceFile scope decision is not INCLUDED: " + file.id());
        }
        List<ScopeDecisionRecord> rootScope = references.rootDecisions()
                .getOrDefault(root.id(), List.of());
        if (rootScope.size() != 1
                || !root.inclusionState().equals(rootScope.getFirst().inclusionState()))
            errors.add(label + " local target SourceRoot lacks one matching scope decision: "
                    + root.id());
    }

    private String extensionResolutionStatus(ResolutionResult<SymbolReference> resolution) {
        return hasUnattributedExternal(resolution) ? ResolutionStatus.UNRESOLVED.name()
                : resolution.status().name();
    }

    private String extensionResolvedTarget(ResolutionResult<SymbolReference> resolution) {
        if (hasUnattributedExternal(resolution)) return null;
        if (resolution.target() != null) return extensionTargetDescriptor(resolution.target());
        return resolution.candidates().isEmpty() ? null : resolution.candidates().stream()
                .map(this::extensionTargetDescriptor).sorted().collect(Collectors.joining("|"));
    }

    private boolean hasUnattributedExternal(ResolutionResult<SymbolReference> resolution) {
        if (resolution.target() != null && hasUnattributedExternal(resolution.target())) return true;
        return resolution.candidates().stream().anyMatch(this::hasUnattributedExternal);
    }

    private boolean hasUnattributedExternal(SymbolReference reference) {
        return switch (reference) {
            case SymbolReference.External external -> !ExternalOrigin.isAttributed(external.origin());
            case SymbolReference.Candidates candidates -> candidates.values().stream()
                    .anyMatch(this::hasUnattributedExternal);
            default -> false;
        };
    }

    private String extensionTargetDescriptor(SymbolReference reference) {
        return switch (reference) {
            case SymbolReference.Local local -> local.stableId();
            case SymbolReference.ProjectExcluded excluded ->
                    FlatResolutionTargetCodec.encodeProjectExcluded(excluded);
            case SymbolReference.External external ->
                    FlatResolutionTargetCodec.encodeExternal(external);
            case SymbolReference.Unresolved unresolved -> unresolved.descriptor();
            case SymbolReference.Candidates candidates -> candidates.descriptor();
        };
    }

    private void verifySlice(SourceDocument source, SourceSpan span, String exact,
                             String label, List<String> errors) {
        if (span == null || exact == null || !source.fileId().equals(span.fileId())
                || !source.slice(span).equals(exact))
            errors.add("Annotation occurrence span is not reversible: " + label);
    }

    private static <T> List<T> typedList(Object raw, Class<T> type,
                                         String label, List<String> errors) {
        if (!(raw instanceof List<?> values)) {
            errors.add(label + " is not a typed list"); return List.of();
        }
        List<T> result = new ArrayList<>();
        for (Object value : values) {
            if (!type.isInstance(value)) errors.add(label + " contains an untyped value");
            else result.add(type.cast(value));
        }
        return result;
    }

    private record DeclarationReference(String fileId, String kind) { }
    private record StaticAnnotationReference(
            String fileId, JavaStaticSemanticsExtension.AnnotationTargetFact fact) { }

    private AuthoritativeModuleVisibility.Graph moduleVisibility(
            RepresentationBundle bundle, List<String> errors) {
        Map<String, String> modulePaths = new HashMap<>();
        Map<String, List<String>> dependencyEdges = new HashMap<>();
        bundle.buildUnits().forEach(unit -> {
            modulePaths.put(unit.id(), unit.modulePath());
            dependencyEdges.put(unit.id(), unit.dependencyEdges());
        });
        Map<String, String> rootModules = new HashMap<>();
        bundle.sourceRoots().forEach(root -> rootModules.put(root.id(), root.buildUnitId()));
        Map<String, String> fileRoots = new HashMap<>();
        bundle.sourceFiles().forEach(file -> fileRoots.put(file.id(), file.sourceRootId()));
        try {
            return AuthoritativeModuleVisibility.fromCanonical(
                    modulePaths, dependencyEdges, rootModules, fileRoots);
        } catch (IllegalArgumentException invalid) {
            errors.add("Canonical module visibility is invalid: " + invalid.getMessage());
            return null;
        }
    }

    private record ReferenceContext(
            Map<String, EntityRecord> entities,
            Map<String, Long> entityCounts,
            Map<String, SourceFileRecord> files,
            Map<String, SourceRootRecord> roots,
            Map<String, List<ScopeDecisionRecord>> fileDecisions,
            Map<String, List<ScopeDecisionRecord>> rootDecisions,
            Map<String, String> rootStates,
            Set<String> excludedRoots,
            AuthoritativeModuleVisibility.Graph visibility,
            String sourceFileId) {
        private ReferenceContext forSourceFile(String fileId) {
            return new ReferenceContext(entities, entityCounts, files, roots,
                    fileDecisions, rootDecisions, rootStates, excludedRoots,
                    visibility, fileId);
        }
    }
}
