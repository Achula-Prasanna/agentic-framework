package io.github.achulaprasanna.agentic.system;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.achulaprasanna.agentic.definition.AgentDefinition;
import io.github.achulaprasanna.agentic.definition.AgentType;
import io.github.achulaprasanna.agentic.model.ModelProfile;
import io.github.achulaprasanna.agentic.model.ModelRegistry;
import io.github.achulaprasanna.agentic.response.EnvelopeSettings;
import io.github.achulaprasanna.agentic.skill.SkillLibrary;
import io.github.achulaprasanna.agentic.support.ScriptedModelProvider;
import io.github.achulaprasanna.agentic.support.TestTools;
import io.github.achulaprasanna.agentic.tool.BeanToolSource;
import io.github.achulaprasanna.agentic.tool.ToolCatalog;
import io.github.achulaprasanna.agentic.tool.ToolSettings;
import dev.langchain4j.model.openai.OpenAiTokenCountEstimator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

class BudgetCheckTest {

    private static final OpenAiTokenCountEstimator TOKENS = new OpenAiTokenCountEstimator("gpt-4o");

    private static BudgetCheck.Inputs inputs(Integer supervisorWindow, Integer specialistWindow, Integer maxOut) {
        var registry = new ModelRegistry(Map.of(
                        "default", new ModelProfile("default", "scripted", "m", null, null, null, null, null, false,
                                supervisorWindow, null),
                        "fast", new ModelProfile("fast", "scripted", "m", null, null, null, null, null, false,
                                specialistWindow, maxOut)),
                List.of(new ScriptedModelProvider()));
        var beans = new StaticListableBeanFactory();
        beans.addBean("tools", new TestTools());
        return new BudgetCheck.Inputs(registry, new ToolCatalog(List.of(new BeanToolSource(beans))),
                new ToolSettings(2000, 5), SkillLibrary.load("classpath:/test-skills/", BudgetCheckTest.class
                        .getClassLoader()), new EnvelopeSettings(800, 2), 3000, 2400, "Today is {{today}}.", TOKENS);
    }

    private static final AgentDefinition SUPERVISOR =
            AgentDefinition.builder("sup", AgentType.SUPERVISOR, "sup.md").description("s").model("default").systemPrompt("Route.").build();
    private static final AgentDefinition SPECIALIST = AgentDefinition.builder("gamma", AgentType.SPECIALIST, "gamma.md").description("Answers project questions.").model("fast").systemPrompt("Gamma.").domains(List.of("project")).maxToolCalls(3).skills(List.of("alpha-rules")).build();

    @Test
    void agentsThatFitPassAndProfilesWithoutAWindowAreNotChecked() {
        assertThat(BudgetCheck.check(List.of(SUPERVISOR, SPECIALIST), inputs(16_000, 16_000, null))).isEmpty();
        assertThatCode(() -> BudgetCheck.check(List.of(SUPERVISOR, SPECIALIST), inputs(null, null, null)))
                .doesNotThrowAnyException();
    }

    @Test
    void aSpecialistThatMayNotFitIsAWarningWithTheArithmetic() {
        // 3 tool calls x 2000 tokens alone exceed a 4k window
        assertThat(BudgetCheck.check(List.of(SUPERVISOR, SPECIALIST), inputs(null, 4096, null)))
                .singleElement().asString()
                .contains("gamma.md: may need up to ~")
                .contains("model profile 'fast' has contextWindow 4096")
                .contains("tool results 3x2000 6000")
                .contains("repair 1600")
                .contains("Lower limits.maxToolCalls");
    }

    @Test
    void theSupervisorIsCheckedWithLangChain4jsPlannerPromptMeasured() {
        assertThat(BudgetCheck.plannerPromptTokens(TOKENS)).isBetween(200, 800);
        // context 3000 + planner memory 2000 + envelope 800 + request + reply + planner prompt > 6000
        assertThat(BudgetCheck.check(List.of(SUPERVISOR, SPECIALIST), inputs(6000, null, null)))
                .singleElement().asString()
                .contains("sup.md: may need up to ~")
                .contains("context 3000 + planner memory 2400 + last envelope 800")
                .contains("Lower agentic.context.max-tokens");
    }

    @Test
    void aReplyCapBelowTheEnvelopeCapFails() {
        assertThatThrownBy(() -> BudgetCheck.check(List.of(SPECIALIST), inputs(null, 100_000, 500)))
                .hasMessageContaining("gamma.md: model profile 'fast' has maxOutputTokens 500, below"
                        + " agentic.envelope.max-tokens 800");
    }

    @Test
    void aTurnMemoryThatCannotHoldThreeRepliesIsAWarning() {
        var in = inputs(null, null, null);
        var small = new BudgetCheck.Inputs(in.models(), in.tools(), in.toolSettings(), in.skills(), in.envelope(),
                in.contextMaxTokens(), 2000, in.specialistContextTemplate(), in.estimator());

        assertThat(BudgetCheck.check(List.of(SUPERVISOR, SPECIALIST), small)).singleElement().asString()
                .startsWith("agentic.memory.planner-max-tokens 2000 holds fewer than 3 specialist replies of up to 800")
                .endsWith("Use at least 2400.");
    }
}
