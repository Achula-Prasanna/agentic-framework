package io.github.achulaprasanna.agentic.memory;

import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.input.PromptTemplate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keeps the rolling summary (L2): when turns leave the verbatim window (L1), the {@code default} model folds them
 * into the summary. The wording is the {@code conversation-summary} prompt file (variables {@code {{summary}}},
 * {@code {{turns}}}, {@code {{maxTokens}}}); Java only picks which turns are due and stores the result.
 */
public class ConversationSummarizer {

    private static final Logger LOG = LoggerFactory.getLogger(ConversationSummarizer.class);

    private final ChatModel model;
    private final MemorySettings settings;
    private final TokenCountEstimator estimator;

    public ConversationSummarizer(ChatModel model, MemorySettings settings, TokenCountEstimator estimator) {
        this.model = model;
        this.settings = settings;
        this.estimator = estimator;
    }

    /**
     * The turns that have left the verbatim window and are not in the summary yet, oldest first. Empty while the
     * unsummarized turns still fit in {@code recentTurns}.
     */
    public List<Turn> due(List<Turn> turns, Optional<ConversationSummary> summary) {
        int through = summary.map(ConversationSummary::throughTurn).orElse(0);
        List<Turn> unsummarized = turns.stream().filter(t -> t.number() > through).toList();
        int excess = unsummarized.size() - settings.recentTurns();
        return excess > 0 ? unsummarized.subList(0, excess) : List.of();
    }

    /**
     * Folds {@code due} turns into the summary with one model call, and stores it. Does nothing if none are due.
     *
     * @param promptTemplate the {@code conversation-summary} prompt of the current agent graph
     */
    public void update(String conversationId, ConversationTranscript transcript, String promptTemplate) {
        Optional<ConversationSummary> current = transcript.summary(conversationId);
        List<Turn> due = due(transcript.turns(conversationId), current);
        if (due.isEmpty()) {
            return;
        }
        String request = PromptTemplate.from(promptTemplate).apply(Map.of(
                        "summary", current.map(ConversationSummary::text).orElse("(none yet)"),
                        "turns", TurnFormat.format(due),
                        "maxTokens", settings.summaryMaxTokens()))
                .text();
        String text = model.chat(UserMessage.from(request)).aiMessage().text();
        if (text == null || text.isBlank()) {
            LOG.warn("Conversation {}: the summarizer returned nothing; turns {}-{} stay verbatim", conversationId,
                    due.get(0).number(), due.get(due.size() - 1).number());
            return;
        }
        int tokens = estimator.estimateTokenCountInText(text);
        if (tokens > settings.summaryMaxTokens()) {
            LOG.warn("Conversation {}: summary is {} tokens, above agentic.memory.summary-max-tokens={}",
                    conversationId, tokens, settings.summaryMaxTokens());
        }
        transcript.saveSummary(conversationId, new ConversationSummary(text.strip(), due.get(due.size() - 1).number()));
    }
}
