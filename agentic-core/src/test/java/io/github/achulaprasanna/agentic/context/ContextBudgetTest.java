package io.github.achulaprasanna.agentic.context;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.achulaprasanna.agentic.memory.ConversationSummary;
import io.github.achulaprasanna.agentic.memory.EntityRegister;
import io.github.achulaprasanna.agentic.memory.Turn;
import io.github.achulaprasanna.agentic.support.TestUsers;
import dev.langchain4j.model.openai.OpenAiTokenCountEstimator;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class ContextBudgetTest {

    static final String TEMPLATE = """
            POLICY: route carefully.
            {{context: user}}
            {{context: page}}
            {{context: summary}}
            {{context: entities}}
            {{context: recentTurns}}""";
    static final OpenAiTokenCountEstimator TOKENS = new OpenAiTokenCountEstimator("gpt-4o");

    private final SupervisorContextRenderer renderer = new SupervisorContextRenderer(BuiltInContextContributors.all());

    private static Turn turn(int n) {
        return new Turn(n, Instant.parse("2026-12-10T09:00:00Z"), "question number " + n + " about the portfolio",
                "a fairly long answer number " + n + " with several words in it", List.of(), List.of());
    }

    private static final List<Turn> TURNS = IntStream.rangeClosed(5, 9).mapToObj(ContextBudgetTest::turn).toList();
    private static final List<EntityRegister.Entry> ENTITIES = List.of(
            new EntityRegister.Entry("project", "30123", "Apollo", 9),
            new EntityRegister.Entry("project", "30124", "Borealis", 7),
            new EntityRegister.Entry("resource", "41003", "Priya Sharma", 5));
    private static final ConversationSummary SUMMARY = new ConversationSummary(
            "The user manages Apollo. " + "Earlier the user asked about many things in detail. ".repeat(20), 4);

    private static ConversationContext full() {
        return new ConversationContext(TestUsers.request("c1"),
                ZonedDateTime.of(2026, 12, 10, 9, 0, 0, 0, ZoneId.of("UTC")),
                TURNS, Optional.of(SUMMARY), ENTITIES, 9, 0, List.of());
    }

    private String trimmedTo(ConversationContext expected, int summaryMaxTokens) {
        int budget = TOKENS.estimateTokenCountInText(renderer.render(TEMPLATE, expected));
        return new ContextBudget(renderer, TOKENS, budget, summaryMaxTokens).render(TEMPLATE, full());
    }

    @Test
    void underBudgetNothingIsCut() {
        String all = renderer.render(TEMPLATE, full());
        assertThat(new ContextBudget(renderer, TOKENS, 100_000, 400).render(TEMPLATE, full())).isEqualTo(all);
    }

    @Test
    void oldestVerbatimTurnsGoFirstWithANoteForTheRecallAgent() {
        ConversationContext expected = full().withRecentTurns(TURNS.subList(2, 5), 2);

        String result = trimmedTo(expected, 400);

        assertThat(result).isEqualTo(renderer.render(TEMPLATE, expected))
                .contains("(2 older turn(s) left out for space; the conversation-history agent can read them)")
                .doesNotContain("question number 5 ").contains("question number 7 ")
                .contains("Priya Sharma"); // entities untouched until turns are down to the newest
    }

    @Test
    void thenTheLeastRecentlyMentionedEntities() {
        ConversationContext expected = full().withRecentTurns(List.of(TURNS.get(4)), 4)
                .withEntities(ENTITIES.subList(0, 1));

        String result = trimmedTo(expected, 400);

        assertThat(result).isEqualTo(renderer.render(TEMPLATE, expected))
                .contains("Apollo").doesNotContain("Borealis").doesNotContain("Priya Sharma");
    }

    @Test
    void thenTheSummaryDownToItsCapThenTheNewestTurnAndNeverPolicyUserOrPage() {
        ContextBudget budget = new ContextBudget(renderer, TOKENS, 100, 40);
        String cut = budget.cut(SUMMARY.text(), 40);
        assertThat(cut).endsWith(" [summary shortened]");
        assertThat(TOKENS.estimateTokenCountInText(cut)).isLessThanOrEqualTo(40);

        ConversationContext expected = full().withRecentTurns(List.of(), 5).withEntities(List.of())
                .withSummary(Optional.of(new ConversationSummary(cut, 4)));
        String result = trimmedTo(expected, 40);

        assertThat(result).isEqualTo(renderer.render(TEMPLATE, expected))
                .startsWith("POLICY: route carefully.")
                .contains("name: Pat Example", "today: 2026-12-10")
                .contains("[summary shortened]")
                .contains("(5 older turn(s) left out for space")
                .doesNotContain("question number");
    }
}
