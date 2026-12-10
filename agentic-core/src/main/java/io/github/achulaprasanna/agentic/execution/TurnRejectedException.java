package io.github.achulaprasanna.agentic.execution;

import io.github.achulaprasanna.agentic.AgenticException;

/** A turn was not started because a limit is reached. Thrown at once, on the caller's thread. */
public class TurnRejectedException extends AgenticException {

    public enum Reason {
        /** The server runs its maximum number of turns. */
        SERVER_BUSY,
        /** This user runs their maximum number of turns. */
        USER_BUSY,
        /** This conversation already has a turn running: one turn at a time per conversation. */
        CONVERSATION_BUSY
    }

    private final Reason reason;

    public TurnRejectedException(Reason reason, String message) {
        super(message, null);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
