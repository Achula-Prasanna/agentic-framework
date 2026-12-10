package io.github.achulaprasanna.agentic.tool;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.achulaprasanna.agentic.support.TestTools;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.openai.OpenAiTokenCountEstimator;
import dev.langchain4j.service.tool.ToolErrorContext;
import dev.langchain4j.service.tool.ToolExecutionResult;
import dev.langchain4j.service.tool.ToolExecutor;
import dev.langchain4j.service.tool.ToolProviderRequest;
import dev.langchain4j.service.tool.ToolProviderResult;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.invocation.InvocationContext;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AgentToolProviderTest {

    /** A tool call outside an agent: no AgenticScope among the managed parameters. */
    private static final InvocationContext CONTEXT =
            InvocationContext.builder().managedParameters(Map.of()).build();

    private final TestTools testTools = new TestTools();
    private final ToolCatalog catalog = new ToolCatalog(List.of(ToolCatalogTest.beans(testTools)));
    private final ToolSelection projectTools =
            new ToolSelection(List.of(new ToolCriterion("project", null, null)), List.of(), false);

    private ToolProviderResult provide(int maxToolCalls) {
        return new AgentToolProvider("gamma", catalog, projectTools, new ToolSettings(2000, 5), maxToolCalls,
                        new OpenAiTokenCountEstimator("gpt-4o"))
                .provideTools(new ToolProviderRequest("m1", UserMessage.from("hi")));
    }

    private static ToolExecutor executor(ToolProviderResult result, String name) {
        return result.tools().entrySet().stream()
                .filter(e -> e.getKey().name().equals(name))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElseThrow();
    }

    private static ToolExecutionRequest call(String name, String args) {
        return ToolExecutionRequest.builder().id("1").name(name).arguments(args).build();
    }

    @Test
    void exposesOnlyTheSelectedReadTools() {
        assertThat(provide(5).tools().keySet()).extracting(ToolSpecification::name)
                .containsExactly("abc_get_project", "abc_get_project_report");
    }

    @Test
    void aResultAboveTheToolsCapIsReplacedByAnExplicitMarker() {
        ToolExecutionResult result = executor(provide(5), "abc_get_project_report")
                .executeWithContext(call("abc_get_project_report", "{\"projectId\":\"1\"}"), CONTEXT);

        assertThat(result.resultText())
                .startsWith("{\"truncated\":true,\"tool\":\"abc_get_project_report\"")
                .contains("exceeds this tool's limit of 20 tokens")
                .contains("narrower filters")
                .doesNotContain("line of a very long project report");
    }

    @Test
    void theCallBudgetIsSharedByAllToolsOfOneAgentCallAndAnsweredGracefully() {
        ToolProviderResult oneAgentCall = provide(2);
        ToolExecutor project = executor(oneAgentCall, "abc_get_project");
        ToolExecutor report = executor(oneAgentCall, "abc_get_project_report");

        project.executeWithContext(call("abc_get_project", "{\"projectId\":\"1\"}"), CONTEXT);
        report.executeWithContext(call("abc_get_project_report", "{\"projectId\":\"1\"}"), CONTEXT);
        ToolExecutionResult third = project.executeWithContext(call("abc_get_project", "{\"projectId\":\"2\"}"), CONTEXT);

        assertThat(third.isError()).isTrue();
        assertThat(third.resultText()).contains("\"code\":\"tool_budget_exhausted\"").contains("Answer now");
        assertThat(testTools.calls).hasSize(2); // the third call never reached the tool

        // the next agent call gets a fresh budget
        ToolExecutor fresh = executor(provide(2), "abc_get_project");
        assertThat(fresh.executeWithContext(call("abc_get_project", "{\"projectId\":\"3\"}"), CONTEXT).isError())
                .isFalse();
    }

    @Test
    void toolFailuresReachTheModelButInternalErrorsDoNotLeak() {
        ToolErrorContext context = ToolErrorContext.builder()
                .toolExecutionRequest(call("abc_get_project", "{}"))
                .invocationContext(CONTEXT)
                .build();

        String notFound = ToolErrorHandlers.execution()
                .handle(new ToolFailure("not_found", "Project 999 does not exist."), context).text();
        assertThat(notFound).contains("\"code\":\"not_found\"").contains("Project 999 does not exist.");

        String internal = ToolErrorHandlers.execution()
                .handle(new IllegalStateException("ORA-00942 secret internals"), context).text();
        assertThat(internal).contains("\"code\":\"internal_error\"").doesNotContain("ORA-00942");

        String badArgs = ToolErrorHandlers.arguments()
                .handle(new IllegalArgumentException("Unexpected character ('}')"), context).text();
        assertThat(badArgs).contains("\"code\":\"invalid_arguments\"").contains("Unexpected character");

        assertThat(ToolErrorHandlers.hallucinatedToolName().apply(call("abc_fly_to_moon", "{}")).text())
                .contains("\"code\":\"unknown_tool\"").contains("abc_fly_to_moon");
    }
}
