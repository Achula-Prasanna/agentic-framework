package io.github.achulaprasanna.agentic.system;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static io.github.achulaprasanna.agentic.support.TestUsers.request;

import io.github.achulaprasanna.agentic.AgenticAssistant;
import io.github.achulaprasanna.agentic.AssistantReply;
import io.github.achulaprasanna.agentic.context.PageContext;
import io.github.achulaprasanna.agentic.context.RequestContext;
import io.github.achulaprasanna.agentic.support.TestTools;
import io.github.achulaprasanna.agentic.tool.CatalogTool;
import io.github.achulaprasanna.agentic.tool.ToolCatalog;
import io.github.achulaprasanna.agentic.tool.ObjectToolSource;
import io.github.achulaprasanna.agentic.tool.ToolSource;
import io.github.achulaprasanna.agentic.tool.ToolAccessPolicy;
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
                {"domainHint": "project", "readOnlyHint": true}""")
        public String milestones(@P("the project id") String projectId) {
            return "[]";
        }
    }

    static final List<String> POLICY_CALLS = new CopyOnWriteArrayList<>();

    /** A host policy that lets nobody use any tool, recording whom it was asked about. */
    @Configuration
    static class DenyAllToolsConfig {
        @Bean
        ToolAccessPolicy denyAll() {
            return (agent, selected, caller) -> {
                POLICY_CALLS.add(agent + ":" + caller.user().userId());
                return List.of();
            };
        }
    }

    /** A host that brings its tools through its own ToolSource instead of @Tool beans. */
    @Configuration
    static class HostToolSourceConfig {
        @Bean
        ToolSource hostTools() {
            return new ObjectToolSource("host", List.of(new MilestoneTools()));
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
        AgenticSystem system = ctx.getBean(AgenticSystemHolder.class).current();

        assertThat(system.definition().id()).isEqualTo("test-supervisor");
        assertThat(system.registeredSubAgentNames()).containsExactlyInAnyOrder("alpha", "beta", "delta", "echo", "gamma");
        assertThat(system.subAgents()).extracting(AgentDefinition::id)
                .containsExactlyInAnyOrder("alpha", "beta", "delta", "echo", "gamma");
    }

    @Test
    void customAgentBeanIsRegisteredAsANonAiSubAgentWithTheFileDescription() {
        start(Map.of());
        var echo = ((AgentInstance) ctx.getBean(AgenticSystemHolder.class).current().supervisor())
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

        // the earlier turn reaches its conversation through the context (recent turns), never another conversation
        List<ChatRequest> calls = planner.requests();
        assertThat(systemText(calls.get(1))).contains("User: My project is Apollo");
        assertThat(systemText(calls.get(2))).doesNotContain("My project is Apollo");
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
    void userAndPageReachThePlannerOnlyThroughTheirContextBlocks() {
        start(Map.of());
        model("default").plan("""
                {"agentName": "done", "arguments": {"response": "hi"}}""");

        ctx.getBean(AgenticAssistant.class)
                .chat(request("c1").withPage(new PageContext("project", "30123")), "Hi!");

        String system = systemText(model("default").requests().get(0));
        assertThat(system)
                .contains("<data name=\"user\">\nname: Pat Example\nlocale: en-US\ntime zone: UTC\ntoday: ")
                .contains("<data name=\"page\">\nentity type: project\nentity id: 30123\n</data>")
                .contains("<data name=\"summary\">\n(none)\n</data>")
                .doesNotContain("RequestContext[");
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
                ScriptedChatModel.envelope("complete", "Project 30123 (Apollo) is red."));

        AssistantReply reply = ctx.getBean(AgenticAssistant.class).chat(request("c1"), "How is project 30123?");

        assertThat(reply.answer()).isEqualTo("Apollo is red.");
        assertThat(reply.invokedAgents()).containsExactly("gamma");
        // the tool ran once, and read the user from the RequestContext in the scope
        assertThat(ctx.getBean(TestTools.class).calls).containsExactly("abc_get_project:30123:pat");
        List<ChatRequest> gammaCalls = model("fast").requests();
        // the model saw only the selected READ tools (plus the framework's page reader): not the excluded report,
        // the WRITE tools or other domains
        assertThat(gammaCalls.get(0).toolSpecifications()).extracting(ToolSpecification::name)
                .containsExactly("abc_get_project", "read_result_page");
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
                ScriptedChatModel.envelope("complete", "999 does not exist and boom could not be read."));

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
                ScriptedChatModel.envelope("complete", "Projects 1 and 2 are red; 3 was not checked."));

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
                ScriptedChatModel.envelope("complete", "One sentence."));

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
    void theSupervisorReceivesTheSpecialistsEnvelopeAsJson() {
        start(Map.of());
        model("default").plan(
                """
                {"agentName": "alpha", "arguments": {"task": "status of A"}}""",
                """
                {"agentName": "done", "arguments": {"response": "A is fine."}}""");

        AssistantReply reply = ctx.getBean(AgenticAssistant.class).chat(request("c1"), "how is A?");

        String envelope = "{\"status\":\"complete\",\"findings\":\"[Alpha specialist.] handled: status of A\"}";
        assertThat(last(userTexts(model("default").requests().get(1)))).contains(envelope);
        assertThat(reply.specialistResults()).singleElement().satisfies(r -> {
            assertThat(r.agent()).isEqualTo("alpha");
            assertThat(r.response().status()).isEqualTo("complete");
        });
        // the 'fast' test profile declares no structured output: LangChain4j asks for the JSON in the prompt
        ChatRequest alphaCall = model("fast").requests().get(0);
        assertThat(alphaCall.responseFormat()).isNull();
        assertThat(last(userTexts(alphaCall))).startsWith("status of A")
                .contains("You must answer strictly in the following JSON format");
    }

    @Test
    void profilesWithStructuredOutputGetTheEnvelopeAsAJsonSchema() {
        start(Map.of("agentic.models.location", "classpath:/test-models-structured.yaml"));
        model("default").plan(
                """
                {"agentName": "alpha", "arguments": {"task": "status of A"}}""",
                """
                {"agentName": "done", "arguments": {"response": "ok"}}""");

        ctx.getBean(AgenticAssistant.class).chat(request("c1"), "how is A?");

        ChatRequest alphaCall = model("fast").requests().get(0);
        assertThat(alphaCall.responseFormat().type()).isEqualTo(dev.langchain4j.model.chat.request.ResponseFormatType.JSON);
        assertThat(alphaCall.responseFormat().jsonSchema().rootElement().toString())
                .contains("status", "findings", "entities", "evidence", "assumptions", "gaps");
        assertThat(last(userTexts(alphaCall))).isEqualTo("status of A");
    }

    @Test
    void anInvalidEnvelopeIsSentBackForRepair() {
        start(Map.of());
        model("default").plan(
                """
                {"agentName": "alpha", "arguments": {"task": "status of A"}}""",
                """
                {"agentName": "done", "arguments": {"response": "A is fine."}}""");
        model("fast").specialist(
                AiMessage.from("A is fine."),
                ScriptedChatModel.envelope("complete", "A is fine."));

        AssistantReply reply = ctx.getBean(AgenticAssistant.class).chat(request("c1"), "how is A?");

        List<ChatRequest> calls = model("fast").requests();
        assertThat(calls).hasSize(2);
        // LangChain4j repairs within the call: system prompt, task, the rejected reply, then the repair prompt
        assertThat(calls.get(1).messages()).extracting(m -> m.type().toString())
                .containsExactly("SYSTEM", "USER", "AI", "USER");
        assertThat(last(userTexts(calls.get(1))))
                .startsWith("Your previous reply cannot be read: the reply must contain one JSON object")
                .endsWith("Your previous reply was:\nA is fine.");
        assertThat(reply.specialistResults()).singleElement()
                .satisfies(r -> assertThat(r.response().findings()).isEqualTo("A is fine."));
    }

    @Test
    void aSpecialistStartsEveryCallFreshAcrossTurns() {
        start(Map.of());
        AgenticAssistant assistant = ctx.getBean(AgenticAssistant.class);
        for (String task : List.of("first", "second")) {
            model("default").plan(
                    """
                    {"agentName": "alpha", "arguments": {"task": "%s"}}""".formatted(task),
                    """
                    {"agentName": "done", "arguments": {"response": "ok"}}""");
            assistant.chat(request("c1"), task);
        }

        ChatRequest second = model("fast").requests().get(1);
        // only its system prompt and the current task: nothing from the previous turn
        assertThat(second.messages()).extracting(m -> m.type().toString()).containsExactly("SYSTEM", "USER");
        assertThat(last(userTexts(second))).startsWith("second");
    }

    @Test
    void aReplyThatStaysUnreadableReachesTheSupervisorAsPlainFindings() {
        start(Map.of());
        model("default").plan(
                """
                {"agentName": "alpha", "arguments": {"task": "status of A"}}""",
                """
                {"agentName": "done", "arguments": {"response": "A is fine."}}""");
        model("fast").specialist(AiMessage.from("A is fine, I think."), AiMessage.from("A is fine."));

        AssistantReply reply = ctx.getBean(AgenticAssistant.class).chat(request("c1"), "how is A?");

        assertThat(model("fast").requests()).hasSize(2); // first reply + one repair, then the text is used
        assertThat(last(userTexts(model("default").requests().get(1))))
                .contains("{\"status\":\"complete\",\"findings\":\"A is fine.\"}");
        assertThat(reply.answer()).isEqualTo("A is fine.");
        assertThat(reply.specialistResults()).singleElement()
                .satisfies(r -> assertThat(r.response().findings()).isEqualTo("A is fine."));
    }

    @Test
    void eachTurnGetsAFreshSupervisorContextOneSystemMessageAndAClearedScope() {
        start(Map.of());
        AgenticAssistant assistant = ctx.getBean(AgenticAssistant.class);
        model("default").plan(
                """
                {"agentName": "alpha", "arguments": {"task": "status of A"}}""",
                """
                {"agentName": "done", "arguments": {"response": "A is fine."}}""");
        assistant.chat(request("c1"), "How is A?");
        model("default").plan("""
                {"agentName": "done", "arguments": {"response": "You're welcome."}}""");
        assistant.chat(request("c1"), "Thanks");

        List<ChatRequest> planner = model("default").requests();
        String first = systemText(planner.get(0));
        String second = systemText(last(planner));
        assertThat(first).contains("TURNS: <data name=\"recentTurns\">\n(none)\n</data>");
        assertThat(second).contains("TURNS: <data name=\"recentTurns\">\nTurn 1 (")
                .contains("User: How is A?\nAssistant: A is fine.");
        // planner memory: exactly one system message, first, and it is this turn's
        var memory = ctx.getBean(AgenticSystemHolder.class).current().supervisor().getChatMemory("c1").messages();
        assertThat(memory.get(0)).isInstanceOf(dev.langchain4j.data.message.SystemMessage.class);
        assertThat(memory).filteredOn(m -> m instanceof dev.langchain4j.data.message.SystemMessage).hasSize(1);
        assertThat(((dev.langchain4j.data.message.SystemMessage) memory.get(0)).text()).contains("Turn 1 (");
        // and only this turn's steps: turn 1 reaches turn 2 through the context, never as old planner steps
        assertThat(memory).hasSize(3); // system, this turn's request, its "done"
        assertThat(last(planner).messages()).filteredOn(m -> !(m instanceof dev.langchain4j.data.message.SystemMessage))
                .extracting(Object::toString)
                .noneMatch(m -> m.contains("How is A?") || m.contains("status of A") || m.contains("A is fine."));
        // scope hygiene: turn 1 wrote task and alphaAnswer; turn 2 called no agent, so both must be gone
        var scope = ctx.getBean(AgenticSystemHolder.class).current().supervisor().getAgenticScope("c1");
        assertThat(scope.hasState("task")).isFalse();
        assertThat(scope.hasState("alphaAnswer")).isFalse();
        // L0: both turns recorded with their envelopes
        var turns = assistant.transcript().turns("c1");
        assertThat(turns).extracting(t -> t.userMessage()).containsExactly("How is A?", "Thanks");
        assertThat(turns.get(0).results()).extracting(r -> r.agent()).containsExactly("alpha");
    }

    @Test
    void entitiesFromEnvelopesFormTheRegisterTheSupervisorSees() {
        start(Map.of());
        AgenticAssistant assistant = ctx.getBean(AgenticAssistant.class);
        model("default").plan(
                """
                {"agentName": "alpha", "arguments": {"task": "health of Apollo"}}""",
                """
                {"agentName": "done", "arguments": {"response": "Apollo is RED."}}""");
        model("fast").specialist(AiMessage.from("""
                {"status": "complete", "findings": "Apollo (30123) is RED.",
                 "entities": [{"type": "project", "id": "30123", "name": "Apollo"}]}"""));
        assistant.chat(request("c1"), "How is Apollo?");
        model("default").plan("""
                {"agentName": "done", "arguments": {"response": "ok"}}""");

        assistant.chat(request("c1"), "What about that project's tasks?");

        assertThat(systemText(last(model("default").requests())))
                .contains("ENTITIES: <data name=\"entities\">\nproject 30123 \"Apollo\" (last mentioned in turn 1)\n</data>");
    }

    @Test
    void turnsLeavingTheWindowAreSummarizedAndTheSummaryReplacesThem() {
        start(Map.of("agentic.memory.recent-turns", "2"));
        AgenticAssistant assistant = ctx.getBean(AgenticAssistant.class);
        model("default").summaries("Turn 1: the user said hello.");
        for (int i = 1; i <= 4; i++) {
            model("default").plan("""
                    {"agentName": "done", "arguments": {"response": "answer %d"}}""".formatted(i));
            assistant.chat(request("c1"), "message " + i);
        }

        // after turn 3, turn 1 left the 2-turn window and was summarized; turn 4 saw the summary + turns 2 and 3
        String fourth = systemText(last(model("default").requests().stream()
                .filter(r -> r.messages().get(0) instanceof dev.langchain4j.data.message.SystemMessage)
                .toList()));
        assertThat(fourth).contains("SUMMARY: <data name=\"summary\">\nTurn 1: the user said hello.\n(covers turns 1-1)")
                .contains("User: message 2").contains("User: message 3").doesNotContain("User: message 1");
        assertThat(assistant.transcript().turns("c1")).hasSize(4); // L0 keeps every turn
    }

    @Test
    void specialistsGetTheUsersDateButNoConversation() {
        start(Map.of());
        model("default").plan(
                """
                {"agentName": "alpha", "arguments": {"task": "status of A"}}""",
                """
                {"agentName": "done", "arguments": {"response": "ok"}}""");

        ctx.getBean(AgenticAssistant.class).chat(request("c1"), "How is A?");

        String system = systemText(model("fast").requests().get(0));
        assertThat(system).startsWith("Alpha specialist.")
                .contains("## Context\nToday is ")
                .contains("in the user's time zone, UTC. The user's locale is en-US.");
    }

    @Test
    void anUnknownContextBlockFailsStartupNamingTheFile() {
        assertThatThrownBy(() -> start(Map.of("agentic.definitions.location", "classpath:/invalid-agents/bad-context/")))
                .rootCause()
                .hasMessageContaining("bad-context/supervisor.md: unknown context block 'weather'");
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
        var binding = ctx.getBean(AgenticSystemHolder.class).current().toolBinding();

        assertThat(binding.toolsByAgent()).containsExactly(Map.entry("gamma", List.of("abc_get_project")));
        // the framework's recall tools have no agent in the test definitions
        assertThat(binding.unselectedTools()).containsExactly("abc_delete_project", "abc_get_project_report",
                "abc_lookup_code", "abc_search_timesheets", "abc_untagged_lookup", "conversation_get_turns",
                "conversation_outline", "conversation_search");
        assertThat(binding.emptySelections()).isEmpty();
    }

    @Test
    void aSelectorThatMatchesNoToolIsReportedWithItsFileButDoesNotFailStartup() {
        start(Map.of("agentic.definitions.location", "classpath:/empty-selection-agents/"));

        var binding = ctx.getBean(AgenticSystemHolder.class).current().toolBinding();

        assertThat(binding.emptySelections()).containsExactly("classpath:/empty-selection-agents/lonely.md");
        assertThat(binding.toolsByAgent()).containsEntry("lonely", List.of());
    }

    @Test
    void aToolAccessPolicyDecidesPerCallerWhatTheModelSees() {
        POLICY_CALLS.clear();
        start(Map.of(), DenyAllToolsConfig.class);
        model("default").plan(
                """
                {"agentName": "gamma", "arguments": {"task": "health of project 30123"}}""",
                """
                {"agentName": "done", "arguments": {"response": "I can't look that up."}}""");
        model("fast").specialist(
                ScriptedChatModel.toolCall("abc_get_project", "{\"projectId\": \"30123\"}"),
                ScriptedChatModel.envelope("complete", "No tools available."));

        ctx.getBean(AgenticAssistant.class).chat(request("c1"), "How is project 30123?");

        assertThat(POLICY_CALLS).containsExactly("gamma:pat");
        List<ChatRequest> gammaCalls = model("fast").requests();
        assertThat(gammaCalls.get(0).toolSpecifications()).isEmpty();
        // calling a tool the policy removed is answered as an unknown tool, and the tool never runs
        assertThat(toolResults(gammaCalls.get(1))).singleElement().asString().contains("\"code\":\"unknown_tool\"");
        assertThat(ctx.getBean(TestTools.class).calls).isEmpty();
        // startup checks still see the full selection
        assertThat(ctx.getBean(AgenticSystemHolder.class).current().toolBinding().toolsByAgent().get("gamma"))
                .containsExactly("abc_get_project");
    }

    @Test
    void withBeanScanningOffToolsComeFromToolSourcesAndTheFrameworkKeepsItsOwn() {
        start(Map.of("agentic.tools.scan-beans", "false"), HostToolSourceConfig.class);

        var catalog = ctx.getBean(ToolCatalog.class);
        assertThat(catalog.tools()).extracting(CatalogTool::name).containsExactlyInAnyOrder(
                "conversation_search", "conversation_get_turns", "conversation_outline", "abc_get_project_milestones");
        assertThat(catalog.tools()).filteredOn(t -> t.name().startsWith("conversation_"))
                .extracting(CatalogTool::source).containsOnly("agentic-framework");
        assertThat(ctx.getBean(AgenticSystemHolder.class).current().toolBinding().toolsByAgent().get("gamma"))
                .containsExactly("abc_get_project_milestones");
    }

    @Test
    void aNewTaggedToolReachesTheAgentWithoutChangingItsDefinition() {
        start(Map.of(), ExtraToolConfig.class);

        assertThat(ctx.getBean(AgenticSystemHolder.class).current().toolBinding().toolsByAgent().get("gamma"))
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
