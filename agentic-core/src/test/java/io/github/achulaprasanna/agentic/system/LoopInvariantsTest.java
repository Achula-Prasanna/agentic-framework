package io.github.achulaprasanna.agentic.system;

import static io.github.achulaprasanna.agentic.support.TestUsers.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import io.github.achulaprasanna.agentic.AgenticAssistant;
import io.github.achulaprasanna.agentic.AssistantReply;
import io.github.achulaprasanna.agentic.execution.TurnFailedException;
import io.github.achulaprasanna.agentic.execution.TurnHandle;
import io.github.achulaprasanna.agentic.execution.TurnListener;
import io.github.achulaprasanna.agentic.spring.EnableAgenticFramework;
import io.github.achulaprasanna.agentic.support.ScriptedChatModel;
import io.github.achulaprasanna.agentic.support.ScriptedModelProvider;
import io.github.achulaprasanna.agentic.support.TestTools;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;

/**
 * Hardening: the loop invariants under injected failures. Whatever the model does, every turn ends exactly once, a
 * turn that doesn't complete leaves nothing behind, the caller gets an answer or a typed error, and the conversation
 * goes on.
 */
class LoopInvariantsTest {

    @Configuration
    @EnableAgenticFramework
    static class Config {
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
            return (task, scope) -> "echo: " + task;
        }
    }

    private AnnotationConfigApplicationContext ctx;
    private AgenticAssistant assistant;

    private void start(Map<String, Object> overrides) {
        Map<String, Object> props = new HashMap<>(Map.of(
                "agentic.definitions.location", "classpath:/test-agents/",
                "agentic.prompts.location", "classpath:/test-prompts/",
                "agentic.models.location", "classpath:/test-models.yaml",
                "agentic.skills.location", "classpath:/test-skills/",
                "agentic.limits.timeout", "10s"));
        props.putAll(overrides);
        ctx = new AnnotationConfigApplicationContext();
        ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", props));
        ctx.register(Config.class);
        ctx.refresh();
        assistant = ctx.getBean(AgenticAssistant.class);
    }

    @AfterEach
    void close() {
        if (ctx != null) {
            ctx.close();
        }
    }

    private ScriptedChatModel model(String profile) {
        return ctx.getBean(ScriptedModelProvider.class).model(profile);
    }

    private static final String ALPHA = """
            {"agentName": "alpha", "arguments": {"task": "status of A"}}""";

    private static String done(String answer) {
        return """
                {"agentName": "done", "arguments": {"response": "%s"}}""".formatted(answer);
    }

    /** Records every listener callback of a turn. */
    static class Recorder implements TurnListener {
        final List<String> events = new CopyOnWriteArrayList<>();

        @Override
        public void finished(TurnHandle turn, AssistantReply reply) {
            events.add("finished");
        }

        @Override
        public void failed(TurnHandle turn, Throwable error) {
            events.add("failed:" + error.getClass().getSimpleName());
        }

        @Override
        public void cancelled(TurnHandle turn, io.github.achulaprasanna.agentic.execution.TurnCancelledException.Reason r) {
            events.add("cancelled");
        }
    }

    static Stream<Arguments> modelFailures() {
        return Stream.of(
                Arguments.of("supervisor's first call", new String[] {ScriptedChatModel.failure("http")}, null),
                Arguments.of("supervisor after a delegation",
                        new String[] {ALPHA, ScriptedChatModel.failure("timeout")}, null),
                Arguments.of("specialist", new String[] {ALPHA}, "http"),
                Arguments.of("rate limited by the proxy", new String[] {ScriptedChatModel.failure("ratelimit")}, null));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("modelFailures")
    void aModelFailureEndsTheTurnOnceWithATypedErrorAndLeavesNothing(String where, String[] plan, String specialist)
            throws Exception {
        start(Map.of());
        model("default").plan(plan);
        if (specialist != null) {
            model("fast").specialist(ScriptedChatModel.failing(specialist));
        }
        Recorder recorder = new Recorder();

        TurnHandle turn = assistant.submit(request("c1"), "How is A?", recorder);

        assertThatThrownBy(() -> turn.result().get())
                .hasCauseInstanceOf(TurnFailedException.class)
                .satisfies(e -> assertThat(((TurnFailedException) e.getCause()).reason())
                        .isEqualTo(TurnFailedException.Reason.MODEL_UNAVAILABLE));
        assertThat(recorder.events).containsExactly("failed:TurnFailedException");
        assertThat(turn.state()).isEqualTo(TurnHandle.State.FAILED);
        assertThat(assistant.transcript().turns("c1")).isEmpty();
        assertThat(assistant.activeTurn("c1")).isEmpty();

        // the conversation goes on
        model("default").plan(done("A is fine."));
        assertThat(assistant.chat(request("c1"), "How is A now?").answer()).isEqualTo("A is fine.");
        assertThat(assistant.transcript().turns("c1")).hasSize(1);
    }

    @Test
    void aRefusalByAContentFilterIsReportedAsSuch() {
        start(Map.of());
        model("default").plan(ScriptedChatModel.failure("refused"));

        assertThatThrownBy(() -> assistant.chat(request("c1"), "hello"))
                .isInstanceOfSatisfying(TurnFailedException.class,
                        e -> assertThat(e.reason()).isEqualTo(TurnFailedException.Reason.MODEL_REFUSED));
    }

    static Stream<Arguments> brokenPlans() {
        return Stream.of(
                Arguments.of("not JSON", "I think alpha should handle this."),
                Arguments.of("JSON in prose", "Sure! {\"agentName\": \"alpha\""),
                Arguments.of("unknown agent", """
                        {"agentName": "zeta", "arguments": {"task": "x"}}"""),
                Arguments.of("no agent name", """
                        {"arguments": {"task": "x"}}"""),
                Arguments.of("done without a response", """
                        {"agentName": "done", "arguments": {}}"""),
                Arguments.of("done with a blank response", """
                        {"agentName": "done", "arguments": {"response": "  "}}"""));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("brokenPlans")
    void aBrokenPlanIsSentBackOnceWithWhatWasWrong(String what, String broken) {
        start(Map.of());
        model("default").plan(broken, done("A is fine."));

        AssistantReply reply = assistant.chat(request("c1"), "How is A?");

        assertThat(reply.answer()).isEqualTo("A is fine.");
        List<ChatRequest> calls = model("default").requests();
        assertThat(calls).hasSize(2);
        assertThat(((UserMessage) calls.get(1).messages().get(calls.get(1).messages().size() - 1)).singleText())
                .contains("not a valid plan");
        assertThat(assistant.transcript().turns("c1")).hasSize(1);
    }

    @Test
    void aPlanThatStaysBrokenFailsTypedAndLeavesNothing() {
        start(Map.of());
        model("default").plan("nonsense", "still nonsense");

        assertThatThrownBy(() -> assistant.chat(request("c1"), "How is A?"))
                .isInstanceOfSatisfying(TurnFailedException.class,
                        e -> assertThat(e.reason()).isEqualTo(TurnFailedException.Reason.INVALID_MODEL_OUTPUT));
        assertThat(assistant.transcript().turns("c1")).isEmpty();
    }

    @Test
    void aFailingSummaryNeverBreaksTheConversation() {
        start(Map.of("agentic.memory.recent-turns", "1"));
        model("default").summaries(ScriptedChatModel.failure("http"), ScriptedChatModel.failure("http"),
                ScriptedChatModel.failure("http"));
        for (int i = 1; i <= 4; i++) {
            model("default").plan(done("answer " + i));
            assertThat(assistant.chat(request("c1"), "message " + i).answer()).isEqualTo("answer " + i);
        }
        assertThat(assistant.transcript().turns("c1")).hasSize(4);
    }

    @Test
    void aSummaryThatHangsDelaysTheNextTurnOnlyBriefly() {
        // turn timeout 4s: a turn waits at most 1s for the previous summary
        start(Map.of("agentic.memory.recent-turns", "1", "agentic.memory.summary-model", "fast",
                "agentic.limits.timeout", "4s"));
        model("fast").summaries(ScriptedChatModel.failure("hang"));
        for (int i = 1; i <= 2; i++) {
            model("default").plan(done("answer " + i));
            assistant.chat(request("c1"), "message " + i);
        }
        model("default").plan(done("answer 3"));

        Instant before = Instant.now();
        assertThat(assistant.chat(request("c1"), "message 3").answer()).isEqualTo("answer 3");
        assertThat(Duration.between(before, Instant.now())).isLessThan(Duration.ofSeconds(3));
    }

    private static final String GAMMA = """
            {"agentName": "gamma", "arguments": {"task": "health of project 30123"}}""";

    @Test
    void aSpecialistThatAnswersWithoutLookingAnythingUpIsSentBackToUseItsTools() {
        start(Map.of());
        model("default").plan(GAMMA, done("Apollo is red."));
        model("fast").specialist(
                ScriptedChatModel.envelope("complete", "Apollo is GREEN, managed by Johansen."), // made up
                ScriptedChatModel.toolCall("abc_get_project", "{\"projectId\": \"30123\"}"),
                ScriptedChatModel.envelope("complete", "Project 30123 (Apollo) is red."));

        AssistantReply reply = assistant.chat(request("c1"), "How is project 30123?");

        assertThat(ctx.getBean(TestTools.class).calls).containsExactly("abc_get_project:30123:pat");
        assertThat(reply.specialistResults()).singleElement()
                .satisfies(r -> assertThat(r.response().findings()).isEqualTo("Project 30123 (Apollo) is red."));
        List<ChatRequest> gamma = model("fast").requests();
        assertThat(((UserMessage) gamma.get(1).messages().get(gamma.get(1).messages().size() - 1)).singleText())
                .contains("you have not called any of your tools");
    }

    @Test
    void aSpecialistThatNeverLooksAnythingUpEndsAsAnErrorNotAsInventedData() {
        start(Map.of());
        model("default").plan(GAMMA, done("I couldn't get that data."));
        model("fast").specialist(
                ScriptedChatModel.envelope("complete", "Apollo is GREEN."),
                ScriptedChatModel.envelope("complete", "Apollo is GREEN."),
                ScriptedChatModel.envelope("complete", "Apollo is GREEN."));

        AssistantReply reply = assistant.chat(request("c1"), "How is project 30123?");

        assertThat(reply.specialistResults()).singleElement()
                .satisfies(r -> assertThat(r.response().status()).isEqualTo("error"));
        assertThat(reply.answer()).isEqualTo("I couldn't get that data.");
    }

    @Test
    void aQuestionAskedWithoutLookingGetsOneReminderThenStands() {
        start(Map.of());
        model("default").plan(GAMMA, done("Which project do you mean?"));
        model("fast").specialist(
                ScriptedChatModel.envelope("needs_info", "Which project do you mean?"),
                ScriptedChatModel.envelope("needs_info", "Which project do you mean?"));

        AssistantReply reply = assistant.chat(request("c1"), "How is my project?");

        assertThat(model("fast").requests()).hasSize(2);
        assertThat(reply.specialistResults()).singleElement()
                .satisfies(r -> assertThat(r.response().status()).isEqualTo("needs_info"));
        assertThat(ctx.getBean(TestTools.class).calls).isEmpty();
    }

    @Test
    void aReminderToLookUpLetsTheSpecialistSearchInsteadOfAsking() {
        // seen with qwen3-8b: "I need the project ID for Apollo" without searching for it
        start(Map.of());
        model("default").plan(GAMMA, done("Apollo is red."));
        model("fast").specialist(
                ScriptedChatModel.envelope("needs_info", "What is the project id of Apollo?"),
                ScriptedChatModel.toolCall("abc_get_project", "{\"projectId\": \"30123\"}"),
                ScriptedChatModel.envelope("complete", "Project 30123 (Apollo) is red."));

        AssistantReply reply = assistant.chat(request("c1"), "How is Apollo?");

        assertThat(ctx.getBean(TestTools.class).calls).containsExactly("abc_get_project:30123:pat");
        assertThat(reply.specialistResults()).singleElement()
                .satisfies(r -> assertThat(r.response().status()).isEqualTo("complete"));
    }

    @Test
    void aQuestionAfterLookingSomethingUpNeedsNoReminder() {
        start(Map.of());
        model("default").plan(GAMMA, done("Which week?"));
        model("fast").specialist(
                ScriptedChatModel.toolCall("abc_get_project", "{\"projectId\": \"30123\"}"),
                ScriptedChatModel.envelope("needs_info", "Which week do you mean?"));

        assistant.chat(request("c1"), "Hours on 30123?");

        assertThat(model("fast").requests()).hasSize(2); // the tool round trip, no reminder
    }

    @Test
    void aQuestionAboutRecordsNeverLookedUpIsSentBackToUseItsTools() {
        // seen with qwen3-8b: "there are two projects called Apollo" with no tool call, naming one that doesn't exist
        start(Map.of());
        model("default").plan(GAMMA, done("Apollo is red."));
        model("fast").specialist(
                AiMessage.from("""
                        {"status": "needs_info", "findings": "Which Apollo: 30123 or 30199 (Apollo 2.0)?",
                         "entities": [{"type": "project", "id": "30199", "name": "Apollo 2.0"}]}"""),
                ScriptedChatModel.toolCall("abc_get_project", "{\"projectId\": \"30123\"}"),
                ScriptedChatModel.envelope("complete", "Project 30123 (Apollo) is red."));

        AssistantReply reply = assistant.chat(request("c1"), "How is Apollo?");

        assertThat(ctx.getBean(TestTools.class).calls).containsExactly("abc_get_project:30123:pat");
        assertThat(reply.specialistResults()).singleElement()
                .satisfies(r -> assertThat(r.response().status()).isEqualTo("complete"));
    }

    @Test
    void textAroundTheJsonFromAProxyNeedsNoRepair() {
        start(Map.of());
        model("default").plan(GAMMA, done("Apollo is red."));
        model("fast").specialist(
                ScriptedChatModel.toolCall("abc_get_project", "{\"projectId\": \"30123\"}"),
                AiMessage.from("[proxy:7f3a] {\"status\": \"complete\", \"findings\": \"Apollo (30123): RED\"}"
                        + "\n-- generated content, id 7f3a --"));

        AssistantReply reply = assistant.chat(request("c1"), "How is project 30123?");

        assertThat(model("fast").requests()).hasSize(2); // the tool round trip, no repair
        assertThat(reply.specialistResults()).singleElement()
                .satisfies(r -> assertThat(r.response().findings()).isEqualTo("Apollo (30123): RED"));
    }

    @Test
    void plainTextThatNeverLookedAnythingUpIsStillSentBackToUseItsTools() {
        start(Map.of());
        model("default").plan(GAMMA, done("Apollo is red."));
        model("fast").specialist(
                AiMessage.from("Apollo is GREEN."), // no JSON, no tool call
                AiMessage.from("Apollo is GREEN."), // still no JSON after the repair: read as plain findings...
                ScriptedChatModel.toolCall("abc_get_project", "{\"projectId\": \"30123\"}"), // ...but ungrounded
                ScriptedChatModel.envelope("complete", "Project 30123 (Apollo) is red."));

        AssistantReply reply = assistant.chat(request("c1"), "How is project 30123?");

        assertThat(ctx.getBean(TestTools.class).calls).containsExactly("abc_get_project:30123:pat");
        assertThat(reply.specialistResults()).singleElement()
                .satisfies(r -> assertThat(r.response().findings()).isEqualTo("Project 30123 (Apollo) is red."));
    }
}

