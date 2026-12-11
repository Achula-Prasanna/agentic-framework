package io.github.achulaprasanna.agentic;

import dev.langchain4j.model.input.PromptTemplate;
import io.github.achulaprasanna.agentic.action.ActionService;
import io.github.achulaprasanna.agentic.action.PendingAction;
import io.github.achulaprasanna.agentic.execution.TurnCancelledException;
import io.github.achulaprasanna.agentic.execution.TurnEvent;
import io.github.achulaprasanna.agentic.execution.TurnExecutor;
import io.github.achulaprasanna.agentic.execution.TurnHandle;
import io.github.achulaprasanna.agentic.execution.TurnListener;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The human-in-the-loop bookkeeping around turns: which changes a running turn proposed (they go into its reply, or
 * are withdrawn if the turn doesn't complete), and putting a confirmation back to open if its turn ends before the
 * write started.
 */
final class ProposalTracker {

    private final ActionService actions;
    /** Actions proposed during the conversation's running turn (one turn per conversation at a time). */
    private final Map<String, List<PendingAction>> byConversation = new ConcurrentHashMap<>();

    ProposalTracker(ActionService actions, TurnExecutor executor) {
        this.actions = actions;
        actions.onProposal((conversationId, action) -> {
            byConversation.computeIfAbsent(conversationId, k -> new CopyOnWriteArrayList<>()).add(action);
            executor.actionProposed(conversationId, action);
        });
    }

    /** A turn starts: nothing proposed yet. */
    void reset(String conversationId) {
        byConversation.remove(conversationId);
    }

    /** The turn completed: what it proposed goes into its reply. */
    List<PendingAction> drain(String conversationId) {
        List<PendingAction> proposed = byConversation.remove(conversationId);
        return proposed == null ? List.of() : List.copyOf(proposed);
    }

    /** The turn didn't complete: the user never sees what it proposed, so nobody may confirm it. */
    void withdrawUnseen(String conversationId) {
        List<PendingAction> unseen = byConversation.remove(conversationId);
        if (unseen != null) {
            unseen.forEach(a -> actions.withdraw(a.id(), "the turn that proposed it did not complete"));
        }
    }

    /** What the supervisor is told after a decision: the {@code action-outcome} prompt, filled with data. */
    static String outcomeMessage(String template, PendingAction action, String decision) {
        return PromptTemplate.from(template).apply(Map.of(
                        "summary", action.summary(),
                        "decision", decision,
                        "status", action.status().name(),
                        "outcome", action.outcome() == null ? "" : action.outcome()))
                .text();
    }

    /**
     * Wraps the caller's listener for a confirm turn: if the turn ends before the write started (cancelled, timed out
     * or failed first), the action is open again, so a confirmation is never left hanging; after the write started
     * this does nothing. Runs before the caller's listener and before the turn's result completes.
     */
    TurnListener reopeningOnEarlyEnd(String actionId, TurnListener listener) {
        TurnListener delegate = listener == null ? TurnListener.NONE : listener;
        return new TurnListener() {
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
        };
    }
}
