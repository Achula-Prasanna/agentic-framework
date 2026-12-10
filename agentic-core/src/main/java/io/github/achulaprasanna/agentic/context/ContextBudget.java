package io.github.achulaprasanna.agentic.context;

import io.github.achulaprasanna.agentic.memory.ConversationSummary;
import io.github.achulaprasanna.agentic.memory.EntityRegister;
import io.github.achulaprasanna.agentic.memory.Turn;
import dev.langchain4j.model.TokenCountEstimator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keeps the rendered supervisor context within {@code agentic.context.max-tokens}. When over, it re-renders with less
 * conversation data in a fixed order (ARCHITECTURE §8.5):
 * <ol>
 *   <li>older verbatim turns, oldest first, keeping the newest turn;</li>
 *   <li>entity-register entries, least recently mentioned first;</li>
 *   <li>the summary, cut to {@code agentic.memory.summary-max-tokens};</li>
 *   <li>the newest turn.</li>
 * </ol>
 * The policy text, user, page and date are never cut. If the context is still over budget it is used anyway, with a
 * warning: the startup fit check is what keeps budgets realistic. Nothing is lost: dropped turns stay in the
 * transcript, reachable through the recall agent.
 */
public class ContextBudget {

    private static final Logger LOG = LoggerFactory.getLogger(ContextBudget.class);

    private final SupervisorContextRenderer renderer;
    private final TokenCountEstimator estimator;
    private final int maxTokens;
    private final int summaryMaxTokens;

    public ContextBudget(SupervisorContextRenderer renderer, TokenCountEstimator estimator, int maxTokens,
            int summaryMaxTokens) {
        if (maxTokens < 100) {
            throw new IllegalArgumentException("agentic.context.max-tokens must be >= 100");
        }
        this.renderer = renderer;
        this.estimator = estimator;
        this.maxTokens = maxTokens;
        this.summaryMaxTokens = summaryMaxTokens;
    }

    public int maxTokens() {
        return maxTokens;
    }

    public String render(String template, ConversationContext context) {
        String rendered = renderer.render(template, context);
        if (fits(rendered)) {
            return rendered;
        }
        ConversationContext c = context;
        int omitted = context.omittedTurns();

        // 1. older verbatim turns, keeping the newest
        List<Turn> turns = new ArrayList<>(c.recentTurns());
        while (turns.size() > 1 && !fits(rendered)) {
            turns.remove(0);
            omitted++;
            c = c.withRecentTurns(turns, omitted);
            rendered = renderer.render(template, c);
        }
        // 2. entities, least recently mentioned first
        List<EntityRegister.Entry> entities = new ArrayList<>(c.entities());
        entities.sort(Comparator.comparingInt(EntityRegister.Entry::lastTurn).reversed());
        while (!entities.isEmpty() && !fits(rendered)) {
            entities.remove(entities.size() - 1);
            c = c.withEntities(entities);
            rendered = renderer.render(template, c);
        }
        // 3. the summary, down to its cap
        if (!fits(rendered) && c.summary().isPresent()) {
            ConversationSummary s = c.summary().get();
            String cut = cut(s.text(), summaryMaxTokens);
            if (!cut.equals(s.text())) {
                c = c.withSummary(Optional.of(new ConversationSummary(cut, s.throughTurn())));
                rendered = renderer.render(template, c);
            }
        }
        // 4. the newest turn
        if (!fits(rendered) && !turns.isEmpty()) {
            c = c.withRecentTurns(List.of(), omitted + turns.size());
            rendered = renderer.render(template, c);
        }
        int tokens = estimator.estimateTokenCountInText(rendered);
        if (tokens > maxTokens) {
            LOG.warn("Conversation {}: supervisor context is {} tokens after trimming, above agentic.context.max-tokens"
                    + "={}; the template or a custom block is too large", context.request().conversationId(), tokens,
                    maxTokens);
        } else {
            LOG.debug("Conversation {}: supervisor context trimmed to {} tokens ({} turn(s) left out)",
                    context.request().conversationId(), tokens, c.omittedTurns());
        }
        return rendered;
    }

    private boolean fits(String text) {
        return estimator.estimateTokenCountInText(text) <= maxTokens;
    }

    /** Whole words up to {@code tokens}, marked as shortened. */
    String cut(String text, int tokens) {
        if (estimator.estimateTokenCountInText(text) <= tokens) {
            return text;
        }
        String[] words = text.split("\\s+");
        int lo = 0;
        int hi = words.length;
        while (lo < hi) { // longest prefix of words that fits, leaving room for the marker
            int mid = (lo + hi + 1) / 2;
            String candidate = String.join(" ", java.util.Arrays.copyOf(words, mid)) + " [summary shortened]";
            if (estimator.estimateTokenCountInText(candidate) <= tokens) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return String.join(" ", java.util.Arrays.copyOf(words, lo)) + " [summary shortened]";
    }
}
