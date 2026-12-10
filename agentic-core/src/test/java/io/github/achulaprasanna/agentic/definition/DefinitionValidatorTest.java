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
        return new AgentDefinition("sup", AgentType.SUPERVISOR, null, "default", null, null, "route", file);
    }

    private static AgentDefinition spec(String id, String file) {
        return new AgentDefinition(id, AgentType.SPECIALIST, "does " + id, "default", null, null, "prompt", file);
    }

    @Test
    void validSetPasses() {
        var custom = new AgentDefinition("echo", AgentType.CUSTOM, "echo", null, null, "echoBean", "", "echo.md");
        assertThatCode(() -> DefinitionValidator.validate(
                        List.of(sup("sup.md"), spec("a", "a.md"), custom), PROFILES, HANDLERS))
                .doesNotThrowAnyException();
    }

    @Test
    void reportsEveryProblemWithItsFile() {
        var noId = new AgentDefinition(null, AgentType.SPECIALIST, "d", "default", null, null, "p", "noid.md");
        var noDesc = new AgentDefinition("x", AgentType.SPECIALIST, null, "default", null, null, "p", "nodesc.md");
        var badModel = new AgentDefinition("y", AgentType.SPECIALIST, "d", "gpt-9", null, null, "p", "badmodel.md");
        var noPrompt = new AgentDefinition("z", AgentType.SPECIALIST, "d", "default", null, null, "", "noprompt.md");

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
        var noHandler = new AgentDefinition("c1", AgentType.CUSTOM, "d", null, null, null, "", "c1.md");
        var unknown = new AgentDefinition("c2", AgentType.CUSTOM, "d", null, null, "nope", "", "c2.md");
        assertThatThrownBy(() -> DefinitionValidator.validate(
                        List.of(sup("s.md"), noHandler, unknown), PROFILES, HANDLERS))
                .hasMessageContaining("c1.md: custom agent needs 'handler: <beanName>'")
                .hasMessageContaining("c2.md: handler bean 'nope' not found");
    }

    @Test
    void handlerOnlyAllowedForCustom() {
        var withHandler = new AgentDefinition("a", AgentType.SPECIALIST, "d", "default", null, "x", "p", "a.md");
        assertThatThrownBy(() -> DefinitionValidator.validate(List.of(sup("s.md"), withHandler), PROFILES, HANDLERS))
                .hasMessageContaining("a.md: 'handler' is only allowed for type: custom");
    }

    @Test
    void leftoverTemplateBracesAreRejected() {
        var braces = new AgentDefinition("a", AgentType.SPECIALIST, "d", "default", null, null, "hi {{name}}", "a.md");
        assertThatThrownBy(() -> DefinitionValidator.validate(List.of(sup("s.md"), braces), PROFILES, HANDLERS))
                .hasMessageContaining("a.md: system prompt contains '{{'");
    }

    @Test
    void badIdIsRejected() {
        assertThatThrownBy(() -> DefinitionValidator.validate(
                        List.of(sup("s.md"), spec("has space", "a.md")), PROFILES, HANDLERS))
                .hasMessageContaining("a.md: id 'has space' must match");
    }
}
