package org.mono2micro.parser.contract.resolution;

import java.util.List;
import java.util.Objects;

public sealed interface SymbolReference permits SymbolReference.Local, SymbolReference.ProjectExcluded,
        SymbolReference.External, SymbolReference.Unresolved, SymbolReference.Candidates {

    record Local(String referenceKind, String stableId, String descriptor) implements SymbolReference {
        public Local(String stableId, String descriptor) { this("LOCAL", stableId, descriptor); }
        public Local { requireKind(referenceKind, "LOCAL"); requireText(stableId, "stableId"); }
    }

    record ProjectExcluded(String referenceKind, String stableId, String scopeRootId,
                           String descriptor) implements SymbolReference {
        public ProjectExcluded(String stableId, String scopeRootId, String descriptor) {
            this("PROJECT_EXCLUDED", stableId, scopeRootId, descriptor);
        }
        public ProjectExcluded {
            requireKind(referenceKind, "PROJECT_EXCLUDED");
            requireText(stableId, "stableId");
            requireText(scopeRootId, "scopeRootId");
        }
    }

    record External(String referenceKind, String externalId, String descriptor, String origin) implements SymbolReference {
        public External(String externalId, String descriptor, String origin) { this("EXTERNAL", externalId, descriptor, origin); }
        public External {
            requireKind(referenceKind, "EXTERNAL");
            requireText(externalId, "externalId");
            requireText(descriptor, "descriptor");
        }
    }

    record Unresolved(String referenceKind, String descriptor, String expectedKind) implements SymbolReference {
        public Unresolved(String descriptor, String expectedKind) { this("UNRESOLVED", descriptor, expectedKind); }
        public Unresolved {
            requireKind(referenceKind, "UNRESOLVED");
            requireText(descriptor, "descriptor");
            requireText(expectedKind, "expectedKind");
        }
    }

    record Candidates(String referenceKind, List<SymbolReference> values, String descriptor) implements SymbolReference {
        public Candidates(List<SymbolReference> values, String descriptor) { this("CANDIDATES", values, descriptor); }
        public Candidates {
            requireKind(referenceKind, "CANDIDATES");
            values = List.copyOf(Objects.requireNonNull(values, "values"));
            if (values.size() < 2) throw new IllegalArgumentException("Ambiguous candidates require at least two values");
            requireText(descriptor, "descriptor");
        }
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
    }

    private static void requireKind(String actual, String expected) {
        if (!expected.equals(actual)) throw new IllegalArgumentException("referenceKind must be " + expected);
    }
}
