package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicReference;
import org.eclipse.jdt.core.dom.IBinding;
import org.eclipse.jdt.core.dom.IMethodBinding;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.junit.jupiter.api.Test;

class JdtResolutionMapperIdentityTest {
    private static final String SCOPE = "analysis:exact-jdt-binding-test";

    @Test void implicitConstructorJoinRetainsThePredicateFromEitherBindingView() {
        ITypeBinding owner = typeBinding("Lp/Target;");
        IMethodBinding projectedDeclaration = methodBinding(
                owner, "Lp/Target;.projected()V", false, false, null);
        IMethodBinding materializedDefault = methodBinding(
                owner, "Lp/Target;.materialized()V", true, false, null);
        IMethodBinding constructorUse = methodBinding(
                owner, "Lp/Target;.use()V", true, false, projectedDeclaration);

        assertThat(JdtResolutionMapper.exactLocalReferenceId(SCOPE, constructorUse))
                .isEqualTo(JdtResolutionMapper.exactLocalReferenceId(
                        SCOPE, materializedDefault));
    }

    @Test void aDeclaringUnitRegistersEveryExactViewOfItsSyntheticConstructor() {
        ITypeBinding owner = typeBinding("Lp/Target;");
        IMethodBinding declaredDefault = methodBinding(
                owner, "Lp/Target;.()V", true, false, null);

        assertThat(JdtResolutionMapper.exactLocalReferenceIds(SCOPE, declaredDefault))
                .hasSize(2)
                .containsExactly(
                        JdtResolutionMapper.exactLocalReferenceId(SCOPE, declaredDefault),
                        JdtResolutionMapper.exactLocalReferenceId(SCOPE, methodBinding(
                                owner, "Lp/Target;.()V", false, false, null)));
    }

    @Test void aCrossUnitUseViewWithoutThePredicateJoinsARegisteredDeclarationView() {
        ITypeBinding owner = typeBinding("Lp/Target;");
        IMethodBinding declaredDefault = methodBinding(
                owner, "Lp/Target;.()V", true, false, null);
        IMethodBinding crossUnitUse = methodBinding(
                owner, "Lp/Target;.()V", false, false, null);

        assertThat(JdtResolutionMapper.exactLocalReferenceId(SCOPE, crossUnitUse))
                .isNotEqualTo(JdtResolutionMapper.exactLocalReferenceId(SCOPE, declaredDefault))
                .isIn(JdtResolutionMapper.exactLocalReferenceIds(SCOPE, declaredDefault));
    }

    @Test void anOrdinaryMethodExposesExactlyOneExactView() {
        ITypeBinding owner = typeBinding("Lp/Target;");
        IMethodBinding method = methodBinding(
                owner, "Lp/Target;.hit()Ljava/lang/String;", false, false, null);

        assertThat(JdtResolutionMapper.exactLocalReferenceIds(SCOPE, method)).hasSize(1);
    }

    @Test void identicallySpelledConstructorsOfDistinctOwnersNeverShareAnExactAlias() {
        IMethodBinding alpha = methodBinding(
                typeBinding("Lalpha/dup/Pair;"), "Lalpha/dup/Pair;.()V", true, false, null);
        IMethodBinding beta = methodBinding(
                typeBinding("Lbeta/dup/Pair;"), "Lbeta/dup/Pair;.()V", true, false, null);

        assertThat(JdtResolutionMapper.exactLocalReferenceIds(SCOPE, alpha))
                .doesNotContainAnyElementsOf(
                        JdtResolutionMapper.exactLocalReferenceIds(SCOPE, beta));
    }

    @Test void anExactAliasIsScopedToItsOwnRunAndNeverLeaksAcrossRuns() {
        ITypeBinding owner = typeBinding("Lp/Target;");
        IMethodBinding constructor = methodBinding(
                owner, "Lp/Target;.()V", true, false, null);

        assertThat(JdtResolutionMapper.exactLocalReferenceIds(SCOPE, constructor))
                .doesNotContainAnyElementsOf(JdtResolutionMapper.exactLocalReferenceIds(
                        "analysis:a-different-run", constructor));
    }

    @Test void recordCanonicalAndClassDefaultConstructorsOccupyDistinctIdentityDomains() {
        ITypeBinding owner = typeBinding("Lp/Target;");
        IMethodBinding defaultConstructor = methodBinding(
                owner, "Lp/Target;.default()V", true, false, null);
        IMethodBinding canonicalConstructor = methodBinding(
                owner, "Lp/Target;.canonical()V", true, true, null);
        IMethodBinding explicitConstructor = methodBinding(
                owner, "Lp/Target;.explicit()V", false, false, null);

        assertThat(JdtResolutionMapper.exactLocalReferenceId(SCOPE, canonicalConstructor))
                .isNotEqualTo(JdtResolutionMapper.exactLocalReferenceId(
                        SCOPE, defaultConstructor))
                .isNotEqualTo(JdtResolutionMapper.exactLocalReferenceId(
                        SCOPE, explicitConstructor));
    }

    private ITypeBinding typeBinding(String key) {
        AtomicReference<ITypeBinding> self = new AtomicReference<>();
        ITypeBinding binding = (ITypeBinding) Proxy.newProxyInstance(
                ITypeBinding.class.getClassLoader(), new Class<?>[]{ITypeBinding.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getTypeDeclaration" -> self.get();
                    case "getKey" -> key;
                    case "getKind" -> IBinding.TYPE;
                    case "toString" -> key;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == arguments[0];
                    default -> primitiveDefault(method.getReturnType());
                });
        self.set(binding);
        return binding;
    }

    private IMethodBinding methodBinding(
            ITypeBinding owner, String key, boolean defaultConstructor,
            boolean canonicalConstructor, IMethodBinding projectedDeclaration) {
        AtomicReference<IMethodBinding> self = new AtomicReference<>();
        IMethodBinding binding = (IMethodBinding) Proxy.newProxyInstance(
                IMethodBinding.class.getClassLoader(), new Class<?>[]{IMethodBinding.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getMethodDeclaration" -> projectedDeclaration == null
                            ? self.get() : projectedDeclaration;
                    case "getDeclaringClass" -> owner;
                    case "getKey" -> key;
                    case "getKind" -> IBinding.METHOD;
                    case "isConstructor" -> true;
                    case "isDefaultConstructor" -> defaultConstructor;
                    case "isCanonicalConstructor" -> canonicalConstructor;
                    case "toString" -> key;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == arguments[0];
                    default -> primitiveDefault(method.getReturnType());
                });
        self.set(binding);
        return binding;
    }

    private Object primitiveDefault(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == char.class) return '\0';
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0F;
        if (type == double.class) return 0D;
        return null;
    }
}
