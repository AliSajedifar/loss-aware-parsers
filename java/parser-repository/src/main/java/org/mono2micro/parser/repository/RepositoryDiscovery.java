package org.mono2micro.parser.repository;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class RepositoryDiscovery {
    public List<DiscoveredBuildUnit> discover(Path repositoryRoot) throws IOException {
        Path root = repositoryRoot.toRealPath();
        List<DiscoveredBuildUnit> result = new ArrayList<>();
        try (var stream = Files.walk(root)) {
            for (Path descriptor : stream.filter(Files::isRegularFile)
                    .filter(this::isDescriptor).sorted().toList()) {
                Path unit = descriptor.getParent();
                BuildSystem kind = descriptor.getFileName().toString().equals("pom.xml")
                        ? BuildSystem.MAVEN : BuildSystem.GRADLE;
                String relativeUnit = normalize(root.relativize(unit));
                List<String> roots = candidateRoots(root, unit);
                result.add(new DiscoveredBuildUnit(relativeUnit.isEmpty() ? "." : relativeUnit, kind,
                        List.of(normalize(root.relativize(descriptor))), roots));
            }
        }
        return result.stream().sorted(Comparator.comparing(DiscoveredBuildUnit::path)).toList();
    }

    private boolean isDescriptor(Path path) {
        String name = path.getFileName().toString();
        return name.equals("pom.xml") || name.equals("build.gradle") || name.equals("build.gradle.kts");
    }

    private List<String> candidateRoots(Path repositoryRoot, Path unit) {
        return List.of("src/main/java", "src/test/java", "target/generated-sources/annotations", "build/generated/sources")
                .stream().map(unit::resolve).filter(Files::isDirectory)
                .map(path -> normalize(repositoryRoot.relativize(path))).toList();
    }

    private String normalize(Path path) { return path.toString().replace('\\', '/'); }
}
