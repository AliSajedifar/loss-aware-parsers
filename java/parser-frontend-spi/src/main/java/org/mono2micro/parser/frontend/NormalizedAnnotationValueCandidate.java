package org.mono2micro.parser.frontend;

import java.util.List;
import org.mono2micro.parser.contract.resolution.SymbolReference;

public sealed interface NormalizedAnnotationValueCandidate permits
        NormalizedAnnotationValueCandidate.Literal,
        NormalizedAnnotationValueCandidate.EnumConstant,
        NormalizedAnnotationValueCandidate.ClassLiteral,
        NormalizedAnnotationValueCandidate.Array,
        NormalizedAnnotationValueCandidate.NestedAnnotation,
        NormalizedAnnotationValueCandidate.Constant {

    record Literal(String literalKind, String canonicalValue) implements NormalizedAnnotationValueCandidate {
        public Literal { if (literalKind == null || canonicalValue == null) throw new IllegalArgumentException(); }
    }
    record EnumConstant(SymbolReference enumType, String constantName) implements NormalizedAnnotationValueCandidate {
        public EnumConstant { if (enumType == null || constantName == null || constantName.isBlank()) throw new IllegalArgumentException(); }
    }
    record ClassLiteral(SymbolReference typeReference) implements NormalizedAnnotationValueCandidate {
        public ClassLiteral { if (typeReference == null) throw new IllegalArgumentException(); }
    }
    record Array(List<NormalizedAnnotationValueCandidate> elements) implements NormalizedAnnotationValueCandidate {
        public Array { elements = List.copyOf(elements); }
    }
    record NestedAnnotation(SymbolReference annotationType, List<AnnotationValueCandidate> memberValues)
            implements NormalizedAnnotationValueCandidate {
        public NestedAnnotation { if (annotationType == null) throw new IllegalArgumentException(); memberValues = List.copyOf(memberValues); }
    }
    record Constant(SymbolReference constantReference, NormalizedAnnotationValueCandidate value)
            implements NormalizedAnnotationValueCandidate {
        public Constant { if (constantReference == null || value == null) throw new IllegalArgumentException(); }
    }
}
