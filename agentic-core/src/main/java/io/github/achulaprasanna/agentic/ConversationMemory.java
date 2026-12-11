package io.github.achulaprasanna.agentic;

import io.github.achulaprasanna.agentic.action.PendingAction;
import io.github.achulaprasanna.agentic.context.ConversationContext;
import io.github.achulaprasanna.agentic.context.RequestContext;
import io.github.achulaprasanna.agentic.execution.TurnExecutor;
import io.github.achulaprasanna.agentic.memory.ConversationSummarizer;
import io.github.achulaprasanna.agentic.memory.ConversationSummary;
import io.github.achulaprasanna.agentic.memory.ConversationTranscript;
import io.github.achulaprasanna.agentic.memory.EntityRegister;
import io.github.achulaprasanna.agentic.memory.Turn;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * What {@link AgenticAssistant} keeps per conversation besides the transcript: when it was last used (for idle
 * release), the summary being written in the background, and the data its supervisor context is rendered from.
 */
final class ConversationMemory {

    private static final Logger LOG = LoggerFactory.getLogger(ConversationMemory.class);

    private final ConversationTranscript transcript;
    private final ConversationSummarizer summarizer;
    private final TurnExecutor executor;
    private final Clock clock;
    private final Duration summaryWait;
    /** When each conversation last had a turn. */
    private final Map<String, Instant> lastActivity = new ConcurrentHashMap<>();
    /** A summary still being written; the conversation's next turn waits for it (briefly). */
    private final Map<String, Future<?>> pendingSummaries = new ConcurrentHashMap<>();

    /**
     * @param turnTimeout a turn waits for the previous summary at most a quarter of its own time (10 s at most), then
     *                    goes on with the previous summary: a slow summary model never eats the user's turn
     */
    ConversationMemory(ConversationTranscript transcript, ConversationSummarizer summarizer, TurnExecutor executor,
            Clock clock, Duration turnTimeout) {
        this.transcript = transcript;
        this.summarizer = summarizer;
        this.executor = executor;
        this.clock = clock;
        Duration quarter = turnTimeout.dividedBy(4);
        this.summaryWait = quarter.compareTo(Duration.ofSeconds(10)) <= 0 ? quarter : Duration.ofSeconds(10);
    }

    ConversationTranscript transcript() {
        return transcript;
    }

    void touch(String conversationId) {
        lastActivity.put(conversationId, clock.instant());
    }

    /** Conversations held in memory. */
    int size() {
        return lastActivity.size();
    }

    /** Conversations without a turn since {@code cutoff}. */
    List<String> idleSince(Instant cutoff) {
        return lastActivity.entrySet().stream()
                .filter(e -> e.getValue().isBefore(cutoff))
                .map(Map.Entry::getKey)
                .toList();
    }

    boolean isIdleSince(String conversationId, Instant cutoff) {
        Instant last = lastActivity.get(conversationId);
        return last != null && last.isBefore(cutoff);
    }

    /** The data the context blocks are rendered from: the turns after the summary are the verbatim ones. */
    ConversationContext context(RequestContext request, List<Turn> turns, List<PendingAction> recentActions) {
        Optional<ConversationSummary> summary = transcript.summary(request.conversationId());
        int through = summary.map(ConversationSummary::throughTurn).orElse(0);
        List<Turn> recent = turns.stream().filter(t -> t.number() > through).toList();
        return new ConversationContext(
                request,
                ZonedDateTime.now(clock.withZone(request.user().timeZone())),
                recent,
                summary,
                EntityRegister.of(turns),
                turns.size(),
                0,
                recentActions);
    }

    /** After the answer: fold turns that left the verbatim window into the summary, off the user's path. */
    void scheduleSummary(String conversationId, String summaryPrompt) {
        if (summarizer.due(transcript.turns(conversationId), transcript.summary(conversationId)).isEmpty()) {
            return;
        }
        pendingSummaries.put(conversationId, executor.submitSummary(() -> {
            try {
                summarizer.update(conversationId, transcript, summaryPrompt);
            } catch (RuntimeException e) {
                if (Thread.currentThread().isInterrupted()) {
                    // cancelled because the conversation was released: nothing is lost
                    LOG.debug("Conversation {}: summary update cancelled", conversationId);
                    return;
                }
                // the turns stay in the verbatim window; the next turn tries again
                LOG.warn("Conversation {}: summary update failed", conversationId, e);
            }
        }));
    }

    /**
     * Waits briefly for this conversation's summary update, so the next context includes it; past that the turn goes
     * on with the previous summary and the update finishes in the background.
     */
    void awaitPendingSummary(String conversationId) {
        Future<?> pending = pendingSummaries.remove(conversationId);
        if (pending == null) {
            return;
        }
        try {
            pending.get(summaryWait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            LOG.warn("Conversation {}: summary update still running; this turn uses the previous summary",
                    conversationId);
        } catch (ExecutionException | CancellationException e) {
            LOG.warn("Conversation {}: summary update failed", conversationId, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AgenticException("interrupted", e);
        }
    }

    /** Forgets the conversation: transcript, summary in progress, activity. */
    void release(String conversationId) {
        Future<?> pending = pendingSummaries.remove(conversationId);
        if (pending != null) {
            pending.cancel(true);
        }
        transcript.release(conversationId);
        lastActivity.remove(conversationId);
    }
}
