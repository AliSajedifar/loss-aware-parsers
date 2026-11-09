package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.AnalysisMode;
import org.mono2micro.parser.contract.AnalysisRequest;
import org.mono2micro.parser.contract.ScientificConfiguration;
import org.mono2micro.parser.contract.SemanticEnvironmentManifest;
import org.mono2micro.parser.frontend.FrontendRunContext;
import org.mono2micro.parser.frontend.ParseRequest;
import org.mono2micro.parser.frontend.ParseStatus;
import org.mono2micro.parser.frontend.ParsedUnit;
import org.mono2micro.parser.frontend.SemanticResolver;
import org.mono2micro.parser.frontend.fixture.FixtureDefinition;
import org.mono2micro.parser.frontend.fixture.FixtureFrontendProvider;
import org.mono2micro.parser.frontend.tck.FrontendContractAssertions;
import org.mono2micro.parser.project.BuildUnit;
import org.mono2micro.parser.project.Completeness;
import org.mono2micro.parser.project.ResolutionEnvironment;
import org.mono2micro.parser.project.ProjectModel;
import org.mono2micro.parser.repository.BuildSystem;
import org.mono2micro.parser.source.SourceDocument;

class FixtureFrontendContractTest {
    @Test void resolverExpiresAndPublicApiIsToolNeutral() {
        var source = SourceDocument.decode("file:test", "class A {}".getBytes(StandardCharsets.UTF_8), "UTF-8");
        var unit = new ParsedUnit("file:test", ParseStatus.PARSED_FULL, List.of(), List.of(), List.of(), Map.of());
        var provider = new FixtureFrontendProvider(new FixtureDefinition(unit, Map.of()));
        var environment = new ResolutionEnvironment("jdk-21", List.of(), List.of(), Map.of(), Completeness.COMPLETE);
        var build = new BuildUnit("unit:test", ".", BuildSystem.MANUAL, 21, List.of(), environment);
        var scientific = new ScientificConfiguration("2.1", "m2m-id-v1", "0".repeat(64), AnalysisMode.FULL,
                "DECLARED_TARGETS", "UTF-8", List.of(), List.of(), List.of());
        var semantic = new SemanticEnvironmentManifest("fixture-jdk", "21", "Maven 3.9.12", List.of(),
                List.of(), List.of(source.contentHash()), List.of(), List.of("frontend-fixture:2.0.0"));
        var request = new AnalysisRequest("snapshot:" + "0".repeat(64), scientific,
                provider.descriptor().implementationConfiguration(), semantic);
        var parseRequest = new ParseRequest(build, source);
        var context = new FrontendRunContext(new ProjectModel(List.of(build), java.util.Set.of()),
                List.of(parseRequest), request, Map.of("parallelism", "1"));
        var frontend = provider.open(context);
        var leaked = new AtomicReference<SemanticResolver>();
        frontend.withParsedUnit(new ParseRequest(build, source), (parsed, resolver) -> { leaked.set(resolver); return null; });
        assertThatThrownBy(() -> leaked.get().resolve(new org.mono2micro.parser.frontend.ResolutionQuery(1, "TARGET")))
                .isInstanceOf(IllegalStateException.class);
        FrontendContractAssertions.assertToolNeutralPublicApi(frontend.getClass(),
                java.util.Set.of("com.github.javaparser", "org.eclipse.jdt", "spoon", "org.openrewrite", "com.sun.tools.javac"));
        FrontendContractAssertions.assertToolNeutralProviderApi(FixtureFrontendProvider.class,
                java.util.Set.of("com.github.javaparser", "org.eclipse.jdt", "spoon", "org.openrewrite", "com.sun.tools.javac"));
        FrontendContractAssertions.assertDescriptorValid(frontend.descriptor());
        FrontendContractAssertions.assertCallbackTokenIsolation(unit);
        FrontendContractAssertions.assertSourceCoordinates(source, unit);
        assertThat(frontend.getClass().getConstructors()).as("sessions must only be opened by a provider").isEmpty();
        frontend.close();
        assertThatThrownBy(() -> frontend.withParsedUnit(new ParseRequest(build, source), (parsed, resolver) -> null))
                .isInstanceOf(IllegalStateException.class);
    }
}
