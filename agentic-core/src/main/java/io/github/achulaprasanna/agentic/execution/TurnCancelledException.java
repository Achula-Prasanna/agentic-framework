package io.github.achulaprasanna.agentic.execution;

import io.github.achulaprasanna.agentic.AgenticException;

/** A turn was stopped before it finished; nothing of it was recorded in the conversation. */
public class TurnCancelledException extends AgenticException {

    public enum Reason {
        /** {@link TurnHandle#cancel()} was called (e.g. the client went away, or the conversation was ended). */
        CANCELLED,
        /** The turn ran longer than {@code agentic.limits.timeout}. */
        TIMED_OUT
    }

    private final Reason reason;

    public TurnCancelledException(Reason reason, String message) {
        super(message, null);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
