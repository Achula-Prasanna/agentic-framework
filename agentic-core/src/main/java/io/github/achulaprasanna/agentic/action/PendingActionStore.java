package io.github.achulaprasanna.agentic.action;

import java.util.List;
import java.util.Optional;

/**
 * Where pending actions are kept. Phase 5 keeps them in memory ({@link InMemoryPendingActionStore}); Phase 4
 * persists them, so a confirmation still works after a restart. Every status change goes through
 * {@link #transition}, which must be atomic: it is what makes a decision happen exactly once.
 */
public interface PendingActionStore {

    void insert(PendingAction action);

    Optional<PendingAction> find(String actionId);

    /**
     * Replaces the action only if its status is still {@code expected}.
     *
     * @return {@code true} if replaced; {@code false} if the action is gone or its status changed meanwhile
     */
    boolean transition(String actionId, ActionStatus expected, PendingAction updated);

    /** The conversation's actions, newest first (the latest change set first, its last change first), at most
     * {@code limit}. */
    List<PendingAction> recent(String conversationId, int limit);

    /** The actions of one change set, in {@code position} order; empty if there is none. */
    List<PendingAction> changeSet(String conversationId, String changeSetId);

    /** Forgets a conversation's actions (it ended or was idle too long; see {@code ConversationTranscript}). */
    default void release(String conversationId) {}
}
