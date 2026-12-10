package io.github.achulaprasanna.agentic;

import io.github.achulaprasanna.agentic.context.ConversationContext;
import io.github.achulaprasanna.agentic.context.RequestContext;
import io.github.achulaprasanna.agentic.context.ContextBudget;
import io.github.achulaprasanna.agentic.memory.ConversationSummarizer;
import io.github.achulaprasanna.agentic.memory.ConversationSummary;
import io.github.achulaprasanna.agentic.memory.ConversationTranscript;
import io.github.achulaprasanna.agentic.memory.EntityRegister;
import io.github.achulaprasanna.agentic.memory.Turn;
import io.github.achulaprasanna.agentic.model.CurrentAgent;
import io.github.achulaprasanna.agentic.system.AgenticLimits;
import io.github.achulaprasanna.agentic.system.AgenticSystem;
import io.github.achulaprasanna.agentic.system.AgenticSystemHolder;
import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Facade of the framework. For each user message it renders the supervisor context (the supervisor definition as a
 * template, filled by the context contributors from the transcript, summary and entity register, trimmed to the
 * context budget), sends the message
 * to the LangChain4j supervisor, records the answered turn, and folds turns that leave the verbatim window into the
 * rolling summary in the background. Java enforces the wall-clock timeout; LangChain4j enforces the iteration limit.
 */
public class AgenticAssistant implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(AgenticAssistant.class);
    private static final AtomicInteger THREAD_COUNTER = new AtomicInteger();

    private final AgenticSystemHolder systems;
    private final AgenticLimits limits;
    private final ConversationTranscript transcript;
    private final ContextBudget contextBudget;
    private final ConversationSummarizer summarizer;
    private final Clock clock;
    /** Java 17 compatible (no virtual threads): daemon platform threads for chat calls and summaries. */
    private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
        Thread t = new Thread(runnable, "agentic-chat-" + THREAD_COUNTER.incrementAndGet());
        t.setDaemon(true);
        return t;
    });
    /** One turn at a time per conversation: the scope, memory and recorder are per conversation id. */
    private final Map<String, ReentrantLock> conversationLocks = new ConcurrentHashMap<>();
    /** A summary still being written; the conversation's next turn waits for it. */
    private final Map<String, Future<?>> pendingSummaries = new ConcurrentHashMap<>();

    public AgenticAssistant(
            AgenticSystemHolder systems,
            AgenticLimits limits,
            ConversationTranscript transcript,
            ContextBudget contextBudget,
            ConversationSummarizer summarizer,
            Clock clock) {
        this.systems = systems;
        this.limits = limits;
        this.transcript = transcript;
        this.contextBudget = contextBudget;
        this.summarizer = summarizer;
        this.clock = clock;
    }

    /**
     * When the supervisor stops at its invocation limit, LangChain4j returns the last sub-agent output, i.e. an
     * envelope's JSON. The user gets that envelope's {@code answer} instead. Exact match only: no interpretation.
     */
    static String userFacing(String answer, List<SpecialistResult> results) {
        if (!results.isEmpty()) {
            SpecialistResult last = results.get(results.size() - 1);
            if (last.response().toString().equals(answer)) {
                return last.response().answer();
            }
        }
        return answer;
    }

    /**
     * Runs one chat turn.
     *
     * @param context     who is asking, in which conversation, from which page
     * @param userMessage the user's message, passed to the supervisor unchanged
     */
    public AssistantReply chat(RequestContext context, String userMessage) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(userMessage, "userMessage");
        String conversationId = context.conversationId();
        ReentrantLock lock = conversationLocks.computeIfAbsent(conversationId, k -> new ReentrantLock());
        lock.lock();
        try {
            awaitPendingSummary(conversationId);
            // one graph for the whole turn: a hot reload during the call doesn't affect it
            AgenticSystem system = systems.current();
            List<Turn> turns = transcript.turns(conversationId);
            String supervisorContext = contextBudget.render(
                    system.definition().systemPrompt(), conversationContext(context, turns));
            system.recorder().reset(conversationId);
            Future<String> call = executor.submit(() -> {
                CurrentAgent.reset();
                try {
                    return system.supervisor().chat(conversationId, userMessage, context, supervisorContext);
                } finally {
                    CurrentAgent.reset();
                }
            });
            AssistantReply reply = await(call, conversationId, system);
            transcript.append(conversationId, new Turn(turns.size() + 1, clock.instant(), userMessage,
                    reply.answer(), reply.invokedAgents(), reply.specialistResults()));
            scheduleSummary(conversationId, system.summaryPrompt());
            return reply;
        } finally {
            lock.unlock();
        }
    }

    /** The data the context blocks are rendered from: the turns after the summary are the verbatim ones. */
    ConversationContext conversationContext(RequestContext context, List<Turn> turns) {
        Optional<ConversationSummary> summary = transcript.summary(context.conversationId());
        int through = summary.map(ConversationSummary::throughTurn).orElse(0);
        List<Turn> recent = turns.stream().filter(t -> t.number() > through).toList();
        return new ConversationContext(
                context,
                ZonedDateTime.now(clock.withZone(context.user().timeZone())),
                recent,
                summary,
                EntityRegister.of(turns),
                turns.size());
    }

    private AssistantReply await(Future<String> call, String conversationId, AgenticSystem system) {
        try {
            String answer = call.get(limits.timeout().toMillis(), TimeUnit.MILLISECONDS);
            List<SpecialistResult> results = system.recorder().drainResults(conversationId);
            return new AssistantReply(userFacing(answer, results), system.recorder().drain(conversationId), results,
                    system.version());
        } catch (TimeoutException e) {
            call.cancel(true);
            system.recorder().reset(conversationId);
            throw new AgenticException("no answer within " + limits.timeout() + " (conversation "
                    + conversationId + ")", e);
        } catch (ExecutionException e) {
            system.recorder().reset(conversationId);
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            throw new AgenticException("agent invocation failed", cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            call.cancel(true);
            throw new AgenticException("interrupted", e);
        }
    }

    /** After the answer: fold turns that left the verbatim window into the summary, off the user's path. */
    private void scheduleSummary(String conversationId, String summaryPrompt) {
        if (summarizer.due(transcript.turns(conversationId), transcript.summary(conversationId)).isEmpty()) {
            return;
        }
        pendingSummaries.put(conversationId, executor.submit(() -> {
            try {
                summarizer.update(conversationId, transcript, summaryPrompt);
            } catch (RuntimeException e) {
                // the turns stay in the verbatim window; the next turn tries again
                LOG.warn("Conversation {}: summary update failed", conversationId, e);
            }
        }));
    }

    /** Waits (up to the chat timeout) for this conversation's summary update, so the next context includes it. */
    private void awaitPendingSummary(String conversationId) {
        Future<?> pending = pendingSummaries.remove(conversationId);
        if (pending == null) {
            return;
        }
        try {
            pending.get(limits.timeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            LOG.warn("Conversation {}: summary update still running; this turn uses the previous summary",
                    conversationId);
        } catch (ExecutionException e) {
            LOG.warn("Conversation {}: summary update failed", conversationId, e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AgenticException("interrupted", e);
        }
    }

    /** The current agent graph (it may be replaced by a hot reload at any time). */
    public AgenticSystem system() {
        return systems.current();
    }

    public ConversationTranscript transcript() {
        return transcript;
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
