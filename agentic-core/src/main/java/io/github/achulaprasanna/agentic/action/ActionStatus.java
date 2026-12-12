package io.github.achulaprasanna.agentic.action;

import java.util.Set;

/**
 * Lifecycle of a {@link PendingAction}:
 * <pre>
 * PROPOSED ──confirm──▶ CONFIRMED ──▶ EXECUTING ──▶ EXECUTED | FAILED | DENIED (permission gone)
 *    │                      │  │  └──checked before the set's first write──▶ STALE (data changed) | FAILED
 *    │                      │  └──an earlier change in its set was not carried out──▶ SKIPPED
 *    │                      └──(the confirm turn could not start or ended before it ran)──▶ PROPOSED
 *    ├──cancel, or left out when the user confirmed the rest of its set──▶ CANCELLED
 *    ├──ttl────▶ EXPIRED
 *    ├──a newer change set in the conversation──▶ SUPERSEDED
 *    └──the turn that proposed it did not complete (failed, cancelled, timed out)──▶ WITHDRAWN
 * </pre>
 * Only {@code PROPOSED} is open (waiting for the user); every transition is atomic, so a decision is taken once.
 */
public enum ActionStatus {
    PROPOSED,
    CONFIRMED,
    EXECUTING,
    EXECUTED,
    FAILED,
    DENIED,
    STALE,
    CANCELLED,
    EXPIRED,
    SUPERSEDED,
    /** Confirmed, but not run: an earlier change in its change set was not carried out. */
    SKIPPED,
    /** The turn that proposed it did not complete, so the user never saw it. */
    WITHDRAWN;

    public static final Set<ActionStatus> FINAL =
            Set.of(EXECUTED, FAILED, DENIED, STALE, CANCELLED, EXPIRED, SUPERSEDED, SKIPPED, WITHDRAWN);

    public boolean isOpen() {
        return this == PROPOSED;
    }

    public boolean isFinal() {
        return FINAL.contains(this);
    }
}
