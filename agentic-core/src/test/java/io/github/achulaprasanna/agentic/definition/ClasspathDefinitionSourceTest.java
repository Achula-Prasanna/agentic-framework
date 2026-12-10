package io.github.achulaprasanna.agentic.definition;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.achulaprasanna.agentic.tool.ToolCriterion;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class ClasspathDefinitionSourceTest {

    @Test
    void loadsMarkdownAndJsonFilesWithIncludes() {
        var source = new ClasspathDefinitionSource("classpath:/test-agents/", "classpath:/test-prompts/");

        Map<String, AgentDefinition> byId = source.load().stream()
                .collect(Collectors.toMap(AgentDefinition::id, Function.identity()));

        assertThat(byId).containsOnlyKeys("test-supervisor", "alpha", "beta", "delta", "echo", "gamma");
        assertThat(byId.get("alpha").systemPrompt())
                .startsWith("Alpha specialist.\nLive data is not connected. Never make up data.\n\n## Your reply")
                .contains("specialist-response-v1"); // framework default fragment
        assertThat(byId.get("alpha").origin()).isEqualTo("classpath:/test-agents/alpha.md");
        assertThat(byId.get("beta").systemPrompt())
                .startsWith("Beta specialist.\nLive data is not connected. Never make up data.\n\n## Your reply");
        assertThat(byId.get("beta").origin()).isEqualTo("classpath:/test-agents/beta.json");
        assertThat(byId.get("echo").type()).isEqualTo(AgentType.CUSTOM);
        assertThat(byId.get("echo").handler()).isEqualTo("testEcho");
        assertThat(byId.get("gamma").tools().include())
                .containsExactly(new ToolCriterion("project", null, null));
        assertThat(byId.get("gamma").tools().exclude())
                .containsExactly(new ToolCriterion(null, null, "abc_get_project_rep*"));
        assertThat(byId.get("gamma").maxToolCalls()).isEqualTo(2);
        assertThat(byId.get("alpha").tools()).isNull();
        // test-prompts has no skills-preamble, so the framework default is used
        assertThat(byId.get("delta").skills()).containsExactly("alpha-rules");
        assertThat(byId.get("delta").systemPrompt()).startsWith("Delta specialist.\n\n## Your reply")
                .contains("\n\n## Skills")
                .contains("activate_skill");
        assertThat(byId.get("alpha").systemPrompt()).doesNotContain("## Skills");
        assertThat(byId.get("echo").systemPrompt()).doesNotContain("## Your reply");
        assertThat(byId.get("test-supervisor").systemPrompt())
                .startsWith("Route to the right agent. Be concise.\nUSER: {{context: user}}"); // kept for rendering
    }

    @Test
    void normalisesLocations() {
        assertThat(ClasspathDefinitionSource.folder("classpath:/agents")).isEqualTo("agents/");
        assertThat(ClasspathDefinitionSource.folder("/agents/")).isEqualTo("agents/");
        assertThat(ClasspathDefinitionSource.folder("classpath*:agents/")).isEqualTo("agents/");
    }

    @Test
    void emptyLocationYieldsNoDefinitions() {
        assertThat(new ClasspathDefinitionSource("classpath:/does-not-exist/", "classpath:/test-prompts/").load())
                .isEmpty();
    }
}
