package io.github.achulaprasanna.agentic.execution;

import io.github.achulaprasanna.agentic.AssistantReply;
import io.github.achulaprasanna.agentic.action.PendingAction;

/**
 * Follows one turn. Called on the framework's threads, always before the turn's result completes; implementations must be quick and must not throw
 * (exceptions are logged and ignored). Exactly one of {@link #finished}, {@link #failed} or {@link #cancelled}
 * ends every turn that was started.
 */
public interface TurnListener {

    TurnListener NONE = new TurnListener() {};

    default void started(TurnHandle turn) {}

    default void progress(TurnHandle turn, TurnEvent event) {}

    /** An agent proposed a change: show the confirmation card (it is also in the reply's proposed actions). */
    default void actionProposed(TurnHandle turn, PendingAction action) {}

    default void finished(TurnHandle turn, AssistantReply reply) {}

    default void failed(TurnHandle turn, Throwable error) {}

    default void cancelled(TurnHandle turn, TurnCancelledException.Reason reason) {}
}
