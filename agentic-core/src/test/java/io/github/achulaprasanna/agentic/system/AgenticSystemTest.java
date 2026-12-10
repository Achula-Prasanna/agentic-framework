package io.github.achulaprasanna.agentic.system;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static io.github.achulaprasanna.agentic.support.TestUsers.request;

import io.github.achulaprasanna.agentic.AgenticAssistant;
import io.github.achulaprasanna.agentic.AssistantReply;
import io.github.achulaprasanna.agentic.context.PageContext;
import io.github.achulaprasanna.agentic.context.RequestContext;
import io.github.achulaprasanna.agentic.support.TestTools;
import io.github.achulaprasanna.agentic.support.TestUsers;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import io.github.achulaprasanna.agentic.definition.AgentDefinition;
import io.github.achulaprasanna.agentic.definition.DefinitionException;
import io.github.achulaprasanna.agentic.spring.EnableAgenticFramework;
import io.github.achulaprasanna.agentic.support.ScriptedChatModel;
import io.github.achulaprasanna.agentic.support.ScriptedModelProvider;
import dev.langchain4j.agentic.planner.AgentArgument;
import dev.langchain4j.agentic.planner.AgentInstance;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;

/** Builds the real agentic system through the Spring configuration, with scripted models instead of an LLM. */
class AgenticSystemTest {

    static final List<String> ECHO_CALLS = new CopyOnWriteArrayList<>();
    /** The RequestContext the echo agent found in the scope, one entry per echo call. */
    static final List<Object> ECHO_CONTEXTS = new CopyOnWriteArrayList<>();

    @Configuration
    @EnableAgenticFramework
    static class TestConfig {
        @Bean
        ScriptedModelProvider scriptedModelProvider() {
            return new ScriptedModelProvider();
        }

        @Bean
        TestTools testTools() {
            return new TestTools();
        }

        @Bean
        CustomAgent testEcho() {
            return (task, scope) -> {
                ECHO_CALLS.add(task);
                ECHO_CONTEXTS.add(scope.readState(RequestContext.SCOPE_KEY));
                return "echo: " + task;
            };
        }
    }

    private AnnotationConfigApplicationContext ctx;

    /** A tool bean added by a host without touching any agent definition. */
    @Configuration
    static class ExtraToolConfig {
        @Bean
        MilestoneTools extraProjectTools() {
            return new MilestoneTools();
        }
    }

    static class MilestoneTools {
        @Tool(name = "abc_get_project_milestones", value = "Returns a project's milestones.", metadata = """
                {"abc.domain": "project", "abc.sideEffect": "READ"}""")
        public String milestones(@P("the project id") String projectId) {
            return "[]";
        }
    }

    private AnnotationConfigApplicationContext start(Map<String, Object> overrides, Class<?>... extraConfig) {
        Map<String, Object> props = new HashMap<>(Map.of(
                "agentic.definitions.location", "classpath:/test-agents/",
                "agentic.prompts.location", "classpath:/test-prompts/",
                "agentic.models.location", "classpath:/test-models.yaml",
                "agentic.skills.location", "classpath:/test-skills/",
                "agentic.limits.timeout", "10s"));
        props.putAll(overrides);
        ctx = new AnnotationConfigApplicationContext();
        ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", props));
        ctx.register(TestConfig.class);
        if (extraConfig.length > 0) {
            ctx.register(extraConfig);
        }
        ctx.refresh();
        return ctx;
    }

    @AfterEach
    void close() {
        ECHO_CALLS.clear();
        ECHO_CONTEXTS.clear();
        if (ctx != null) {
            ctx.close();
        }
    }

    private ScriptedChatModel model(String profile) {
        return ctx.getBean(ScriptedModelProvider.class).model(profile);
    }

    @Test
    void buildsSupervisorWithAllSubAgentsFromTheFiles() {
        start(Map.of());
        AgenticSystem system = ctx.getBean(AgenticSystem.class);

        assertThat(system.definition().id()).isEqualTo("test-supervisor");
        assertThat(system.registeredSubAgentNames()).containsExactlyInAnyOrder("alpha", "beta", "delta", "echo", "gamma");
        assertThat(system.subAgents()).extracting(AgentDefinition::id)
                .containsExactlyInAnyOrder("alpha", "beta", "delta", "echo", "gamma");
    }

    @Test
    void customAgentBeanIsRegisteredAsANonAiSubAgentWithTheFileDescription() {
        start(Map.of());
        var echo = ((AgentInstance) ctx.getBean(AgenticSystem.class).supervisor())
                .subagents().stream()
                .filter(a -> a.name().equals("echo"))
                .findFirst()
                .orElseThrow();
        assertThat(echo.description()).isEqualTo("Echoes the task back. For testing only.");
        assertThat(echo.arguments()).extracting(AgentArgument::name).containsExactly(AgenticSystemBuilder.TASK_KEY);
    }

    @Test
    void supervisorDelegatesAndWritesTheFinalAnswer() {
        start(Map.of());
        model("default").plan(
                """
                {"agentName": "alpha", "arguments": {"task": "status of Apollo"}}""",
                """
                {"agentName": "done", "arguments": {"response": "Apollo: live data is not connected yet."}}""");

        AssistantReply reply = ctx.getBean(AgenticAssistant.class).chat(request("c1"), "What's the status of project Apollo?");

        assertThat(reply.answer()).isEqualTo("Apollo: live data is not connected yet.");
        assertThat(reply.invokedAgents()).containsExactly("alpha");
        // alpha uses profile 'fast' (its own model), and got the task the supervisor wrote, with its system prompt
        List<ChatRequest> alphaCalls = model("fast").requests();
        assertThat(alphaCalls).hasSize(1);
        assertThat(alphaCalls.get(0).messages().toString())
                .contains("Alpha specialist.")
                .contains("Never make up data.")
                .contains("status of Apollo");
        // the supervisor file body reached LangChain4j as supervisor context
        assertThat(model("default").requests().get(0).messages().toString())
                .contains("Route to the right agent. Be concise.");
    }

    @Test
    void supervisorCanAnswerWithoutDelegating() {
        start(Map.of());
        model("default").plan("""
                {"agentName": "done", "arguments": {"response": "Hi! How can I help?"}}""");

        AssistantReply reply = ctx.getBean(AgenticAssistant.class).chat(request("c1"), "Hi!");

        assertThat(reply.answer()).isEqualTo("Hi! How can I help?");
        assertThat(reply.invokedAgents()).isEmpty();
        assertThat(model("fast").requests()).isEmpty();
    }

    @Test
    void customJavaAgentIsInvokedLikeAnyOtherAgent() {
        start(Map.of());
        model("default").plan(
                """
                {"agentName": "echo", "arguments": {"task": "ping"}}""",
                """
                {"agentName": "done", "arguments": {"response": "echo said ping"}}""");

        AssistantReply reply = ctx.getBean(AgenticAssistant.class).chat(request("c1"), "echo ping");

        assertThat(ECHO_CALLS).containsExactly("ping");
        assertThat(reply.invokedAgents()).containsExactly("echo");
        assertThat(reply.answer()).isEqualTo("echo said ping");
    }

    @Test
    void multipleAgentsCanBeInvokedForOneMessage() {
        start(Map.of());
        model("default").plan(
                """
                {"agentName": "alpha", "arguments": {"task": "Apollo status"}}""",
                """
                {"agentName": "beta", "arguments": {"task": "missing timesheets"}}""",
                """
                {"agentName": "done", "arguments": {"response": "combined"}}""");

        AssistantReply reply = ctx.getBean(AgenticAssistant.class).chat(request("c1"), "Apollo status and my timesheets");

        assertThat(reply.invokedAgents()).containsExactly("alpha", "beta");
        assertThat(reply.answer()).isEqualTo("combined");
    }

    @Test
    void maxIterationsIsEnforcedByLangChain4j() {
        start(Map.of("agentic.limits.max-iterations", "2"));
        // the planner would keep delegating forever; only two invocations are allowed
        model("default").plan(
                """
                {"agentName": "alpha", "arguments": {"task": "one"}}""",
                """
                {"agentName": "alpha", "arguments": {"task": "two"}}""");

        AssistantReply reply = ctx.getBean(AgenticAssistant.class).chat(request("c1"), "loop");

        assertThat(reply.invokedAgents()).containsExactly("alpha", "alpha");
        // when the limit is hit, LangChain4j returns the last sub-agent response (not a supervisor summary)
        assertThat(reply.answer()).isEqualTo("[Alpha specialist.] handled: two");
    }

    @Test
    void conversationMemoryIsKeptPerConversationId() {
        start(Map.of());
        ScriptedChatModel planner = model("default");
        AgenticAssistant assistant = ctx.getBean(AgenticAssistant.class);

        planner.plan("""
                {"agentName": "done", "arguments": {"response": "noted"}}""");
        assistant.chat(request("conv-A"), "My project is Apollo");
        planner.plan("""
                {"agentName": "done", "arguments": {"response": "ok"}}""");
        assistant.chat(request("conv-A"), "What is its status?");
        planner.plan("""
                {"agentName": "done", "arguments": {"response": "ok"}}""");
        assistant.chat(request("conv-B"), "What is its status?");

        List<ChatRequest> calls = planner.requests();
        assertThat(userTexts(calls.get(1))).anyMatch(t -> t.contains("My project is Apollo"));
        assertThat(userTexts(calls.get(2))).noneMatch(t -> t.contains("My project is Apollo"));
    }

    @Test
    void requestContextOfEachTurnReachesTheAgentsThroughTheScope() {
        start(Map.of());
        ScriptedChatModel planner = model("default");
        AgenticAssistant assistant = ctx.getBean(AgenticAssistant.class);
        RequestContext onProject = request("c1").withPage(new PageContext("project", "30123"));
        RequestContext noPage = request("c1");

        planner.plan(
                """
                {"agentName": "echo", "arguments": {"task": "one"}}""",
                """
                {"agentName": "done", "arguments": {"response": "ok"}}""");
        assistant.chat(onProject, "echo one");
        planner.plan(
                """
                {"agentName": "echo", "arguments": {"task": "two"}}""",
                """
                {"agentName": "done", "arguments": {"response": "ok"}}""");
        assistant.chat(noPage, "echo two");

        // the second turn sees its own context, not the page of the first turn
        assertThat(ECHO_CONTEXTS).containsExactly(onProject, noPage);
        assertThat(((RequestContext) ECHO_CONTEXTS.get(0)).user()).isEqualTo(TestUsers.PAT);
    }

    @Test
    void requestContextIsNotShownToThePlanner() {
        start(Map.of());
        model("default").plan("""
                {"agentName": "done", "arguments": {"response": "hi"}}""");

        ctx.getBean(AgenticAssistant.class)
                .chat(request("c1").withPage(new PageContext("project", "30123")), "Hi!");

        // Phase 2 step 1 only plumbs the context; it reaches the supervisor prompt through context contributors
        assertThat(model("default").requests().get(0).messages().toString()).doesNotContain("30123");
    }

    @Test
    void specialistCallsItsSelectedToolsAsTheCurrentUser() {
        start(Map.of());
        model("default").plan(
                """
                {"agentName": "gamma", "arguments": {"task": "health of project 30123"}}""",
                """
                {"agentName": "done", "arguments": {"response": "Apollo is red."}}""");
        model("fast").specialist(
                ScriptedChatModel.toolCall("abc_get_project", "{\"projectId\": \"30123\"}"),
                AiMessage.from("Project 30123 (Apollo) is red."));

        AssistantReply reply = ctx.getBean(AgenticAssistant.class).chat(request("c1"), "How is project 30123?");

        assertThat(reply.answer()).isEqualTo("Apollo is red.");
        assertThat(reply.invokedAgents()).containsExactly("gamma");
        // the tool ran once, and read the user from the RequestContext in the scope
        assertThat(ctx.getBean(TestTools.class).calls).containsExactly("abc_get_project:30123:pat");
        List<ChatRequest> gammaCalls = model("fast").requests();
        // the model saw only the selected READ tools: not the excluded report, the WRITE tools or other domains
        assertThat(gammaCalls.get(0).toolSpecifications()).extracting(ToolSpecification::name)
                .containsExactly("abc_get_project");
        assertThat(toolResults(gammaCalls.get(1))).containsExactly("{\"id\":\"30123\",\"name\":\"Apollo\",\"health\":\"red\"}");
    }

    @Test
    void toolProblemsGoBackToTheModelAsStructuredErrors() {
        start(Map.of());
        model("default").plan(
                """
                {"agentName": "gamma", "arguments": {"task": "projects 999 and boom"}}""",
                """
                {"agentName": "done", "arguments": {"response": "explained"}}""");
        model("fast").specialist(
                ScriptedChatModel.toolCall("abc_get_project", "{\"projectId\": \"999\"}"),
                ScriptedChatModel.toolCall("abc_fly_to_the_moon", "{}"),
                ScriptedChatModel.toolCall("abc_get_project", "{\"projectId\": \"boom\"}"),
                AiMessage.from("999 does not exist and boom could not be read."));

        AssistantReply reply = ctx.getBean(AgenticAssistant.class).chat(request("c1"), "projects 999 and boom");

        assertThat(reply.answer()).isEqualTo("explained");
        List<String> results = toolResults(last(model("fast").requests()));
        assertThat(results).hasSize(3);
        assertThat(results.get(0)).contains("\"code\":\"not_found\"").contains("Project 999 does not exist.");
        assertThat(results.get(1)).contains("\"code\":\"unknown_tool\"");
        assertThat(results.get(2)).contains("\"code\":\"internal_error\"").doesNotContain("ORA-00942");
    }

    @Test
    void theToolCallBudgetEndsGracefullyAndTheAgentStillAnswers() {
        start(Map.of());
        model("default").plan(
                """
                {"agentName": "gamma", "arguments": {"task": "three projects"}}""",
                """
                {"agentName": "done", "arguments": {"response": "partial answer"}}""");
        model("fast").specialist( // gamma.md: limits.maxToolCalls = 2
                ScriptedChatModel.toolCall("abc_get_project", "{\"projectId\": \"1\"}"),
                ScriptedChatModel.toolCall("abc_get_project", "{\"projectId\": \"2\"}"),
                ScriptedChatModel.toolCall("abc_get_project", "{\"projectId\": \"3\"}"),
                AiMessage.from("Projects 1 and 2 are red; 3 was not checked."));

        AssistantReply reply = ctx.getBean(AgenticAssistant.class).chat(request("c1"), "three projects");

        assertThat(reply.answer()).isEqualTo("partial answer");
        assertThat(ctx.getBean(TestTools.class).calls).hasSize(2);
        assertThat(last(toolResults(last(model("fast").requests())))).contains("tool_budget_exhausted");
    }

    @Test
    void aSpecialistSeesOnlyItsSkillsAndActivatesThemThroughLangChain4j() {
        start(Map.of());
        model("default").plan(
                """
                {"agentName": "delta", "arguments": {"task": "an alpha question"}}""",
                """
                {"agentName": "done", "arguments": {"response": "done"}}""");
        model("fast").specialist(
                ScriptedChatModel.toolCall("activate_skill", "{\"skill_name\": \"alpha-rules\"}"),
                ScriptedChatModel.toolCall("activate_skill", "{\"skill_name\": \"beta-rules\"}"),
                AiMessage.from("One sentence."));

        ctx.getBean(AgenticAssistant.class).chat(request("c1"), "an alpha question");

        List<ChatRequest> calls = model("fast").requests();
        String system = systemText(calls.get(0));
        // progressive disclosure: preamble + name/description only, never the body
        assertThat(system).startsWith("Delta specialist.")
                .contains("call `activate_skill`")
                .contains("<name>alpha-rules</name>")
                .doesNotContain("beta-rules")
                .doesNotContain("ALPHA RULE BODY");
        assertThat(calls.get(0).toolSpecifications()).extracting(ToolSpecification::name)
                .containsExactly("activate_skill");
        List<String> results = toolResults(last(calls));
        assertThat(results.get(0)).contains("ALPHA RULE BODY");
        // a skill the agent doesn't list cannot be activated; the model is told which ones it has
        assertThat(results.get(1)).contains("\"code\":\"tool_error\"", "no skill with name 'beta-rules'",
                "'alpha-rules'");
    }

    @Test
    void anUnknownSkillFailsStartupNamingTheFile() {
        assertThatThrownBy(() -> start(Map.of("agentic.skills.location", "classpath:/no-skills-here/")))
                .rootCause()
                .hasMessageContaining("test-agents/delta.md: unknown skill 'alpha-rules'");
    }

    @Test
    void theToolBindingIsReportedAtStartup() {
        start(Map.of());
        var binding = ctx.getBean(AgenticSystem.class).toolBinding();

        assertThat(binding.toolsByAgent()).containsExactly(Map.entry("gamma", List.of("abc_get_project")));
        assertThat(binding.unselectedTools())
                .containsExactly("abc_get_project_report", "abc_search_timesheets", "abc_untagged_lookup");
        assertThat(binding.emptySelections()).isEmpty();
    }

    @Test
    void aNewTaggedToolReachesTheAgentWithoutChangingItsDefinition() {
        start(Map.of(), ExtraToolConfig.class);

        assertThat(ctx.getBean(AgenticSystem.class).toolBinding().toolsByAgent().get("gamma"))
                .containsExactly("abc_get_project", "abc_get_project_milestones");
    }

    @Test
    void invalidDefinitionsFailContextStartupNamingTheFiles() {
        assertThatThrownBy(() -> start(Map.of("agentic.definitions.location", "classpath:/invalid-agents/")))
                .isInstanceOf(BeanCreationException.class)
                .rootCause()
                .isInstanceOf(DefinitionException.class)
                .hasMessageContaining("exactly one supervisor is allowed")
                .hasMessageContaining("classpath:/invalid-agents/a.md: unknown model profile 'missing-profile'");
    }

    private static String systemText(ChatRequest request) {
        return request.messages().stream()
                .filter(dev.langchain4j.data.message.SystemMessage.class::isInstance)
                .map(m -> ((dev.langchain4j.data.message.SystemMessage) m).text())
                .findFirst()
                .orElseThrow();
    }

    private static List<String> toolResults(ChatRequest request) {
        return request.messages().stream()
                .filter(ToolExecutionResultMessage.class::isInstance)
                .map(m -> ((ToolExecutionResultMessage) m).text())
                .toList();
    }

    private static <T> T last(List<T> list) {
        return list.get(list.size() - 1);
    }

    private static List<String> userTexts(ChatRequest request) {
        return request.messages().stream()
                .filter(UserMessage.class::isInstance)
                .map(m -> ((UserMessage) m).singleText())
                .toList();
    }
}
