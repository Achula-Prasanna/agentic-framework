package io.github.achulaprasanna.agentic.abc;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.achulaprasanna.agentic.AgenticAssistant;
import io.github.achulaprasanna.agentic.AssistantReply;
import io.github.achulaprasanna.agentic.abc.gateway.PageRequest;
import io.github.achulaprasanna.agentic.spring.EnableAgenticFramework;
import io.github.achulaprasanna.agentic.support.ScriptedChatModel;
import io.github.achulaprasanna.agentic.support.ScriptedModelProvider;
import io.github.achulaprasanna.agentic.support.TestUsers;
import io.github.achulaprasanna.agentic.system.AgenticSystem;
import io.github.achulaprasanna.agentic.system.AgenticSystemHolder;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.MapPropertySource;

/** The abc_ tools inside real LangChain4j agents, driven by the scripted model. */
class AbcToolsAgentTest {

    @Configuration
    @EnableAgenticFramework
    @Import(AbcToolsConfiguration.class)
    static class Config {
        @Bean
        ScriptedModelProvider scriptedModelProvider() {
            return new ScriptedModelProvider();
        }
    }

    private AnnotationConfigApplicationContext ctx;

    @BeforeEach
    void start() {
        ctx = new AnnotationConfigApplicationContext();
        ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", Map.of(
                "agentic.definitions.location", "classpath:/abc-test-agents/",
                "agentic.prompts.location", "classpath:/test-prompts/",
                "agentic.models.location", "classpath:/test-models.yaml",
                "agentic.limits.timeout", "10s")));
        ctx.register(Config.class);
        ctx.refresh();
    }

    @AfterEach
    void stop() {
        ctx.close();
    }

    private ScriptedChatModel model(String profile) {
        return ctx.getBean(ScriptedModelProvider.class).model(profile);
    }

    @Test
    void eachSpecialistGetsTheToolsOfItsDomainAndNoToolIsLeftOver() {
        var binding = ctx.getBean(AgenticSystemHolder.class).current().toolBinding();

        assertThat(binding.toolsByAgent().get("project-agent")).containsExactly(
                "abc_get_project", "abc_get_project_health", "abc_get_project_tasks", "abc_get_resource_allocation",
                "abc_search_projects", "abc_update_task_progress");
        assertThat(binding.toolsByAgent().get("timesheet-agent")).containsExactly(
                "abc_add_timesheet_line", "abc_get_missing_timesheets", "abc_get_timesheet", "abc_search_timesheets",
                "abc_submit_timesheet");
        assertThat(binding.toolsByAgent().get("resource-agent")).containsExactly(
                "abc_get_overallocated_resources", "abc_get_resource_allocation", "abc_search_resources");
        assertThat(binding.unselectedTools()).isEmpty();
    }

    @Test
    void theAgentPagesWithNextCursorThenAnswersFromTheToolResults() {
        model("default").plan(
                """
                {"agentName": "project-agent", "arguments": {"task": "health of project Apollo"}}""",
                """
                {"agentName": "done", "arguments": {"response": "Apollo (30123) is RED."}}""");
        model("fast").specialist(
                ScriptedChatModel.toolCall("abc_search_projects", "{\"limit\": 2}"),
                ScriptedChatModel.toolCall("abc_search_projects",
                        "{\"limit\": 2, \"cursor\": \"" + PageRequest.cursorAt(2) + "\"}"),
                ScriptedChatModel.toolCall("abc_get_project_health", "{\"projectId\": \"30123\"}"),
                ScriptedChatModel.envelope("complete", "Apollo (30123) is RED: integration testing is behind."));

        AssistantReply reply = ctx.getBean(AgenticAssistant.class)
                .chat(TestUsers.request("c1"), "What's the health of project Apollo?");

        assertThat(reply.answer()).isEqualTo("Apollo (30123) is RED.");
        List<ChatRequest> calls = model("fast").requests();
        assertThat(calls.get(0).toolSpecifications()).extracting(ToolSpecification::name)
                .contains("abc_get_project_health").doesNotContain("abc_search_timesheets");
        List<String> results = toolResults(calls.get(calls.size() - 1));
        assertThat(results.get(0)).contains("\"truncated\":true", "\"nextCursor\":\"" + PageRequest.cursorAt(2));
        assertThat(results.get(1)).contains("\"returned\":2").doesNotContain("truncated");
        assertThat(results.get(2)).contains("\"overall\":\"RED\"", "vendor");
    }

    @Test
    void unknownProjectReachesTheModelAsNotFound() {
        model("default").plan(
                """
                {"agentName": "project-agent", "arguments": {"task": "health of project 999"}}""",
                """
                {"agentName": "done", "arguments": {"response": "Project 999 was not found."}}""");
        model("fast").specialist(
                ScriptedChatModel.toolCall("abc_get_project_health", "{\"projectId\": \"999\"}"),
                ScriptedChatModel.envelope("complete", "There is no project 999."));

        ctx.getBean(AgenticAssistant.class).chat(TestUsers.request("c1"), "How is project 999?");

        List<ChatRequest> calls = model("fast").requests();
        assertThat(toolResults(calls.get(calls.size() - 1)).get(0))
                .contains("\"code\":\"not_found\"", "No project with id '999'");
    }

    private static List<String> toolResults(ChatRequest request) {
        return request.messages().stream()
                .filter(ToolExecutionResultMessage.class::isInstance)
                .map(m -> ((ToolExecutionResultMessage) m).text())
                .toList();
    }
}
