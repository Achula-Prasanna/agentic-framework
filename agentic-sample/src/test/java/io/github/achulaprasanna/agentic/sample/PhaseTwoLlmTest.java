package io.github.achulaprasanna.agentic.sample;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.achulaprasanna.agentic.AgenticAssistant;
import io.github.achulaprasanna.agentic.AssistantReply;
import io.github.achulaprasanna.agentic.SpecialistResult;
import io.github.achulaprasanna.agentic.context.RequestContext;
import io.github.achulaprasanna.agentic.response.SpecialistResponse.EntityRef;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/**
 * Phase 2 acceptance criteria that need a real model (1, 2, 3, 4, 9, 10), against the mock ABC data. Skipped in a
 * normal build; run with {@code mvn verify -Pllm}. Answers are checked for the facts in the fixtures, not for wording.
 * Small local models may fail some of these; that is a finding about the model, prompts or descriptions.
 */
@Tag("llm")
class PhaseTwoLlmTest {

    private static AnnotationConfigApplicationContext ctx;
    private static AgenticAssistant assistant;

    @BeforeAll
    static void start() {
        ctx = new AnnotationConfigApplicationContext(SampleConfiguration.class);
        assistant = ctx.getBean(AgenticAssistant.class);
    }

    @AfterAll
    static void stop() {
        if (ctx != null) {
            ctx.close();
        }
    }

    private static RequestContext newConversation() {
        return RequestContext.of(UUID.randomUUID().toString(), ConsoleChatDemo.DEMO_USER);
    }

    private static AssistantReply ask(RequestContext request, String message) {
        AssistantReply reply = assistant.chat(request, message);
        System.out.println("you> " + message + "\n  -> " + reply.invokedAgents() + "\n  " + reply.answer());
        return reply;
    }

    private static List<EntityRef> entities(AssistantReply reply) {
        return reply.specialistResults().stream().flatMap(r -> r.response().entities().stream()).toList();
    }

    private static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
    }

    /** 1. The project specialist reads Apollo's health with the tools; the answer matches the mock data. */
    @Test
    void healthOfApolloComesFromTheTools() {
        AssistantReply reply = ask(newConversation(), "What's the health of project Apollo?");

        assertThat(reply.invokedAgents()).contains("project-specialist");
        assertThat(entities(reply)).anyMatch(e -> "30123".equals(e.id()));
        assertThat(lower(reply.answer())).contains("red");
    }

    /** 2. Resource and project data combined: Priya and Tom are overallocated next month and both are on Apollo. */
    @Test
    void overallocatedNextMonthAndOnApollo() {
        AssistantReply reply = ask(newConversation(), "Who is overallocated next month and are they on Apollo?");

        assertThat(reply.invokedAgents()).contains("resource-specialist");
        assertThat(reply.answer()).contains("Priya").contains("Tom");
    }

    /** 3. "I" is the signed-in user and "last week" is resolved from today's date: Demo User's is still a draft. */
    @Test
    void myLastWeeksTimesheetIsADraft() {
        AssistantReply reply = ask(newConversation(), "Did I submit last week's timesheet?");

        assertThat(reply.invokedAgents()).contains("time-specialist");
        assertThat(lower(reply.answer())).containsAnyOf("draft", "not submitted", "haven't", "have not", "no,");
    }

    /** 4. Unknown data is reported as not found, never made up. */
    @Test
    void unknownProjectIsNotFound() {
        AssistantReply reply = ask(newConversation(), "What's the health of project Zeus?");

        assertThat(entities(reply)).noneMatch(e -> "project".equalsIgnoreCase(e.type()));
        assertThat(lower(reply.answer())).containsAnyOf("not found", "no project", "couldn't find", "could not find",
                "doesn't exist", "does not exist", "no matching");
    }

    /** 10. "That project" resolves to Apollo's id in the specialist's task, through the entity register. */
    @Test
    void thatProjectResolvesToApollosId() {
        RequestContext conversation = newConversation();
        ask(conversation, "How is project Apollo doing?");

        AssistantReply reply = ask(conversation, "What about that project's tasks?");

        assertThat(reply.invokedAgents()).contains("project-specialist");
        String task = ctx.getBean(io.github.achulaprasanna.agentic.system.AgenticSystemHolder.class).current().supervisor()
                .getAgenticScope(conversation.conversationId()).readState("task", "");
        System.out.println("  task: " + task);
        assertThat(task).contains("30123");
    }

    /** 9. After 10+ turns, a fact from turn 2 is still known (summary, entity register or the recall agent). */
    @Test
    void aFactFromTurnTwoIsRecalledAfterTenTurns() {
        RequestContext conversation = newConversation();
        ask(conversation, "Hi!");
        ask(conversation, "For context: my cost center is CC-4711. Just remember it, no need to look anything up.");
        for (String filler : List.of("Thanks.", "What can you do?", "OK.", "Good to know.", "Nice.", "Great.",
                "Alright.", "Thanks again.", "Cool.")) {
            ask(conversation, filler);
        }

        AssistantReply reply = ask(conversation, "Which cost center did I mention earlier?");

        assertThat(reply.answer()).contains("4711");
        List<SpecialistResult> recall = reply.specialistResults().stream()
                .filter(r -> r.agent().equals("conversation-history"))
                .toList();
        System.out.println("  recall agent used: " + !recall.isEmpty());
    }
}
