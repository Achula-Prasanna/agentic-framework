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
import io.github.achulaprasanna.agentic.tool.ToolCriterion;
import io.github.achulaprasanna.agentic.tool.ToolSelection;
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
                        .getClassLoader()), new EnvelopeSettings(800, 2), 3000, 2000, "Today is {{today}}.", TOKENS);
    }

    private static final AgentDefinition SUPERVISOR =
            new AgentDefinition("sup", AgentType.SUPERVISOR, "s", "default", null, null, "Route.", "sup.md");
    private static final AgentDefinition SPECIALIST = new AgentDefinition("gamma", AgentType.SPECIALIST,
            "Answers project questions.", "fast", null, null, "Gamma.", "gamma.md",
            new ToolSelection(List.of(new ToolCriterion("project", null, null)), List.of(), false), 3,
            List.of("alpha-rules"));

    @Test
    void agentsThatFitPassAndProfilesWithoutAWindowAreNotChecked() {
        assertThatCode(() -> BudgetCheck.check(List.of(SUPERVISOR, SPECIALIST), inputs(16_000, 16_000, null)))
                .doesNotThrowAnyException();
        assertThatCode(() -> BudgetCheck.check(List.of(SUPERVISOR, SPECIALIST), inputs(null, null, null)))
                .doesNotThrowAnyException();
    }

    @Test
    void aSpecialistThatCannotFitFailsWithTheArithmetic() {
        // 3 tool calls x 2000 tokens alone exceed a 4k window
        assertThatThrownBy(() -> BudgetCheck.check(List.of(SUPERVISOR, SPECIALIST), inputs(null, 4096, null)))
                .hasMessageContaining("gamma.md: needs up to ~")
                .hasMessageContaining("model profile 'fast' has contextWindow 4096")
                .hasMessageContaining("tool results 3x2000 6000")
                .hasMessageContaining("repair 1600")
                .hasMessageContaining("Lower limits.maxToolCalls");
    }

    @Test
    void theSupervisorIsCheckedWithLangChain4jsPlannerPromptMeasured() {
        assertThat(BudgetCheck.plannerPromptTokens(TOKENS)).isBetween(200, 800);
        // context 3000 + planner memory 2000 + envelope 800 + request + reply + planner prompt > 6000
        assertThatThrownBy(() -> BudgetCheck.check(List.of(SUPERVISOR, SPECIALIST), inputs(6000, null, null)))
                .hasMessageContaining("sup.md: needs up to ~")
                .hasMessageContaining("context 3000 + planner memory 2000 + last envelope 800")
                .hasMessageContaining("Lower agentic.context.max-tokens");
    }

    @Test
    void aReplyCapBelowTheEnvelopeCapFails() {
        assertThatThrownBy(() -> BudgetCheck.check(List.of(SPECIALIST), inputs(null, 100_000, 500)))
                .hasMessageContaining("gamma.md: model profile 'fast' has maxOutputTokens 500, below"
                        + " agentic.envelope.max-tokens 800");
    }
}
