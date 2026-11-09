package org.mono2micro.parser.project;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.contract.M2mCanonical;

public record ResolutionEnvironment(String jdkDescriptor, List<String> classpath, List<String> modulePath,
                                    Map<String, String> compilerOptions, Completeness completeness, String hash) {
    public ResolutionEnvironment(String jdkDescriptor, List<String> classpath, List<String> modulePath,
                                 Map<String, String> compilerOptions, Completeness completeness) {
        this(jdkDescriptor, List.copyOf(classpath), List.copyOf(modulePath), Map.copyOf(new TreeMap<>(compilerOptions)),
                completeness, calculate(jdkDescriptor, classpath, modulePath, compilerOptions, completeness));
    }

    public ResolutionEnvironment {
        if (jdkDescriptor == null || jdkDescriptor.isBlank()) throw new IllegalArgumentException("jdkDescriptor is required");
        classpath = List.copyOf(classpath);
        modulePath = List.copyOf(modulePath);
        compilerOptions = Map.copyOf(new TreeMap<>(compilerOptions));
        Objects.requireNonNull(completeness, "completeness");
        if (!hash.equals(calculate(jdkDescriptor, classpath, modulePath, compilerOptions, completeness)))
            throw new IllegalArgumentException("Resolution environment hash mismatch");
    }

    private static String calculate(String jdk, List<String> cp, List<String> mp,
                                    Map<String, String> options, Completeness completeness) {
        String body = String.join("|",
                M2mCanonical.segment("jdk", jdk),
                M2mCanonical.segment("classpath", M2mCanonical.list(cp)),
                M2mCanonical.segment("modulePath", M2mCanonical.list(mp)),
                M2mCanonical.segment("options", M2mCanonical.map(options)),
                M2mCanonical.segment("completeness", completeness.name()));
        return M2mCanonical.hash("m2m-resolution-environment-v1", body);
    }
}
