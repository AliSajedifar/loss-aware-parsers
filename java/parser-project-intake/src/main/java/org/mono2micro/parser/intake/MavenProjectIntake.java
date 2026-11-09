package org.mono2micro.parser.intake;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathFactory;
import org.mono2micro.parser.contract.Hashing;
import org.w3c.dom.Document;

final class MavenProjectIntake {
    private static final String DEPENDENCY_PLUGIN =
            "org.apache.maven.plugins:maven-dependency-plugin:3.8.1:";
    private static final String HELP_PLUGIN = "org.apache.maven.plugins:maven-help-plugin:3.5.1:";
    private static final Pattern VERSION = Pattern.compile("Apache Maven ([^\\s]+)");
    private static final Pattern JAVA = Pattern.compile("Java version: ([^,]+), vendor: ([^,]+)");
    private static final Pattern MODULE_SUFFIX = Pattern.compile("\\s+--\\s*module\\s+[^/\\\\]+$");
    private static final Pattern OPTIONAL_SUFFIX = Pattern.compile("\\s+\\(\\s*optional\\s*\\)\\s*$");
    private final ControlledProcessRunner processes = new ControlledProcessRunner();

    MavenIntakeEvidence inspect(RepositoryIntakeRequest request, Path workingDirectory) throws IOException {
        Path repository = request.repositoryPath();
        Path descriptor = repository.resolve(request.buildDescriptor()).normalize();
        if (!Files.isRegularFile(descriptor))
            throw new IllegalArgumentException("Maven build descriptor not found: " + request.buildDescriptor());
        ToolEvidence tool = toolEvidence(request);
        Files.createDirectories(workingDirectory);
        Files.createDirectories(request.environment().isolatedMavenRepository());
        Files.createDirectories(request.environment().isolatedMavenUserHome());

        Path effectivePom = workingDirectory.resolve("effective-pom.xml");
        Path dependencyTree = workingDirectory.resolve("dependency-tree.txt");
        Path classpath = workingDirectory.resolve("compile-classpath.txt");
        Path dependencyList = workingDirectory.resolve("dependency-list.txt");
        Path activeProfiles = workingDirectory.resolve("active-profiles.txt");
        Path effectiveSettings = workingDirectory.resolve("effective-settings.xml");

        String versionOutput = maven(request, List.of("-v")).stdout();
        String mavenVersion = match(VERSION, versionOutput, "Maven version");
        Matcher java = JAVA.matcher(versionOutput);
        if (!java.find()) throw new IllegalArgumentException("Maven did not report its Java runtime");
        String javaVersion = java.group(1).strip();
        String javaVendor = java.group(2).strip();

        invoke(request, HELP_PLUGIN + "effective-pom", "-Doutput=" + effectivePom);
        invoke(request, DEPENDENCY_PLUGIN + "tree", "-Dscope=compile", "-DoutputType=text",
                "-DoutputFile=" + dependencyTree, "-DappendOutput=false");
        invoke(request, DEPENDENCY_PLUGIN + "build-classpath", "-DincludeScope=compile",
                "-Dmdep.outputFile=" + classpath);
        invoke(request, DEPENDENCY_PLUGIN + "list", "-DincludeScope=compile",
                "-DoutputAbsoluteArtifactFilename=true", "-DoutputFile=" + dependencyList,
                "-DappendOutput=false");
        invoke(request, HELP_PLUGIN + "active-profiles", "-Doutput=" + activeProfiles);
        invoke(request, HELP_PLUGIN + "effective-settings", "-Doutput=" + effectiveSettings,
                "-DshowPasswords=false");

        byte[] effectivePomBytes = Files.readAllBytes(effectivePom);
        byte[] dependencyTreeBytes = normalizeLines(Files.readAllBytes(dependencyTree));
        byte[] activeProfilesBytes = normalizeLines(Files.readAllBytes(activeProfiles));
        byte[] effectiveSettingsBytes = Files.readAllBytes(effectiveSettings);
        EffectiveModel model = effectiveModel(effectivePom);
        Map<Path, DependencyCoordinate> coordinates = parseDependencyList(dependencyList);
        List<Path> orderedClasspath = parseClasspath(Files.readString(classpath), !coordinates.isEmpty());
        List<MavenArtifactEntry> artifacts = artifacts(orderedClasspath, coordinates,
                request.environment().isolatedMavenRepository());
        List<MavenResolutionArtifactEntry> resolutionArtifacts = resolutionArtifacts(
                request.environment().isolatedMavenRepository(), coordinates);

        PinnedMavenExecution direct = request.environment().directMaven();
        String distributionUrl = tool.distributionUrl();
        String distributionSha = direct == null
                ? distributionHash(distributionUrl, request.environment().isolatedMavenUserHome())
                : direct.distributionSha256();
        String effectivePomHash = Hashing.sha256Hex(effectivePomBytes);
        String treeHash = Hashing.sha256Hex(dependencyTreeBytes);
        String resolutionArtifactHash = MavenProjectManifest.calculateResolutionArtifactHash(resolutionArtifacts);
        String modelHash = MavenProjectManifest.calculateModelHash(model.coordinates(), model.languageLevel(),
                mavenVersion, javaVersion, javaVendor, effectivePomHash, treeHash, resolutionArtifactHash);
        String classpathHash = MavenProjectManifest.calculateClasspathHash(artifacts);
        MavenProjectManifest manifest = new MavenProjectManifest(request.buildDescriptor(), model.coordinates(),
                model.languageLevel(), mavenVersion, javaVersion, javaVendor,
                tool.wrapperPropertiesSha256(), tool.wrapperJarSha256(),
                distributionUrl, distributionSha,
                effectivePomHash, treeHash, modelHash, classpathHash, artifacts,
                resolutionArtifactHash, resolutionArtifacts, direct);
        return new MavenIntakeEvidence(manifest, effectivePomBytes, dependencyTreeBytes,
                activeProfilesBytes, effectiveSettingsBytes);
    }

    /** Validate the complete tool provenance before any build-configuration code is executed. */
    static ToolEvidence toolEvidence(RepositoryIntakeRequest request) throws IOException {
        Path repository = request.repositoryPath().toAbsolutePath().normalize();
        Path descriptor = repository.resolve(request.buildDescriptor()).normalize();
        if (!descriptor.startsWith(repository)) throw new IllegalArgumentException("Descriptor escapes repository");
        PinnedMavenExecution direct = request.environment().directMaven();
        if (direct != null) direct = new PinnedMavenExecution(direct.executable(), direct.executableSha256(),
                direct.distributionArchive(), direct.distributionSha256(), direct.userSettings(),
                direct.userSettingsSha256(), direct.globalSettings(), direct.globalSettingsSha256(),
                direct.distributionProvenance());
        if (direct != null && direct.distributionProvenance()
                == PinnedMavenExecution.DistributionProvenance.EXPLICIT_DIRECT) {
            for (Path current = descriptor.getParent(); current != null && current.startsWith(repository);
                    current = current.getParent()) {
                if (Files.exists(current.resolve(".mvn/wrapper/maven-wrapper.properties")))
                    throw new IllegalArgumentException("Explicit direct provenance cannot replace declared wrapper evidence");
            }
            return new ToolEvidence(null, null, direct.distributionArchive().toUri().toString());
        }
        Path root = wrapperRoot(repository, descriptor);
        Path propertiesPath = root.resolve(".mvn/wrapper/maven-wrapper.properties");
        Path jar = root.resolve(".mvn/wrapper/maven-wrapper.jar");
        if (direct == null && !Files.isRegularFile(jar))
            throw new IllegalArgumentException("Pinned wrapper JAR is required without direct Maven");
        Properties properties = new Properties();
        try (InputStream input = Files.newInputStream(propertiesPath)) { properties.load(input); }
        String url = IntakeText.requireText(properties.getProperty("distributionUrl"), "distributionUrl");
        if (direct != null && !Path.of(URI.create(url).getPath()).getFileName()
                .equals(direct.distributionArchive().getFileName()))
            throw new IllegalArgumentException("Direct Maven archive differs from the declared wrapper distribution");
        String declaredSha = properties.getProperty("distributionSha256Sum");
        if (direct != null && declaredSha != null && !declaredSha.equals(direct.distributionSha256()))
            throw new IllegalArgumentException("Direct Maven archive hash differs from declared wrapper checksum");
        return new ToolEvidence(Hashing.sha256HexOfFile(propertiesPath),
                Files.isRegularFile(jar) ? Hashing.sha256HexOfFile(jar) : null, url);
    }

    record ToolEvidence(String wrapperPropertiesSha256, String wrapperJarSha256, String distributionUrl) { }

    private void invoke(RepositoryIntakeRequest request, String... arguments) throws IOException {
        List<String> args = new ArrayList<>();
        args.add("-B");
        args.add("-ntp");
        args.add("-Dstyle.color=never");
        args.addAll(List.of(arguments));
        ControlledProcessResult result = maven(request, args);
        if (result.exitCode() != 0)
            throw new IllegalArgumentException("Maven model discovery failed: " + result.stderr() + result.stdout());
    }

    private ControlledProcessResult maven(RepositoryIntakeRequest request, List<String> arguments) throws IOException {
        PinnedMavenExecution direct = request.environment().directMaven();
        Path wrapper = direct != null ? direct.executable()
                : wrapperRoot(request.repositoryPath(), request.repositoryPath().resolve(request.buildDescriptor()))
                        .resolve(IntakePaths.isWindows() ? "mvnw.cmd" : "mvnw");
        if (!Files.isRegularFile(wrapper)) throw new IllegalArgumentException("Maven Wrapper not found: " + wrapper);
        List<String> command = new ArrayList<>();
        if (IntakePaths.isWindows()) command.addAll(List.of("cmd.exe", "/d", "/c", "call", wrapper.toString()));
        else command.add(wrapper.toString());
        command.add("-f");
        command.add(request.buildDescriptor());
        if (direct != null) command.addAll(List.of("-s", direct.userSettings().toString(),
                "-gs", direct.globalSettings().toString()));
        command.add("-Dmaven.repo.local=" + request.environment().isolatedMavenRepository());
        if (request.environment().offline()) command.add("-o");
        command.addAll(arguments);
        Map<String, String> environment = new HashMap<>();
        environment.put("JAVA_HOME", request.environment().javaHome().toString());
        environment.put("MAVEN_USER_HOME", request.environment().isolatedMavenUserHome().toString());
        // A wrapperless checkout nested below another .mvn directory must not inherit that
        // unrelated project's configuration. Maven's launcher honors this explicit root.
        environment.put("MAVEN_PROJECTBASEDIR", metadataProjectRoot(request).toString());
        environment.put("MAVEN_OPTS", "-Dfile.encoding=" + request.environment().filesystemEncoding()
                + " -Duser.language=en -Duser.country=US -Duser.timezone=" + request.environment().timezone()
                + " \"-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir") + "\"");
        String path = System.getenv("PATH");
        environment.put("PATH", request.environment().javaHome().resolve("bin")
                + java.io.File.pathSeparator + (path == null ? "" : path));
        return processes.run(request.repositoryPath(), command, environment,
                Duration.ofMillis(request.environment().timeoutMillis()));
    }

    static Path wrapperRoot(Path repository, Path descriptor) {
        Path root = repository.toAbsolutePath().normalize();
        for (Path current = descriptor.toAbsolutePath().normalize().getParent();
                current != null && current.startsWith(root); current = current.getParent()) {
            if (Files.isRegularFile(current.resolve(".mvn/wrapper/maven-wrapper.properties"))) return current;
        }
        throw new IllegalArgumentException("No pinned Maven wrapper properties between build descriptor and repository root");
    }

    static Path metadataProjectRoot(RepositoryIntakeRequest request) {
        Path descriptor = request.repositoryPath().resolve(request.buildDescriptor()).toAbsolutePath().normalize();
        PinnedMavenExecution direct = request.environment().directMaven();
        return direct != null && direct.distributionProvenance()
                == PinnedMavenExecution.DistributionProvenance.EXPLICIT_DIRECT
                ? descriptor.getParent() : wrapperRoot(request.repositoryPath(), descriptor);
    }

    EffectiveModel effectiveModel(Path effectivePom) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(false);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            Document document = factory.newDocumentBuilder().parse(effectivePom.toFile());
            var xpath = XPathFactory.newInstance().newXPath();
            String group = text(xpath.evaluate("/*[local-name()='project']/*[local-name()='groupId'][1]", document));
            String artifact = text(xpath.evaluate("/*[local-name()='project']/*[local-name()='artifactId'][1]", document));
            String version = text(xpath.evaluate("/*[local-name()='project']/*[local-name()='version'][1]", document));
            String level = firstText(
                    xpath.evaluate("/*[local-name()='project']/*[local-name()='properties']/*[local-name()='maven.compiler.release'][1]", document),
                    xpath.evaluate("/*[local-name()='project']/*[local-name()='properties']/*[local-name()='java.version'][1]", document),
                    xpath.evaluate("/*[local-name()='project']/*[local-name()='properties']/*[local-name()='maven.compiler.source'][1]", document),
                    compilerConfiguration(xpath, document, "release"),
                    compilerExecutionConfiguration(xpath, document, "release"),
                    compilerConfiguration(xpath, document, "source"),
                    compilerExecutionConfiguration(xpath, document, "source"),
                    compilerConfiguration(xpath, document, "target"),
                    compilerExecutionConfiguration(xpath, document, "target"));
            if (level.startsWith("1.")) level = level.substring(2);
            return new EffectiveModel(group + ":" + artifact + ":" + version, Integer.parseInt(level));
        } catch (Exception failure) {
            throw new IllegalArgumentException("Unable to read effective Maven model", failure);
        }
    }

    private static String compilerConfiguration(javax.xml.xpath.XPath xpath, Document document, String field)
            throws javax.xml.xpath.XPathExpressionException {
        return xpath.evaluate("/*[local-name()='project']/*[local-name()='build']/*[local-name()='plugins']"
                + "/*[local-name()='plugin'][*[local-name()='artifactId']='maven-compiler-plugin']"
                + "/*[local-name()='configuration']/*[local-name()='" + field + "'][1]", document);
    }

    private static String compilerExecutionConfiguration(
            javax.xml.xpath.XPath xpath, Document document, String field)
            throws javax.xml.xpath.XPathExpressionException {
        return xpath.evaluate("/*[local-name()='project']/*[local-name()='build']/*[local-name()='plugins']"
                + "/*[local-name()='plugin'][*[local-name()='artifactId']='maven-compiler-plugin']"
                + "/*[local-name()='executions']/*[local-name()='execution']"
                + "/*[local-name()='configuration']/*[local-name()='" + field + "'][1]", document);
    }

    static List<Path> parseClasspath(String content, boolean hasCompileDependencies) {
        String line = content.replace("\r", "").lines().filter(value -> !value.isBlank()).findFirst()
                .orElse("");
        if (line.isEmpty()) {
            // Maven writes an empty file for a dependency-free project. Accept it only when
            // the independently obtained dependency list agrees; never drop declared binaries.
            if (hasCompileDependencies) throw new IllegalArgumentException(
                    "Maven compile classpath is empty despite declared compile dependencies");
            return List.of();
        }
        List<Path> paths = new ArrayList<>();
        for (String value : line.split(Pattern.quote(java.io.File.pathSeparator))) {
            Path path = Path.of(value).toAbsolutePath().normalize();
            if (!Files.isRegularFile(path)) throw new IllegalArgumentException("Classpath artifact missing: " + path);
            paths.add(path);
        }
        return List.copyOf(paths);
    }

    private Map<Path, DependencyCoordinate> parseDependencyList(Path file) throws IOException {
        Map<Path, DependencyCoordinate> result = new LinkedHashMap<>();
        List<String> lines = Files.readAllLines(file);
        for (int index = 0; index < lines.size(); index++) {
            String raw = lines.get(index);
            String line = raw.strip();
            if (line.isBlank() || line.startsWith("The following") || line.startsWith("none")) continue;
            DependencyListEntry entry;
            try { entry = parseDependencyListLine(line); }
            catch (IllegalArgumentException failure) {
                throw new IllegalArgumentException("Malformed Maven dependency list at line " + (index + 1), failure);
            }
            Path path;
            try { path = Path.of(entry.artifactPath()).toAbsolutePath().normalize(); }
            catch (RuntimeException failure) {
                throw new IllegalArgumentException("Invalid Maven dependency path at line " + (index + 1), failure);
            }
            if (!Files.isRegularFile(path))
                throw new IllegalArgumentException("Maven dependency artifact missing at line " + (index + 1)
                        + ": " + path);
            result.put(path, new DependencyCoordinate(entry.coordinate(), entry.scope()));
        }
        return result;
    }

    static DependencyListEntry parseDependencyListLine(String raw) {
        String line = raw == null ? "" : raw.strip();
        if (line.isEmpty()) throw new IllegalArgumentException("Maven dependency line is empty");
        String[] pieces = line.split(":", -1);
        int pathStart = pathStart(pieces);
        if (pathStart < 5)
            throw new IllegalArgumentException("Maven dependency line has no absolute artifact path: " + line);
        int scopeIndex = pathStart - 1;
        int coordinatePartCount = scopeIndex;
        if (coordinatePartCount < 4 || coordinatePartCount > 5)
            throw new IllegalArgumentException("Maven dependency line has a missing or malformed coordinate: " + line);
        List<String> coordinateParts = java.util.Arrays.stream(pieces, 0, scopeIndex)
                .map(String::strip).toList();
        if (coordinateParts.stream().anyMatch(String::isEmpty))
            throw new IllegalArgumentException("Maven dependency line has a missing coordinate component: " + line);
        String scope = pieces[scopeIndex].strip();
        if (!scope.matches("[A-Za-z][A-Za-z0-9_-]*"))
            throw new IllegalArgumentException("Maven dependency line has an invalid scope: " + line);
        String artifactPath = String.join(":",
                java.util.Arrays.copyOfRange(pieces, pathStart, pieces.length)).strip();
        artifactPath = stripDependencyAnnotations(artifactPath);
        if (artifactPath.isEmpty())
            throw new IllegalArgumentException("Maven dependency line has an empty artifact path: " + line);
        return new DependencyListEntry(String.join(":", coordinateParts), scope, artifactPath);
    }

    private static String stripDependencyAnnotations(String value) {
        String current = value;
        String previous;
        do {
            previous = current;
            current = MODULE_SUFFIX.matcher(current).replaceFirst("").stripTrailing();
            current = OPTIONAL_SUFFIX.matcher(current).replaceFirst("").stripTrailing();
        } while (!current.equals(previous));
        return current;
    }

    private static int pathStart(String[] pieces) {
        for (int index = 5; index < pieces.length; index++) {
            String value = pieces[index].strip();
            if (value.matches("[A-Za-z]") && index + 1 < pieces.length) {
                String next = pieces[index + 1].strip();
                if (next.startsWith("\\") || next.startsWith("/")) return index;
            }
            if (value.startsWith("/") || value.startsWith("\\\\")) return index;
        }
        return -1;
    }

    private List<MavenArtifactEntry> artifacts(List<Path> classpath, Map<Path, DependencyCoordinate> coordinates,
                                               Path repository) throws IOException {
        Path root = repository.toAbsolutePath().normalize();
        List<MavenArtifactEntry> entries = new ArrayList<>();
        for (int index = 0; index < classpath.size(); index++) {
            Path artifact = classpath.get(index);
            if (!artifact.startsWith(root))
                throw new IllegalArgumentException("Classpath artifact is outside isolated repository: " + artifact);
            DependencyCoordinate coordinate = coordinates.get(artifact);
            if (coordinate == null)
                throw new IllegalArgumentException("No Maven coordinate for classpath artifact: " + artifact);
            // Digested by streaming: a classpath can carry hundreds of artifacts and reading each
            // one into an array made the peak footprint of intake follow the largest artifact.
            entries.add(new MavenArtifactEntry(coordinate.coordinate(), coordinate.scope(), repositoryOrigin(artifact),
                    root.relativize(artifact).toString(), artifact.toString(), Files.size(artifact),
                    Hashing.sha256HexOfFile(artifact), index));
        }
        return List.copyOf(entries);
    }

    private List<MavenResolutionArtifactEntry> resolutionArtifacts(
            Path repository, Map<Path, DependencyCoordinate> classpathCoordinates) throws IOException {
        Path root = repository.toAbsolutePath().normalize();
        List<MavenResolutionArtifactEntry> result = new ArrayList<>();
        try (var stream = Files.walk(root)) {
            for (Path artifact : stream.filter(path -> Files.isRegularFile(path)
                    && (path.getFileName().toString().endsWith(".pom")
                    || path.getFileName().toString().endsWith(".jar"))).sorted().toList()) {
                String relative = IntakePaths.requireRelative(root.relativize(artifact).toString(), "Maven artifact");
                DependencyCoordinate classpath = classpathCoordinates.get(artifact.toAbsolutePath().normalize());
                String coordinate = classpath == null ? coordinateFromRepositoryPath(relative) : classpath.coordinate();
                String usage = classpath != null ? "COMPILE_CLASSPATH"
                        : relative.endsWith(".pom") ? "MODEL_OR_INTAKE_DISCOVERY" : "INTAKE_DISCOVERY";
                result.add(new MavenResolutionArtifactEntry(coordinate, usage, repositoryOrigin(artifact), relative,
                        artifact.toString(), Files.size(artifact), Hashing.sha256HexOfFile(artifact)));
            }
        }
        return List.copyOf(result);
    }

    private String coordinateFromRepositoryPath(String relative) {
        String[] segments = relative.split("/");
        if (segments.length < 4) throw new IllegalArgumentException("Non-canonical Maven artifact path: " + relative);
        String artifact = segments[segments.length - 3];
        String version = segments[segments.length - 2];
        String filename = segments[segments.length - 1];
        String type = filename.endsWith(".pom") ? "pom" : "jar";
        String group = String.join(".", java.util.Arrays.copyOf(segments, segments.length - 3));
        return group + ":" + artifact + ":" + type + ":" + version;
    }

    String repositoryOrigin(Path artifact) throws IOException {
        Path metadata = artifact.getParent().resolve("_remote.repositories");
        if (!Files.isRegularFile(metadata)) return "UNKNOWN_LOCAL_ORIGIN";
        String prefix = artifact.getFileName() + ">";
        for (String line : Files.readAllLines(metadata, StandardCharsets.UTF_8)) {
            if (line.startsWith(prefix) && line.endsWith("=")) {
                String repository = line.substring(prefix.length(), line.length() - 1);
                return repository.isBlank() ? "LOCAL_REACTOR_INSTALL" : repository;
            }
        }
        return "UNKNOWN_LOCAL_ORIGIN";
    }

    private String distributionHash(String distributionUrl, Path mavenUserHome) throws IOException {
        URI uri = URI.create(distributionUrl);
        String filename = Path.of(uri.getPath()).getFileName().toString();
        Path directory = mavenUserHome.resolve("m2m-intake-distributions");
        Path target = directory.resolve(filename);
        Files.createDirectories(directory);
        if (!Files.isRegularFile(target)) {
            Path temporary = Files.createTempFile(directory, filename, ".partial");
            try {
                URLConnection connection = uri.toURL().openConnection();
                connection.setConnectTimeout(30_000);
                connection.setReadTimeout(120_000);
                try (InputStream input = connection.getInputStream()) {
                    Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING);
                }
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temporary);
            }
        }
        return Hashing.sha256Hex(Files.readAllBytes(target));
    }

    private String match(Pattern pattern, String value, String label) {
        Matcher matcher = pattern.matcher(value);
        if (!matcher.find()) throw new IllegalArgumentException(label + " missing from Maven output");
        return matcher.group(1).strip();
    }

    private String firstText(String... values) {
        for (String value : values) if (!value.isBlank()) return value.strip();
        throw new IllegalArgumentException("No explicit Java language level in effective POM");
    }

    private String text(String value) {
        value = value.strip();
        if (value.isEmpty()) throw new IllegalArgumentException("Required effective-POM coordinate is empty");
        return value;
    }

    private byte[] normalizeLines(byte[] input) {
        return new String(input, StandardCharsets.UTF_8).replace("\r\n", "\n")
                .getBytes(StandardCharsets.UTF_8);
    }

    record EffectiveModel(String coordinates, int languageLevel) { }
    private record DependencyCoordinate(String coordinate, String scope) { }
    record DependencyListEntry(String coordinate, String scope, String artifactPath) { }
}
