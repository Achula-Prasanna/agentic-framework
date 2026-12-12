package io.github.achulaprasanna.agentic;

import io.github.achulaprasanna.agentic.action.ActionNotOpenException;
import io.github.achulaprasanna.agentic.action.ActionService;
import io.github.achulaprasanna.agentic.action.ActionStatus;
import io.github.achulaprasanna.agentic.action.PendingAction;
import io.github.achulaprasanna.agentic.context.ContextBudget;
import io.github.achulaprasanna.agentic.context.RequestContext;
import io.github.achulaprasanna.agentic.execution.ExecutionSettings;
import io.github.achulaprasanna.agentic.execution.TurnCancelledException;
import io.github.achulaprasanna.agentic.execution.TurnExecutor;
import io.github.achulaprasanna.agentic.execution.TurnFailedException;
import io.github.achulaprasanna.agentic.execution.TurnHandle;
import io.github.achulaprasanna.agentic.execution.TurnListener;
import io.github.achulaprasanna.agentic.execution.TurnRejectedException;
import io.github.achulaprasanna.agentic.execution.TurnStats;
import io.github.achulaprasanna.agentic.memory.ConversationSummarizer;
import io.github.achulaprasanna.agentic.memory.ConversationTranscript;
import io.github.achulaprasanna.agentic.memory.MemorySettings;
import io.github.achulaprasanna.agentic.memory.Turn;
import io.github.achulaprasanna.agentic.model.CurrentAgent;
import io.github.achulaprasanna.agentic.system.AgenticLimits;
import io.github.achulaprasanna.agentic.system.AgenticSystem;
import io.github.achulaprasanna.agentic.system.AgenticSystemHolder;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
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
 * {@link #confirmActions} ({@link #cancelAction} declines it). The changes proposed in one turn form one change set,
 * decided on at once. The chat is never blocked by an open proposal.
 *
 * <p>Conversations are released from memory by {@link #endConversation} or after {@code agentic.memory.idle-timeout}
 * without a turn.
 */
public class AgenticAssistant implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(AgenticAssistant.class);

    private final AgenticSystemHolder systems;
    private final AgenticLimits limits;
    private final ContextBudget contextBudget;
    private final Clock clock;
    private final Duration idleTimeout;
    private final TurnExecutor executor;
    private final ActionService actions;
    private final ConversationMemory memory;
    private final ProposalTracker proposals;
    /** Releases idle conversations; {@code null} when the idle timeout is 0. */
    private final ScheduledExecutorService sweeper;

    public AgenticAssistant(
            AgenticSystemHolder systems,
            AgenticLimits limits,
            ConversationTranscript transcript,
            ContextBudget contextBudget,
            ConversationSummarizer summarizer,
            Clock clock,
            MemorySettings memorySettings,
            TaskDecorator taskDecorator,
            ExecutionSettings execution,
            ActionService actions) {
        this.systems = systems;
        this.limits = limits;
        this.contextBudget = contextBudget;
        this.clock = clock;
        this.idleTimeout = memorySettings.idleTimeout();
        this.executor = new TurnExecutor(execution, taskDecorator, clock);
        this.actions = actions;
        this.memory = new ConversationMemory(transcript, summarizer, executor, clock, limits.timeout());
        this.proposals = new ProposalTracker(actions, executor);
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

    // ---- turns ----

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
        return start(context, listener, turn -> runTurn(turn, context, userMessage));
    }

    /**
     * Runs one turn and waits for its answer.
     *
     * @throws TurnRejectedException  if the conversation already has a turn running or a limit is reached
     * @throws TurnCancelledException if the turn timed out (or was cancelled through its handle)
     * @throws TurnFailedException    if the turn failed (nothing recorded; the conversation goes on)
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
     * The user confirmed a proposed change: {@link #confirmActions} with one id. If the change set holds other open
     * changes, they are cancelled.
     */
    public TurnHandle confirmAction(RequestContext context, String actionId, TurnListener listener) {
        return confirmActions(context, List.of(actionId), listener);
    }

    /**
     * The user confirmed changes of one change set (the confirmation card's Confirm, with the changes they kept
     * selected). Recorded at once, exactly once; the set's other open changes are cancelled. Then a turn executes the
     * confirmed changes in the order they were proposed (each: permission and data version re-checked, run once as
     * the user, never retried; after a change that is not carried out the rest are skipped) and the supervisor tells
     * the user the outcome, or proposes the request's next step.
     *
     * @param actionIds the changes to run, all from one change set ({@link PendingAction#changeSetId()})
     * @throws ActionNotOpenException if one is unknown here, someone else's, expired or already decided (a second
     *     click); nothing is recorded and nothing runs
     * @throws TurnRejectedException  if the conversation is busy or a limit is reached; the confirmed changes are open
     *     again
     */
    public TurnHandle confirmActions(RequestContext context, List<String> actionIds, TurnListener listener) {
        List<PendingAction> decided = actions.confirm(actionIds, context);
        List<PendingAction> toRun = decided.stream().filter(a -> a.status() == ActionStatus.CONFIRMED).toList();
        List<String> runIds = toRun.stream().map(PendingAction::id).toList();
        try {
            return start(context, proposals.reopeningOnEarlyEnd(runIds, listener), turn -> {
                actions.executeConfirmed(runIds, context, turn::uninterruptibly);
                return runTurn(turn, context, outcomeMessage("confirmed", current(decided)));
            });
        } catch (TurnRejectedException e) {
            runIds.forEach(actions::reopen);
            throw e;
        }
    }

    /**
     * The user cancelled a change set (the confirmation card's Cancel): every open change of the set {@code actionId}
     * belongs to is cancelled. Recorded at once; then a turn lets the supervisor acknowledge it.
     *
     * @throws ActionNotOpenException if the action is unknown here, someone else's, expired or already decided
     * @throws TurnRejectedException  if the acknowledging turn can't start (the cancellation stands; the supervisor
     *     sees it in its context on the next turn)
     */
    public TurnHandle cancelAction(RequestContext context, String actionId, TurnListener listener) {
        List<PendingAction> cancelled = actions.cancel(actionId, context);
        return start(context, listener, turn -> runTurn(turn, context, outcomeMessage("cancelled", cancelled)));
    }

    /** The conversation's latest proposed changes, newest first (e.g. to show open confirmation cards again). */
    public List<PendingAction> actions(String conversationId) {
        return actions.recent(conversationId, Integer.MAX_VALUE);
    }

    private String outcomeMessage(String decision, List<PendingAction> changes) {
        return ProposalTracker.outcomeMessage(systems.current().prompts().actionOutcome(), decision, changes);
    }

    /** The changes as they are now (after running), in position order. */
    private List<PendingAction> current(List<PendingAction> changes) {
        return changes.stream().map(a -> actions.find(a.id()).orElse(a)).toList();
    }

    /**
     * Starts a turn whose failures reach the caller as {@link TurnFailedException} (classified, the original as
     * cause); a cancellation stays a {@link TurnCancelledException}. A turn that doesn't complete withdraws what it
     * proposed.
     */
    private TurnHandle start(RequestContext context, TurnListener listener, Function<TurnHandle, AssistantReply> body) {
        String conversationId = context.conversationId();
        return executor.start(conversationId, context.user().userId(), limits.timeout(), listener, turn -> {
            try {
                return body.apply(turn);
            } catch (RuntimeException e) {
                proposals.withdrawUnseen(conversationId);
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
        });
    }

    /** The turn body, on a worker thread. */
    private AssistantReply runTurn(TurnHandle turn, RequestContext context, String userMessage) {
        String conversationId = context.conversationId();
        memory.touch(conversationId);
        memory.awaitPendingSummary(conversationId);
        // one graph for the whole turn: a hot reload during the call doesn't affect it
        AgenticSystem system = systems.current();
        system.recorder().progressSink((memoryId, event) -> executor.progress(String.valueOf(memoryId), event));
        List<Turn> turns = memory.transcript().turns(conversationId);
        String supervisorContext = contextBudget.render(system.definition().systemPrompt(), memory.context(context,
                turns, actions.recent(conversationId, actions.settings().contextActions())));
        system.recorder().reset(conversationId);
        proposals.reset(conversationId);
        // the planner's memory is this turn's scratch pad: the conversation reaches it through the supervisor
        // context (recent turns, summary, entities, changes), so earlier turns' steps would only be stale copies
        system.supervisor().evictChatMemory(conversationId);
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
        AssistantReply reply = new AssistantReply(userFacing(answer, results), system.recorder().drain(conversationId),
                results, system.version(), proposals.drain(conversationId));
        if (!turn.commit()) {
            // cancelled or timed out while the supervisor was answering: record nothing
            throw new TurnCancelledException(TurnCancelledException.Reason.CANCELLED, "cancelled");
        }
        memory.transcript().append(conversationId, new Turn(turns.size() + 1, clock.instant(), userMessage,
                reply.answer(), reply.invokedAgents(), reply.specialistResults()));
        memory.scheduleSummary(conversationId, system.prompts().conversationSummary());
        memory.touch(conversationId);
        return reply;
    }

    /**
     * When the supervisor stops at its invocation limit, LangChain4j returns the last sub-agent output, i.e. an
     * response's JSON. The user gets that response's {@code findings} instead. Exact match only: no interpretation.
     */
    static String userFacing(String answer, List<SpecialistResult> results) {
        if (!results.isEmpty()) {
            SpecialistResult last = results.get(results.size() - 1);
            if (last.response().toString().equals(answer)) {
                return last.response().findings();
            }
        }
        return answer;
    }

    // ---- conversations ----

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

    /** Releases conversations idle longer than the timeout; skips any with a turn running. */
    void releaseIdleConversations() {
        Instant cutoff = clock.instant().minus(idleTimeout);
        for (String conversationId : memory.idleSince(cutoff)) {
            if (!executor.reserve(conversationId)) {
                continue;
            }
            try {
                if (memory.isIdleSince(conversationId, cutoff)) {
                    LOG.debug("Conversation {} idle since before {}: released", conversationId, cutoff);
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
        AgenticSystem system = systems.current();
        system.supervisor().evictAgenticScope(conversationId);
        system.supervisor().evictChatMemory(conversationId);
        system.recorder().reset(conversationId);
        memory.release(conversationId);
        actions.release(conversationId);
        proposals.reset(conversationId);
    }

    // ---- state ----

    /** Conversations currently held in memory (with at least one turn or one in progress). */
    public int activeConversations() {
        return memory.size();
    }

    /** Running turns, rejections, cancellations and timeouts, e.g. for a health endpoint. */
    public TurnStats turnStats() {
        return executor.stats();
    }

    /** The turn running in a conversation, if any. */
    public Optional<TurnHandle> activeTurn(String conversationId) {
        return executor.activeTurn(conversationId);
    }

    /** The current agent graph (it may be replaced by a hot reload at any time). */
    public AgenticSystem system() {
        return systems.current();
    }

    public ConversationTranscript transcript() {
        return memory.transcript();
    }

    @Override
    public void close() {
        if (sweeper != null) {
            sweeper.shutdownNow();
        }
        executor.close();
    }
}
