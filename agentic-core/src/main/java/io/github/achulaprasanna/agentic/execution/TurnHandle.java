package io.github.achulaprasanna.agentic.execution;

import io.github.achulaprasanna.agentic.AssistantReply;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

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
     * @return {@code true} if this call cancelled the turn; {@code false} if it had already ended or is recording
     *     its answer
     */
    public boolean cancel() {
        return executor.cancel(this, TurnCancelledException.Reason.CANCELLED);
    }

    /** Called by the turn's body right before it records the answer; {@code false} if the turn was cancelled. */
    public boolean commit() {
        return state.compareAndSet(State.RUNNING, State.COMMITTING);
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
