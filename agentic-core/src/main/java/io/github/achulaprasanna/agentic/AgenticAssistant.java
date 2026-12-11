package io.github.achulaprasanna.agentic;

import dev.langchain4j.model.input.PromptTemplate;
import io.github.achulaprasanna.agentic.action.ActionNotOpenException;
import io.github.achulaprasanna.agentic.action.ActionService;
import io.github.achulaprasanna.agentic.action.PendingAction;
import io.github.achulaprasanna.agentic.context.ContextBudget;
import io.github.achulaprasanna.agentic.context.ConversationContext;
import io.github.achulaprasanna.agentic.context.RequestContext;
import io.github.achulaprasanna.agentic.execution.ExecutionSettings;
import io.github.achulaprasanna.agentic.execution.TurnExecutor;
import io.github.achulaprasanna.agentic.execution.TurnHandle;
import io.github.achulaprasanna.agentic.execution.TurnListener;
import io.github.achulaprasanna.agentic.execution.TurnCancelledException;
import io.github.achulaprasanna.agentic.execution.TurnRejectedException;
import io.github.achulaprasanna.agentic.execution.TurnStats;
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
import java.util.concurrent.CancellationException;
import io.github.achulaprasanna.agentic.execution.TurnFailedException;
import io.github.achulaprasanna.agentic.execution.TurnEvent;
import io.github.achulaprasanna.agentic.memory.MemorySettings;
import java.util.function.Function;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.TaskDecorator;

/**
 * Facade of the framework. For each user message it renders the supervisor context (the supervisor definition as a
 * template, filled by the context contributors from the transcript, summary and entity register, trimmed to the
 * context budget), sends the message to the LangChain4j supervisor, records the answered turn, and folds turns that
 * leave the verbatim window into the rolling summary in the background.
 *
 * <p>Turns run on the framework's bounded {@link TurnExecutor}, never on the caller's thread: {@link #submit} returns
 * at once with a {@link TurnHandle} (result, state, cancel); {@link #chat} waits for it. One turn at a time per
 * conversation, and per-server and per-user limits: over any of them a turn is rejected at once with a
 * {@link TurnRejectedException}. {@code agentic.limits.timeout} cancels a turn that runs too long. A cancelled or
 * timed-out turn leaves nothing in the conversation.
 *
 * <p>A host that keeps request-bound state in thread locals (security context, logging MDC, tenant) provides a Spring
 * {@link TaskDecorator}: it is applied to every task, on the caller's thread, exactly like Spring's {@code @Async}.
 *
 * <p>Tools that change data are never executed by the model: calling one proposes the change
 * ({@link PendingAction}, in {@link AssistantReply#proposedActions()}), and it runs only after the user confirms it with
 * {@link #confirmAction} ({@link #cancelAction} declines it). The chat is never blocked by an open proposal.
 *
 * <p>Conversations are released from memory by {@link #endConversation} or after {@code agentic.memory.idle-timeout}
 * without a turn.
 */
public class AgenticAssistant implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(AgenticAssistant.class);

    private final AgenticSystemHolder systems;
    private final AgenticLimits limits;
    private final ConversationTranscript transcript;
    private final ContextBudget contextBudget;
    private final ConversationSummarizer summarizer;
    private final Clock clock;
    private final Duration idleTimeout;
    private final Duration summaryWait;
    private final TurnExecutor executor;
    private final ActionService actions;
    /** Actions proposed during the conversation's running turn (one turn per conversation at a time). */
    private final Map<String, List<PendingAction>> turnProposals = new ConcurrentHashMap<>();
    /** Releases idle conversations; {@code null} when the idle timeout is 0. */
    private final ScheduledExecutorService sweeper;
    /** When each conversation last had a turn, for idle eviction. */
    private final Map<String, Instant> lastActivity = new ConcurrentHashMap<>();
    /** A summary still being written; the conversation's next turn waits for it. */
    private final Map<String, Future<?>> pendingSummaries = new ConcurrentHashMap<>();

    public AgenticAssistant(
            AgenticSystemHolder systems,
            AgenticLimits limits,
            ConversationTranscript transcript,
            ContextBudget contextBudget,
            ConversationSummarizer summarizer,
            Clock clock,
            MemorySettings memory,
            TaskDecorator taskDecorator,
            ExecutionSettings execution,
            ActionService actions) {
        this.systems = systems;
        this.limits = limits;
        this.transcript = transcript;
        this.contextBudget = contextBudget;
        this.summarizer = summarizer;
        this.clock = clock;
        this.idleTimeout = memory.idleTimeout();
        this.summaryWait = memory.summaryWait();
        this.executor = new TurnExecutor(execution, taskDecorator, clock);
        this.actions = actions;
        actions.onProposal((conversationId, action) -> {
            turnProposals.computeIfAbsent(conversationId, k -> new CopyOnWriteArrayList<>()).add(action);
            executor.actionProposed(conversationId, action);
        });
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
     * Starts a turn and returns at once; the caller's thread is never used for the turn.
     *
     * @param context     who is asking, in which conversation, from which page
     * @param userMessage the user's message, passed to the supervisor unchanged
     * @param listener    follows the turn (started, progress, finished/failed/cancelled); {@code null} for none
     * @throws TurnRejectedException at once, if the conversation already has a turn running or a limit is reached
     */
    public TurnHandle submit(RequestContext context, String userMessage, TurnListener listener) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(userMessage, "userMessage");
        String conversationId = context.conversationId();
        return executor.start(conversationId, context.user().userId(), limits.timeout(), listener,
                typed(conversationId, turn -> runTurn(turn, context, userMessage)));
    }

    /**
     * Runs one turn and waits for its answer.
     *
     * @throws TurnRejectedException  if the conversation already has a turn running or a limit is reached
     * @throws TurnCancelledException if the turn timed out (or was cancelled through its handle)
     */
    public AssistantReply chat(RequestContext context, String userMessage) {
        TurnHandle turn = submit(context, userMessage, null);
        try {
            return turn.result().get();
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            throw new AgenticException("agent invocation failed", cause);
        } catch (CancellationException e) {
            throw new TurnCancelledException(TurnCancelledException.Reason.CANCELLED, "the turn was cancelled");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            turn.cancel();
            throw new AgenticException("interrupted while waiting for the answer", e);
        }
    }

    /**
     * A turn body whose failures reach the caller as {@link TurnFailedException} (classified, the original as cause);
     * a cancellation stays a {@link TurnCancelledException}.
     */
    private Function<TurnHandle, AssistantReply> typed(
            String conversationId, Function<TurnHandle, AssistantReply> body) {
        return turn -> {
            try {
                return body.apply(turn);
            } catch (RuntimeException e) {
                // the turn didn't complete: the user never sees what it proposed, so nobody may confirm it
                List<PendingAction> unseen = turnProposals.remove(conversationId);
                if (unseen != null) {
                    unseen.forEach(a -> actions.withdraw(a.id(), "the turn that proposed it did not complete"));
                }
                if (e instanceof TurnCancelledException || turn.state() == TurnHandle.State.CANCELLED
                        || turn.state() == TurnHandle.State.TIMED_OUT) {
                    throw e; // cancelled or timed out: already reported; the failure is just the interruption
                }
                TurnFailedException failure = TurnFailedException.of(conversationId, e);
                if (failure.reason() == TurnFailedException.Reason.INTERNAL) {
                    LOG.error("Conversation {}: turn failed", conversationId, e);
                } else {
                    LOG.warn("Conversation {}: turn failed ({}): {}", conversationId, failure.reason(),
                            failure.getMessage());
                }
                throw failure;
            }
        };
    }

    /** The turn body, on a worker thread. */
    private AssistantReply runTurn(TurnHandle turn, RequestContext context, String userMessage) {
        String conversationId = context.conversationId();
        lastActivity.put(conversationId, clock.instant());
        awaitPendingSummary(conversationId);
        // one graph for the whole turn: a hot reload during the call doesn't affect it
        AgenticSystem system = systems.current();
        system.recorder().progressSink((memoryId, event) -> executor.progress(String.valueOf(memoryId), event));
        List<Turn> turns = transcript.turns(conversationId);
        String supervisorContext = contextBudget.render(
                system.definition().systemPrompt(), conversationContext(context, turns));
        system.recorder().reset(conversationId);
        turnProposals.remove(conversationId);
        CurrentAgent.reset();
        String answer;
        try {
            answer = system.supervisor().chat(conversationId, userMessage, context, supervisorContext);
        } catch (RuntimeException e) {
            system.recorder().reset(conversationId);
            throw e;
        } finally {
            CurrentAgent.reset();
        }
        List<SpecialistResult> results = system.recorder().drainResults(conversationId);
        List<PendingAction> proposed = turnProposals.remove(conversationId);
        AssistantReply reply = new AssistantReply(userFacing(answer, results), system.recorder().drain(conversationId),
                results, system.version(), proposed);
        if (!turn.commit()) {
            // cancelled or timed out while the supervisor was answering: record nothing
            throw new TurnCancelledException(TurnCancelledException.Reason.CANCELLED, "cancelled");
        }
        transcript.append(conversationId, new Turn(turns.size() + 1, clock.instant(), userMessage,
                reply.answer(), reply.invokedAgents(), reply.specialistResults()));
        scheduleSummary(conversationId, system.prompts().conversationSummary());
        lastActivity.put(conversationId, clock.instant());
        return reply;
    }

    /**
     * The user confirmed a proposed change (the confirmation card's button). Recorded at once, exactly once; then a
     * turn executes it (permission and data version re-checked, run once as the user, never retried) and the
     * supervisor tells the user the outcome.
     *
     * @throws ActionNotOpenException if the action is unknown here, someone else's, expired or already decided (a
     *     second click); nothing runs
     * @throws TurnRejectedException  if the conversation is busy or a limit is reached; the action stays open
     */
    public TurnHandle confirmAction(RequestContext context, String actionId, TurnListener listener) {
        PendingAction confirmed = actions.decide(actionId, context, ActionService.Decision.CONFIRM);
        String conversationId = context.conversationId();
        try {
            return executor.start(conversationId, context.user().userId(), limits.timeout(),
                    new ReopeningListener(confirmed.id(), listener),
                    typed(conversationId, turn -> {
                        // the write is never interrupted halfway; a cancel or timeout takes effect right after it
                        PendingAction done = turn.uninterruptibly(() -> actions.execute(confirmed.id(), context));
                        return runTurn(turn, context, outcomeMessage(done, "confirmed"));
                    }));
        } catch (TurnRejectedException e) {
            actions.reopen(confirmed.id());
            throw e;
        }
    }

    /**
     * Puts a confirmed action back to open if its turn ends before the write started (cancelled, timed out or failed
     * first), so a confirmation is never left hanging; after the write started this does nothing. Runs before the
     * caller's listener and before the turn's result completes.
     */
    private final class ReopeningListener implements TurnListener {
        private final String actionId;
        private final TurnListener delegate;

        ReopeningListener(String actionId, TurnListener delegate) {
            this.actionId = actionId;
            this.delegate = delegate == null ? TurnListener.NONE : delegate;
        }

        @Override
        public void started(TurnHandle turn) {
            delegate.started(turn);
        }

        @Override
        public void progress(TurnHandle turn, TurnEvent event) {
            delegate.progress(turn, event);
        }

        @Override
        public void actionProposed(TurnHandle turn, PendingAction action) {
            delegate.actionProposed(turn, action);
        }

        @Override
        public void finished(TurnHandle turn, AssistantReply reply) {
            delegate.finished(turn, reply);
        }

        @Override
        public void failed(TurnHandle turn, Throwable error) {
            actions.reopen(actionId);
            delegate.failed(turn, error);
        }

        @Override
        public void cancelled(TurnHandle turn, TurnCancelledException.Reason reason) {
            actions.reopen(actionId);
            delegate.cancelled(turn, reason);
        }
    }

    /**
     * The user cancelled a proposed change. Recorded at once; then a turn lets the supervisor acknowledge it.
     *
     * @throws ActionNotOpenException if the action is unknown here, someone else's, expired or already decided
     * @throws TurnRejectedException  if the acknowledging turn can't start (the cancellation stands; the supervisor
     *     sees it in its context on the next turn)
     */
    public TurnHandle cancelAction(RequestContext context, String actionId, TurnListener listener) {
        PendingAction cancelled = actions.decide(actionId, context, ActionService.Decision.CANCEL);
        return executor.start(context.conversationId(), context.user().userId(), limits.timeout(), listener,
                typed(context.conversationId(),
                        turn -> runTurn(turn, context, outcomeMessage(cancelled, "cancelled"))));
    }

    /** The conversation's latest proposed changes, newest first (e.g. to show open confirmation cards again). */
    public List<PendingAction> actions(String conversationId) {
        return actions.recent(conversationId, Integer.MAX_VALUE);
    }

    /** What the supervisor is told after a decision: the {@code action-outcome} prompt file, filled with data. */
    private String outcomeMessage(PendingAction action, String decision) {
        return PromptTemplate.from(systems.current().prompts().actionOutcome()).apply(Map.of(
                        "summary", action.summary(),
                        "decision", decision,
                        "status", action.status().name(),
                        "outcome", action.outcome() == null ? "" : action.outcome()))
                .text();
    }

    /**
     * Ends a conversation: cancels a turn still running in it, then frees its transcript (in-memory store), summary,
     * LangChain4j scope and planner memory. Call it when the host knows the conversation is over (e.g. the user's
     * session ended). A later message with the same id starts a new conversation.
     */
    public void endConversation(String conversationId) {
        while (!executor.reserve(conversationId)) {
            executor.activeTurn(conversationId).ifPresent(turn -> {
                turn.cancel();
                try {
                    executor.exited(turn).get(limits.timeout().toMillis(), TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AgenticException("interrupted while ending conversation " + conversationId, e);
                } catch (ExecutionException | TimeoutException e) {
                    LOG.warn("Conversation {}: the cancelled turn did not stop in time", conversationId);
                }
            });
        }
        try {
            release(conversationId);
        } finally {
            executor.unreserve(conversationId);
        }
    }

    /** Conversations currently held in memory (with at least one turn or one in progress). */
    public int activeConversations() {
        return lastActivity.size();
    }

    /** Running turns, rejections, cancellations and timeouts, e.g. for a health endpoint. */
    public TurnStats turnStats() {
        return executor.stats();
    }

    /** The turn running in a conversation, if any. */
    public Optional<TurnHandle> activeTurn(String conversationId) {
        return executor.activeTurn(conversationId);
    }

    /** Releases conversations idle longer than the timeout; skips any with a turn running. */
    void releaseIdleConversations() {
        Instant cutoff = clock.instant().minus(idleTimeout);
        for (Map.Entry<String, Instant> e : lastActivity.entrySet()) {
            String conversationId = e.getKey();
            if (!e.getValue().isBefore(cutoff) || !executor.reserve(conversationId)) {
                continue;
            }
            try {
                Instant last = lastActivity.get(conversationId);
                if (last != null && last.isBefore(cutoff)) {
                    LOG.debug("Conversation {} idle since {}: released", conversationId, last);
                    release(conversationId);
                }
            } catch (RuntimeException ex) {
                LOG.warn("Releasing idle conversation {} failed", conversationId, ex);
            } finally {
                executor.unreserve(conversationId);
            }
        }
    }

    /** Frees everything held for the conversation. Called while it is reserved (no turn can start). */
    private void release(String conversationId) {
        Future<?> pending = pendingSummaries.remove(conversationId);
        if (pending != null) {
            pending.cancel(true);
        }
        AgenticSystem system = systems.current();
        system.supervisor().evictAgenticScope(conversationId);
        system.supervisor().evictChatMemory(conversationId);
        system.recorder().reset(conversationId);
        transcript.release(conversationId);
        actions.release(conversationId);
        turnProposals.remove(conversationId);
        lastActivity.remove(conversationId);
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
                turns.size(),
                0,
                actions.recent(context.conversationId(), actions.settings().contextActions()));
    }

    /** After the answer: fold turns that left the verbatim window into the summary, off the user's path. */
    private void scheduleSummary(String conversationId, String summaryPrompt) {
        if (summarizer.due(transcript.turns(conversationId), transcript.summary(conversationId)).isEmpty()) {
            return;
        }
        pendingSummaries.put(conversationId, executor.submitSummary(() -> {
            try {
                summarizer.update(conversationId, transcript, summaryPrompt);
            } catch (RuntimeException e) {
                // the turns stay in the verbatim window; the next turn tries again
                LOG.warn("Conversation {}: summary update failed", conversationId, e);
            }
        }));
    }

    /**
     * Waits (up to {@code agentic.memory.summary-wait}) for this conversation's summary update, so the next context
     * includes it; past that the turn goes on with the previous summary and the update finishes in the background.
     */
    private void awaitPendingSummary(String conversationId) {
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
        executor.close();
    }
}
