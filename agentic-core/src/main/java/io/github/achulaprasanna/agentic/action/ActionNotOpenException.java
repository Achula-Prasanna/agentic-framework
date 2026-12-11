package io.github.achulaprasanna.agentic.action;

import io.github.achulaprasanna.agentic.AgenticException;

/** A confirm or cancel that can't be applied: the action is unknown, someone else's, expired or already decided. */
public class ActionNotOpenException extends AgenticException {

    public enum Reason {
        NOT_FOUND,
        /** Only the user who received the proposal may decide on it. */
        NOT_YOURS,
        EXPIRED,
        /** Confirmed, cancelled or superseded already (e.g. a second click on Confirm). */
        ALREADY_DECIDED
    }

    private final Reason reason;
    private final ActionStatus status;

    public ActionNotOpenException(Reason reason, ActionStatus status, String message) {
        super(message, null);
        this.reason = reason;
        this.status = status;
    }

    public Reason reason() {
        return reason;
    }

    /** The action's status, or {@code null} if it doesn't exist. */
    public ActionStatus status() {
        return status;
    }
}
