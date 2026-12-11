package io.github.achulaprasanna.agentic.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.achulaprasanna.agentic.SpecialistResult;
import io.github.achulaprasanna.agentic.context.RequestContext;
import io.github.achulaprasanna.agentic.response.SpecialistResponse;
import io.github.achulaprasanna.agentic.response.SpecialistResponse.EntityRef;
import io.github.achulaprasanna.agentic.support.TestUsers;
import io.github.achulaprasanna.agentic.tool.ToolFailure;
import dev.langchain4j.agentic.scope.AgenticScope;
import dev.langchain4j.agentic.scope.DefaultAgenticScope;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.openai.OpenAiTokenCountEstimator;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class MemoryUnitTest {

    static Turn turn(int n, String user, String answer, EntityRef... entities) {
        List<SpecialistResult> results = entities.length == 0 ? List.of() : List.of(new SpecialistResult("x",
                new SpecialistResponse("complete", answer, List.of(entities), null, null, null)));
        return new Turn(n, Instant.parse("2026-12-10T09:00:00Z").plusSeconds(n), user, answer, List.of("x"), results);
    }

    static ConversationTranscript transcript(String conversationId, Turn... turns) {
        ConversationTranscript t = new InMemoryConversationTranscript();
        for (Turn turn : turns) {
            t.append(conversationId, turn);
        }
        return t;
    }

    @Test
    void theTranscriptOnlyAcceptsTheNextTurn() {
        ConversationTranscript t = transcript("c1", turn(1, "a", "b"));
        assertThatThrownBy(() -> t.append("c1", turn(3, "a", "b"))).hasMessageContaining("is not the next turn");
        assertThat(t.turns("other")).isEmpty();
    }

    @Test
    void theEntityRegisterKeepsTheLatestMentionAndName() {
        var register = EntityRegister.of(List.of(
                turn(1, "q", "a", new EntityRef("project", "30123", "Apollo"), new EntityRef("resource", "41003",
                        "Priya")),
                turn(2, "q", "a", new EntityRef("project", "30124", "Borealis")),
                turn(3, "q", "a", new EntityRef("Project", "30123", null))));

        assertThat(register).containsExactly(
                new EntityRegister.Entry("Project", "30123", "Apollo", 3),
                new EntityRegister.Entry("project", "30124", "Borealis", 2),
                new EntityRegister.Entry("resource", "41003", "Priya", 1));
    }

    @Test
    void theSummarizerFoldsOnlyTurnsThatLeftTheVerbatimWindow() {
        List<ChatRequest> requests = new ArrayList<>();
        ChatModel model = new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                requests.add(request);
                return ChatResponse.builder().aiMessage(AiMessage.from("Apollo (30123) is RED (turn 1).")).build();
            }
        };
        var summarizer = new ConversationSummarizer(model, new MemorySettings(2, 400, 2000, MemorySettings.DEFAULT_IDLE_TIMEOUT),
                new OpenAiTokenCountEstimator("gpt-4o"));
        String template = "SUM {{summary}} | {{turns}} | max {{maxTokens}}";
        ConversationTranscript t = transcript("c1",
                turn(1, "How is Apollo?", "RED", new EntityRef("project", "30123", "Apollo")),
                turn(2, "and {{x}}?", "b"));

        assertThat(summarizer.due(t.turns("c1"), Optional.empty())).isEmpty();
        summarizer.update("c1", t, template);
        assertThat(requests).isEmpty(); // nothing due: no model call

        t.append("c1", turn(3, "q3", "a3"));
        assertThat(summarizer.due(t.turns("c1"), Optional.empty())).extracting(Turn::number).containsExactly(1);
        summarizer.update("c1", t, template);

        String prompt = ((UserMessage) requests.get(0).messages().get(0)).singleText();
        assertThat(prompt).startsWith("SUM (none yet) | Turn 1").contains("User: How is Apollo?")
                .contains("Entities: project 30123 \"Apollo\"").endsWith("| max 400").doesNotContain("Turn 2");
        assertThat(t.summary("c1")).contains(new ConversationSummary("Apollo (30123) is RED (turn 1).", 1));
        assertThat(summarizer.due(t.turns("c1"), t.summary("c1"))).isEmpty();
    }

    @Test
    void recallToolsSearchAndReadOnlyTheCurrentConversation() {
        ConversationTranscript t = transcript("c1",
                turn(1, "How is Apollo?", "Apollo is RED.", new EntityRef("project", "30123", "Apollo")),
                turn(2, "Who is overallocated?", "Priya and Tom."),
                turn(3, "Thanks", "You're welcome."));
        t.append("other", turn(1, "secret Apollo plans", "x"));
        var tools = new ConversationHistoryTools(t);
        AgenticScope scope = DefaultAgenticScope.ephemeralAgenticScope();
        scope.writeState(RequestContext.SCOPE_KEY, TestUsers.request("c1"));

        assertThat(tools.search("apollo 30123", null, scope)).startsWith("Turn 1 (").doesNotContain("secret");
        assertThat(tools.search("overallocated", 5, scope)).startsWith("Turn 2 (").doesNotContain("Turn 1");
        assertThat(tools.search("budget", null, scope)).isEqualTo(
                "No earlier turn of this conversation (3 turns) mentions: budget");
        assertThat(tools.getTurns(2, 3, scope)).contains("Turn 2 (", "Turn 3 (").doesNotContain("Turn 1 (");
        assertThatThrownBy(() -> tools.getTurns(5, 6, scope)).isInstanceOf(ToolFailure.class)
                .hasMessage("this conversation has 3 turns");
        assertThatThrownBy(() -> tools.getTurns(1, 20, scope)).hasMessageContaining("at most 10 turns");
        assertThatThrownBy(() -> tools.search("a", null, scope)).hasMessageContaining("at least one word");
    }

    @Test
    void theOutlineListsEveryTurnOfTheCurrentConversationOnOneLine() {
        ConversationTranscript t = transcript("c1",
                turn(1, "How is Apollo?", "Apollo is RED."),
                turn(2, "Tell me about the vendor delay\nand what it means for go-live. " + "x".repeat(200), "..."));
        t.append("other", turn(1, "secret Apollo plans", "x"));
        AgenticScope scope = DefaultAgenticScope.ephemeralAgenticScope();
        scope.writeState(RequestContext.SCOPE_KEY, TestUsers.request("c1"));

        String outline = new ConversationHistoryTools(t).outline(scope);

        assertThat(outline.lines()).hasSize(2);
        assertThat(outline).startsWith("Turn 1: How is Apollo?\nTurn 2: Tell me about the vendor delay and what")
                .endsWith("...").doesNotContain("secret");
        AgenticScope empty = DefaultAgenticScope.ephemeralAgenticScope();
        empty.writeState(RequestContext.SCOPE_KEY, TestUsers.request("new"));
        assertThat(new ConversationHistoryTools(t).outline(empty)).isEqualTo("This conversation has no earlier turns.");
    }
}
