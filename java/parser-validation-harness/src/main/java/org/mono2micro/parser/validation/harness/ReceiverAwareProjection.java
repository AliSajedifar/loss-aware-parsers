package org.mono2micro.parser.validation.harness;

import java.util.List;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Non-canonical, read-only projections over a validated representation bundle. */
public record ReceiverAwareProjection(
        List<Map<String, Object>> receiverDependencies,
        List<Map<String, Object>> receiverClassDependencies,
        List<Map<String, Object>> receiverPackageDependencies,
        List<Map<String, Object>> architecturalDependencies,
        List<Map<String, Object>> architecturalClassDependencies,
        List<Map<String, Object>> architecturalPackageDependencies) {

    public ReceiverAwareProjection {
        receiverDependencies = immutableRows(receiverDependencies);
        receiverClassDependencies = immutableRows(receiverClassDependencies);
        receiverPackageDependencies = immutableRows(receiverPackageDependencies);
        architecturalDependencies = immutableRows(architecturalDependencies);
        architecturalClassDependencies = immutableRows(architecturalClassDependencies);
        architecturalPackageDependencies = immutableRows(architecturalPackageDependencies);
    }

    private static List<Map<String, Object>> immutableRows(List<Map<String, Object>> rows) {
        return rows.stream()
                .map(row -> Collections.unmodifiableMap(new LinkedHashMap<>(row)))
                .toList();
    }
}
