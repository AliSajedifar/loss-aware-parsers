package org.mono2micro.parser.intake;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.mono2micro.parser.scope.SourceRole;

/** Command-line preparation tool. It never opens a frontend or runs application/build lifecycle goals. */
public final class RealProjectIntakeCli {
    private RealProjectIntakeCli() { }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) usage();
        if ("authority-hash".equals(args[0])) {
            if (args.length != 2) usage();
            System.out.println(new PilotAuthorityValidator().payloadHash(Path.of(args[1])));
            return;
        }
        if ("validate-authority".equals(args[0])) {
            if (args.length != 2) usage();
            var validation = new PilotAuthorityValidator().validate(Path.of(args[1]));
            if (!validation.valid()) {
                validation.errors().forEach(System.err::println);
                System.exit(2);
            }
            System.out.println("VALID " + validation.actualPayloadSha256());
            return;
        }
        if (!"intake".equals(args[0])) usage();
        Arguments input = Arguments.parse(java.util.Arrays.copyOfRange(args, 1, args.length));
        List<SourceRootSpec> roots = input.many("source-root").stream().map(RealProjectIntakeCli::sourceRoot).toList();
        RepositoryIntakeRequest request = new RepositoryIntakeRequest(input.path("repository"),
                input.one("repository-key"), input.one("commit"), input.one("build-descriptor"),
                new SourceScope(roots, input.many("exclude"), input.oneOr("encoding", "UTF-8")),
                new IntakeEnvironmentControls(input.path("java-home"), input.path("maven-repository"),
                        input.path("maven-user-home"), input.oneOr("locale", "en-US"),
                        input.oneOr("timezone", "UTC"), input.oneOr("encoding", "UTF-8"),
                        Long.parseLong(input.oneOr("timeout-millis", "600000")),
                        Boolean.parseBoolean(input.oneOr("offline", "false"))));
        Path output = input.path("output");
        Path working = input.path("working-directory");
        if (java.nio.file.Files.exists(working))
            throw new IllegalArgumentException("Working directory already exists: " + working);
        java.nio.file.Files.createDirectories(working);
        var execution = new RealProjectIntake().inspect(request, working);
        new IntakeArtifactWriter().write(output, request, execution);
        System.out.println("INTAKE_READY " + execution.result().repositorySnapshot().snapshotId());
        System.out.println("CONTENT " + execution.result().repositorySnapshot().contentManifestHash());
        System.out.println("SOURCES " + execution.result().sourceInventory().manifestHash());
        System.out.println("MAVEN " + execution.result().mavenProject().mavenModelHash());
        System.out.println("CLASSPATH " + execution.result().mavenProject().classpathManifestHash());
    }

    private static SourceRootSpec sourceRoot(String value) {
        int separator = value.lastIndexOf(':');
        if (separator <= 0) throw new IllegalArgumentException("source-root must be path:ROLE");
        return new SourceRootSpec(value.substring(0, separator), SourceRole.valueOf(value.substring(separator + 1)));
    }

    private static void usage() {
        throw new IllegalArgumentException("Usage: intake --repository PATH --repository-key KEY --commit SHA "
                + "--build-descriptor pom.xml --source-root src/main/java:PRODUCTION [--exclude PATH] "
                + "--java-home PATH --maven-repository PATH --maven-user-home PATH --working-directory PATH "
                + "--output PATH [--offline true|false]; "
                + "or authority-hash FILE; or validate-authority FILE");
    }

    private record Arguments(Map<String, List<String>> values) {
        static Arguments parse(String[] arguments) {
            Map<String, List<String>> values = new HashMap<>();
            for (int index = 0; index < arguments.length; index += 2) {
                if (!arguments[index].startsWith("--") || index + 1 >= arguments.length)
                    throw new IllegalArgumentException("Options must be --name value pairs");
                values.computeIfAbsent(arguments[index].substring(2), ignored -> new ArrayList<>())
                        .add(arguments[index + 1]);
            }
            return new Arguments(values);
        }

        String one(String name) {
            List<String> found = values.get(name);
            if (found == null || found.size() != 1) throw new IllegalArgumentException("Exactly one --" + name + " required");
            return found.getFirst();
        }

        String oneOr(String name, String fallback) {
            return values.containsKey(name) ? one(name) : fallback;
        }

        List<String> many(String name) { return List.copyOf(values.getOrDefault(name, List.of())); }
        Path path(String name) { return Path.of(one(name)).toAbsolutePath().normalize(); }
    }
}
