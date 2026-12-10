package io.github.achulaprasanna.agentic.system;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static io.github.achulaprasanna.agentic.support.TestUsers.request;

import io.github.achulaprasanna.agentic.AgenticAssistant;
import io.github.achulaprasanna.agentic.AssistantReply;
import io.github.achulaprasanna.agentic.context.PageContext;
import io.github.achulaprasanna.agentic.context.RequestContext;
import io.github.achulaprasanna.agentic.support.TestUsers;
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
        CustomAgent testEcho() {
            return (task, scope) -> {
                ECHO_CALLS.add(task);
                ECHO_CONTEXTS.add(scope.readState(RequestContext.SCOPE_KEY));
                return "echo: " + task;
            };
        }
    }

    private AnnotationConfigApplicationContext ctx;

    private AnnotationConfigApplicationContext start(Map<String, Object> overrides) {
        Map<String, Object> props = new HashMap<>(Map.of(
                "agentic.definitions.location", "classpath:/test-agents/",
                "agentic.prompts.location", "classpath:/test-prompts/",
                "agentic.models.location", "classpath:/test-models.yaml",
                "agentic.limits.timeout", "10s"));
        props.putAll(overrides);
        ctx = new AnnotationConfigApplicationContext();
        ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", props));
        ctx.register(TestConfig.class);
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
        assertThat(system.registeredSubAgentNames()).containsExactlyInAnyOrder("alpha", "beta", "echo");
        assertThat(system.subAgents()).extracting(AgentDefinition::id).containsExactlyInAnyOrder("alpha", "beta", "echo");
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
    void invalidDefinitionsFailContextStartupNamingTheFiles() {
        assertThatThrownBy(() -> start(Map.of("agentic.definitions.location", "classpath:/invalid-agents/")))
                .isInstanceOf(BeanCreationException.class)
                .rootCause()
                .isInstanceOf(DefinitionException.class)
                .hasMessageContaining("exactly one supervisor is allowed")
                .hasMessageContaining("classpath:/invalid-agents/a.md: unknown model profile 'missing-profile'");
    }

    private static List<String> userTexts(ChatRequest request) {
        return request.messages().stream()
                .filter(UserMessage.class::isInstance)
                .map(m -> ((UserMessage) m).singleText())
                .toList();
    }
}
