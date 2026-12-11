package io.github.achulaprasanna.agentic.execution;

import io.github.achulaprasanna.agentic.AssistantReply;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * One running turn, returned at once by {@code AgenticAssistant.submit}: its {@link #result()}, its {@link #state()}
 * and {@link #cancel()}. A turn either completes (its answer is recorded in the conversation) or ends without leaving
 * anything behind (cancelled, timed out, failed); a cancel that arrives while the answer is being recorded has no
 * effect.
 */
public final class TurnHandle {

    public enum State {
        RUNNING,
        /** The answer is being recorded; the turn can no longer be cancelled. */
        COMMITTING,
        COMPLETED,
        FAILED,
        CANCELLED,
        TIMED_OUT
    }

    private final String id;
    private final String conversationId;
    private final String userId;
    private final Instant startedAt;
    private final AtomicReference<State> state = new AtomicReference<>(State.RUNNING);
    private final CompletableFuture<AssistantReply> result = new CompletableFuture<>();
    private final TurnExecutor executor;
    /** Guards {@link #shielded} against a concurrent cancel (see {@link #uninterruptibly}). */
    final Object shieldLock = new Object();
    private boolean shielded;
    private TurnCancelledException.Reason deferredCancel;

    TurnHandle(String id, String conversationId, String userId, Instant startedAt, TurnExecutor executor) {
        this.id = id;
        this.conversationId = conversationId;
        this.userId = userId;
        this.startedAt = startedAt;
        this.executor = executor;
    }

    public String id() {
        return id;
    }

    public String conversationId() {
        return conversationId;
    }

    public String userId() {
        return userId;
    }

    public Instant startedAt() {
        return startedAt;
    }

    public State state() {
        return state.get();
    }

    /**
     * The answer, or an exception: {@link TurnCancelledException} (cancelled or timed out), or the turn's failure.
     * A copy: cancelling the returned future does not stop the turn; use {@link #cancel()}.
     */
    public CompletableFuture<AssistantReply> result() {
        return result.copy();
    }

    /**
     * Stops the turn: the worker is interrupted, its slot and the conversation are freed, and nothing is recorded.
     *
     * @return {@code true} if this call cancelled the turn (or, during {@link #uninterruptibly} work, will cancel it
     *     right after); {@code false} if it had already ended or is recording its answer
     */
    public boolean cancel() {
        return executor.cancel(this, TurnCancelledException.Reason.CANCELLED);
    }

    /** Called by the turn's body right before it records the answer; {@code false} if the turn was cancelled. */
    public boolean commit() {
        return state.compareAndSet(State.RUNNING, State.COMMITTING);
    }

    /**
     * Runs work that must not be interrupted halfway, such as a confirmed change to data: a cancel or a timeout that
     * arrives meanwhile is held back and takes effect right after it (the turn then ends {@code CANCELLED} or
     * {@code TIMED_OUT}). The work should be bounded by its own timeouts.
     *
     * @throws TurnCancelledException if the turn had already ended before the work started (it doesn't run), or was
     *     cancelled while it ran (after it finished)
     */
    public <T> T uninterruptibly(Supplier<T> work) {
        synchronized (shieldLock) {
            if (state.get() != State.RUNNING) {
                throw new TurnCancelledException(TurnCancelledException.Reason.CANCELLED,
                        "the turn ended before the work started (" + this + ")");
            }
            shielded = true;
        }
        T result;
        try {
            result = work.get();
        } finally {
            TurnCancelledException.Reason deferred;
            synchronized (shieldLock) {
                shielded = false;
                deferred = deferredCancel;
                deferredCancel = null;
            }
            if (deferred != null) {
                executor.cancel(this, deferred);
            }
        }
        if (state.get() == State.CANCELLED || state.get() == State.TIMED_OUT) {
            throw new TurnCancelledException(state.get() == State.TIMED_OUT
                    ? TurnCancelledException.Reason.TIMED_OUT
                    : TurnCancelledException.Reason.CANCELLED, "cancelled after uninterruptible work");
        }
        return result;
    }

    /** Called under {@link #shieldLock}: holds a cancel back while uninterruptible work runs. */
    boolean deferCancel(TurnCancelledException.Reason reason) {
        if (!shielded) {
            return false;
        }
        if (deferredCancel == null) {
            deferredCancel = reason;
        }
        return true;
    }

    boolean transition(State from, State to) {
        return state.compareAndSet(from, to);
    }

    CompletableFuture<AssistantReply> future() {
        return result;
    }

    @Override
    public String toString() {
        return "Turn[" + id + ", conversation " + conversationId + ", user " + userId + ", " + state.get() + "]";
    }
}
