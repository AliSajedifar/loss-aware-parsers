package org.mono2micro.parser.frontend.jdt;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.eclipse.jdt.core.dom.IBinding;
import org.eclipse.jdt.core.dom.IMethodBinding;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.IVariableBinding;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.identity.IdentityKeyBuilders;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.frontend.NativeEvidenceKind;
import org.mono2micro.parser.frontend.NativeEvidenceSink;

/** Conservative public-binding to ten-state neutral-resolution translation. */
final class JdtResolutionMapper {
    private final boolean requested;
    private final String buildUnitId;
    private final String sourceFileId;
    private final String localBindingScopeId;
    private final String sourceBindingOrigin;
    private final Map<String, String> localDescriptors;
    private final Map<String, Long> localReferenceDeclarationTokens;
    private final Map<String, String> binaryTypeOrigins;
    private final JdtPlatformReleaseSymbols platformSymbols;
    private final NativeEvidenceSink nativeEvidenceSink;

    JdtResolutionMapper(boolean requested, String buildUnitId, String sourceFileId,
                        String localBindingScopeId,
                        Map<String, String> localDescriptors,
                        Map<String, Long> localReferenceDeclarationTokens,
                        Map<String, String> binaryTypeOrigins,
                        JdtPlatformReleaseSymbols platformSymbols,
                        NativeEvidenceSink nativeEvidenceSink) {
        this.requested = requested;
        this.buildUnitId = buildUnitId;
        this.sourceFileId = sourceFileId;
        this.localBindingScopeId = requireDescriptor(localBindingScopeId);
        this.sourceBindingOrigin = "jdt-source-binding@sha256:"
                + Hashing.sha256Hex("m2m-jdt-source-binding-origin-v1\n" + localBindingScopeId);
        this.localDescriptors = Map.copyOf(localDescriptors);
        this.localReferenceDeclarationTokens = Map.copyOf(localReferenceDeclarationTokens);
        this.binaryTypeOrigins = Map.copyOf(binaryTypeOrigins);
        this.platformSymbols = platformSymbols;
        this.nativeEvidenceSink = nativeEvidenceSink;
    }

    JdtResolutionMapper(boolean requested, String buildUnitId, String sourceFileId,
                        Map<String, String> localDescriptors, Map<String, String> binaryTypeOrigins,
                        JdtPlatformReleaseSymbols platformSymbols,
                        NativeEvidenceSink nativeEvidenceSink) {
        this(requested, buildUnitId, sourceFileId, buildUnitId, localDescriptors, Map.of(),
                binaryTypeOrigins, platformSymbols, nativeEvidenceSink);
    }

    JdtResolutionMapper(boolean requested, String buildUnitId, String sourceFileId,
                        Map<String, String> localDescriptors, NativeEvidenceSink nativeEvidenceSink) {
        this(requested, buildUnitId, sourceFileId, buildUnitId, localDescriptors, Map.of(),
                Map.of(), JdtPlatformReleaseSymbols.current(), nativeEvidenceSink);
    }

    ResolutionResult<SymbolReference> binding(IBinding binding, String lexicalDescriptor,
                                               String expectedKind, ITypeBinding receiverType) {
        if (!requested) return ResolutionResult.notAttempted("PROFILE_NOT_REQUESTED");
        IBinding nativeBinding = binding;
        binding = platformSymbols.releaseBinding(binding);
        // The entity universe contains the authored element declaration, not an array entity.
        // Preserve dimensions in declaredTypeSyntax/source occurrences and the native evidence,
        // while keeping the resolved descriptor coherent with its exact declaration target.
        if (binding instanceof ITypeBinding array && array.isArray() && !array.isRecovered()
                && array.getElementType().getTypeDeclaration().isFromSource())
            binding = array.getElementType();
        String descriptor = descriptor(binding, lexicalDescriptor);
        if (binding == null) {
            String evidence = nativeEvidenceSink.record(NativeEvidenceKind.NATIVE_MESSAGE,
                    "Eclipse JDT returned no binding", Map.of(
                            "descriptor", requireDescriptor(descriptor),
                            "expectedKind", requireDescriptor(expectedKind),
                            "sourceFileId", sourceFileId));
            return unresolved(descriptor, "DECLARATION_NOT_FOUND", receiverType, evidence);
        }
        if (!platformSymbols.available(binding)) {
            String evidence = nativeEvidenceSink.record(NativeEvidenceKind.NATIVE_MESSAGE,
                    "Resolved JDT binding is outside the requested Java platform release", Map.of(
                            "descriptor", requireDescriptor(descriptor),
                            "platformRelease", Integer.toString(platformSymbols.release()),
                            "sourceFileId", sourceFileId));
            return unresolved(descriptor, "PLATFORM_SYMBOL_NOT_IN_RELEASE", receiverType, evidence);
        }
        String bindingEvidence = bindingEvidence(nativeBinding, descriptor, expectedKind);
        // Admit only an exact alias registered against the verified source-owned constructor.
        if (binding instanceof IMethodBinding method && method.isConstructor()
                && method.getDeclaringClass() != null && method.getDeclaringClass().isAnonymous()
                && exactLocalReferenceIds(localBindingScopeId, binding).stream()
                .noneMatch(localReferenceDeclarationTokens::containsKey)) {
            return unresolved(descriptor, "JDT_ANONYMOUS_CONSTRUCTOR_NOT_REPRESENTED",
                    receiverType, bindingEvidence);
        }
        descriptor = localDescriptors.getOrDefault(descriptor, descriptor);
        SymbolReference target = reference(binding);
        SymbolReference declaring = declaringType(binding);
        SymbolReference receiver = reference(receiverType);
        if (binding.isRecovered()) {
            List<SymbolReference> candidates = target == null ? List.of() : List.of(target);
            String recoveryEvidence = nativeEvidenceSink.record(NativeEvidenceKind.RECOVERY_TRACE,
                    "Eclipse JDT recovered binding", Map.of(
                            "bindingEvidenceReference", bindingEvidence,
                            "bindingKind", bindingKind(binding),
                            "descriptor", requireDescriptor(descriptor),
                            "expectedKind", requireDescriptor(expectedKind),
                            "sourceFileId", sourceFileId));
            return new ResolutionResult<>(true, true, ResolutionStatus.RECOVERED_PARTIAL, null, candidates,
                    descriptor, "JDT_RECOVERED_BINDING", List.of(), declaring, receiver, recoveryEvidence);
        }
        if (target == null) return unresolved(descriptor, "INCOMPLETE_BINDING_EVIDENCE", receiverType,
                bindingEvidence);
        ResolutionStatus status = target instanceof SymbolReference.Local
                ? ResolutionStatus.RESOLVED_LOCAL : ResolutionStatus.RESOLVED_EXTERNAL;
        return new ResolutionResult<>(true, true, status, target, List.of(), descriptor, null, List.of(),
                declaring, receiver, bindingEvidence);
    }

    ResolutionResult<SymbolReference> ambiguous(String descriptor, ITypeBinding receiverType,
                                                 String evidenceReference) {
        if (!requested) return ResolutionResult.notAttempted("PROFILE_NOT_REQUESTED");
        return new ResolutionResult<>(true, true, ResolutionStatus.AMBIGUOUS, null, List.of(),
                requireDescriptor(descriptor), "UNENUMERATED_AMBIGUITY", List.of(), null,
                reference(receiverType), evidenceReference);
    }

    /**
     * Retains the exact compiler alias for a source binding whose visible declaration set is
     * ambiguous. The run-level semantic-module index expands this opaque alias into the complete
     * compatible visible candidate set; no descriptor or JDT-selected declaration is trusted as a
     * tie-breaker.
     */
    ResolutionResult<SymbolReference> ambiguous(
            String descriptor, IBinding binding, ITypeBinding receiverType,
            String evidenceReference) {
        if (!requested) return ResolutionResult.notAttempted("PROFILE_NOT_REQUESTED");
        SymbolReference candidate = reference(binding);
        if (candidate == null) return ambiguous(descriptor, receiverType, evidenceReference);
        // The single opaque alias is transport metadata, not a claim that the per-file analysis
        // enumerated the run-level declaration set. Preserve the established explicit ambiguity
        // status and cause; only run-level localization may expand and publish its candidates.
        return new ResolutionResult<>(true, true, ResolutionStatus.AMBIGUOUS, null,
                List.of(candidate), requireDescriptor(descriptor),
                "UNENUMERATED_AMBIGUITY", List.of(), null,
                reference(receiverType), evidenceReference);
    }

    ResolutionResult<SymbolReference> notApplicable(String descriptor, String cause) {
        return new ResolutionResult<>(false, false, ResolutionStatus.NOT_APPLICABLE, null, List.of(),
                requireDescriptor(descriptor), cause, List.of(), null, null, null);
    }

    SymbolReference reference(IBinding binding) {
        if (binding == null) return null;
        binding = platformSymbols.releaseBinding(binding);
        if (!platformSymbols.available(binding)) return null;
        // Arrays have no source declaration entity. Their exact element binding supplies the
        // source alias; the surrounding resolution/structural occurrence keeps array syntax.
        if (binding instanceof ITypeBinding array && array.isArray()
                && array.getElementType().getTypeDeclaration().isFromSource())
            return reference(array.getElementType());
        String descriptor = descriptor(binding, null);
        if (descriptor == null || descriptor.isBlank()) return null;
        ITypeBinding declaringType = typeOf(binding);
        if (platformSymbols.platformType(declaringType)) {
            String origin = origin(declaringType);
            if (origin == null) return null;
            String binaryName = binaryName(declaringType);
            if (binaryName == null) binaryName = descriptor;
            String signature = binding instanceof IMethodBinding method ? methodSignature(method)
                    : binding instanceof IVariableBinding variable ? variable.getName() : "";
            String id = new IdentityService().idFor(
                    IdentityKeyBuilders.externalSymbol(origin, binaryName, signature)).value();
            return new SymbolReference.External(id, descriptor, origin);
        }
        if (binding instanceof ITypeBinding variable && variable.isTypeVariable()) {
            IBinding owner = variable.getDeclaringMethod() != null
                    ? variable.getDeclaringMethod() : variable.getDeclaringClass();
            if (owner == null || owner.isRecovered() || !isSourceDeclaration(owner)) return null;
            String alias = exactLocalReferenceId(localBindingScopeId, variable);
            return alias == null ? null : new SymbolReference.External(alias, variable.getName(), sourceBindingOrigin);
        }
        if (isSourceDeclaration(binding)) {
            descriptor = localDescriptors.getOrDefault(descriptor, descriptor);
            String exactId = exactLocalReferenceId(localBindingScopeId, binding);
            return exactId == null ? null
                    : new SymbolReference.External(exactId, descriptor, sourceBindingOrigin);
        }
        String binaryName = binaryName(declaringType);
        if (binaryName == null) binaryName = descriptor;
        String signature = binding instanceof IMethodBinding method ? methodSignature(method)
                : binding instanceof IVariableBinding variable ? variable.getName() : "";
        String origin = origin(declaringType);
        if (origin == null) return null;
        String id = new IdentityService().idFor(
                IdentityKeyBuilders.externalSymbol(origin, binaryName, signature)).value();
        return new SymbolReference.External(id, descriptor, origin);
    }

    String descriptor(IBinding binding, String fallback) {
        String value = switch (binding) {
            case ITypeBinding type -> type.isTypeVariable() ? type.getName() : typeName(type);
            case IMethodBinding method -> {
                String owner = typeName(method.getDeclaringClass());
                yield owner == null ? methodSignature(method) : owner + "." + methodSignature(method);
            }
            case IVariableBinding variable -> {
                String owner = typeName(variable.getDeclaringClass());
                yield owner == null ? variable.getName() : owner + "." + variable.getName();
            }
            case null -> fallback;
            default -> fallback == null ? binding.getName() : fallback;
        };
        return value == null || value.isBlank() ? requireDescriptor(fallback) : value;
    }

    String typeName(ITypeBinding type) {
        if (type == null) return null;
        if (type.isArray()) return typeName(type.getElementType()) + "[]".repeat(type.getDimensions());
        if (type.isPrimitive()) return type.getName();
        if (type.isWildcardType()) {
            ITypeBinding bound = type.getBound();
            return bound == null ? "?" : "? " + (type.isUpperbound() ? "extends " : "super ") + typeName(bound);
        }
        if (type.isCapture()) return typeName(type.getWildcard());
        ITypeBinding erasure = type.getErasure();
        String qualified = erasure == null ? type.getQualifiedName() : erasure.getQualifiedName();
        if (qualified == null || qualified.isBlank()) qualified = type.getQualifiedName();
        if (qualified == null || qualified.isBlank()) qualified = type.getName();
        return qualified == null || qualified.isBlank() ? null : qualified.replace('$', '.');
    }

    private ResolutionResult<SymbolReference> unresolved(String descriptor, String cause,
                                                          ITypeBinding receiverType,
                                                          String evidenceReference) {
        return new ResolutionResult<>(true, true, ResolutionStatus.UNRESOLVED, null, List.of(),
                requireDescriptor(descriptor), cause, List.of(), null, reference(receiverType), evidenceReference);
    }

    private String bindingEvidence(IBinding binding, String descriptor, String expectedKind) {
        String key = binding.getKey();
        Map<String, String> attributes = Map.of(
                "bindingKind", bindingKind(binding),
                "bindingName", binding.getName() == null || binding.getName().isBlank()
                        ? "<anonymous>" : binding.getName(),
                "descriptor", requireDescriptor(descriptor),
                "nativeDescriptor", descriptor(binding, descriptor),
                "platformRelease", Integer.toString(platformSymbols.release()),
                "expectedKind", requireDescriptor(expectedKind),
                "recovered", Boolean.toString(binding.isRecovered()),
                "sourceFileId", sourceFileId);
        if (key != null && !key.isBlank())
            return nativeEvidenceSink.record(NativeEvidenceKind.NATIVE_HANDLE_REFERENCE, key, attributes);
        return nativeEvidenceSink.record(NativeEvidenceKind.NATIVE_MESSAGE,
                "Eclipse JDT binding has no public key", attributes);
    }

    private String bindingKind(IBinding binding) {
        return switch (binding.getKind()) {
            case IBinding.TYPE -> "TYPE";
            case IBinding.METHOD -> "METHOD";
            case IBinding.VARIABLE -> "VARIABLE";
            case IBinding.PACKAGE -> "PACKAGE";
            case IBinding.ANNOTATION -> "ANNOTATION";
            case IBinding.MEMBER_VALUE_PAIR -> "MEMBER_VALUE_PAIR";
            case IBinding.MODULE -> "MODULE";
            default -> "UNKNOWN";
        };
    }

    private SymbolReference declaringType(IBinding binding) {
        return reference(typeOf(binding));
    }

    private ITypeBinding typeOf(IBinding binding) {
        return switch (binding) {
            case ITypeBinding type -> type;
            case IMethodBinding method -> method.getMethodDeclaration().getDeclaringClass();
            case IVariableBinding variable -> variable.getDeclaringClass() != null
                    ? variable.getDeclaringClass() : variable.getType();
            case null, default -> null;
        };
    }

    private boolean isSourceDeclaration(IBinding binding) {
        ITypeBinding declaringType = typeOf(binding);
        if (declaringType == null) return false;
        ITypeBinding declaration = declaringType.getTypeDeclaration();
        return declaration != null && declaration.isFromSource()
                && switch (binding.getKind()) {
                    case IBinding.TYPE, IBinding.METHOD -> true;
                    case IBinding.VARIABLE -> binding instanceof IVariableBinding variable
                            && variable.getDeclaringClass() != null;
                    default -> false;
                };
    }

    /**
     * The exact alias a use site presents for this authoritative declaration binding.
     * Compiler-created constructors are normalized through the declaring type declaration key
     * plus JDT's explicit default/canonical-constructor predicate because JDT may expose distinct
     * synthetic method keys for declaration and constructor-reference views.
     */
    static String exactLocalReferenceId(String localBindingScopeId, IBinding binding) {
        List<String> views = exactLocalReferenceIds(localBindingScopeId, binding);
        return views.isEmpty() ? null : views.getFirst();
    }

    /**
     * Every exact alias view under which JDT can present one authoritative declaration binding.
     *
     * <p>The alias-view function is the same at a declaration site and at a use site. Both derive
     * their views from the same exact JDT binding APIs — the declaration projection of the binding,
     * its canonicalized declaration key, and, for compiler-created constructors, the exact
     * declaring-type declaration key together with JDT's own default/canonical predicates. No
     * descriptor, requested target text, simple name, qualified name, arity, parameter count,
     * source proximity, declaration order, first-compatible match or repository-wide scan
     * participates in the contract.
     *
     * <p>Every key is first put through {@link #canonicalBindingKey(String)}, which removes the
     * operational compilation-unit path that Eclipse JDT embeds when a type is reached through the
     * source path rather than compiled in the current unit. Without that step the same declaration
     * carries different keys at its declaration and its cross-unit use sites on platforms whose
     * file separator JDT does not segment, and no exact join is possible.
     *
     * <p>A declaration legitimately presents several exact views; one view may never denote two
     * declarations. The synthetic constructor view carries the declaring-type declaration key, so
     * two views can never close over different owners, and record-canonical and class-default
     * constructors stay in distinct identity domains.
     */
    static List<String> exactLocalReferenceIds(String localBindingScopeId, IBinding binding) {
        IBinding declaration = switch (binding) {
            case ITypeBinding type -> type.getTypeDeclaration();
            case IMethodBinding method -> method.getMethodDeclaration();
            case IVariableBinding variable -> variable.getVariableDeclaration();
            default -> binding;
        };
        if (declaration == null) declaration = binding;
        String prefix = switch (declaration.getKind()) {
            case IBinding.TYPE -> "type";
            case IBinding.METHOD -> "exec";
            case IBinding.VARIABLE -> "field";
            default -> null;
        };
        if (prefix == null) return List.of();
        List<String> keys = new java.util.ArrayList<>();
        if (binding instanceof IMethodBinding method
                && declaration instanceof IMethodBinding methodDeclaration
                && (method.isConstructor() || methodDeclaration.isConstructor())) {
            String syntheticKey = implicitConstructorKey(method, methodDeclaration);
            if (syntheticKey != null) keys.add(syntheticKey);
        }
        String declarationKey = canonicalBindingKey(declaration.getKey());
        if (declarationKey != null && !declarationKey.isBlank() && !keys.contains(declarationKey))
            keys.add(declarationKey);
        return keys.stream().map(key -> "external:" + Hashing.sha256Hex(
                "m2m-jdt-local-binding-v1\n" + localBindingScopeId + "\n"
                        + prefix + "\n" + key)).distinct().toList();
    }

    /**
     * The canonical, operational-path-free form of one Eclipse JDT binding key.
     *
     * <p>JDT names the compilation unit that declares a source type inside the type's binding key,
     * as {@code L<package>/<compilation-unit>~<TypeName>;}. The compilation unit is spelled with
     * the file name JDT holds for it, segmented on {@code '/'} only. A unit compiled from the
     * current source therefore contributes its bare unit name, while a unit reached through the
     * source path on a platform that separates path elements with {@code '\'} contributes its whole
     * absolute path. The same declaration then carries two different keys, and its declaration and
     * cross-unit use sites cannot join.
     *
     * <p>Two exact rewrites make the form symmetric, and neither consults anything but the key:
     *
     * <ol>
     *   <li>the operational path is removed from every compilation-unit qualifier, keeping only the
     *       segment after its last {@code '\'} — the spelling JDT itself produces when it segments
     *       the same file name;</li>
     *   <li>a compilation-unit qualifier that equals the simple name of the type it qualifies is
     *       dropped, because the declaring unit spells a compilation unit's primary type without a
     *       qualifier at all.</li>
     * </ol>
     *
     * <p>Neither rewrite can merge two distinct declarations: {@code '\'} is not legal in any
     * package name, type name or signature JDT emits, and two compilation units of one package
     * cannot share a simple name. Any residual operational path fails closed rather than entering
     * semantic identity.
     */
    static String canonicalBindingKey(String key) {
        if (key == null || key.isBlank()) return key;
        String canonical = dropCompilationUnitPaths(key);
        canonical = dropPrimaryTypeQualifiers(canonical);
        if (canonical.indexOf('\\') >= 0 || OPERATIONAL_PATH.matcher(canonical).find())
            throw new IllegalStateException(
                    "Eclipse JDT binding key retains an operational path: " + key);
        return canonical;
    }

    private static final java.util.regex.Pattern OPERATIONAL_PATH =
            java.util.regex.Pattern.compile("[A-Za-z]:[/\\\\]");

    /** Keeps only the last {@code '\'} segment of every compilation-unit qualifier. */
    private static String dropCompilationUnitPaths(String key) {
        StringBuilder output = new StringBuilder(key.length());
        int consumed = 0;
        for (int index = key.indexOf('~'); index >= 0; index = key.indexOf('~', consumed)) {
            int separator = key.lastIndexOf('\\', index);
            if (separator < consumed) {
                output.append(key, consumed, index + 1);
                consumed = index + 1;
                continue;
            }
            int start = Math.max(consumed, key.lastIndexOf('/', separator) + 1);
            if (start == 0) start = 1;
            output.append(key, consumed, start);
            output.append(key, separator + 1, index + 1);
            consumed = index + 1;
        }
        output.append(key, consumed, key.length());
        return output.toString();
    }

    /** Drops every compilation-unit qualifier that equals the simple name it qualifies. */
    private static String dropPrimaryTypeQualifiers(String key) {
        StringBuilder output = new StringBuilder(key.length());
        int consumed = 0;
        for (int index = key.indexOf('~'); index >= 0; index = key.indexOf('~', consumed)) {
            int start = Math.max(consumed, key.lastIndexOf('/', index) + 1);
            if (start == 0) start = 1;
            String qualifier = key.substring(start, index);
            int end = index + 1;
            while (end < key.length() && ";<>$.(),[".indexOf(key.charAt(end)) < 0) end++;
            String simpleName = key.substring(index + 1, end);
            output.append(key, consumed, start);
            if (!qualifier.equals(simpleName) || qualifier.isEmpty())
                output.append(qualifier).append('~');
            consumed = index + 1;
        }
        output.append(key, consumed, key.length());
        return output.toString();
    }

    /**
     * JDT can project a constructor-use binding to a declaration view whose synthetic-constructor
     * predicate differs from the original use binding.  The use and declaration bindings are both
     * authoritative compiler objects, so retain the predicate from either view and join through
     * their exact declaring-type declaration key.  Canonical wins when JDT also labels an implicit
     * record constructor as default; that keeps record canonical constructors in a distinct domain.
     */
    private static String implicitConstructorKey(
            IMethodBinding method, IMethodBinding methodDeclaration) {
        boolean canonical = method.isCanonicalConstructor()
                || methodDeclaration.isCanonicalConstructor();
        boolean defaultConstructor = method.isDefaultConstructor()
                || methodDeclaration.isDefaultConstructor();
        if (!canonical && !defaultConstructor) return null;

        String ownerKey = exactTypeDeclarationKey(method.getDeclaringClass());
        String declarationOwnerKey = exactTypeDeclarationKey(
                methodDeclaration.getDeclaringClass());
        if (ownerKey != null && declarationOwnerKey != null
                && !ownerKey.equals(declarationOwnerKey)) return null;
        if (ownerKey == null) ownerKey = declarationOwnerKey;
        if (ownerKey == null) return null;

        String kind = canonical
                ? "jdt-canonical-constructor-v1" : "jdt-default-constructor-v1";
        return kind + "\n" + ownerKey;
    }

    private static String exactTypeDeclarationKey(ITypeBinding type) {
        if (type == null) return null;
        ITypeBinding declaration = type.getTypeDeclaration();
        if (declaration == null) declaration = type;
        String key = canonicalBindingKey(declaration.getKey());
        return key == null || key.isBlank() ? null : key;
    }

    private String methodSignature(IMethodBinding method) {
        IMethodBinding declaration = method.getMethodDeclaration();
        String name = declaration.isConstructor() ? "<init>" : declaration.getName();
        String parameters = java.util.Arrays.stream(declaration.getParameterTypes())
                .map(this::typeName).map(value -> value == null ? "<unknown>" : value)
                .collect(java.util.stream.Collectors.joining(","));
        return name + "(" + parameters + ")";
    }

    private String binaryName(ITypeBinding type) {
        if (type == null) return null;
        String binary = type.getErasure().getBinaryName();
        if (binary == null || binary.isBlank()) binary = typeName(type);
        return binary == null ? null : binary.replace('$', '.');
    }

    private String origin(ITypeBinding type) {
        if (type != null) {
            ITypeBinding leaf = type.isArray() ? type.getElementType() : type;
            String name = typeName(leaf);
            String artifactOrigin = name == null ? null : binaryTypeOrigins.get(name);
            if (artifactOrigin != null) return artifactOrigin;
            if (platformSymbols.platformType(leaf))
                return platformSymbols.canonicalOrigin();
        }
        return null;
    }

    private String requireDescriptor(String value) {
        return value == null || value.isBlank() ? "<unavailable-" + "symbol".toLowerCase(Locale.ROOT) + ">" : value;
    }
}
