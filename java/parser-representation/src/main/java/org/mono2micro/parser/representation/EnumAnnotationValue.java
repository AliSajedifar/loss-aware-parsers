package org.mono2micro.parser.representation;

import org.mono2micro.parser.contract.resolution.SymbolReference;

public record EnumAnnotationValue(String kind, SymbolReference enumType, String constantName)
        implements AnnotationNormalizedValue {
    public EnumAnnotationValue(SymbolReference enumType, String constantName) {
        this("ENUM_CONSTANT", enumType, constantName);
    }
    public EnumAnnotationValue {
        if (!"ENUM_CONSTANT".equals(kind) || enumType == null || constantName == null || constantName.isBlank())
            throw new IllegalArgumentException("Invalid enum annotation value");
    }
}
