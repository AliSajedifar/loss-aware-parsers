package org.mono2micro.parser.frontend.jdt;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.eclipse.jdt.core.compiler.IProblem;
import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.AbstractTypeDeclaration;
import org.eclipse.jdt.core.dom.AnnotatableType;
import org.eclipse.jdt.core.dom.Annotation;
import org.eclipse.jdt.core.dom.AnnotationTypeDeclaration;
import org.eclipse.jdt.core.dom.AnnotationTypeMemberDeclaration;
import org.eclipse.jdt.core.dom.AnonymousClassDeclaration;
import org.eclipse.jdt.core.dom.ArrayInitializer;
import org.eclipse.jdt.core.dom.Block;
import org.eclipse.jdt.core.dom.BlockComment;
import org.eclipse.jdt.core.dom.BodyDeclaration;
import org.eclipse.jdt.core.dom.BooleanLiteral;
import org.eclipse.jdt.core.dom.CharacterLiteral;
import org.eclipse.jdt.core.dom.ClassInstanceCreation;
import org.eclipse.jdt.core.dom.Comment;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.ConstructorInvocation;
import org.eclipse.jdt.core.dom.CreationReference;
import org.eclipse.jdt.core.dom.EnumConstantDeclaration;
import org.eclipse.jdt.core.dom.EnumDeclaration;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.jdt.core.dom.ExpressionMethodReference;
import org.eclipse.jdt.core.dom.FieldDeclaration;
import org.eclipse.jdt.core.dom.IBinding;
import org.eclipse.jdt.core.dom.IAnnotationBinding;
import org.eclipse.jdt.core.dom.IMemberValuePairBinding;
import org.eclipse.jdt.core.dom.IMethodBinding;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.IVariableBinding;
import org.eclipse.jdt.core.dom.Initializer;
import org.eclipse.jdt.core.dom.Javadoc;
import org.eclipse.jdt.core.dom.LineComment;
import org.eclipse.jdt.core.dom.MarkerAnnotation;
import org.eclipse.jdt.core.dom.MemberValuePair;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.MethodInvocation;
import org.eclipse.jdt.core.dom.MethodReference;
import org.eclipse.jdt.core.dom.Modifier;
import org.eclipse.jdt.core.dom.Name;
import org.eclipse.jdt.core.dom.NormalAnnotation;
import org.eclipse.jdt.core.dom.NullLiteral;
import org.eclipse.jdt.core.dom.NumberLiteral;
import org.eclipse.jdt.core.dom.RecordDeclaration;
import org.eclipse.jdt.core.dom.SimpleName;
import org.eclipse.jdt.core.dom.SingleMemberAnnotation;
import org.eclipse.jdt.core.dom.SingleVariableDeclaration;
import org.eclipse.jdt.core.dom.StringLiteral;
import org.eclipse.jdt.core.dom.SuperConstructorInvocation;
import org.eclipse.jdt.core.dom.SuperMethodInvocation;
import org.eclipse.jdt.core.dom.SuperMethodReference;
import org.eclipse.jdt.core.dom.ThisExpression;
import org.eclipse.jdt.core.dom.Type;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.eclipse.jdt.core.dom.TypeMethodReference;
import org.eclipse.jdt.core.dom.TypeLiteral;
import org.eclipse.jdt.core.dom.VariableDeclarationFragment;
import org.eclipse.jdt.core.dom.VariableDeclarationExpression;
import org.eclipse.jdt.core.dom.VariableDeclarationStatement;
import org.mono2micro.parser.contract.RequirementId;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.diagnostics.DiagnosticCode;
import org.mono2micro.parser.diagnostics.DiagnosticDisposition;
import org.mono2micro.parser.diagnostics.DiagnosticFactory;
import org.mono2micro.parser.diagnostics.DiagnosticRecord;
import org.mono2micro.parser.diagnostics.DiagnosticSeverity;
import org.mono2micro.parser.diagnostics.DiagnosticStage;
import org.mono2micro.parser.frontend.AnnotationCandidate;
import org.mono2micro.parser.frontend.AnnotationValueCandidate;
import org.mono2micro.parser.frontend.CommentCandidate;
import org.mono2micro.parser.frontend.DeclarationCandidate;
import org.mono2micro.parser.frontend.DeclarationKind;
import org.mono2micro.parser.frontend.InvocationCandidate;
import org.mono2micro.parser.frontend.InvocationKind;
import org.mono2micro.parser.frontend.JavaAnnotationSemanticsCandidate;
import org.mono2micro.parser.frontend.JavaAnnotationDefaultSemanticsCandidate;
import org.mono2micro.parser.frontend.JavaAnnotationOccurrenceCandidate;
import org.mono2micro.parser.frontend.JavaDeclarationSemanticsCandidate;
import org.mono2micro.parser.frontend.JavaInvocationSemanticsCandidate;
import org.mono2micro.parser.frontend.JavaStaticSemanticsCandidates;
import org.mono2micro.parser.frontend.JavaStructuralRelationCandidate;
import org.mono2micro.parser.frontend.LexicalCandidate;
import org.mono2micro.parser.frontend.NativeEvidenceKind;
import org.mono2micro.parser.frontend.NativeEvidenceSink;
import org.mono2micro.parser.frontend.NormalizationDrop;
import org.mono2micro.parser.frontend.NormalizedAnnotationValueCandidate;
import org.mono2micro.parser.frontend.ParseRequest;
import org.mono2micro.parser.frontend.ParseStatus;
import org.mono2micro.parser.frontend.ParsedUnit;
import org.mono2micro.parser.source.SourceSpan;

/** Maps one callback-scoped JDT CompilationUnit into neutral immutable observations. */
final class JdtUnitMapper {
    private static final Set<Integer> AMBIGUOUS_PROBLEM_IDS = problemIdsStartingWith("Ambiguous");
    private static final Set<Integer> UNRESOLVED_PROBLEM_IDS = unresolvedProblemIds();

    private final ParseRequest request;
    private final CompilationUnit compilationUnit;
    private final JdtSourceCoordinates coordinates;
    private final boolean resolutionRequested;
    private final boolean fieldsRequested;
    private final boolean annotationsRequested;
    private final boolean commentsRequested;
    private final boolean lexicalRequested;
    private final boolean invocationsRequested;
    private final AtomicLong tokens = new AtomicLong(1);
    private final List<NativeDeclaration> nativeDeclarations = new ArrayList<>();
    private final IdentityHashMap<ASTNode, NativeDeclaration> declarationsByNode = new IdentityHashMap<>();
    private final Map<Long, ResolutionResult<SymbolReference>> resolutions = new LinkedHashMap<>();
    private final List<NormalizationDrop> drops = new ArrayList<>();
    private final List<Annotation> nonBaseAnnotations = new ArrayList<>();
    private final Map<String, String> problemEvidenceReferences = new HashMap<>();
    private final NativeEvidenceSink nativeEvidenceSink;
    private final String localBindingScopeId;
    private final Set<String> ambiguousQualifiedNames;
    private final Map<String, String> binaryTypeOrigins;
    private final JdtPlatformReleaseSymbols platformSymbols;
    private final Map<InitializerKey, NativeDeclaration> initializerExecutables = new LinkedHashMap<>();
    private final List<JavaInvocationSemanticsCandidate> javaInvocationDetails = new ArrayList<>();

    private JdtResolutionMapper resolutionMapper;

    JdtUnitMapper(ParseRequest request, CompilationUnit compilationUnit, boolean resolutionRequested,
                  List<RequirementId> activeRequirements, NativeEvidenceSink nativeEvidenceSink,
                  String localBindingScopeId,
                  Set<String> ambiguousQualifiedNames, Map<String, String> binaryTypeOrigins,
                  JdtPlatformReleaseSymbols platformSymbols) {
        this.request = Objects.requireNonNull(request, "request");
        this.compilationUnit = Objects.requireNonNull(compilationUnit, "compilationUnit");
        this.nativeEvidenceSink = Objects.requireNonNull(nativeEvidenceSink, "nativeEvidenceSink");
        this.localBindingScopeId = Objects.requireNonNull(localBindingScopeId, "localBindingScopeId");
        this.ambiguousQualifiedNames = Set.copyOf(
                Objects.requireNonNull(ambiguousQualifiedNames, "ambiguousQualifiedNames"));
        this.binaryTypeOrigins = Map.copyOf(Objects.requireNonNull(binaryTypeOrigins, "binaryTypeOrigins"));
        this.platformSymbols = Objects.requireNonNull(platformSymbols, "platformSymbols");
        this.coordinates = new JdtSourceCoordinates(request.source());
        this.resolutionRequested = resolutionRequested;
        Set<String> requirements = activeRequirements.stream().map(RequirementId::value)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        this.fieldsRequested = requirements.contains("JPR-ENT-003");
        this.annotationsRequested = requirements.contains("JPR-ANN-001");
        this.commentsRequested = requirements.contains("JPR-LEX-002");
        this.lexicalRequested = requirements.contains("JPR-LEX-002");
        this.invocationsRequested = requirements.contains("JPR-REL-002")
                || requirements.contains("JPR-REL-004");
    }

    JdtMappedUnit map() { return map(false); }

    JdtMappedUnit map(boolean layeredAnnotationCoverage) {
        collectDeclarations();
        assignOwnersAndOrdinals();
        collectImplicitConstructors();
        collectImplicitEnumHelpers();
        Map<String, String> localDescriptors = localDescriptors();
        Map<String, Long> localReferenceDeclarationTokens = localReferenceDeclarationTokens();
        resolutionMapper = new JdtResolutionMapper(resolutionRequested, request.buildUnit().id(),
                request.source().fileId(), localBindingScopeId,
                localDescriptors, localReferenceDeclarationTokens,
                binaryTypeOrigins, platformSymbols, nativeEvidenceSink);
        List<DiagnosticRecord> diagnostics = diagnostics();
        List<DeclarationCandidate> declarations = declarationCandidates();
        List<InvocationCandidate> invocations = invocationCandidates();
        List<AnnotationCandidate> annotations = annotationCandidates();
        List<CommentCandidate> comments = commentCandidates();
        List<LexicalCandidate> lexical = lexicalCandidates();
        JavaStaticSemanticsCandidates javaSemantics = javaStaticSemanticsCandidates();
        for (Annotation annotation : nonBaseAnnotations) {
            if (!layeredAnnotationCoverage && (annotation.getParent() instanceof MemberValuePair
                    || annotation.getParent() instanceof Annotation)) continue;
            SourceSpan span = coordinates.safeSpan(annotation);
            boolean typed = span != null && javaSemantics.annotations().stream()
                    .anyMatch(value -> span.equals(value.span()));
            boolean nested = span != null && javaSemantics.annotationOccurrences().stream()
                    .anyMatch(value -> "NESTED_ANNOTATION".equals(value.exactKind()) && span.equals(value.span()));
            if (!layeredAnnotationCoverage || !typed && !nested)
                drop("annotation", annotation, "NO_NEUTRAL_DECLARATION_TARGET");
        }
        captureAstRecoverySummary();
        ParseStatus status = parseStatus(diagnostics, declarations);
        Map<String, Long> counts = Map.of(
                "declaration", (long) declarations.size() + countDrops("declaration"),
                "invocation", (long) invocations.size() + countDrops("invocation"),
                "annotation", (long) annotations.size() + countDrops("annotation"),
                "comment", (long) comments.size() + countDrops("comment"));
        String packageName = compilationUnit.getPackage() == null ? ""
                : compilationUnit.getPackage().getName().getFullyQualifiedName();
        ParsedUnit unit = new ParsedUnit(request.source().fileId(), packageName, status, declarations, invocations,
                annotations, comments, diagnostics, counts, drops, lexical, javaSemantics,
                IndependentJdtOccurrenceCensus.census(
                        request.buildUnit().id(), request.source(), compilationUnit,
                        fieldsRequested, lexicalRequested, invocationsRequested, commentsRequested),
                localReferenceDeclarationTokens);
        return new JdtMappedUnit(unit, resolutions, localDescriptors);
    }

    private long countDrops(String family) {
        return drops.stream().filter(value -> family.equals(value.family())).count();
    }

    private void collectDeclarations() {
        compilationUnit.accept(new ASTVisitor() {
            @Override public boolean visit(TypeDeclaration node) {
                addType(node, node.getName(), node.isInterface() ? DeclarationKind.INTERFACE : DeclarationKind.CLASS,
                        node.typeParameters().size(), List.of());
                return true;
            }
            @Override public boolean visit(EnumDeclaration node) {
                addType(node, node.getName(), DeclarationKind.ENUM, 0, List.of());
                return true;
            }
            @Override public boolean visit(RecordDeclaration node) {
                List<String> components = node.recordComponents().stream()
                        .map(value -> parameterType((SingleVariableDeclaration) value)).toList();
                addType(node, node.getName(), DeclarationKind.RECORD, node.typeParameters().size(), components);
                NativeDeclaration owner = declarationsByNode.get(node);
                for (Object value : node.recordComponents()) {
                    SingleVariableDeclaration component = (SingleVariableDeclaration) value;
                    boolean explicitAccessor = node.bodyDeclarations().stream()
                            .anyMatch(body -> body instanceof MethodDeclaration method
                                    && !method.isConstructor() && method.parameters().isEmpty()
                                    && method.getName().getIdentifier().equals(
                                    component.getName().getIdentifier()));
                    if (explicitAccessor) continue;
                    IMethodBinding binding = implicitRecordAccessorBinding(node, component);
                    NativeDeclaration accessor = NativeDeclaration.implicitRecordAccessor(
                            owner, component, binding);
                    accessor.token = tokens.getAndIncrement();
                    nativeDeclarations.add(accessor);
                }
                return true;
            }
            @Override public boolean visit(AnnotationTypeDeclaration node) {
                addType(node, node.getName(), DeclarationKind.ANNOTATION, 0, List.of());
                return true;
            }
            @Override public boolean visit(AnonymousClassDeclaration node) {
                if (node.getParent() instanceof ClassInstanceCreation creation) {
                    NativeDeclaration value = new NativeDeclaration(creation, null, DeclarationKind.CLASS,
                            creation.getType().toString(), List.of(), 0, false, null, List.of(), "ANONYMOUS");
                    add(value);
                    declarationsByNode.put(node, value);
                }
                return true;
            }
            @Override public boolean visit(MethodDeclaration node) {
                List<String> parameters = node.parameters().stream()
                        .map(value -> parameterType((SingleVariableDeclaration) value)).toList();
                if (node.isConstructor() && isCompactConstructor(node)) {
                    RecordDeclaration record = ancestor(node, RecordDeclaration.class);
                    if (record != null) parameters = record.recordComponents().stream()
                            .map(value -> parameterType((SingleVariableDeclaration) value)).toList();
                }
                add(new NativeDeclaration(node, node.getName(), node.isConstructor()
                        ? DeclarationKind.CONSTRUCTOR : DeclarationKind.METHOD, node.getName().getIdentifier(),
                        parameters, node.typeParameters().size(), node.isVarargs(),
                        node.getBody(), List.of(), "NOT_APPLICABLE"));
                return true;
            }
            @Override public boolean visit(AnnotationTypeMemberDeclaration node) {
                add(new NativeDeclaration(node, node.getName(), DeclarationKind.METHOD,
                        node.getName().getIdentifier(), List.of(), 0, false, null, List.of(), "NOT_APPLICABLE"));
                return true;
            }
            @Override public boolean visit(FieldDeclaration node) {
                if (node.fragments().stream().anyMatch(value ->
                        ((VariableDeclarationFragment) value).getInitializer() != null))
                    ensureInitializer(node, Modifier.isStatic(node.getModifiers()));
                if (!fieldsRequested) return true;
                for (Object value : node.fragments()) {
                    VariableDeclarationFragment fragment = (VariableDeclarationFragment) value;
                    String type = node.getType() + "[]".repeat(fragment.getExtraDimensions());
                    add(new NativeDeclaration(node, fragment.getName(), DeclarationKind.FIELD,
                            fragment.getName().getIdentifier(), List.of(), 0, false, null, List.of(),
                            "NOT_APPLICABLE", type, fragment));
                }
                return true;
            }
            @Override public boolean visit(EnumConstantDeclaration node) {
                ensureInitializer(node, true);
                if (fieldsRequested) add(new NativeDeclaration(node, node.getName(), DeclarationKind.FIELD,
                        node.getName().getIdentifier(), List.of(), 0, false, null, List.of(),
                        "NOT_APPLICABLE", enumTypeName(node), node));
                return true;
            }
            @Override public boolean visit(Initializer node) {
                ensureInitializer(node, Modifier.isStatic(node.getModifiers()));
                return true;
            }
        });
    }

    private NativeDeclaration ensureInitializer(ASTNode site, boolean staticInitializer) {
        NativeDeclaration owner = enclosingNativeType(site);
        if (owner == null) return null;
        InitializerKey key = new InitializerKey(owner.token, staticInitializer);
        return initializerExecutables.computeIfAbsent(key, ignored -> {
            String name = staticInitializer ? "$static_initializer" : "$instance_initializer";
            NativeDeclaration value = new NativeDeclaration(owner.spanNode, null, DeclarationKind.METHOD,
                    name, List.of(), 0, false, null, List.of(), "NOT_APPLICABLE", null,
                    owner.bindingNode, "LANGUAGE_SYNTHETIC", true);
            value.token = tokens.getAndIncrement();
            value.owner = owner;
            value.ordinal = staticInitializer ? 1 : 0;
            nativeDeclarations.add(value);
            return value;
        });
    }

    private NativeDeclaration enclosingNativeType(ASTNode node) {
        ASTNode current = node;
        while (current != null) {
            NativeDeclaration declaration = declarationsByNode.get(current);
            if (declaration != null && isTypeKind(declaration.kind)) return declaration;
            current = current.getParent();
        }
        return null;
    }

    private void addType(ASTNode node, SimpleName name, DeclarationKind kind, int typeParameters,
                         List<String> recordComponents) {
        add(new NativeDeclaration(node, name, kind, name.getIdentifier(), List.of(), typeParameters, false,
                null, recordComponents, typeNesting(node)));
    }

    private void add(NativeDeclaration value) {
        value.token = tokens.getAndIncrement();
        nativeDeclarations.add(value);
        declarationsByNode.put(value.identityNode, value);
    }

    private static boolean isTypeKind(DeclarationKind kind) {
        return switch (kind) {
            case CLASS, INTERFACE, ENUM, RECORD, ANNOTATION -> true;
            case METHOD, CONSTRUCTOR, FIELD -> false;
        };
    }

    private void assignOwnersAndOrdinals() {
        Map<Long, Integer> localTypeOrdinals = new HashMap<>();
        Map<Long, Integer> fieldOrdinals = new HashMap<>();
        for (NativeDeclaration value : nativeDeclarations) {
            if (value.owner != null && value.implicit) continue;
            boolean nestedType = isTypeKind(value.kind);
            ASTNode parent = value.identityNode.getParent();
            while (parent != null) {
                NativeDeclaration owner = declarationsByNode.get(parent);
                // A field is not a declaration scope that can enclose a type, so an anonymous type
                // written in a field initializer belongs to the element that declares the field.
                if (owner != null && owner != value
                        && !(nestedType && owner.kind == DeclarationKind.FIELD)) {
                    value.owner = owner;
                    break;
                }
                parent = parent.getParent();
            }
            if (value.kind == DeclarationKind.FIELD && value.owner != null)
                value.ordinal = fieldOrdinals.merge(value.owner.token, 1, Integer::sum) - 1;
            if (("LOCAL".equals(value.nesting) || "ANONYMOUS".equals(value.nesting)) && value.owner != null)
                value.ordinal = localTypeOrdinals.merge(value.owner.token, 1, Integer::sum) - 1;
        }
    }

    /**
     * Materializes source-language constructors before any binding alias is registered. JDT's
     * public default/canonical-constructor predicates provide the exact declaration binding; no
     * descriptor, requested target, or source-position inference participates in the join.
     */
    private void collectImplicitConstructors() {
        List<NativeDeclaration> types = nativeDeclarations.stream()
                .filter(value -> isTypeKind(value.kind))
                .sorted(Comparator.comparingLong(value -> value.token)).toList();
        for (NativeDeclaration type : types) {
            if ("ANONYMOUS".equals(type.nesting)) {
                collectAnonymousConstructor(type);
                continue;
            }
            if (type.kind == DeclarationKind.INTERFACE
                    || type.kind == DeclarationKind.ANNOTATION) continue;
            List<NativeDeclaration> constructors = nativeDeclarations.stream()
                    .filter(value -> value.kind == DeclarationKind.CONSTRUCTOR
                            && value.owner == type).toList();
            boolean missing = switch (type.kind) {
                case CLASS, ENUM -> constructors.isEmpty();
                case RECORD -> constructors.stream().noneMatch(value ->
                        value.parameterTypes.equals(type.recordComponentTypes));
                default -> false;
            };
            if (!missing) continue;

            IBinding typeBinding = declarationBinding(type);
            IMethodBinding implicitBinding = null;
            if (typeBinding instanceof ITypeBinding sourceType) {
                List<IMethodBinding> candidates = Arrays.stream(sourceType.getDeclaredMethods())
                        .filter(IMethodBinding::isConstructor)
                        .filter(value -> type.kind == DeclarationKind.RECORD
                                ? value.isCanonicalConstructor() : value.isDefaultConstructor())
                        .toList();
                if (candidates.size() > 1
                        || resolutionRequested && sourceType.isFromSource()
                        && candidates.size() != 1)
                    throw new IllegalStateException(
                            "JDT did not expose exactly one implicit constructor binding for a source type");
                if (candidates.size() == 1) implicitBinding = candidates.getFirst();
            }
            List<String> parameters = type.kind == DeclarationKind.RECORD
                    ? type.recordComponentTypes : List.of();
            NativeDeclaration constructor = NativeDeclaration.implicitConstructor(
                    type, parameters, implicitBinding);
            constructor.token = tokens.getAndIncrement();
            nativeDeclarations.add(constructor);
        }
    }

    /** JLS-defined methods belong to their source enum, without authored bodies or spans. */
    private void collectImplicitEnumHelpers() {
        for (NativeDeclaration type : List.copyOf(nativeDeclarations)) {
            if (type.kind != DeclarationKind.ENUM || !(type.bindingNode instanceof EnumDeclaration)) continue;
            ITypeBinding owner = declarationBinding(type) instanceof ITypeBinding value ? value : null;
            for (String name : List.of("values", "valueOf")) {
                List<String> parameters = name.equals("values") ? List.of() : List.of("java.lang.String");
                IMethodBinding binding = null;
                if (owner != null && !owner.isRecovered()) {
                    var candidates = Arrays.stream(owner.getDeclaredMethods())
                            .filter(value -> enumHelper(value, name, owner)).toList();
                    if (candidates.size() == 1) binding = candidates.getFirst().getMethodDeclaration();
                }
                // Language membership follows from the enum syntax. Only a verified native
                // declaration binding may provide an alias used to resolve a call.
                NativeDeclaration helper = new NativeDeclaration(type.spanNode, null, DeclarationKind.METHOD,
                        name, parameters, 0, false, null, List.of(), "NOT_APPLICABLE",
                        null, null, "LANGUAGE_IMPLICIT", true, binding);
                helper.owner = type; helper.token = tokens.getAndIncrement(); nativeDeclarations.add(helper);
                if (binding != null) nativeEvidenceSink.record(NativeEvidenceKind.NATIVE_HANDLE_REFERENCE,
                        "JLS 8.9.3 source-owned implicit enum helper", Map.of(
                                "bindingKey", binding.getKey(), "ownerBindingKey", owner.getKey(),
                                "returnType", binding.getReturnType().getQualifiedName(),
                                "parameterTypes", parameters.toString(), "sourceFileId", request.source().fileId()));
            }
        }
    }

    private boolean enumHelper(IMethodBinding method, String name, ITypeBinding owner) {
        if (method.isRecovered() || method.isConstructor() || !method.getName().equals(name)
                || !Modifier.isStatic(method.getModifiers()) || !Modifier.isPublic(method.getModifiers())
                || !owner.isEqualTo(method.getDeclaringClass())) return false;
        ITypeBinding result = method.getReturnType();
        return name.equals("values") ? method.getParameterTypes().length == 0 && result.isArray()
                && result.getDimensions() == 1 && owner.isEqualTo(result.getElementType())
                : method.getParameterTypes().length == 1 && owner.isEqualTo(result)
                && "java.lang.String".equals(method.getParameterTypes()[0].getQualifiedName());
    }

    /** Source-owned allocation constructor; never a superclass/interface substitute. */
    private void collectAnonymousConstructor(NativeDeclaration type) {
        if (!resolutionRequested || !(type.bindingNode instanceof ClassInstanceCreation creation)) return;
        ITypeBinding owner = creation.resolveTypeBinding();
        IMethodBinding binding = creation.resolveConstructorBinding();
        if (owner == null || owner.isRecovered() || !owner.isAnonymous()
                || binding == null || binding.isRecovered() || !binding.isConstructor()
                || binding.getDeclaringClass() == null
                || !owner.isEqualTo(binding.getDeclaringClass())
                || binding.getKey() == null || binding.getKey().isBlank()) return;
        ITypeBinding[] parameterBindings = binding.getParameterTypes();
        if (Arrays.stream(parameterBindings).anyMatch(value -> value == null || value.isRecovered())) return;
        List<String> parameters = Arrays.stream(parameterBindings)
                .map(this::bindingDescriptor).toList();
        NativeDeclaration constructor = NativeDeclaration.implicitConstructor(type, parameters, binding);
        constructor.token = tokens.getAndIncrement();
        nativeDeclarations.add(constructor);
        nativeEvidenceSink.record(NativeEvidenceKind.NATIVE_HANDLE_REFERENCE,
                "Verified source-owned language-implicit anonymous allocation constructor", Map.of(
                        "constructorBindingKey", binding.getKey(),
                        "anonymousTypeBindingKey", owner.getKey(),
                        "parameterTypes", parameters.toString(),
                        "varargs", Boolean.toString(binding.isVarargs()),
                        "sourceFileId", request.source().fileId(),
                        "creationStartUtf16", Integer.toString(creation.getStartPosition()),
                        "creationLengthUtf16", Integer.toString(creation.getLength()),
                        "enclosingExpression", creation.getExpression() == null
                                ? "IMPLICIT_LEXICAL_CONTEXT" : creation.getExpression().toString()));
    }

    private IMethodBinding implicitRecordAccessorBinding(
            RecordDeclaration record, SingleVariableDeclaration component) {
        ITypeBinding recordBinding = record.resolveBinding();
        IVariableBinding componentBinding = component.resolveBinding();
        if (recordBinding == null) return null;
        List<IMethodBinding> candidates = Arrays.stream(recordBinding.getDeclaredMethods())
                .filter(value -> !value.isConstructor())
                .filter(IMethodBinding::isSyntheticRecordMethod)
                .filter(value -> value.getName().equals(component.getName().getIdentifier()))
                .filter(value -> value.getParameterTypes().length == 0)
                .filter(value -> componentBinding == null
                        || value.getReturnType().isEqualTo(componentBinding.getType()))
                .toList();
        if (candidates.size() > 1
                || resolutionRequested && recordBinding.isFromSource()
                && candidates.size() != 1)
            throw new IllegalStateException(
                    "JDT did not expose exactly one implicit record-accessor binding");
        return candidates.isEmpty() ? null : candidates.getFirst().getMethodDeclaration();
    }

    private Map<String, String> localDescriptors() {
        Map<String, String> descriptors = new HashMap<>();
        for (NativeDeclaration declaration : nativeDeclarations) {
            String syntax = syntacticDescriptor(declaration);
            IBinding binding = declarationBinding(declaration);
            if (binding != null) descriptors.put(bindingDescriptor(binding),
                    syntax == null ? bindingDescriptor(binding) : syntax);
            if (syntax != null) descriptors.put(syntax, syntax);
        }
        return Map.copyOf(descriptors);
    }

    /**
     * Registers every exact JDT alias view of each declaration in this unit against that
     * declaration's callback-local token. A use site elsewhere in the run may legitimately present
     * a different authoritative view of the same synthetic constructor, so all views are recorded
     * here, where the exact declaration identity is still available. Two declarations that claim
     * one alias fail closed rather than letting either win by order.
     */
    private Map<String, Long> localReferenceDeclarationTokens() {
        Map<String, Long> tokensByReference = new HashMap<>();
        for (NativeDeclaration declaration : nativeDeclarations) {
            IBinding binding = declarationBinding(declaration);
            if (binding == null) continue;
            for (String referenceId : JdtResolutionMapper.exactLocalReferenceIds(
                    localBindingScopeId, binding)) {
                Long previous = tokensByReference.putIfAbsent(referenceId, declaration.token);
                if (previous != null && previous.longValue() != declaration.token)
                    throw new IllegalStateException(
                            "JDT declaration binding key maps to multiple callback-local tokens");
            }
        }
        return Map.copyOf(tokensByReference);
    }

    private List<DeclarationCandidate> declarationCandidates() {
        List<DeclarationCandidate> output = new ArrayList<>();
        for (NativeDeclaration value : nativeDeclarations) {
            SourceSpan span = value.implicit ? null : coordinates.safeSpan(value.spanNode);
            if (!value.implicit && span == null) {
                drop("declaration", value.spanNode, "JDT_RANGE_UNAVAILABLE");
                continue;
            }
            SourceSpan bodySpan = value.implicit ? null : coordinates.safeSpan(value.bodyNode);
            String simpleName = value.nesting.equals("ANONYMOUS") || value.nameNode == null
                    ? value.name : value.nameNode.getIdentifier();
            output.add(new DeclarationCandidate(value.token, value.kind, simpleName,
                    value.owner == null ? null : value.owner.token, value.parameterTypes,
                    value.typeParameterCount, value.varargs, span, bodySpan, value.provenance, value.nesting,
                    value.implicit, value.ordinal, value.declaredTypeSyntax, value.recordComponentTypes));
            if (value.kind == DeclarationKind.FIELD) {
                IBinding binding = declarationBinding(value);
                ITypeBinding type = binding instanceof IVariableBinding variable ? variable.getType() : null;
                resolutions.put(value.token, resolution(type, value.declaredTypeSyntax, "TYPE", null, value.spanNode));
            }
        }
        return output;
    }

    private List<InvocationCandidate> invocationCandidates() {
        if (!invocationsRequested) return List.of();
        List<InvocationCandidate> output = new ArrayList<>();
        compilationUnit.accept(new ASTVisitor() {
            @Override public boolean visit(MethodInvocation node) {
                IMethodBinding binding = node.resolveMethodBinding();
                addInvocation(output, node, InvocationKind.METHOD_CALL, node.getName().getIdentifier(),
                        node.arguments().size(), node.getExpression(), binding,
                        node.getExpression() == null ? implicitMethodReceiver(node, binding)
                                : node.getExpression().resolveTypeBinding());
                return true;
            }
            @Override public boolean visit(SuperMethodInvocation node) {
                IMethodBinding binding = node.resolveMethodBinding();
                addInvocation(output, node, InvocationKind.METHOD_CALL, node.getName().getIdentifier(),
                        node.arguments().size(), null, binding, declaringType(binding, enclosingType(node)));
                return true;
            }
            @Override public boolean visit(ClassInstanceCreation node) {
                addInvocation(output, node, InvocationKind.CONSTRUCTOR_CALL, node.getType().toString(),
                        node.arguments().size(), node.getExpression(), node.resolveConstructorBinding(),
                        node.getType().resolveBinding());
                return true;
            }
            @Override public boolean visit(EnumConstantDeclaration node) {
                addInvocation(output, node, InvocationKind.CONSTRUCTOR_CALL, enumTypeName(node),
                        node.arguments().size(), null, node.resolveConstructorBinding(), enclosingType(node));
                return true;
            }
            @Override public boolean visit(ConstructorInvocation node) {
                addInvocation(output, node, InvocationKind.CONSTRUCTOR_CALL, "this",
                        node.arguments().size(), null, node.resolveConstructorBinding(), enclosingType(node));
                return true;
            }
            @Override public boolean visit(SuperConstructorInvocation node) {
                IMethodBinding binding = node.resolveConstructorBinding();
                addInvocation(output, node, InvocationKind.CONSTRUCTOR_CALL, "super",
                        node.arguments().size(), node.getExpression(), binding,
                        declaringType(binding, enclosingType(node)));
                return true;
            }
            @Override public boolean visit(ExpressionMethodReference node) {
                addInvocation(output, node, InvocationKind.METHOD_REFERENCE, node.getName().getIdentifier(), 0,
                        node.getExpression(), node.resolveMethodBinding(), node.getExpression().resolveTypeBinding());
                return true;
            }
            @Override public boolean visit(TypeMethodReference node) {
                addInvocation(output, node, InvocationKind.METHOD_REFERENCE, node.getName().getIdentifier(), 0,
                        node.getType(), node.resolveMethodBinding(), node.getType().resolveBinding());
                return true;
            }
            @Override public boolean visit(SuperMethodReference node) {
                IMethodBinding binding = node.resolveMethodBinding();
                addInvocation(output, node, InvocationKind.METHOD_REFERENCE, node.getName().getIdentifier(), 0,
                        null, binding, declaringType(binding, enclosingType(node)));
                return true;
            }
            @Override public boolean visit(CreationReference node) {
                addInvocation(output, node, InvocationKind.METHOD_REFERENCE, "new", 0, node.getType(),
                        node.resolveMethodBinding(), node.getType().resolveBinding());
                return true;
            }
        });
        return output;
    }

    private ITypeBinding implicitMethodReceiver(ASTNode node, IMethodBinding binding) {
        if (binding != null && Modifier.isStatic(binding.getModifiers()))
            return declaringType(binding, enclosingType(node));
        return enclosingType(node);
    }

    private ITypeBinding declaringType(IMethodBinding binding, ITypeBinding fallback) {
        return binding == null || binding.getDeclaringClass() == null ? fallback : binding.getDeclaringClass();
    }

    private void addInvocation(List<InvocationCandidate> output, ASTNode node, InvocationKind kind,
                               String lexicalName, int argumentCount, ASTNode receiver, IMethodBinding binding,
                               ITypeBinding receiverType) {
        NativeDeclaration caller = nearestExecutable(node);
        SourceSpan span = coordinates.safeSpan(node);
        if (caller == null || span == null) {
            drop("invocation", node, caller == null ? "NO_EXECUTABLE_OWNER" : "JDT_RANGE_UNAVAILABLE");
            return;
        }
        long token = tokens.getAndIncrement();
        String lexicalDescriptor = request.source().slice(span);
        SourceSpan receiverSpan = coordinates.safeSpan(receiver);
        output.add(new InvocationCandidate(token, kind, caller.token, lexicalDescriptor, lexicalName, span,
                receiverSpan, argumentCount));
        String exactKind = switch (node) {
            case CreationReference ignored -> "CONSTRUCTOR_REFERENCE";
            case MethodReference ignored -> "METHOD_REFERENCE";
            case ConstructorInvocation ignored -> "EXPLICIT_CONSTRUCTOR_INVOCATION";
            case SuperConstructorInvocation ignored -> "EXPLICIT_CONSTRUCTOR_INVOCATION";
            case ClassInstanceCreation ignored -> "CONSTRUCTOR_INVOCATION";
            case EnumConstantDeclaration ignored -> "ENUM_CONSTANT_CONSTRUCTION";
            default -> "METHOD_INVOCATION";
        };
        ASTNode typeNode = switch (node) {
            case ClassInstanceCreation creation -> creation.getType();
            case CreationReference reference -> reference.getType();
            case EnumConstantDeclaration constant -> constant.getName();
            default -> null;
        };
        SourceSpan typeSpan = coordinates.safeSpan(typeNode);
        String constructedType = typeSpan == null ? null : request.source().slice(typeSpan);
        javaInvocationDetails.add(new JavaInvocationSemanticsCandidate(token, exactKind,
                constructedType, typeSpan));
        resolutions.put(token, resolution(binding, lexicalDescriptor, "EXECUTABLE", receiverType, node));
    }

    private List<AnnotationCandidate> annotationCandidates() {
        if (!annotationsRequested) return List.of();
        List<AnnotationCandidate> output = new ArrayList<>();
        compilationUnit.accept(new ASTVisitor() {
            @Override public boolean visit(MarkerAnnotation node) { addAnnotation(output, node); return true; }
            @Override public boolean visit(SingleMemberAnnotation node) { addAnnotation(output, node); return true; }
            @Override public boolean visit(NormalAnnotation node) { addAnnotation(output, node); return true; }
        });
        return output;
    }

    private void addAnnotation(List<AnnotationCandidate> output, Annotation node) {
        NativeDeclaration target = annotationTarget(node);
        if (target == null) {
            nonBaseAnnotations.add(node);
            return;
        }
        SourceSpan span = coordinates.safeSpan(node);
        if (span == null) {
            drop("annotation", node, "JDT_RANGE_UNAVAILABLE");
            return;
        }
        long token = tokens.getAndIncrement();
        IAnnotationBinding binding = resolutionRequested ? node.resolveAnnotationBinding() : null;
        List<AnnotationValueCandidate> values = annotationValues(node, binding);
        output.add(new AnnotationCandidate(token, target.token, span, values));
        resolutions.put(token, resolution(binding == null ? null : binding.getAnnotationType(),
                node.getTypeName().getFullyQualifiedName(), "ANNOTATION_TYPE", null, node));
    }

    private List<AnnotationValueCandidate> annotationValues(Annotation syntax, IAnnotationBinding binding) {
        Map<String, Expression> explicit = explicitValues(syntax);
        Map<String, ValueInput> inputs = new LinkedHashMap<>();
        if (binding != null) {
            for (IMemberValuePairBinding pair : binding.getAllMemberValuePairs()) {
                String name = pair.getName();
                inputs.put(name, new ValueInput(name, explicit.get(name), pair.getValue(), pair));
            }
        }
        explicit.forEach((name, expression) ->
                inputs.putIfAbsent(name, new ValueInput(name, expression, null, null)));
        return inputs.values().stream().sorted(Comparator.comparing(ValueInput::name))
                .map(this::annotationValue).toList();
    }

    private AnnotationValueCandidate annotationValue(ValueInput input) {
        long token = tokens.getAndIncrement();
        Expression expression = input.expression();
        NormalizedAnnotationValueCandidate normalized = expression != null
                ? normalizedExpression(expression) : normalizedBindingValue(input.bindingValue());
        String valueKind = valueKind(normalized);
        String origin = expression == null ? "DEFAULT" : "EXPLICIT";
        String raw = expression == null ? null : request.source().slice(coordinates.span(expression));
        ResolutionResult<SymbolReference> result;
        if (!resolutionRequested) {
            result = ResolutionResult.notAttempted("PROFILE_NOT_REQUESTED");
        } else if (normalized instanceof NormalizedAnnotationValueCandidate.Array) {
            result = resolutionMapper.notApplicable(descriptorForValue(input), "AGGREGATE_VALUE");
        } else {
            IBinding target = valueTarget(input);
            result = resolution(target, descriptorForValue(input), "ANNOTATION_VALUE", null,
                    expression == null ? compilationUnit : expression);
        }
        resolutions.put(token, result);
        SourceSpan valueSpan = expression == null ? null : coordinates.safeSpan(expression);
        SourceSpan memberSpan = expression != null && expression.getParent() instanceof MemberValuePair pair
                ? coordinates.safeSpan(pair.getName()) : null;
        String syntheticMemberAnchor = expression != null
                && expression.getParent() instanceof SingleMemberAnnotation ? "SINGLE_MEMBER" : null;
        return new AnnotationValueCandidate(input.name(), valueKind, raw, normalized, origin, token,
                sourceKind(expression, valueKind), memberSpan, valueSpan, syntheticMemberAnchor);
    }

    private String sourceKind(Expression expression, String fallback) {
        if (expression == null) return fallback;
        if (expression instanceof ArrayInitializer) return "ARRAY";
        if (expression instanceof Annotation) return "NESTED_ANNOTATION";
        if (expression instanceof TypeLiteral) return "CLASS_LITERAL";
        if (expression instanceof StringLiteral || expression instanceof CharacterLiteral
                || expression instanceof BooleanLiteral || expression instanceof NumberLiteral
                || expression instanceof NullLiteral) return "LITERAL";
        if (expression instanceof Name) return "ENUM_OR_CONSTANT";
        return "EXPRESSION";
    }

    private IBinding valueTarget(ValueInput input) {
        Expression expression = input.expression();
        if (expression instanceof TypeLiteral type) return type.getType().resolveBinding();
        if (expression instanceof Annotation annotation) return annotation.resolveAnnotationBinding() == null
                ? null : annotation.resolveAnnotationBinding().getAnnotationType();
        if (expression instanceof Name name) return name.resolveBinding();
        // IAnnotationBinding also implements IBinding. A default nested annotation denotes
        // its annotation type; passing the annotation binding itself loses that type owner.
        if (input.bindingValue() instanceof IAnnotationBinding annotation) return annotation.getAnnotationType();
        if (input.bindingValue() instanceof IBinding binding) return binding;
        return input.pair() == null ? null : input.pair().getMethodBinding();
    }

    private String descriptorForValue(ValueInput input) {
        IBinding binding = valueTarget(input);
        if (binding != null) return bindingDescriptor(binding);
        if (input.pair() != null && input.pair().getMethodBinding() != null)
            return bindingDescriptor(input.pair().getMethodBinding());
        return input.expression() == null ? input.name() : input.expression().toString();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Expression> explicitValues(Annotation annotation) {
        Map<String, Expression> result = new LinkedHashMap<>();
        if (annotation instanceof SingleMemberAnnotation single) result.put("value", single.getValue());
        if (annotation instanceof NormalAnnotation normal) {
            for (MemberValuePair pair : (List<MemberValuePair>) (List<?>) normal.values())
                result.put(pair.getName().getIdentifier(), pair.getValue());
        }
        return result;
    }

    private NormalizedAnnotationValueCandidate normalizedExpression(Expression expression) {
        if (expression instanceof ArrayInitializer array)
            return new NormalizedAnnotationValueCandidate.Array(array.expressions().stream()
                    .map(value -> normalizedExpression((Expression) value)).toList());
        if (expression instanceof Annotation annotation) {
            IAnnotationBinding binding = resolutionRequested ? annotation.resolveAnnotationBinding() : null;
            SymbolReference type = binding == null
                    ? new SymbolReference.Unresolved(annotation.getTypeName().getFullyQualifiedName(), "ANNOTATION_TYPE")
                    : resolutionMapper.reference(binding.getAnnotationType());
            return new NormalizedAnnotationValueCandidate.NestedAnnotation(type,
                    annotationValues(annotation, binding));
        }
        if (expression instanceof TypeLiteral literal) {
            ITypeBinding binding = resolutionRequested ? literal.getType().resolveBinding() : null;
            SymbolReference type = binding == null
                    ? new SymbolReference.Unresolved(literal.getType().toString(), "TYPE")
                    : resolutionMapper.reference(binding);
            return new NormalizedAnnotationValueCandidate.ClassLiteral(type);
        }
        if (expression instanceof Name name) {
            IBinding binding = resolutionRequested ? name.resolveBinding() : null;
            if (binding instanceof IVariableBinding variable && variable.isEnumConstant()) {
                SymbolReference type = resolutionMapper.reference(variable.getDeclaringClass());
                return new NormalizedAnnotationValueCandidate.EnumConstant(type, variable.getName());
            }
            if (binding instanceof IVariableBinding variable && variable.getConstantValue() != null) {
                return new NormalizedAnnotationValueCandidate.Constant(resolutionMapper.reference(variable),
                        literal(variable.getConstantValue(), expression));
            }
        }
        Object constant = expression.resolveConstantExpressionValue();
        if (constant != null) return literal(constant, expression);
        return literal(expression.toString(), expression);
    }

    private NormalizedAnnotationValueCandidate normalizedBindingValue(Object value) {
        if (value instanceof Object[] array)
            return new NormalizedAnnotationValueCandidate.Array(Arrays.stream(array)
                    .map(this::normalizedBindingValue).toList());
        if (value instanceof IVariableBinding variable && variable.isEnumConstant())
            return new NormalizedAnnotationValueCandidate.EnumConstant(
                    resolutionMapper.reference(variable.getDeclaringClass()), variable.getName());
        if (value instanceof IVariableBinding variable && variable.getConstantValue() != null)
            return new NormalizedAnnotationValueCandidate.Constant(resolutionMapper.reference(variable),
                    literal(variable.getConstantValue(), null));
        if (value instanceof ITypeBinding type)
            return new NormalizedAnnotationValueCandidate.ClassLiteral(resolutionMapper.reference(type));
        if (value instanceof IAnnotationBinding annotation)
            return new NormalizedAnnotationValueCandidate.NestedAnnotation(
                    resolutionMapper.reference(annotation.getAnnotationType()), nestedAnnotationValues(annotation));
        return literal(value == null ? "<unresolved>" : value, null);
    }

    private List<AnnotationValueCandidate> nestedAnnotationValues(IAnnotationBinding binding) {
        List<AnnotationValueCandidate> result = new ArrayList<>();
        for (IMemberValuePairBinding pair : binding.getAllMemberValuePairs())
            result.add(annotationValue(new ValueInput(pair.getName(), null, pair.getValue(), pair)));
        return result.stream().sorted(Comparator.comparing(AnnotationValueCandidate::memberName)).toList();
    }

    private NormalizedAnnotationValueCandidate.Literal literal(Object value, Expression expression) {
        String kind;
        String canonical;
        if (value instanceof Boolean) { kind = "BOOLEAN"; canonical = value.toString(); }
        else if (value instanceof Character character) { kind = "CHAR"; canonical = character.toString(); }
        else if (value instanceof Byte || value instanceof Short || value instanceof Integer) {
            kind = "INT"; canonical = value.toString();
        } else if (value instanceof Long) { kind = "LONG"; canonical = value.toString(); }
        else if (value instanceof Float) { kind = "FLOAT"; canonical = canonicalDecimal(value.toString()); }
        else if (value instanceof Double) { kind = "DOUBLE"; canonical = canonicalDecimal(value.toString()); }
        else if (expression instanceof CharacterLiteral character) {
            kind = "CHAR"; canonical = Character.toString(character.charValue());
        } else if (expression instanceof StringLiteral string) {
            kind = "STRING"; canonical = string.getLiteralValue();
        } else if (expression instanceof BooleanLiteral bool) {
            kind = "BOOLEAN"; canonical = Boolean.toString(bool.booleanValue());
        } else if (expression instanceof NumberLiteral number) {
            kind = "NUMBER"; canonical = number.getToken().replace("_", "");
        } else if (expression instanceof NullLiteral) {
            kind = "NULL"; canonical = "null";
        } else { kind = "STRING"; canonical = value.toString(); }
        return new NormalizedAnnotationValueCandidate.Literal(kind, canonical);
    }

    private String canonicalDecimal(String value) {
        if (value.equals("NaN") || value.endsWith("Infinity")) return value;
        return new BigDecimal(value).stripTrailingZeros().toPlainString();
    }

    private String valueKind(NormalizedAnnotationValueCandidate value) {
        return switch (value) {
            case NormalizedAnnotationValueCandidate.Literal ignored -> "LITERAL";
            case NormalizedAnnotationValueCandidate.EnumConstant ignored -> "ENUM";
            case NormalizedAnnotationValueCandidate.ClassLiteral ignored -> "CLASS_LITERAL";
            case NormalizedAnnotationValueCandidate.Array ignored -> "ARRAY";
            case NormalizedAnnotationValueCandidate.NestedAnnotation ignored -> "NESTED_ANNOTATION";
            case NormalizedAnnotationValueCandidate.Constant ignored -> "CONSTANT";
        };
    }

    private List<CommentCandidate> commentCandidates() {
        if (!commentsRequested) return List.of();
        List<CommentCandidate> output = new ArrayList<>();
        @SuppressWarnings("unchecked") List<Comment> comments = compilationUnit.getCommentList();
        for (Comment comment : comments) {
            SourceSpan span = coordinates.safeSpan(comment);
            if (span == null) {
                drop("comment", comment, "JDT_RANGE_UNAVAILABLE");
                continue;
            }
            NativeDeclaration docTarget = comment instanceof Javadoc ? javadocTarget((Javadoc) comment) : null;
            NativeDeclaration containment = docTarget == null ? containmentOwner(comment) : null;
            List<Long> adjacency = docTarget != null ? List.of(docTarget.token) : adjacencyTargets(comment, containment);
            String association = docTarget != null ? "OWNED" : containment == null ? "FILE_OWNED"
                    : adjacency.isEmpty() ? "OWNED" : "AMBIGUOUS";
            String kind = comment instanceof Javadoc ? "JAVADOC"
                    : comment instanceof LineComment ? "LINE"
                    : comment instanceof BlockComment ? "BLOCK" : "BLOCK";
            output.add(new CommentCandidate(tokens.getAndIncrement(), span, kind,
                    containment == null ? null : containment.token, docTarget == null ? null : docTarget.token,
                    adjacency, association));
        }
        return output;
    }

    private NativeDeclaration javadocTarget(Javadoc comment) {
        ASTNode parent = comment.getParent();
        return parent == null ? null : declarationForNode(parent);
    }

    private NativeDeclaration containmentOwner(Comment comment) {
        int start = comment.getStartPosition();
        int end = start + comment.getLength();
        return nativeDeclarations.stream().filter(value -> {
            int ownerStart = value.spanNode.getStartPosition();
            int ownerEnd = ownerStart + value.spanNode.getLength();
            return ownerStart <= start && ownerEnd >= end;
        }).min(Comparator.comparingInt(value -> value.spanNode.getLength())).orElse(null);
    }

    private List<Long> adjacencyTargets(Comment comment, NativeDeclaration containment) {
        if (containment == null) return List.of();
        int end = comment.getStartPosition() + comment.getLength();
        NativeDeclaration next = nativeDeclarations.stream()
                .filter(value -> value.owner == containment && value.spanNode.getStartPosition() >= end)
                .min(Comparator.comparingInt(value -> value.spanNode.getStartPosition())).orElse(null);
        if (next == null) return List.of();
        String between = request.source().text().substring(end, next.spanNode.getStartPosition());
        return between.isBlank() ? List.of(next.token) : List.of();
    }

    private List<LexicalCandidate> lexicalCandidates() {
        if (!lexicalRequested) return List.of();
        List<LexicalCandidate> output = new ArrayList<>();
        for (NativeDeclaration declaration : nativeDeclarations) {
            if (declaration.implicit || declaration.nameNode == null
                    || declaration.nesting.equals("ANONYMOUS")) continue;
            SourceSpan span = coordinates.safeSpan(declaration.nameNode);
            if (span == null) continue;
            String role = switch (declaration.kind) {
                case CLASS, INTERFACE, ENUM, RECORD, ANNOTATION -> "TYPE";
                case METHOD, CONSTRUCTOR -> "METHOD";
                case FIELD -> "FIELD";
            };
            output.add(new LexicalCandidate(declaration.token, role, span));
        }
        compilationUnit.accept(new ASTVisitor() {
            @Override public boolean visit(SingleVariableDeclaration node) {
                NativeDeclaration executable = nearestExecutable(node);
                if (executable == null) return true;
                String role = node.getParent() instanceof MethodDeclaration ? "PARAMETER" : "LOCAL";
                SourceSpan span = coordinates.safeSpan(node.getName());
                if (span != null) output.add(new LexicalCandidate(executable.token, role, span));
                return true;
            }
            @Override public boolean visit(VariableDeclarationFragment node) {
                if (node.getParent() instanceof FieldDeclaration) return true;
                NativeDeclaration executable = nearestExecutable(node);
                SourceSpan span = coordinates.safeSpan(node.getName());
                if (executable != null && span != null)
                    output.add(new LexicalCandidate(executable.token, "LOCAL", span));
                return true;
            }
        });
        return output;
    }

    private JavaStaticSemanticsCandidates javaStaticSemanticsCandidates() {
        List<JavaDeclarationSemanticsCandidate> declarationFacts = new ArrayList<>();
        List<JavaStructuralRelationCandidate> relationFacts = new ArrayList<>();
        List<JavaAnnotationSemanticsCandidate> annotationFacts = new ArrayList<>();
        List<JavaAnnotationDefaultSemanticsCandidate> annotationDefaults = new ArrayList<>();
        List<JavaAnnotationOccurrenceCandidate> annotationOccurrences = new ArrayList<>();
        Map<Long, Annotation> annotationSyntaxByToken = new HashMap<>();
        IdentityHashMap<ASTNode, Long> semanticTokens = new IdentityHashMap<>();
        IdentityHashMap<Type, Boolean> specializedTypes = new IdentityHashMap<>();

        for (NativeDeclaration declaration : nativeDeclarations) {
            String kind = switch (declaration.kind) {
                case CLASS, INTERFACE, ENUM, RECORD, ANNOTATION -> "TYPE_DETAIL";
                case METHOD, CONSTRUCTOR -> "EXECUTABLE_DETAIL";
                case FIELD -> "FIELD_DETAIL";
            };
            SourceSpan span = declaration.implicit ? null : coordinates.safeSpan(declaration.spanNode);
            SourceSpan nameSpan = declaration.implicit ? null : coordinates.safeSpan(declaration.nameNode);
            String returnType = null;
            SourceSpan returnTypeSpan = null;
            if (declaration.bindingNode instanceof MethodDeclaration method && !method.isConstructor()
                    && method.getReturnType2() != null) {
                returnTypeSpan = coordinates.safeSpan(method.getReturnType2());
                if (returnTypeSpan != null) returnType = request.source().slice(returnTypeSpan);
            }
            if (declaration.bindingNode instanceof AnnotationTypeMemberDeclaration member) {
                returnTypeSpan = coordinates.safeSpan(member.getType());
                if (returnTypeSpan != null) returnType = request.source().slice(returnTypeSpan);
            }
            int modifiers = effectiveModifiers(declaration);
            declarationFacts.add(new JavaDeclarationSemanticsCandidate(declaration.token, declaration.token,
                    declaration.owner == null ? null : declaration.owner.token, kind, declaration.name,
                    declaration.declaredTypeSyntax, returnType, returnTypeSpan, visibility(modifiers),
                    modifierNames(modifiers), span, nameSpan, declaration.implicit, declaration.ordinal));
            boolean languageSynthetic = declaration.implicit
                    && "LANGUAGE_SYNTHETIC".equals(declaration.provenance);
            if (!languageSynthetic && declaration.identityNode != null)
                semanticTokens.put(declaration.identityNode, declaration.token);
            if (!languageSynthetic && declaration.bindingNode != null)
                semanticTokens.put(declaration.bindingNode, declaration.token);

        }

        Map<Long, Integer> extensionOrdinals = new HashMap<>();
        compilationUnit.accept(new ASTVisitor() {
            @Override public boolean visit(org.eclipse.jdt.core.dom.TypeParameter node) {
                NativeDeclaration owner = declarationsByNode.get(node.getParent());
                if (owner == null) return true;
                long token = tokens.getAndIncrement();
                semanticTokens.put(node, token);
                var binding = resolutionRequested ? node.resolveBinding() : null;
                String alias = null;
                String erasure = null;
                if (binding != null && binding.isTypeVariable() && !binding.isRecovered()) {
                    IBinding nativeOwner = binding.getDeclaringMethod() != null
                            ? binding.getDeclaringMethod() : binding.getDeclaringClass();
                    IBinding authoredOwner = declarationBinding(owner);
                    if (nativeOwner != null && authoredOwner != null && !nativeOwner.isRecovered()
                            && nativeOwner.isEqualTo(authoredOwner)) {
                        alias = JdtResolutionMapper.exactLocalReferenceId(localBindingScopeId, binding);
                        var erased = binding.getErasure();
                        if (erased != null && !erased.isRecovered()
                                && java.util.Arrays.stream(binding.getTypeBounds()).noneMatch(ITypeBinding::isRecovered))
                            erasure = resolutionMapper.typeName(erased);
                    }
                }
                List<?> parameters = node.getParent() instanceof MethodDeclaration method ? method.typeParameters()
                        : node.getParent() instanceof TypeDeclaration type ? type.typeParameters()
                        : node.getParent() instanceof RecordDeclaration record ? record.typeParameters() : List.of();
                SourceSpan span = coordinates.safeSpan(node);
                declarationFacts.add(new JavaDeclarationSemanticsCandidate(token, null, owner.token,
                        "TYPE_PARAMETER", node.getName().getIdentifier(), request.source().slice(span),
                        null, null, "NOT_APPLICABLE", List.of(), span, coordinates.safeSpan(node.getName()),
                        false, parameters.indexOf(node), alias, erasure));
                return true;
            }
            @Override public boolean visit(SingleVariableDeclaration node) {
                NativeDeclaration method = node.getParent() instanceof MethodDeclaration
                        ? nearestExecutable(node) : null;
                NativeDeclaration record = node.getParent() instanceof RecordDeclaration
                        ? declarationsByNode.get(node.getParent()) : null;
                NativeDeclaration owner = method != null ? method : record != null ? record : nearestExecutable(node);
                if (owner == null) return true;
                String kind = record == null ? (node.getParent() instanceof MethodDeclaration
                        || node.getParent() instanceof org.eclipse.jdt.core.dom.LambdaExpression
                        ? "PARAMETER" : "LOCAL") : "RECORD_COMPONENT";
                long token = tokens.getAndIncrement();
                semanticTokens.put(node, token);
                SourceSpan span = coordinates.safeSpan(node);
                declarationFacts.add(new JavaDeclarationSemanticsCandidate(token, null, owner.token, kind,
                        node.getName().getIdentifier(), parameterType(node), null, null,
                        visibility(node.getModifiers()), modifierNames(node.getModifiers()), span,
                        coordinates.safeSpan(node.getName()), false,
                        extensionOrdinals.merge(owner.token, 1, Integer::sum) - 1));
                specializedTypes.put(node.getType(), true);
                return true;
            }

            @Override public boolean visit(VariableDeclarationFragment node) {
                if (node.getParent() instanceof FieldDeclaration) return true;
                NativeDeclaration owner = nearestExecutable(node);
                if (owner == null) return true;
                long token = tokens.getAndIncrement();
                semanticTokens.put(node, token);
                String type = node.resolveBinding() == null ? "<unresolved>" :
                        node.resolveBinding().getType().getName();
                SourceSpan span = coordinates.safeSpan(node);
                declarationFacts.add(new JavaDeclarationSemanticsCandidate(token, null, owner.token, "LOCAL",
                        node.getName().getIdentifier(), type, null, null, "LOCAL", List.of(), span,
                        coordinates.safeSpan(node.getName()), false,
                        extensionOrdinals.merge(owner.token, 1, Integer::sum) - 1));
                return true;
            }

            @Override public boolean visit(Initializer node) {
                NativeDeclaration owner = ensureInitializer(node, Modifier.isStatic(node.getModifiers()));
                addInitializerFact(node, owner, Modifier.isStatic(node.getModifiers())
                        ? "STATIC_INITIALIZER_BLOCK" : "INSTANCE_INITIALIZER_BLOCK", declarationFacts,
                        semanticTokens, extensionOrdinals);
                return true;
            }

            @Override public boolean visit(FieldDeclaration node) {
                NativeDeclaration owner = ensureInitializer(node, Modifier.isStatic(node.getModifiers()));
                for (Object value : node.fragments()) {
                    VariableDeclarationFragment fragment = (VariableDeclarationFragment) value;
                    if (fragment.getInitializer() == null) continue;
                    addInitializerFact(fragment.getInitializer(), owner,
                            (Modifier.isStatic(node.getModifiers()) ? "STATIC_FIELD_INITIALIZER:"
                                    : "INSTANCE_FIELD_INITIALIZER:") + fragment.getName().getIdentifier(),
                            declarationFacts, semanticTokens, extensionOrdinals);
                }
                return true;
            }

            @Override public boolean visit(EnumConstantDeclaration node) {
                NativeDeclaration owner = ensureInitializer(node, true);
                addInitializerFact(node, owner, "ENUM_CONSTANT_INITIALIZER:" + node.getName().getIdentifier(),
                        declarationFacts, semanticTokens, extensionOrdinals);
                return true;
            }

            @Override public boolean visit(org.eclipse.jdt.core.dom.PackageDeclaration node) {
                long token = tokens.getAndIncrement();
                semanticTokens.put(node, token);
                declarationFacts.add(new JavaDeclarationSemanticsCandidate(token, null, null, "PACKAGE",
                        node.getName().getFullyQualifiedName(), null, null, null, "NOT_APPLICABLE", List.of(),
                        coordinates.safeSpan(node), coordinates.safeSpan(node.getName()), false, 0));
                return true;
            }

            @Override public boolean visit(org.eclipse.jdt.core.dom.PrimitiveType node) {
                addTypeUseIfAnnotated(node); return true;
            }
            @Override public boolean visit(org.eclipse.jdt.core.dom.SimpleType node) {
                addTypeUseIfAnnotated(node); return true;
            }
            @Override public boolean visit(org.eclipse.jdt.core.dom.QualifiedType node) {
                addTypeUseIfAnnotated(node); return true;
            }
            @Override public boolean visit(org.eclipse.jdt.core.dom.NameQualifiedType node) {
                addTypeUseIfAnnotated(node); return true;
            }
            @Override public boolean visit(org.eclipse.jdt.core.dom.WildcardType node) {
                addTypeUseIfAnnotated(node); return true;
            }
            @Override public boolean visit(org.eclipse.jdt.core.dom.ArrayType node) {
                addTypeUseIfAnnotated(node); return true;
            }
            @Override public boolean visit(org.eclipse.jdt.core.dom.ParameterizedType node) {
                addTypeUseIfAnnotated(node); return true;
            }

            private void addTypeUseIfAnnotated(Type node) {
                if (!(node instanceof AnnotatableType annotatable) || annotatable.annotations().isEmpty()) return;
                long owner = sourceDeclarationToken(node, semanticTokens);
                if (owner < 0) return;
                long token = tokens.getAndIncrement();
                semanticTokens.put(node, token);
                declarationFacts.add(new JavaDeclarationSemanticsCandidate(token, null, owner, "TYPE_USE",
                        node.toString(), node.toString(), null, null, "NOT_APPLICABLE", List.of(),
                        coordinates.safeSpan(node), null, false,
                        extensionOrdinals.merge(owner, 1, Integer::sum) - 1));
            }
        });

        collectStructuralRelations(relationFacts, semanticTokens, specializedTypes);
        compilationUnit.accept(new ASTVisitor() {
            @Override public boolean visit(MarkerAnnotation node) { add(node); return true; }
            @Override public boolean visit(SingleMemberAnnotation node) { add(node); return true; }
            @Override public boolean visit(NormalAnnotation node) { add(node); return true; }
            private void add(Annotation node) {
                if (annotationTarget(node) != null || node.getParent() instanceof MemberValuePair
                        || node.getParent() instanceof Annotation) return;
                if (node.getParent() instanceof VariableDeclarationStatement statement) {
                    for (Object fragment : statement.fragments()) add(node, semanticTokens.get(fragment));
                    return;
                }
                if (node.getParent() instanceof VariableDeclarationExpression expression) {
                    for (Object fragment : expression.fragments()) add(node, semanticTokens.get(fragment));
                    return;
                }
                long target = sourceDeclarationToken(node, semanticTokens);
                add(node, target < 0 ? null : target);
            }
            private void add(Annotation node, Long target) {
                if (target == null) return;
                JavaDeclarationSemanticsCandidate targetFact = declarationFacts.stream()
                        .filter(value -> value.token() == target).findFirst().orElse(null);
                if (targetFact == null || !Set.of("PARAMETER", "LOCAL", "PACKAGE", "TYPE_USE",
                        "RECORD_COMPONENT").contains(targetFact.kind())) return;
                long token = tokens.getAndIncrement();
                IAnnotationBinding binding = resolutionRequested ? node.resolveAnnotationBinding() : null;
                annotationFacts.add(new JavaAnnotationSemanticsCandidate(token, target, targetFact.kind(),
                        node.getTypeName().getFullyQualifiedName(), resolution(
                        binding == null ? null : binding.getAnnotationType(),
                        node.getTypeName().getFullyQualifiedName(), "ANNOTATION_TYPE", null, node),
                        coordinates.safeSpan(node)));
                annotationSyntaxByToken.put(token, node);
            }
        });
        collectAnnotationOccurrenceCandidates(semanticTokens, annotationOccurrences);
        List<JavaAnnotationSemanticsCandidate> completeAnnotationFacts = annotationFacts.stream()
                .map(candidate -> {
                    Annotation syntax = annotationSyntaxByToken.get(candidate.token());
                    IAnnotationBinding binding = resolutionRequested ? syntax.resolveAnnotationBinding() : null;
                    return new JavaAnnotationSemanticsCandidate(candidate.token(),
                            candidate.targetSemanticsToken(), candidate.targetKind(),
                            candidate.annotationType(), candidate.typeResolution(), candidate.span(),
                            annotationValues(syntax, binding));
                }).toList();
        for (NativeDeclaration declaration : nativeDeclarations) {
            if (!(declaration.bindingNode instanceof AnnotationTypeMemberDeclaration member)
                    || member.getDefault() == null) continue;
            AnnotationValueCandidate mapped = annotationValue(new ValueInput(
                    member.getName().getIdentifier(), member.getDefault(), member.resolveBinding(), null));
            AnnotationValueCandidate defaultValue = new AnnotationValueCandidate(
                    mapped.memberName(), mapped.valueKind(), null, mapped.normalizedValue(), "DEFAULT",
                    mapped.resolutionToken(), mapped.sourceKind(), coordinates.safeSpan(member.getName()),
                    coordinates.safeSpan(member.getDefault()), null);
            annotationDefaults.add(new JavaAnnotationDefaultSemanticsCandidate(
                    declaration.token, member.getName().getIdentifier(),
                    coordinates.safeSpan(member.getName()), coordinates.safeSpan(member.getDefault()),
                    coordinates.safeSpan(member), defaultValue));
            annotationOccurrences.add(new JavaAnnotationOccurrenceCandidate(
                    "annotation.member", "DEFAULT", declaration.token, "",
                    coordinates.safeSpan(member.getName()), null, null));
            collectAnnotationValueOccurrences(member.getDefault(), declaration.token,
                    "default", annotationOccurrences);
        }
        return new JavaStaticSemanticsCandidates(declarationFacts, relationFacts, completeAnnotationFacts,
                javaInvocationDetails, annotationDefaults, annotationOccurrences);
    }

    private void collectAnnotationOccurrenceCandidates(
            IdentityHashMap<ASTNode, Long> semanticTokens,
            List<JavaAnnotationOccurrenceCandidate> output) {
        compilationUnit.accept(new ASTVisitor() {
            @Override public boolean visit(MarkerAnnotation node) { add(node); return true; }
            @Override public boolean visit(SingleMemberAnnotation node) { add(node); return true; }
            @Override public boolean visit(NormalAnnotation node) { add(node); return true; }

            private void add(Annotation node) {
                if (isNestedAnnotation(node)) return;
                List<Long> targets = new ArrayList<>();
                NativeDeclaration base = annotationTarget(node);
                if (base != null) targets.add(base.token);
                else if (node.getParent() instanceof VariableDeclarationStatement statement) {
                    for (Object fragment : statement.fragments()) {
                        Long token = semanticTokens.get(fragment);
                        if (token != null) targets.add(token);
                    }
                } else if (node.getParent() instanceof VariableDeclarationExpression expression) {
                    for (Object fragment : expression.fragments()) {
                        Long token = semanticTokens.get(fragment);
                        if (token != null) targets.add(token);
                    }
                } else {
                    long token = sourceDeclarationToken(node, semanticTokens);
                    if (token >= 0) targets.add(token);
                }
                for (long target : targets) addValues(node, target);
            }

            private boolean isNestedAnnotation(Annotation node) {
                ASTNode current = node.getParent();
                while (current != null) {
                    if (current instanceof Annotation) return true;
                    if (current instanceof BodyDeclaration
                            || current instanceof org.eclipse.jdt.core.dom.VariableDeclaration)
                        return false;
                    current = current.getParent();
                }
                return false;
            }

            private void addValues(Annotation node, long target) {
                if (node instanceof SingleMemberAnnotation single) {
                    SourceSpan annotationSpan = coordinates.safeSpan(node);
                    String anchor = annotationSpan.startUtf8Byte() + ":"
                            + annotationSpan.endUtf8Byte() + "|value";
                    output.add(new JavaAnnotationOccurrenceCandidate(
                            "annotation.member", "EXPLICIT", target, "", null,
                            "MEMBER", anchor));
                    collectAnnotationValueOccurrences(single.getValue(), target, "value", output);
                } else if (node instanceof NormalAnnotation normal) {
                    for (Object raw : normal.values()) {
                        MemberValuePair pair = (MemberValuePair) raw;
                        output.add(new JavaAnnotationOccurrenceCandidate(
                                "annotation.member", "EXPLICIT", target, "",
                                coordinates.safeSpan(pair.getName()), null, null));
                        collectAnnotationValueOccurrences(pair.getValue(), target,
                                pair.getName().getIdentifier(), output);
                    }
                }
            }
        });
    }

    private void collectAnnotationValueOccurrences(
            Expression expression, long target, String path,
            List<JavaAnnotationOccurrenceCandidate> output) {
        output.add(new JavaAnnotationOccurrenceCandidate(
                "annotation.value", sourceKind(expression, "EXPRESSION"), target, "|" + path,
                coordinates.safeSpan(expression), null, null));
        if (expression instanceof ArrayInitializer array) {
            for (int index = 0; index < array.expressions().size(); index++)
                collectAnnotationValueOccurrences((Expression) array.expressions().get(index), target,
                        path + '[' + index + ']', output);
        } else if (expression instanceof NormalAnnotation nested) {
            for (Object raw : nested.values()) {
                MemberValuePair pair = (MemberValuePair) raw;
                output.add(new JavaAnnotationOccurrenceCandidate(
                        "annotation.member", "EXPLICIT", target, "|" + path,
                        coordinates.safeSpan(pair.getName()), null, null));
                collectAnnotationValueOccurrences(pair.getValue(), target,
                        path + '.' + pair.getName().getIdentifier(), output);
            }
        } else if (expression instanceof SingleMemberAnnotation nested) {
            output.add(new JavaAnnotationOccurrenceCandidate(
                    "annotation.member", "EXPLICIT", target, "", null,
                    "MEMBER", path + "|value"));
            collectAnnotationValueOccurrences(nested.getValue(), target,
                    path + ".value", output);
        }
    }

    private void addInitializerFact(ASTNode spanNode, NativeDeclaration owner, String name,
                                    List<JavaDeclarationSemanticsCandidate> facts,
                                    IdentityHashMap<ASTNode, Long> semanticTokens,
                                    Map<Long, Integer> ordinals) {
        if (owner == null) return;
        long token = tokens.getAndIncrement();
        semanticTokens.put(spanNode, token);
        facts.add(new JavaDeclarationSemanticsCandidate(token, null, owner.token, "INITIALIZER", name,
                null, null, null, "NOT_APPLICABLE", List.of(), coordinates.safeSpan(spanNode), null, false,
                ordinals.merge(owner.token, 1, Integer::sum) - 1));
    }

    private void collectStructuralRelations(List<JavaStructuralRelationCandidate> output,
                                            IdentityHashMap<ASTNode, Long> semanticTokens,
                                            IdentityHashMap<Type, Boolean> specializedTypes) {
        compilationUnit.accept(new ASTVisitor() {
            @Override public boolean visit(TypeDeclaration node) {
                long source = declarationsByNode.get(node).token;
                if (node.getSuperclassType() != null)
                    addType("EXTENDS", source, node.getSuperclassType());
                for (Object value : node.superInterfaceTypes())
                    addType(node.isInterface() ? "EXTENDS" : "IMPLEMENTS", source, (Type) value);
                return true;
            }
            @Override public boolean visit(EnumDeclaration node) {
                long source = declarationsByNode.get(node).token;
                for (Object value : node.superInterfaceTypes()) addType("IMPLEMENTS", source, (Type) value);
                return true;
            }
            @Override public boolean visit(RecordDeclaration node) {
                long source = declarationsByNode.get(node).token;
                for (Object value : node.superInterfaceTypes()) addType("IMPLEMENTS", source, (Type) value);
                return true;
            }
            @Override public boolean visit(FieldDeclaration node) {
                for (Object value : node.fragments()) {
                    NativeDeclaration field = declarationsByNode.get(value);
                    if (field != null) addType("FIELD_TYPE", field.token, node.getType());
                }
                return true;
            }
            @Override public boolean visit(SingleVariableDeclaration node) {
                Long source = semanticTokens.get(node);
                if (source != null) addType("PARAMETER_TYPE", source, node.getType());
                return true;
            }
            @Override public boolean visit(VariableDeclarationStatement node) {
                addLocalDeclarationTypes(node.getType(), node.fragments());
                return true;
            }
            @Override public boolean visit(VariableDeclarationExpression node) {
                addLocalDeclarationTypes(node.getType(), node.fragments());
                return true;
            }
            @Override public boolean visit(MethodDeclaration node) {
                if (!node.isConstructor() && node.getReturnType2() != null) {
                    NativeDeclaration method = declarationsByNode.get(node);
                    if (method != null) addType("RETURN_TYPE", method.token, node.getReturnType2());
                }
                return true;
            }
            @Override public boolean visit(AnnotationTypeMemberDeclaration node) {
                NativeDeclaration method = declarationsByNode.get(node);
                if (method != null) addType("RETURN_TYPE", method.token, node.getType());
                return true;
            }
            @Override public boolean visit(ClassInstanceCreation node) {
                addConstruction(node, node.getType(), node.getType().resolveBinding()); return true;
            }
            @Override public boolean visit(EnumConstantDeclaration node) {
                IVariableBinding variable = node.resolveVariable();
                addConstruction(node, node.getName(), variable == null ? null : variable.getDeclaringClass());
                return true;
            }
            @Override public boolean visit(CreationReference node) {
                addConstruction(node, node.getType(), node.getType().resolveBinding());
                addReference(node, node.resolveMethodBinding());
                return true;
            }
            @Override public boolean visit(ExpressionMethodReference node) {
                addReference(node, node.resolveMethodBinding()); return true;
            }
            @Override public boolean visit(TypeMethodReference node) {
                addReference(node, node.resolveMethodBinding()); return true;
            }
            @Override public boolean visit(SuperMethodReference node) {
                addReference(node, node.resolveMethodBinding()); return true;
            }
            @Override public void endVisit(TypeDeclaration node) { addNesting(node); }
            @Override public void endVisit(EnumDeclaration node) { addNesting(node); }
            @Override public void endVisit(RecordDeclaration node) { addNesting(node); }
            @Override public void endVisit(AnnotationTypeDeclaration node) { addNesting(node); }

            private void addType(String kind, long source, Type type) {
                specializedTypes.put(type, true);
                SourceSpan span = coordinates.safeSpan(type);
                if (span == null) return;
                output.add(new JavaStructuralRelationCandidate(tokens.getAndIncrement(), kind, source,
                        request.source().slice(span), resolution(type.resolveBinding(), type.toString(),
                        "TYPE", null, type), span));
            }
            private void addLocalDeclarationTypes(Type type, List<?> fragments) {
                specializedTypes.put(type, true);
                for (Object value : fragments) {
                    Long source = semanticTokens.get(value);
                    if (source != null) addType("GENERAL_TYPE_REFERENCE", source, type);
                }
            }
            private void addConstruction(ASTNode invocation, ASTNode typeNode, ITypeBinding binding) {
                NativeDeclaration caller = nearestExecutable(invocation);
                if (caller == null) return;
                SourceSpan span = coordinates.safeSpan(typeNode);
                if (span == null) span = coordinates.safeSpan(invocation);
                String target = span == null ? invocation.toString() : request.source().slice(span);
                if (span != null) output.add(new JavaStructuralRelationCandidate(tokens.getAndIncrement(),
                        "CONSTRUCTS_TYPE", caller.token, target,
                        resolution(binding, target, "TYPE", null, invocation), span));
            }
            private void addReference(MethodReference reference, IMethodBinding binding) {
                NativeDeclaration caller = nearestExecutable(reference);
                if (caller == null) return;
                SourceSpan span = coordinates.safeSpan(reference);
                output.add(new JavaStructuralRelationCandidate(tokens.getAndIncrement(),
                        "REFERENCES_EXECUTABLE", caller.token,
                        request.source().slice(span), resolution(binding, request.source().slice(span),
                        "EXECUTABLE", null, reference), span));
            }
            private void addNesting(AbstractTypeDeclaration node) {
                NativeDeclaration nested = declarationsByNode.get(node);
                if (nested == null || nested.owner == null || !isTypeKind(nested.owner.kind)) return;
                SourceSpan span = coordinates.safeSpan(node.getName());
                String target = request.source().slice(span);
                output.add(new JavaStructuralRelationCandidate(tokens.getAndIncrement(), "NESTED_TYPE",
                        nested.owner.token, target, resolution((ITypeBinding) declarationBinding(nested),
                        target, "TYPE", null, node), span));
            }
        });
        compilationUnit.accept(new ASTVisitor() {
            @Override public void preVisit(ASTNode node) {
                if (!(node instanceof Type type) || specializedTypes.containsKey(type)) return;
                long source = structuralRelationSourceDeclarationToken(type, semanticTokens);
                SourceSpan span = coordinates.safeSpan(type);
                if (source < 0 || span == null) return;
                output.add(new JavaStructuralRelationCandidate(tokens.getAndIncrement(),
                        "GENERAL_TYPE_REFERENCE", source, request.source().slice(span),
                        resolution(type.resolveBinding(), type.toString(), "TYPE", null, type), span));
            }
        });
    }

    private long structuralRelationSourceDeclarationToken(Type type, IdentityHashMap<ASTNode, Long> semanticTokens) {
        ClassInstanceCreation creation = anonymousConstructionType(type);
        if (creation != null && creation.getType() != type
                && creation.getParent() instanceof VariableDeclarationFragment fragment
                && fragment.getInitializer() == creation
                && fragment.getParent() instanceof FieldDeclaration) {
            for (ASTNode current = type; current != null; current = current.getParent()) {
                Long semantic = semanticTokens.get(current);
                if (semantic != null) return semantic;
                if (current == creation) break;
            }
        }
        return sourceDeclarationToken(type, semanticTokens);
    }

    private long sourceDeclarationToken(ASTNode node, IdentityHashMap<ASTNode, Long> semanticTokens) {
        ClassInstanceCreation anonymousCreation = anonymousConstructionType(node);
        if (anonymousCreation != null && anonymousCreation.getType() == node) {
            NativeDeclaration caller = nearestExecutable(anonymousCreation);
            if (caller != null) return caller.token;
        }
        ASTNode current = anonymousCreation == null ? node : anonymousCreation.getParent();
        while (current != null) {
            // Allocation qualifiers/arguments execute in their enclosing lexical scope.
            // Only the anonymous body introduces the allocated type's member scope.
            if (current instanceof ClassInstanceCreation creation
                    && creation.getAnonymousClassDeclaration() != null) {
                current = current.getParent();
                continue;
            }
            Long semantic = semanticTokens.get(current);
            if (semantic != null) return semantic;
            NativeDeclaration declaration = declarationsByNode.get(current);
            if (declaration != null) return declaration.token;
            current = current.getParent();
        }
        return -1;
    }

    private ClassInstanceCreation anonymousConstructionType(ASTNode node) {
        ASTNode current = node;
        while (current instanceof Type) {
            ASTNode parent = current.getParent();
            if (parent instanceof ClassInstanceCreation creation
                    && creation.getType() == current
                    && creation.getAnonymousClassDeclaration() != null)
                return creation;
            current = parent;
        }
        return null;
    }

    private int effectiveModifiers(NativeDeclaration declaration) {
        IBinding binding = declarationBinding(declaration);
        if (binding != null) return binding.getModifiers();
        if (declaration.implicit && declaration.kind == DeclarationKind.METHOD && declaration.owner != null
                && declaration.owner.kind == DeclarationKind.ENUM
                && List.of("values", "valueOf").contains(declaration.name)) return Modifier.PUBLIC | Modifier.STATIC;
        ASTNode node = declaration.bindingNode;
        if (node instanceof BodyDeclaration body) return body.getModifiers();
        if (node instanceof SingleVariableDeclaration variable) return variable.getModifiers();
        if (node instanceof VariableDeclarationFragment fragment
                && fragment.getParent() instanceof FieldDeclaration field) return field.getModifiers();
        return 0;
    }

    private String visibility(int modifiers) {
        if (Modifier.isPublic(modifiers)) return "PUBLIC";
        if (Modifier.isProtected(modifiers)) return "PROTECTED";
        if (Modifier.isPrivate(modifiers)) return "PRIVATE";
        return "PACKAGE_PRIVATE";
    }

    private List<String> modifierNames(int modifiers) {
        List<String> values = new ArrayList<>();
        if (Modifier.isPublic(modifiers)) values.add("PUBLIC");
        if (Modifier.isProtected(modifiers)) values.add("PROTECTED");
        if (Modifier.isPrivate(modifiers)) values.add("PRIVATE");
        if (Modifier.isAbstract(modifiers)) values.add("ABSTRACT");
        if (Modifier.isStatic(modifiers)) values.add("STATIC");
        if (Modifier.isFinal(modifiers)) values.add("FINAL");
        if (Modifier.isSynchronized(modifiers)) values.add("SYNCHRONIZED");
        if (Modifier.isNative(modifiers)) values.add("NATIVE");
        if (Modifier.isStrictfp(modifiers)) values.add("STRICTFP");
        if (Modifier.isTransient(modifiers)) values.add("TRANSIENT");
        if (Modifier.isVolatile(modifiers)) values.add("VOLATILE");
        if (Modifier.isDefault(modifiers)) values.add("DEFAULT");
        return values.stream().distinct().sorted().toList();
    }

    private List<DiagnosticRecord> diagnostics() {
        List<ProblemDiagnostic> mapped = Arrays.stream(compilationUnit.getProblems())
                .map(problem -> new ProblemDiagnostic(problem, diagnostic(problem))).toList();
        Map<String, DiagnosticRecord> result = new LinkedHashMap<>();
        for (ProblemDiagnostic value : mapped) {
            IProblem problem = value.problem();
            DiagnosticRecord diagnostic = value.diagnostic();
            result.putIfAbsent(diagnostic.diagnosticId(), diagnostic);
            boolean syntax = (problem.getID() & IProblem.Syntax) != 0;
            Map<String, String> attributes = new LinkedHashMap<>();
            attributes.put("category", syntax ? "SYNTAX" : "COMPILER");
            attributes.put("normalizedDiagnosticCode", diagnostic.code().stableCode());
            attributes.put("problemIdentifier", Integer.toUnsignedString(problem.getID()));
            attributes.put("severity", problem.isError() ? "ERROR" : "WARNING");
            attributes.put("sourceEndUtf16Exclusive", Integer.toString(problem.getSourceEnd() + 1));
            attributes.put("sourceFileId", request.source().fileId());
            attributes.put("sourceLine", Integer.toString(problem.getSourceLineNumber()));
            attributes.put("sourceStartUtf16", Integer.toString(problem.getSourceStart()));
            if (diagnostic.location() != null) {
                attributes.put("sourceEndUtf8", Long.toString(diagnostic.location().endUtf8Byte()));
                attributes.put("sourceStartUtf8", Long.toString(diagnostic.location().startUtf8Byte()));
            }
            String message = problem.getMessage() == null || problem.getMessage().isBlank()
                    ? "<no JDT problem message>" : problem.getMessage();
            String reference = nativeEvidenceSink.record(NativeEvidenceKind.NATIVE_MESSAGE, message,
                    List.of(diagnostic.diagnosticId()), attributes);
            problemEvidenceReferences.put(problemKey(problem), reference);
            if (syntax || problem.isError()) {
                nativeEvidenceSink.record(NativeEvidenceKind.RECOVERY_TRACE,
                        "Eclipse JDT problem recovery context", List.of(diagnostic.diagnosticId()), Map.of(
                                "bindingRecoveryEnabled", Boolean.toString(resolutionRequested),
                                "problemEvidenceReference", reference,
                                "problemIdentifier", Integer.toUnsignedString(problem.getID()),
                                "sourceFileId", request.source().fileId(),
                                "statementRecoveryEnabled", "true"));
            }
        }
        return result.values().stream().sorted().toList();
    }

    private DiagnosticRecord diagnostic(IProblem problem) {
        boolean syntax = (problem.getID() & IProblem.Syntax) != 0;
        SourceSpan location = problem.getSourceStart() < 0 ? null
                : coordinates.safeSpan(problem.getSourceStart(), Math.min(request.source().text().length(),
                problem.getSourceEnd() + 1));
        String collisionName = location == null ? null
                : collisionName(request.source().slice(location));
        DiagnosticCode code = syntax ? (problem.isError() ? DiagnosticCode.PARSE_FAILED
                : DiagnosticCode.PARSE_RECOVERED)
                : collisionName != null || AMBIGUOUS_PROBLEM_IDS.contains(problem.getID())
                ? DiagnosticCode.SYMBOL_AMBIGUOUS
                : UNRESOLVED_PROBLEM_IDS.contains(problem.getID())
                ? DiagnosticCode.SYMBOL_UNRESOLVED : DiagnosticCode.COMPILER_DIAGNOSTIC;
        Map<String, String> parameters;
        if (code == DiagnosticCode.SYMBOL_UNRESOLVED) {
            String descriptor = location == null ? "<unknown-symbol>" : request.source().slice(location);
            parameters = Map.of("descriptor", descriptor.isBlank() ? "<unknown-symbol>" : descriptor,
                    "expected_kind", "SYMBOL");
        } else if (code == DiagnosticCode.SYMBOL_AMBIGUOUS) {
            String descriptor = collisionName == null ? "<ambiguous-symbol>" : collisionName;
            parameters = Map.of("descriptor", descriptor, "expected_kind", "SYMBOL");
        } else if (code == DiagnosticCode.COMPILER_DIAGNOSTIC) {
            String descriptor = location == null ? "<compiler-diagnostic>" : request.source().slice(location);
            parameters = Map.of("descriptor", descriptor.isBlank() ? "<compiler-diagnostic>" : descriptor,
                    "problem_id", Integer.toUnsignedString(problem.getID()),
                    "problem_kind", "COMPILER");
        } else {
            parameters = Map.of("problem_kind", syntax ? "SYNTAX" : "COMPILER",
                    "recovery", problem.isError() ? "ERROR" : "WARNING");
        }
        return DiagnosticFactory.create(code, problem.isError() ? DiagnosticSeverity.ERROR
                : DiagnosticSeverity.WARNING, syntax ? DiagnosticStage.PARSE : DiagnosticStage.RESOLUTION,
                location, parameters, List.of(), problem.isError() ? DiagnosticDisposition.FILE_PARTIAL
                : DiagnosticDisposition.CONTINUED);
    }

    private ParseStatus parseStatus(List<DiagnosticRecord> diagnostics, List<DeclarationCandidate> declarations) {
        boolean syntaxError = Arrays.stream(compilationUnit.getProblems())
                .anyMatch(problem -> problem.isError() && (problem.getID() & IProblem.Syntax) != 0);
        if (!syntaxError) return ParseStatus.PARSED_FULL;
        return declarations.isEmpty() ? ParseStatus.PARSED_FAILED : ParseStatus.PARSED_PARTIAL;
    }

    private ResolutionResult<SymbolReference> resolution(IBinding binding, String descriptor, String expectedKind,
                                                          ITypeBinding receiver, ASTNode site) {
        if (!resolutionRequested) return ResolutionResult.notAttempted("PROFILE_NOT_REQUESTED");
        // JDT may return a nonrecovered selected method even for an erroneous call.
        // Reject only proven incompatibility against the instantiated parameter types;
        // never select another overload or invent a missing generic substitution.
        if (binding instanceof IMethodBinding selected && !selected.isRecovered()
                && !selected.isVarargs() && selected.getTypeParameters().length == 0
                && site instanceof MethodInvocation call && receiver != null
                && receiver.isParameterizedType() && !receiver.isRecovered()
                && selected.getParameterTypes().length == call.arguments().size()) {
            ITypeBinding[] formal = selected.getParameterTypes();
            for (int i = 0; i < formal.length; i++) {
                ITypeBinding actual = ((Expression) call.arguments().get(i)).resolveTypeBinding();
                if (actual != null && !actual.isRecovered() && !formal[i].isRecovered()
                        && !formal[i].isTypeVariable() && !formal[i].isCapture() && !formal[i].isWildcardType()
                        && !actual.isAssignmentCompatible(formal[i])) {
                    nativeEvidenceSink.record(NativeEvidenceKind.RECOVERY_TRACE,
                            "Selected parameterized method has a provably incompatible argument",
                            Map.of("methodBindingKey", selected.getKey(), "argumentIndex", Integer.toString(i),
                                    "actualType", actual.getQualifiedName(), "formalType", formal[i].getQualifiedName()));
                    binding = null;
                    break;
                }
            }
        }
        if (binding == null && site instanceof MethodInvocation call && call.arguments().isEmpty()
                && call.typeArguments().isEmpty() && receiver != null && receiver.isRecovered()) {
            ITypeBinding declaration = receiver.getTypeDeclaration();
            if (declaration != null && !declaration.isRecovered() && platformSymbols.platformType(declaration)
                    && platformSymbols.available(declaration)) {
                // The exact native receiver declaration owns a unique public final, zero-argument
                // method. Neither overload applicability nor an unavailable inherited override
                // can select another declaration. No substitution of a missing type argument is made.
                var candidates = Arrays.stream(declaration.getDeclaredMethods())
                        .filter(m -> m.getName().equals(call.getName().getIdentifier())
                                && m.getParameterTypes().length == 0 && !m.isVarargs()
                                && m.getTypeParameters().length == 0).toList();
                if (candidates.size() == 1) {
                    IMethodBinding candidate = candidates.getFirst();
                    if (!candidate.isRecovered() && !candidate.isConstructor()
                            && Modifier.isPublic(candidate.getModifiers()) && Modifier.isFinal(candidate.getModifiers())
                            && !Modifier.isStatic(candidate.getModifiers()) && platformSymbols.available(candidate)) {
                        binding = candidate.getMethodDeclaration();
                        nativeEvidenceSink.record(NativeEvidenceKind.RECOVERY_TRACE,
                                "Exact final zero-argument platform declaration with unresolved receiver type arguments",
                                Map.of("methodBindingKey", binding.getKey(), "receiverDeclarationKey", declaration.getKey(),
                                        "receiverBindingKey", receiver.getKey(), "sourceFileId", request.source().fileId()));
                    }
                }
            }
        }
        if (binding instanceof IMethodBinding method && site instanceof MethodInvocation call
                && method.getDeclaringClass() != null && method.getDeclaringClass().isEnum()
                && method.getDeclaringClass().isFromSource()
                && enumHelper(method, method.getName(), method.getDeclaringClass())
                && List.of("values", "valueOf").contains(method.getName())) {
            ITypeBinding[] parameters = method.getParameterTypes();
            boolean applicable = call.arguments().size() == parameters.length;
            for (int index = 0; applicable && index < parameters.length; index++) {
                ITypeBinding argument = ((Expression) call.arguments().get(index)).resolveTypeBinding();
                applicable = argument != null && !argument.isRecovered()
                        && argument.isAssignmentCompatible(parameters[index]);
            }
            if (!applicable) return resolutionMapper.binding(null, descriptor, expectedKind, receiver);
        }
        String semanticCollision = semanticCollision(binding, receiver, descriptor);
        if (semanticCollision != null) {
            String resolvedDescriptor = resolutionMapper.descriptor(binding, descriptor);
            String evidence = nativeEvidenceSink.record(NativeEvidenceKind.NATIVE_MESSAGE,
                    "Multiple visible Gradle modules declare the same qualified source type", Map.of(
                            "descriptor", resolvedDescriptor,
                            "qualifiedType", semanticCollision,
                            "sourceFileId", request.source().fileId()));
            return resolutionMapper.ambiguous(
                    resolvedDescriptor, binding, receiver, evidence);
        }
        String ambiguityEvidence = ambiguousEvidenceReference(site);
        return ambiguityEvidence != null ? resolutionMapper.ambiguous(descriptor, receiver, ambiguityEvidence)
                : resolutionMapper.binding(binding, descriptor, expectedKind, receiver);
    }

    private String ambiguousEvidenceReference(ASTNode node) {
        int start = node.getStartPosition();
        int end = start + node.getLength();
        return Arrays.stream(compilationUnit.getProblems()).filter(problem ->
                AMBIGUOUS_PROBLEM_IDS.contains(problem.getID()) && problem.getSourceStart() < end
                        && problem.getSourceEnd() + 1 > start).map(problem ->
                        problemEvidenceReferences.get(problemKey(problem))).filter(Objects::nonNull)
                .findFirst().orElse(null);
    }

    private String semanticCollision(IBinding binding, ITypeBinding receiver, String descriptor) {
        ITypeBinding type = switch (binding) {
            case ITypeBinding value -> value;
            case IMethodBinding value -> value.getDeclaringClass();
            case IVariableBinding value -> value.getDeclaringClass() == null
                    ? value.getType() : value.getDeclaringClass();
            case null, default -> receiver;
        };
        String qualifiedName = qualifiedName(type);
        if (qualifiedName != null && ambiguousQualifiedNames.contains(qualifiedName)) return qualifiedName;
        qualifiedName = qualifiedName(receiver);
        if (qualifiedName != null && ambiguousQualifiedNames.contains(qualifiedName)) return qualifiedName;
        return collisionName(descriptor);
    }

    private String qualifiedName(ITypeBinding type) {
        if (type == null) return null;
        ITypeBinding erasure = type.getErasure();
        String name = erasure == null ? type.getQualifiedName() : erasure.getQualifiedName();
        if (name == null || name.isBlank()) name = type.getQualifiedName();
        return name == null || name.isBlank() ? null : name.replace('$', '.');
    }

    private String collisionName(String sourceText) {
        if (sourceText == null || sourceText.isBlank()) return null;
        for (String qualifiedName : ambiguousQualifiedNames.stream().sorted().toList()) {
            String simpleName = qualifiedName.substring(qualifiedName.lastIndexOf('.') + 1);
            if (containsIdentifier(sourceText, qualifiedName) || containsIdentifier(sourceText, simpleName)) {
                return qualifiedName;
            }
        }
        return null;
    }

    private boolean containsIdentifier(String text, String identifier) {
        int from = 0;
        while (from < text.length()) {
            int index = text.indexOf(identifier, from);
            if (index < 0) return false;
            int end = index + identifier.length();
            boolean left = index == 0 || !Character.isJavaIdentifierPart(text.charAt(index - 1));
            boolean right = end == text.length() || !Character.isJavaIdentifierPart(text.charAt(end));
            if (left && right) return true;
            from = index + 1;
        }
        return false;
    }

    private void captureAstRecoverySummary() {
        int[] recovered = new int[1];
        int[] malformed = new int[1];
        compilationUnit.accept(new ASTVisitor() {
            @Override public void preVisit(ASTNode node) {
                if ((node.getFlags() & ASTNode.RECOVERED) != 0) recovered[0]++;
                if ((node.getFlags() & ASTNode.MALFORMED) != 0) malformed[0]++;
            }
        });
        if (recovered[0] > 0 || malformed[0] > 0) {
            nativeEvidenceSink.record(NativeEvidenceKind.RECOVERY_TRACE,
                    "Eclipse JDT AST recovery summary", Map.of(
                            "malformedNodeCount", Integer.toString(malformed[0]),
                            "recoveredNodeCount", Integer.toString(recovered[0]),
                            "sourceFileId", request.source().fileId()));
        }
    }

    private String problemKey(IProblem problem) {
        return problem.getID() + "|" + problem.getSourceStart() + "|" + problem.getSourceEnd()
                + "|" + Objects.toString(problem.getMessage(), "");
    }

    private NativeDeclaration annotationTarget(Annotation annotation) {
        ASTNode parent = annotation.getParent();
        if (parent instanceof SingleVariableDeclaration variable
                && variable.getParent() instanceof RecordDeclaration) return null;
        if (parent instanceof FieldDeclaration field) {
            for (Object fragment : field.fragments()) {
                NativeDeclaration declaration = declarationsByNode.get(fragment);
                if (declaration != null) return declaration;
            }
        }
        return declarationForNode(parent);
    }

    private NativeDeclaration declarationForNode(ASTNode node) {
        NativeDeclaration direct = declarationsByNode.get(node);
        if (direct != null) return direct;
        return nativeDeclarations.stream().filter(value -> value.spanNode == node).findFirst().orElse(null);
    }

    private NativeDeclaration nearestExecutable(ASTNode node) {
        ASTNode current = node.getParent();
        while (current != null) {
            NativeDeclaration declaration = declarationsByNode.get(current);
            if (declaration != null && (declaration.kind == DeclarationKind.METHOD
                    || declaration.kind == DeclarationKind.CONSTRUCTOR)) return declaration;
            current = current.getParent();
        }
        InitializerContext initializer = initializerContext(node);
        if (initializer == null) return null;
        NativeDeclaration owner = enclosingNativeType(initializer.site());
        return owner == null ? null : initializerExecutables.get(
                new InitializerKey(owner.token, initializer.staticInitializer()));
    }

    private InitializerContext initializerContext(ASTNode node) {
        ASTNode current = node;
        while (current != null) {
            if (current instanceof Initializer initializer)
                return new InitializerContext(initializer, Modifier.isStatic(initializer.getModifiers()));
            if (current instanceof EnumConstantDeclaration constant)
                return new InitializerContext(constant, true);
            if (current instanceof VariableDeclarationFragment fragment
                    && fragment.getParent() instanceof FieldDeclaration field)
                return new InitializerContext(field, Modifier.isStatic(field.getModifiers()));
            if (current instanceof MethodDeclaration || current instanceof AnnotationTypeMemberDeclaration)
                return null;
            current = current.getParent();
        }
        return null;
    }

    private ITypeBinding enclosingType(ASTNode node) {
        ASTNode current = node;
        while (current != null) {
            if (current instanceof AbstractTypeDeclaration type) return type.resolveBinding();
            if (current instanceof AnonymousClassDeclaration anonymous) return anonymous.resolveBinding();
            current = current.getParent();
        }
        return null;
    }

    private IBinding declarationBinding(NativeDeclaration declaration) {
        if (declaration.bindingOverride != null) return declaration.bindingOverride;
        if (declaration.implicit && "LANGUAGE_SYNTHETIC".equals(declaration.provenance)) return null;
        ASTNode node = declaration.bindingNode;
        if (node == null) return null;
        return switch (node) {
            case AbstractTypeDeclaration type -> type.resolveBinding();
            case ClassInstanceCreation creation -> creation.resolveTypeBinding();
            case MethodDeclaration method -> method.resolveBinding();
            case AnnotationTypeMemberDeclaration member -> member.resolveBinding();
            case VariableDeclarationFragment fragment -> fragment.resolveBinding();
            case EnumConstantDeclaration constant -> constant.resolveVariable();
            default -> null;
        };
    }

    private String bindingDescriptor(IBinding binding) {
        JdtResolutionMapper temporary = resolutionMapper == null
                ? new JdtResolutionMapper(resolutionRequested, request.buildUnit().id(),
                request.source().fileId(), Map.of(), binaryTypeOrigins, platformSymbols,
                nativeEvidenceSink) : resolutionMapper;
        return temporary.descriptor(binding, binding.getName());
    }

    private String syntacticDescriptor(NativeDeclaration declaration) {
        String owner = declaration.owner == null ? packagePrefix() : syntacticTypeOwner(declaration.owner);
        return switch (declaration.kind) {
            case CLASS, INTERFACE, ENUM, RECORD, ANNOTATION -> declaration.nesting.equals("ANONYMOUS") ? null
                    : join(owner, declaration.name);
            case METHOD -> join(owner, declaration.name + "(" + String.join(",", declaration.parameterTypes) + ")");
            case CONSTRUCTOR -> join(owner, "<init>(" + String.join(",", declaration.parameterTypes) + ")");
            case FIELD -> join(owner, declaration.name);
        };
    }

    private String syntacticTypeOwner(NativeDeclaration declaration) {
        NativeDeclaration current = declaration;
        while (current != null && current.kind != DeclarationKind.CLASS && current.kind != DeclarationKind.INTERFACE
                && current.kind != DeclarationKind.ENUM && current.kind != DeclarationKind.RECORD
                && current.kind != DeclarationKind.ANNOTATION) current = current.owner;
        return current == null ? packagePrefix() : syntacticDescriptor(current);
    }

    private String packagePrefix() {
        return compilationUnit.getPackage() == null ? ""
                : compilationUnit.getPackage().getName().getFullyQualifiedName();
    }

    private String join(String owner, String member) {
        return owner == null || owner.isBlank() ? member : owner + "." + member;
    }

    private String typeNesting(ASTNode node) {
        ASTNode parent = node.getParent();
        while (parent != null) {
            if (parent instanceof MethodDeclaration || parent instanceof Block) return "LOCAL";
            if (parent instanceof AbstractTypeDeclaration || parent instanceof AnonymousClassDeclaration) return "MEMBER";
            if (parent instanceof CompilationUnit) return "TOP_LEVEL";
            parent = parent.getParent();
        }
        return "TOP_LEVEL";
    }

    private String parameterType(SingleVariableDeclaration parameter) {
        return parameter.getType().toString() + "[]".repeat(parameter.getExtraDimensions());
    }

    private boolean isCompactConstructor(MethodDeclaration node) {
        try {
            return (boolean) MethodDeclaration.class.getMethod("isCompactConstructor").invoke(node);
        } catch (ReflectiveOperationException ignored) {
            return false;
        }
    }

    private String enumTypeName(EnumConstantDeclaration node) {
        EnumDeclaration owner = ancestor(node, EnumDeclaration.class);
        return owner == null ? "<enum>" : owner.getName().getIdentifier();
    }

    private <T extends ASTNode> T ancestor(ASTNode node, Class<T> type) {
        ASTNode current = node.getParent();
        while (current != null) {
            if (type.isInstance(current)) return type.cast(current);
            current = current.getParent();
        }
        return null;
    }

    private void drop(String family, ASTNode node, String cause) {
        int start = Math.max(0, node == null ? 0 : node.getStartPosition());
        int end = node == null || node.getLength() < 0 ? start : start + node.getLength();
        drops.add(new NormalizationDrop(family,
                request.source().fileId() + "|" + family + "|" + start + ":" + end, cause));
    }

    private static Set<Integer> problemIdsStartingWith(String prefix) {
        Set<Integer> ids = new HashSet<>();
        for (Field field : IProblem.class.getFields()) {
            if (field.getName().startsWith(prefix) && field.getType() == int.class) {
                try { ids.add(field.getInt(null)); } catch (IllegalAccessException ignored) { }
            }
        }
        return Set.copyOf(ids);
    }

    private static Set<Integer> unresolvedProblemIds() {
        Set<Integer> ids = new HashSet<>();
        for (Field field : IProblem.class.getFields()) {
            String name = field.getName();
            boolean unresolved = name.startsWith("Undefined") || name.endsWith("NotFound")
                    || name.startsWith("MissingType") || name.equals("UnresolvedVariable")
                    || name.contains("WithUnresolvedOwningAnnotation");
            if (unresolved && field.getType() == int.class) {
                try { ids.add(field.getInt(null)); } catch (IllegalAccessException ignored) { }
            }
        }
        return Set.copyOf(ids);
    }

    private record ValueInput(String name, Expression expression, Object bindingValue,
                              IMemberValuePairBinding pair) { }

    private record ProblemDiagnostic(IProblem problem, DiagnosticRecord diagnostic) { }

    private record InitializerKey(long ownerToken, boolean staticInitializer) { }

    private record InitializerContext(ASTNode site, boolean staticInitializer) { }

    private static final class NativeDeclaration {
        private final ASTNode spanNode;
        private final ASTNode identityNode;
        private final ASTNode bindingNode;
        private final SimpleName nameNode;
        private final DeclarationKind kind;
        private final String name;
        private final List<String> parameterTypes;
        private final int typeParameterCount;
        private final boolean varargs;
        private final ASTNode bodyNode;
        private final List<String> recordComponentTypes;
        private final String nesting;
        private final String declaredTypeSyntax;
        private final String provenance;
        private final boolean implicit;
        private final IBinding bindingOverride;
        private NativeDeclaration owner;
        private long token;
        private int ordinal;

        private NativeDeclaration(ASTNode spanNode, SimpleName nameNode, DeclarationKind kind, String name,
                                  List<String> parameterTypes, int typeParameterCount, boolean varargs,
                                  ASTNode bodyNode, List<String> recordComponentTypes, String nesting) {
            this(spanNode, nameNode, kind, name, parameterTypes, typeParameterCount, varargs, bodyNode,
                    recordComponentTypes, nesting, null, spanNode, "SOURCE", false, null);
        }

        private NativeDeclaration(ASTNode spanNode, SimpleName nameNode, DeclarationKind kind, String name,
                                  List<String> parameterTypes, int typeParameterCount, boolean varargs,
                                  ASTNode bodyNode, List<String> recordComponentTypes, String nesting,
                                  String declaredTypeSyntax, ASTNode bindingNode) {
            this(spanNode, nameNode, kind, name, parameterTypes, typeParameterCount, varargs, bodyNode,
                    recordComponentTypes, nesting, declaredTypeSyntax, bindingNode, "SOURCE", false, null);
        }

        private NativeDeclaration(ASTNode spanNode, SimpleName nameNode, DeclarationKind kind, String name,
                                  List<String> parameterTypes, int typeParameterCount, boolean varargs,
                                  ASTNode bodyNode, List<String> recordComponentTypes, String nesting,
                                  String declaredTypeSyntax, ASTNode bindingNode,
                                  String provenance, boolean implicit) {
            this(spanNode, nameNode, kind, name, parameterTypes, typeParameterCount, varargs,
                    bodyNode, recordComponentTypes, nesting, declaredTypeSyntax, bindingNode,
                    provenance, implicit, null);
        }

        private NativeDeclaration(ASTNode spanNode, SimpleName nameNode, DeclarationKind kind, String name,
                                  List<String> parameterTypes, int typeParameterCount, boolean varargs,
                                  ASTNode bodyNode, List<String> recordComponentTypes, String nesting,
                                  String declaredTypeSyntax, ASTNode bindingNode,
                                  String provenance, boolean implicit, IBinding bindingOverride) {
            this.spanNode = spanNode;
            this.identityNode = bindingNode;
            this.bindingNode = bindingNode;
            this.nameNode = nameNode;
            this.kind = kind;
            this.name = name;
            this.parameterTypes = List.copyOf(parameterTypes);
            this.typeParameterCount = typeParameterCount;
            this.varargs = varargs;
            this.bodyNode = bodyNode;
            this.recordComponentTypes = List.copyOf(recordComponentTypes);
            this.nesting = nesting;
            this.declaredTypeSyntax = declaredTypeSyntax;
            this.provenance = provenance;
            this.implicit = implicit;
            this.bindingOverride = bindingOverride;
        }

        private static NativeDeclaration implicitConstructor(
                NativeDeclaration owner, List<String> parameters, IMethodBinding binding) {
            NativeDeclaration value = new NativeDeclaration(
                    owner.spanNode, null, DeclarationKind.CONSTRUCTOR, owner.name,
                    parameters, 0, binding != null && binding.isVarargs(), null, List.of(), "NOT_APPLICABLE",
                    null, null, "LANGUAGE_IMPLICIT", true, binding);
            value.owner = owner;
            return value;
        }

        private static NativeDeclaration implicitRecordAccessor(
                NativeDeclaration owner, SingleVariableDeclaration component,
                IMethodBinding binding) {
            NativeDeclaration value = new NativeDeclaration(
                    owner.spanNode, component.getName(), DeclarationKind.METHOD,
                    component.getName().getIdentifier(), List.of(), 0, false,
                    null, List.of(), "NOT_APPLICABLE", null, null,
                    "LANGUAGE_IMPLICIT", true, binding);
            value.owner = owner;
            return value;
        }
    }
}
