package io.github.achulaprasanna.agentic.definition;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DefinitionValidatorTest {

    private static final Set<String> PROFILES = Set.of("default", "fast");
    private static final Set<String> HANDLERS = Set.of("echoBean");

    private static AgentDefinition sup(String file) {
        return AgentDefinition.builder("sup", AgentType.SUPERVISOR, file).model("default").systemPrompt("route").build();
    }

    private static AgentDefinition spec(String id, String file) {
        return AgentDefinition.builder(id, AgentType.SPECIALIST, file).description("does " + id).model("default").systemPrompt("prompt").build();
    }

    @Test
    void validSetPasses() {
        var custom = AgentDefinition.builder("echo", AgentType.CUSTOM, "echo.md").description("echo").handler("echoBean").systemPrompt("").build();
        assertThatCode(() -> DefinitionValidator.validate(
                        List.of(sup("sup.md"), spec("a", "a.md"), custom), PROFILES, HANDLERS))
                .doesNotThrowAnyException();
    }

    @Test
    void reportsEveryProblemWithItsFile() {
        var noId = AgentDefinition.builder(null, AgentType.SPECIALIST, "noid.md").description("d").model("default").systemPrompt("p").build();
        var noDesc = AgentDefinition.builder("x", AgentType.SPECIALIST, "nodesc.md").model("default").systemPrompt("p").build();
        var badModel = AgentDefinition.builder("y", AgentType.SPECIALIST, "badmodel.md").description("d").model("gpt-9").systemPrompt("p").build();
        var noPrompt = AgentDefinition.builder("z", AgentType.SPECIALIST, "noprompt.md").description("d").model("default").systemPrompt("").build();

        assertThatThrownBy(() -> DefinitionValidator.validate(
                        List.of(sup("sup.md"), noId, noDesc, badModel, noPrompt), PROFILES, HANDLERS))
                .isInstanceOf(DefinitionException.class)
                .hasMessageContaining("noid.md: missing required field 'id'")
                .hasMessageContaining("nodesc.md: missing required field 'description'")
                .hasMessageContaining("badmodel.md: unknown model profile 'gpt-9'")
                .hasMessageContaining("noprompt.md: specialist needs a system prompt");
    }

    @Test
    void duplicateIdsNameBothFiles() {
        assertThatThrownBy(() -> DefinitionValidator.validate(
                        List.of(sup("sup.md"), spec("a", "a1.md"), spec("a", "a2.json")), PROFILES, HANDLERS))
                .hasMessageContaining("a2.json: duplicate id 'a' (also defined in a1.md)");
    }

    @Test
    void exactlyOneSupervisor() {
        assertThatThrownBy(() -> DefinitionValidator.validate(List.of(spec("a", "a.md")), PROFILES, HANDLERS))
                .hasMessageContaining("no definition with type: supervisor");

        assertThatThrownBy(() -> DefinitionValidator.validate(
                        List.of(sup("s1.md"), sup("s2.md"), spec("a", "a.md")), PROFILES, HANDLERS))
                .hasMessageContaining("exactly one supervisor is allowed, found 2: [s1.md, s2.md]");
    }

    @Test
    void supervisorNeedsSubAgents() {
        assertThatThrownBy(() -> DefinitionValidator.validate(List.of(sup("s.md")), PROFILES, HANDLERS))
                .hasMessageContaining("no sub-agents");
    }

    @Test
    void customAgentNeedsAnExistingHandlerBean() {
        var noHandler = AgentDefinition.builder("c1", AgentType.CUSTOM, "c1.md").description("d").systemPrompt("").build();
        var unknown = AgentDefinition.builder("c2", AgentType.CUSTOM, "c2.md").description("d").handler("nope").systemPrompt("").build();
        assertThatThrownBy(() -> DefinitionValidator.validate(
                        List.of(sup("s.md"), noHandler, unknown), PROFILES, HANDLERS))
                .hasMessageContaining("c1.md: custom agent needs 'handler: <beanName>'")
                .hasMessageContaining("c2.md: handler bean 'nope' not found");
    }

    @Test
    void handlerOnlyAllowedForCustom() {
        var withHandler = AgentDefinition.builder("a", AgentType.SPECIALIST, "a.md").description("d").model("default").handler("x").systemPrompt("p").build();
        assertThatThrownBy(() -> DefinitionValidator.validate(List.of(sup("s.md"), withHandler), PROFILES, HANDLERS))
                .hasMessageContaining("a.md: 'handler' is only allowed for type: custom");
    }

    @Test
    void leftoverTemplateBracesAreRejected() {
        var braces = AgentDefinition.builder("a", AgentType.SPECIALIST, "a.md").description("d").model("default").systemPrompt("hi {{name}}").build();
        assertThatThrownBy(() -> DefinitionValidator.validate(List.of(sup("s.md"), braces), PROFILES, HANDLERS))
                .hasMessageContaining("a.md: system prompt contains '{{'");
    }

    @Test
    void badIdIsRejected() {
        assertThatThrownBy(() -> DefinitionValidator.validate(
                        List.of(sup("s.md"), spec("has space", "a.md")), PROFILES, HANDLERS))
                .hasMessageContaining("a.md: id 'has space' must match");
    }

    @Test
    void onlySpecialistsMayHaveDomainsOrLimits() {
        var supervisor = AgentDefinition.builder("sup", AgentType.SUPERVISOR, "sup.md").description("s").model("default").systemPrompt("p").domains(List.of("project")).build();
        var custom = AgentDefinition.builder("echo", AgentType.CUSTOM, "echo.md").description("e").handler("echoBean").systemPrompt("").maxToolCalls(3).build();
        var specialist = AgentDefinition.builder("a", AgentType.SPECIALIST, "a.md").description("a").model("default").systemPrompt("p").domains(List.of("project")).maxToolCalls(3).build();
        var limitsWithoutDomains = AgentDefinition.builder("b", AgentType.SPECIALIST, "b.md").description("b").model("default").systemPrompt("p").maxToolCalls(3).build();

        assertThatThrownBy(() -> DefinitionValidator.validate(
                        List.of(supervisor, custom, specialist, limitsWithoutDomains), PROFILES, HANDLERS))
                .hasMessageContaining("sup.md: 'domains', 'toolSearch' and 'limits' are only allowed for type:"
                        + " specialist")
                .hasMessageContaining("echo.md: 'domains', 'toolSearch' and 'limits' are only allowed for type:"
                        + " specialist")
                .hasMessageContaining("b.md: 'toolSearch' and 'limits' need 'domains'")
                .hasMessageNotContaining("a.md:");
    }

    @Test
    void skillsMustExistAndBelongToSpecialists() {
        var specialist = AgentDefinition.builder("a", AgentType.SPECIALIST, "a.md").description("a").model("default").systemPrompt("p").skills(List.of("known", "unknown")).build();
        var supervisor = AgentDefinition.builder("sup", AgentType.SUPERVISOR, "sup.md").description("s").model("default").systemPrompt("p").skills(List.of("known")).build();

        assertThatThrownBy(() -> DefinitionValidator.validate(List.of(supervisor, specialist), PROFILES, HANDLERS,
                        Set.of("known")))
                .hasMessageContaining("a.md: unknown skill 'unknown' (known: [known])")
                .hasMessageContaining("sup.md: 'skills' is only allowed for type: specialist");
    }
}
