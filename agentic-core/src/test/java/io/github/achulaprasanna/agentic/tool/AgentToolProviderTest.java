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
import io.github.achulaprasanna.agentic.context.RequestContext;
import io.github.achulaprasanna.agentic.support.TestUsers;
import dev.langchain4j.agentic.scope.AgenticScope;
import dev.langchain4j.agentic.scope.DefaultAgenticScope;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AgentToolProviderTest {

    /** A tool call outside an agent: no AgenticScope among the managed parameters. */
    private static final InvocationContext CONTEXT =
            InvocationContext.builder().managedParameters(Map.of()).build();

    private final TestTools testTools = new TestTools();
    private final ToolCatalog catalog = new ToolCatalog(List.of(ToolCatalogTest.beans(testTools)));
    /** gamma-like agent: the project domain, plus the reporting domain of the over-long report tool. */
    private final Set<String> projectTools = Set.of("project", "reporting");

    private ToolProviderResult provide(int maxToolCalls) {
        // result cap 200 tokens: the report tool's ~350-token result is over it, the project tool's is not
        return new AgentToolProvider("gamma", ToolRuntime.readOnly(catalog, new ToolSettings(200, 5),
                        new OpenAiTokenCountEstimator("gpt-4o")), projectTools, maxToolCalls)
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
    void exposesOnlyTheSelectedReadToolsPlusThePageReader() {
        assertThat(provide(5).tools().keySet()).extracting(ToolSpecification::name)
                .containsExactly("abc_get_project", "abc_get_project_report", "read_result_page");
    }

    @Test
    void aResultAboveThePageSizeComesInPagesTheModelCanRead() {
        ToolProviderResult tools = provide(5);
        ToolExecutionResult first = executor(tools, "abc_get_project_report")
                .executeWithContext(call("abc_get_project_report", "{\"projectId\":\"1\"}"), CONTEXT);

        assertThat(first.resultText())
                .startsWith("[Page 1 of ")
                .contains("of the result of abc_get_project_report")
                .contains("Result id: r1.")
                .contains("line of a very long project report");
        int pages = Integer.parseInt(first.resultText().replaceAll("(?s)^\\[Page 1 of (\\d+) .*", "$1"));
        assertThat(pages).isGreaterThan(1);

        ToolExecutionResult last = executor(tools, "read_result_page")
                .executeWithContext(call("read_result_page", "{\"resultId\":\"r1\",\"page\":" + pages + "}"), CONTEXT);
        assertThat(last.resultText()).startsWith("[Page " + pages + " of " + pages + " of result r1 (abc_get_project_report).]");

        ToolExecutionResult unknown = executor(tools, "read_result_page")
                .executeWithContext(call("read_result_page", "{\"resultId\":\"r9\",\"page\":2}"), CONTEXT);
        assertThat(unknown.resultText()).contains("\"code\":\"not_found\"");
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

    // ---- ToolAccessPolicy ----

    private static ToolProviderRequest requestFor(RequestContext caller) {
        AgenticScope scope = DefaultAgenticScope.ephemeralAgenticScope();
        if (caller != null) {
            scope.writeState(RequestContext.SCOPE_KEY, caller);
        }
        return ToolProviderRequest.builder()
                .invocationContext(InvocationContext.builder()
                        .managedParameters(Map.of(AgenticScope.class, scope))
                        .build())
                .userMessage(UserMessage.from("hi"))
                .build();
    }

    private List<String> offered(ToolProviderRequest request, ToolAccessPolicy... policies) {
        ToolRuntime runtime = new ToolRuntime(catalog, new ToolSettings(2000, 5),
                new OpenAiTokenCountEstimator("gpt-4o"), () -> List.of(policies), WriteProposals.NONE);
        return new AgentToolProvider("gamma", runtime, projectTools, 5)
                .provideTools(request).tools().keySet().stream().map(ToolSpecification::name).toList();
    }

    private static final RequestContext PAT = TestUsers.request("c1");

    @Test
    void withoutPoliciesEverySelectedToolIsOffered() {
        assertThat(offered(requestFor(null))).containsExactly("abc_get_project", "abc_get_project_report", "read_result_page");
    }

    @Test
    void aPolicyNarrowsTheToolsForTheCaller() {
        List<String> seen = new ArrayList<>();
        ToolAccessPolicy onlyProject = (agent, selected, caller) -> {
            seen.add(agent + ":" + caller.user().userId() + ":" + selected.size());
            return selected.stream().filter(t -> t.name().equals("abc_get_project")).toList();
        };

        assertThat(offered(requestFor(PAT), onlyProject)).containsExactly("abc_get_project", "read_result_page");
        assertThat(seen).containsExactly("gamma:pat:2");
    }

    @Test
    void policiesApplyInTurnAndCanOnlyRemove() {
        CatalogTool foreign = catalog.tools().stream()
                .filter(t -> t.name().equals("abc_search_timesheets")).findFirst().orElseThrow();
        ToolAccessPolicy tryToAdd = (agent, selected, caller) -> {
            List<CatalogTool> more = new ArrayList<>(selected);
            more.add(foreign); // not selected for gamma: ignored
            return more;
        };
        ToolAccessPolicy dropReport = (agent, selected, caller) ->
                selected.stream().filter(t -> !t.name().endsWith("_report")).toList();

        assertThat(offered(requestFor(PAT), tryToAdd, dropReport)).containsExactly("abc_get_project", "read_result_page");
    }

    @Test
    void policiesFailClosed() {
        ToolAccessPolicy all = (agent, selected, caller) -> selected;
        ToolAccessPolicy broken = (agent, selected, caller) -> {
            throw new IllegalStateException("grant service down");
        };

        assertThat(offered(requestFor(null), all)).as("no caller").isEmpty();
        assertThat(offered(requestFor(PAT), broken)).as("policy failed").isEmpty();
        assertThat(offered(requestFor(PAT), (agent, selected, caller) -> null)).as("null result").isEmpty();
    }
}
