package io.github.achulaprasanna.agentic.skill;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.achulaprasanna.agentic.definition.DefinitionException;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.exception.ToolErrorVisibleToLlm;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.service.tool.ToolExecutor;
import dev.langchain4j.service.tool.ToolProviderRequest;
import dev.langchain4j.skills.Skill;
import dev.langchain4j.skills.Skills;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SkillLibraryTest {

    private static final ClassLoader CL = SkillLibraryTest.class.getClassLoader();

    @Test
    void loadsSkillFoldersFromTheClasspath() {
        SkillLibrary library = SkillLibrary.load("classpath:/test-skills/", CL);

        assertThat(library.names()).containsExactlyInAnyOrder("alpha-rules", "beta-rules");
    }

    @Test
    void aMissingLocationIsAnEmptyLibrary() {
        assertThat(SkillLibrary.load("classpath:/no-such-skills/", CL).names()).isEmpty();
        assertThat(SkillLibrary.load("/no/such/dir", CL).names()).isEmpty();
    }

    @Test
    void invalidSkillsFailStartupNamingTheSkill() {
        assertThatThrownBy(() -> SkillLibrary.load("classpath:/bad-skills/", CL))
                .isInstanceOf(DefinitionException.class)
                .hasMessageContaining("classpath:/bad-skills/no-description/SKILL.md: description cannot be null or blank");
        assertThatThrownBy(() -> new SkillLibrary(List.of(
                        skill("Bad_Name", "d"), skill("braces", "use {{x}}"), skill("twice", "d"), skill("twice", "d")),
                "test"))
                .hasMessageContaining("skill 'Bad_Name': 'name' must be lowercase")
                .hasMessageContaining("skill 'braces': 'description' must not contain '{{'")
                .hasMessageContaining("skill 'twice': defined twice");
    }

    @Test
    void anAgentSeesAndCanActivateOnlyItsOwnSkills() {
        Skills alphaOnly = SkillLibrary.load("classpath:/test-skills/", CL).forAgent(List.of("alpha-rules"));

        assertThat(alphaOnly.formatAvailableSkills())
                .contains("<name>alpha-rules</name>")
                .doesNotContain("beta-rules");

        var tools = alphaOnly.toolProvider().provideTools(new ToolProviderRequest("m", UserMessage.from("x"))).tools();
        // alpha-rules has no extra files, so there is no read_skill_resource tool
        assertThat(tools.keySet()).extracting(ToolSpecification::name).containsExactly("activate_skill");
        ToolExecutor activate = tools.values().iterator().next();
        InvocationContext ctx = InvocationContext.builder().managedParameters(Map.of()).build();

        assertThat(activate.executeWithContext(call("{\"skill_name\": \"alpha-rules\"}"), ctx).resultText())
                .contains("ALPHA RULE BODY");
        assertThatThrownBy(() -> activate.executeWithContext(call("{\"skill_name\": \"beta-rules\"}"), ctx))
                .isInstanceOf(ToolErrorVisibleToLlm.class)
                .hasMessageContaining("There is no skill with name 'beta-rules'")
                .hasMessageContaining("'alpha-rules'");
    }

    @Test
    void unknownNamesAreRejected() {
        assertThatThrownBy(() -> SkillLibrary.load("classpath:/test-skills/", CL).forAgent(List.of("nope")))
                .hasMessageContaining("unknown skill 'nope'");
    }

    private static ToolExecutionRequest call(String args) {
        return ToolExecutionRequest.builder().id("1").name("activate_skill").arguments(args).build();
    }

    private static Skill skill(String name, String description) {
        return Skill.builder().name(name).description(description).content("body").build();
    }
}
