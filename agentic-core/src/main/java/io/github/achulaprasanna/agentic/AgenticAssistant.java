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
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.TaskDecorator;

/**
 * Facade of the framework. For each user message it renders the supervisor context (the supervisor definition as a
 * template, filled by the context contributors from the transcript, summary and entity register, trimmed to the
 * context budget), sends the message
 * to the LangChain4j supervisor, records the answered turn, and folds turns that leave the verbatim window into the
 * rolling summary in the background. Java enforces the wall-clock timeout; LangChain4j enforces the iteration limit.
 *
 * <p>Work runs on the framework's own threads. A host that keeps request-bound state in thread locals (security
 * context, logging MDC, tenant) provides a Spring {@link TaskDecorator}: it is applied to every task, on the caller's
 * thread, exactly like Spring's {@code @Async} does.
 *
 * <p>Conversations are released from memory by {@link #endConversation} or after {@code agentic.memory.idle-timeout}
 * without a turn.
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
    private final TaskDecorator taskDecorator;
    private final Duration idleTimeout;
    /** Java 17 compatible (no virtual threads): daemon platform threads for chat calls and summaries. */
    private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
        Thread t = new Thread(runnable, "agentic-chat-" + THREAD_COUNTER.incrementAndGet());
        t.setDaemon(true);
        return t;
    });
    /** Releases idle conversations; {@code null} when the idle timeout is 0. */
    private final ScheduledExecutorService sweeper;
    /** When each conversation last had a turn, for idle eviction. */
    private final Map<String, Instant> lastActivity = new ConcurrentHashMap<>();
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
            Clock clock,
            Duration idleTimeout,
            TaskDecorator taskDecorator) {
        this.systems = systems;
        this.limits = limits;
        this.transcript = transcript;
        this.contextBudget = contextBudget;
        this.summarizer = summarizer;
        this.clock = clock;
        this.idleTimeout = idleTimeout;
        this.taskDecorator = taskDecorator == null ? runnable -> runnable : taskDecorator;
        if (idleTimeout.isZero()) {
            this.sweeper = null;
        } else {
            this.sweeper = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "agentic-idle-sweeper");
                t.setDaemon(true);
                return t;
            });
            long period = Math.max(1000, Math.min(60_000, idleTimeout.toMillis() / 4));
            sweeper.scheduleWithFixedDelay(this::releaseIdleConversations, period, period, TimeUnit.MILLISECONDS);
        }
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
        ReentrantLock lock = lockConversation(conversationId);
        try {
            lastActivity.put(conversationId, clock.instant());
            awaitPendingSummary(conversationId);
            // one graph for the whole turn: a hot reload during the call doesn't affect it
            AgenticSystem system = systems.current();
            List<Turn> turns = transcript.turns(conversationId);
            String supervisorContext = contextBudget.render(
                    system.definition().systemPrompt(), conversationContext(context, turns));
            system.recorder().reset(conversationId);
            Future<String> call = submit(() -> {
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
            lastActivity.put(conversationId, clock.instant());
            return reply;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Ends a conversation: frees its transcript (in-memory store), summary, LangChain4j scope and planner memory. Call
     * it when the host knows the conversation is over (e.g. the user's session ended). Waits for a turn in progress.
     * A later message with the same id starts a new conversation.
     */
    public void endConversation(String conversationId) {
        ReentrantLock lock = lockConversation(conversationId);
        try {
            release(conversationId, lock);
        } finally {
            lock.unlock();
        }
    }

    /** Conversations currently held in memory (with at least one turn or one in progress). */
    public int activeConversations() {
        return lastActivity.size();
    }

    /** Releases conversations idle longer than the timeout; skips any with a turn in progress. */
    void releaseIdleConversations() {
        Instant cutoff = clock.instant().minus(idleTimeout);
        for (Map.Entry<String, Instant> e : lastActivity.entrySet()) {
            if (!e.getValue().isBefore(cutoff)) {
                continue;
            }
            ReentrantLock lock = conversationLocks.get(e.getKey());
            if (lock == null || !lock.tryLock()) {
                continue;
            }
            try {
                Instant last = lastActivity.get(e.getKey());
                if (last != null && last.isBefore(cutoff)) {
                    LOG.debug("Conversation {} idle since {}: released", e.getKey(), last);
                    release(e.getKey(), lock);
                }
            } catch (RuntimeException ex) {
                LOG.warn("Releasing idle conversation {} failed", e.getKey(), ex);
            } finally {
                lock.unlock();
            }
        }
    }

    /** Frees everything held for the conversation. Called with its lock held. */
    private void release(String conversationId, ReentrantLock lock) {
        Future<?> pending = pendingSummaries.remove(conversationId);
        if (pending != null) {
            pending.cancel(true);
        }
        AgenticSystem system = systems.current();
        system.supervisor().evictAgenticScope(conversationId);
        system.supervisor().evictChatMemory(conversationId);
        system.recorder().reset(conversationId);
        transcript.release(conversationId);
        lastActivity.remove(conversationId);
        conversationLocks.remove(conversationId, lock);
    }

    /**
     * Locks the conversation for one turn. A lock released (and removed) by eviction while this thread waited for it
     * is not used: the thread retries with the conversation's current lock.
     */
    private ReentrantLock lockConversation(String conversationId) {
        while (true) {
            ReentrantLock lock = conversationLocks.computeIfAbsent(conversationId, k -> new ReentrantLock());
            lock.lock();
            if (conversationLocks.get(conversationId) == lock) {
                return lock;
            }
            lock.unlock();
        }
    }

    /** Runs a task on the framework's threads, through the host's {@link TaskDecorator} (applied on this thread). */
    private <T> Future<T> submit(Callable<T> task) {
        FutureTask<T> future = new FutureTask<>(task);
        executor.execute(taskDecorator.decorate(future));
        return future;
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
        pendingSummaries.put(conversationId, submit(() -> {
            try {
                summarizer.update(conversationId, transcript, summaryPrompt);
            } catch (RuntimeException e) {
                // the turns stay in the verbatim window; the next turn tries again
                LOG.warn("Conversation {}: summary update failed", conversationId, e);
            }
            return null;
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
        if (sweeper != null) {
            sweeper.shutdownNow();
        }
        executor.shutdownNow();
    }
}
