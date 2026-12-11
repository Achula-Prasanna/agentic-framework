package io.github.achulaprasanna.agentic.execution;

import io.github.achulaprasanna.agentic.AssistantReply;
import java.time.Clock;
import java.time.Duration;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.TaskDecorator;

/**
 * Runs turns on a bounded pool, enforcing the limits of {@link ExecutionSettings} at admission: one turn per
 * conversation, at most N per server and M per user. Over a limit a turn is rejected at once
 * ({@link TurnRejectedException}); nothing is queued. Each turn gets a timeout and can be cancelled; either way its
 * worker is interrupted and its slot is freed when the worker exits. Background summaries run on a separate small
 * pool so they never compete with turns.
 *
 * <p>LangChain4j runs an agentic system synchronously on the calling thread and has no notion of limits or
 * cancellation for a whole run, hence this class (ARCHITECTURE §14).
 */
public final class TurnExecutor implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(TurnExecutor.class);
    private static final AtomicInteger THREADS = new AtomicInteger();

    private final ExecutionSettings settings;
    private final TaskDecorator decorator;
    private final Clock clock;
    private final ThreadPoolExecutor turns;
    private final ThreadPoolExecutor summaries;
    private final ScheduledThreadPoolExecutor timer;

    /** Admission state, guarded by {@code this}. A conversation maps to its turn, or to {@link #RESERVED}. */
    private final Map<String, Object> busyConversations = new HashMap<>();
    private final Map<String, Integer> runningPerUser = new HashMap<>();
    private int running;
    private static final Object RESERVED = new Object();

    private final Map<TurnHandle, Running> runningTurns = new ConcurrentHashMap<>();
    private final Map<TurnRejectedException.Reason, AtomicLong> rejected =
            new EnumMap<>(TurnRejectedException.Reason.class);
    private final AtomicLong cancelled = new AtomicLong();
    private final AtomicLong timedOut = new AtomicLong();
    private final AtomicLong completed = new AtomicLong();
    private final AtomicLong failed = new AtomicLong();

    /** What the executor keeps per running turn. */
    private static final class Running {
        final TurnListener listener;
        volatile Future<?> task;
        volatile ScheduledFuture<?> timeout;
        final AtomicBoolean released = new AtomicBoolean();
        final CompletableFuture<Void> exited = new CompletableFuture<>();

        Running(TurnListener listener) {
            this.listener = listener;
        }
    }

    /** @param decorator applied to every task on the caller's thread (host thread context); {@code null} for none */
    public TurnExecutor(ExecutionSettings settings, TaskDecorator decorator, Clock clock) {
        this.settings = settings;
        this.decorator = decorator == null ? r -> r : decorator;
        this.clock = clock;
        // as many threads as turns may run; admission keeps the queue empty
        this.turns = pool(settings.maxConcurrentTurns(), "agentic-turn-", new LinkedBlockingQueue<>());
        this.summaries = pool(settings.maxConcurrentSummaries(), "agentic-summary-", new LinkedBlockingQueue<>(1000));
        this.timer = new ScheduledThreadPoolExecutor(1, r -> daemon(r, "agentic-turn-timeout"));
        timer.setRemoveOnCancelPolicy(true);
        for (TurnRejectedException.Reason r : TurnRejectedException.Reason.values()) {
            rejected.put(r, new AtomicLong());
        }
    }

    /**
     * Admits and starts a turn, or rejects it at once.
     *
     * @param body runs on a worker; it must call {@link TurnHandle#commit()} before recording anything and stop if
     *     that returns {@code false}
     * @throws TurnRejectedException if a limit is reached
     */
    public TurnHandle start(
            String conversationId,
            String userId,
            Duration timeout,
            TurnListener listener,
            Function<TurnHandle, AssistantReply> body) {
        TurnHandle turn = new TurnHandle(UUID.randomUUID().toString(), conversationId, userId, clock.instant(), this);
        admit(turn);
        Running state = new Running(listener == null ? TurnListener.NONE : listener);
        runningTurns.put(turn, state);
        notify(state, l -> l.started(turn));
        AtomicBoolean ran = new AtomicBoolean();
        Callable<Void> work = () -> {
            ran.set(true);
            run(turn, state, body);
            return null;
        };
        FutureTask<Void> task = new FutureTask<>(work) {
            @Override
            protected void done() {
                if (!ran.get()) {
                    release(turn, state); // cancelled before it started
                }
            }
        };
        state.task = task;
        state.timeout = timer.schedule(() -> cancel(turn, TurnCancelledException.Reason.TIMED_OUT),
                timeout.toMillis(), TimeUnit.MILLISECONDS);
        try {
            turns.execute(decorator.decorate(task));
        } catch (RejectedExecutionException e) {
            release(turn, state);
            throw new TurnRejectedException(TurnRejectedException.Reason.SERVER_BUSY, "the server is shutting down");
        }
        return turn;
    }

    private void run(TurnHandle turn, Running state, Function<TurnHandle, AssistantReply> body) {
        try {
            AssistantReply reply = body.apply(turn);
            turn.commit(); // a body that records nothing commits here; no effect if it already did
            if (turn.transition(TurnHandle.State.COMMITTING, TurnHandle.State.COMPLETED)) {
                completed.incrementAndGet();
                // listener first: whoever waits on the result sees the listener's work done
                notify(state, l -> l.finished(turn, reply));
                turn.future().complete(reply);
            }
        } catch (Throwable e) {
            if (turn.transition(TurnHandle.State.RUNNING, TurnHandle.State.FAILED)
                    || turn.transition(TurnHandle.State.COMMITTING, TurnHandle.State.FAILED)) {
                failed.incrementAndGet();
                notify(state, l -> l.failed(turn, e));
                turn.future().completeExceptionally(e);
            }
            // otherwise the turn was cancelled: already reported, and the failure is just the interruption
        } finally {
            release(turn, state);
        }
    }

    /** Cancels a running turn (not one that is recording its answer). */
    boolean cancel(TurnHandle turn, TurnCancelledException.Reason reason) {
        TurnHandle.State target = reason == TurnCancelledException.Reason.TIMED_OUT
                ? TurnHandle.State.TIMED_OUT
                : TurnHandle.State.CANCELLED;
        synchronized (turn.shieldLock) {
            if (turn.deferCancel(reason)) {
                LOG.debug("{}: {} held back until its uninterruptible work ends", turn, reason);
                return true;
            }
            if (!turn.transition(TurnHandle.State.RUNNING, target)) {
                return false;
            }
        }
        (reason == TurnCancelledException.Reason.TIMED_OUT ? timedOut : cancelled).incrementAndGet();
        String message = reason == TurnCancelledException.Reason.TIMED_OUT
                ? "no answer within the turn timeout (conversation " + turn.conversationId() + ")"
                : "the turn was cancelled (conversation " + turn.conversationId() + ")";
        Running state = runningTurns.get(turn);
        if (state != null) {
            notify(state, l -> l.cancelled(turn, reason));
        }
        turn.future().completeExceptionally(new TurnCancelledException(reason, message));
        if (state != null) {
            Future<?> task = state.task;
            if (task != null) {
                task.cancel(true); // interrupts the worker; its slot is freed when it exits
            }
        }
        LOG.debug("{} {}", turn, reason);
        return true;
    }

    /** Forwards a progress event to the turn running in the conversation, if any. */
    public void progress(String conversationId, TurnEvent event) {
        Object busy;
        synchronized (this) {
            busy = busyConversations.get(conversationId);
        }
        if (busy instanceof TurnHandle turn) {
            Running state = runningTurns.get(turn);
            if (state != null && turn.state() == TurnHandle.State.RUNNING) {
                notify(state, l -> l.progress(turn, event));
            }
        }
    }

    /** Forwards a proposed action to the turn running in the conversation, if any. */
    public void actionProposed(String conversationId, io.github.achulaprasanna.agentic.action.PendingAction action) {
        activeTurn(conversationId).ifPresent(turn -> {
            Running state = runningTurns.get(turn);
            if (state != null) {
                notify(state, l -> l.actionProposed(turn, action));
            }
        });
    }

    /** The turn running in the conversation, if any. */
    public synchronized Optional<TurnHandle> activeTurn(String conversationId) {
        return busyConversations.get(conversationId) instanceof TurnHandle t ? Optional.of(t) : Optional.empty();
    }

    /** Completes when the turn's worker has exited (its slot is free). */
    public CompletableFuture<Void> exited(TurnHandle turn) {
        Running state = runningTurns.get(turn);
        return state == null ? CompletableFuture.completedFuture(null) : state.exited;
    }

    /**
     * Marks an idle conversation as busy so no turn starts while it is being released.
     *
     * @return {@code false} if a turn is running in it
     */
    public synchronized boolean reserve(String conversationId) {
        if (busyConversations.containsKey(conversationId)) {
            return false;
        }
        busyConversations.put(conversationId, RESERVED);
        return true;
    }

    public synchronized void unreserve(String conversationId) {
        busyConversations.remove(conversationId, RESERVED);
    }

    /** Runs a background summary update on the summary pool, through the decorator. */
    public Future<?> submitSummary(Runnable task) {
        FutureTask<Void> future = new FutureTask<>(task, null);
        try {
            summaries.execute(decorator.decorate(future));
        } catch (RejectedExecutionException e) {
            LOG.warn("Summary queue full; the summary is updated after a later turn");
            future.cancel(false);
        }
        return future;
    }

    public synchronized TurnStats stats() {
        Map<TurnRejectedException.Reason, Long> r = new EnumMap<>(TurnRejectedException.Reason.class);
        rejected.forEach((k, v) -> r.put(k, v.get()));
        return new TurnStats(running, runningPerUser, r, cancelled.get(), timedOut.get(), completed.get(),
                failed.get());
    }

    private synchronized void admit(TurnHandle turn) {
        TurnRejectedException.Reason reason = null;
        String message = null;
        Object busy = busyConversations.get(turn.conversationId());
        if (busy != null) {
            reason = TurnRejectedException.Reason.CONVERSATION_BUSY;
            boolean stopping = busy instanceof TurnHandle t
                    && (t.state() == TurnHandle.State.CANCELLED || t.state() == TurnHandle.State.TIMED_OUT
                            || t.state() == TurnHandle.State.FAILED);
            message = "conversation " + turn.conversationId() + (stopping
                    ? "'s previous turn ended and is still stopping; try again in a moment"
                    : " already has a turn running; wait for it to finish");
        } else if (running >= settings.maxConcurrentTurns()) {
            reason = TurnRejectedException.Reason.SERVER_BUSY;
            message = "the assistant is busy (" + running + " turns running); try again shortly";
        } else if (runningPerUser.getOrDefault(turn.userId(), 0) >= settings.maxConcurrentTurnsPerUser()) {
            reason = TurnRejectedException.Reason.USER_BUSY;
            message = "user " + turn.userId() + " already has " + settings.maxConcurrentTurnsPerUser()
                    + " turns running; wait for one to finish";
        }
        if (reason != null) {
            rejected.get(reason).incrementAndGet();
            throw new TurnRejectedException(reason, message);
        }
        busyConversations.put(turn.conversationId(), turn);
        runningPerUser.merge(turn.userId(), 1, Integer::sum);
        running++;
    }

    private void release(TurnHandle turn, Running state) {
        if (!state.released.compareAndSet(false, true)) {
            return;
        }
        ScheduledFuture<?> timeout = state.timeout;
        if (timeout != null) {
            timeout.cancel(false);
        }
        synchronized (this) {
            busyConversations.remove(turn.conversationId(), turn);
            runningPerUser.computeIfPresent(turn.userId(), (u, n) -> n > 1 ? n - 1 : null);
            running--;
        }
        runningTurns.remove(turn);
        state.exited.complete(null);
    }

    private static void notify(Running state, java.util.function.Consumer<TurnListener> call) {
        try {
            call.accept(state.listener);
        } catch (RuntimeException e) {
            LOG.warn("TurnListener failed; ignored", e);
        }
    }

    private static ThreadPoolExecutor pool(int size, String prefix, LinkedBlockingQueue<Runnable> queue) {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(size, size, 60, TimeUnit.SECONDS, queue,
                r -> daemon(r, prefix + THREADS.incrementAndGet()));
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }

    @Override
    public void close() {
        timer.shutdownNow();
        turns.shutdownNow();
        summaries.shutdownNow();
    }
}
