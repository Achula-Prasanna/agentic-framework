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
import java.util.stream.Collectors;

/**
 * The human-in-the-loop bookkeeping around turns: which changes a running turn proposed (one change set per turn; they
 * go into its reply, or are withdrawn if the turn doesn't complete), putting confirmations back to open if their turn
 * ends before they ran, and the outcome message for the supervisor.
 */
final class ProposalTracker {

    /** Characters of a change's outcome the supervisor gets: room for ids and messages, not for payloads. */
    private static final int MAX_DETAILS = 600;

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

    /** A turn starts: nothing proposed yet, and what it proposes forms a new change set. */
    void reset(String conversationId) {
        byConversation.remove(conversationId);
        actions.newChangeSet(conversationId);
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

    /**
     * What the supervisor is told after a decision: the {@code action-outcome} prompt, filled with data. Each change is
     * one numbered entry: its summary, its result and the tool's or framework's details.
     */
    static String outcomeMessage(String template, String decision, List<PendingAction> changes) {
        String list = changes.stream()
                .map(a -> a.position() + ". " + a.summary() + "\n   result: " + a.status().name()
                        + details(a.outcome()))
                .collect(Collectors.joining("\n"));
        return PromptTemplate.from(template).apply(Map.of("decision", decision, "changes", list)).text();
    }

    /** The outcome, shortened: enough for new ids and error messages, never a whole payload. */
    private static String details(String outcome) {
        if (outcome == null || outcome.isBlank()) {
            return "";
        }
        String text = outcome.strip();
        return "\n   details: " + (text.length() > MAX_DETAILS ? text.substring(0, MAX_DETAILS) + "…" : text);
    }

    /**
     * Wraps the caller's listener for a confirm turn: if the turn ends before all its writes ran (cancelled, timed out
     * or failed first), the changes not yet run are open again, so a confirmation is never left hanging; a change
     * that ran or was skipped keeps its status. Runs before the caller's listener and before the turn's result completes.
     */
    TurnListener reopeningOnEarlyEnd(List<String> actionIds, TurnListener listener) {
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
                actionIds.forEach(actions::reopen);
                delegate.failed(turn, error);
            }

            @Override
            public void cancelled(TurnHandle turn, TurnCancelledException.Reason reason) {
                actionIds.forEach(actions::reopen);
                delegate.cancelled(turn, reason);
            }
        };
    }
}
