package io.github.achulaprasanna.agentic.action;

import java.util.Set;

/**
 * Lifecycle of a {@link PendingAction}:
 * <pre>
 * PROPOSED ──confirm──▶ CONFIRMED ──▶ EXECUTING ──▶ EXECUTED | FAILED
 *    │                      │                └──▶ DENIED (permission gone) | STALE (data changed)
 *    │                      └──(the confirm turn could not start)──▶ PROPOSED
 *    ├──cancel──▶ CANCELLED
 *    ├──ttl────▶ EXPIRED
 *    └──a newer proposal in the conversation──▶ SUPERSEDED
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
    SUPERSEDED;

    public static final Set<ActionStatus> FINAL = Set.of(EXECUTED, FAILED, DENIED, STALE, CANCELLED, EXPIRED, SUPERSEDED);

    public boolean isOpen() {
        return this == PROPOSED;
    }

    public boolean isFinal() {
        return FINAL.contains(this);
    }
}
