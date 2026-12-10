package io.github.achulaprasanna.agentic.execution;

import io.github.achulaprasanna.agentic.AssistantReply;

/**
 * Follows one turn. Called on the framework's threads, always before the turn's result completes; implementations must be quick and must not throw
 * (exceptions are logged and ignored). Exactly one of {@link #finished}, {@link #failed} or {@link #cancelled}
 * ends every turn that was started.
 */
public interface TurnListener {

    TurnListener NONE = new TurnListener() {};

    default void started(TurnHandle turn) {}

    default void progress(TurnHandle turn, TurnEvent event) {}

    default void finished(TurnHandle turn, AssistantReply reply) {}

    default void failed(TurnHandle turn, Throwable error) {}

    default void cancelled(TurnHandle turn, TurnCancelledException.Reason reason) {}
}
